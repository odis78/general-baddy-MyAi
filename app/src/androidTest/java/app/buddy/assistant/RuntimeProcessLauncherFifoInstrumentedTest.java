package app.buddy.assistant;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertTrue;

import android.content.Context;
import android.system.ErrnoException;
import android.system.Os;
import android.system.OsConstants;

import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;

import org.junit.Test;
import org.junit.runner.RunWith;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.InputStream;
import java.io.FileDescriptor;
import java.io.OutputStream;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;

@RunWith(AndroidJUnit4.class)
public class RuntimeProcessLauncherFifoInstrumentedTest {
    @Test
    public void javaWriterHandsOffOneShotSecretThroughRealFifo() throws Exception {
        Context context = InstrumentationRegistry.getInstrumentation().getTargetContext();
        File fifo = new File(context.getCacheDir(), "buddy-fifo-" + System.nanoTime());
        byte[] expected = "synthetic-fifo-test-secret".getBytes(StandardCharsets.UTF_8);
        FileDescriptor readerFd = null;
        Thread writerThread = null;
        FutureTask<Void> writerTask = null;
        try {
            Os.mkfifo(fifo.getAbsolutePath(), 0600);

            Method writer = RuntimeProcessLauncher.class.getDeclaredMethod(
                    "writeSecretFifo", File.class, String.class, Process.class);
            writer.setAccessible(true);
            writerTask = new FutureTask<>(() -> {
                try {
                    writer.invoke(null, fifo, new String(expected, StandardCharsets.UTF_8),
                            new AlwaysAliveProcess());
                    return null;
                } catch (InvocationTargetException error) {
                    Throwable cause = error.getCause();
                    if (cause instanceof Exception) throw (Exception) cause;
                    throw new RuntimeException(cause);
                }
            });
            writerThread = new Thread(writerTask, "buddy-fifo-instrumentation-test");
            writerThread.start();
            // Let the writer observe ENXIO before a reader appears; it must retry safely.
            Thread.sleep(150);
            readerFd = Os.open(fifo.getAbsolutePath(),
                    OsConstants.O_RDONLY | OsConstants.O_NONBLOCK, 0);

            ByteArrayOutputStream received = new ByteArrayOutputStream();
            byte[] buffer = new byte[128];
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
            while (received.size() < expected.length && System.nanoTime() < deadline) {
                try {
                    int count = Os.read(readerFd, buffer, 0, buffer.length);
                    if (count > 0) received.write(buffer, 0, count);
                } catch (ErrnoException error) {
                    if (error.errno != OsConstants.EAGAIN) throw error;
                }
                if (received.size() < expected.length) Thread.sleep(10);
            }

            assertArrayEquals("FIFO reader must receive the exact one-shot secret",
                    expected, received.toByteArray());
            writerTask.get(5, TimeUnit.SECONDS);
            writerThread.join(1000);
            assertTrue("writer thread must finish after one successful handoff",
                    !writerThread.isAlive());
        } finally {
            if (writerThread != null && writerThread.isAlive()) {
                writerThread.interrupt();
                writerThread.join(1500);
            }
            if (readerFd != null) Os.close(readerFd);
            if (fifo.exists()) fifo.delete();
        }
    }

    private static final class AlwaysAliveProcess extends Process {
        @Override public OutputStream getOutputStream() { return new ByteArrayOutputStream(); }
        @Override public InputStream getInputStream() { return new ByteArrayInputStream(new byte[0]); }
        @Override public InputStream getErrorStream() { return new ByteArrayInputStream(new byte[0]); }
        @Override public int waitFor() { return 0; }
        @Override public int exitValue() { return 0; }
        @Override public void destroy() { }
        @Override public boolean isAlive() { return true; }
    }
}
