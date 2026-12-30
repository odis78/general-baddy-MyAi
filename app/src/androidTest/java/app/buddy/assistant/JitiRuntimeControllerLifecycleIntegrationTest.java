package app.buddy.assistant;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import android.content.Context;

import androidx.test.platform.app.InstrumentationRegistry;

import org.junit.Test;

import java.io.IOException;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

public final class JitiRuntimeControllerLifecycleIntegrationTest {
    private static final long WAIT_SECONDS = 8L;

    @Test
    public void startThenTerminalStopCancelsActiveWorkerAndDrainsQueuedStop() throws Exception {
        JitiRuntimeController controller = newController();
        CountDownLatch startEntered = new CountDownLatch(1);
        CountDownLatch startInterrupted = new CountDownLatch(1);
        CountDownLatch stopEntered = new CountDownLatch(1);
        CountDownLatch stopRelease = new CountDownLatch(1);
        ListenerResult start = new ListenerResult();
        ListenerResult stop = new ListenerResult();
        try {
            submit(controller, start, interruptibleWork(startEntered, startInterrupted), false, false, "start", true);
            await(startEntered, "Start worker did not enter");
            submit(controller, stop, () -> {
                stopEntered.countDown();
                await(stopRelease, "Stop worker release timed out");
                return true;
            }, true, true, "stop", false);

            await(start.finished, "Cancelled Start callback did not finish");
            await(stopEntered, "Terminal Stop did not run after Start cancellation");
            assertFalse("Cancelled Start must report false", start.value());
            assertTrue("Active Start worker must observe interruption", startInterrupted.getCount() == 0);
            stopRelease.countDown();
            await(stop.finished, "Terminal Stop callback did not finish");
            assertTrue("Terminal Stop work should complete", stop.value());
        } finally {
            stopRelease.countDown();
            controller.shutdown();
        }
    }

    @Test
    public void startStopStartRejectsNewStartUntilTerminalStopFinishes() throws Exception {
        JitiRuntimeController controller = newController();
        CountDownLatch startEntered = new CountDownLatch(1);
        CountDownLatch startInterrupted = new CountDownLatch(1);
        CountDownLatch stopEntered = new CountDownLatch(1);
        CountDownLatch stopRelease = new CountDownLatch(1);
        ListenerResult firstStart = new ListenerResult();
        ListenerResult duplicateStart = new ListenerResult();
        ListenerResult stop = new ListenerResult();
        ListenerResult prematureStart = new ListenerResult();
        ListenerResult retryStart = new ListenerResult();
        try {
            submit(controller, firstStart, interruptibleWork(startEntered, startInterrupted), false, false, "start", true);
            await(startEntered, "First Start worker did not enter");
            submit(controller, duplicateStart, () -> true, false, false, "start", true);
            await(duplicateStart.finished, "Duplicate Start rejection was not reported");
            assertFalse("A second Start must not enter while the first Start is active", duplicateStart.value());
            submit(controller, stop, () -> {
                stopEntered.countDown();
                await(stopRelease, "Stop worker release timed out");
                return true;
            }, true, true, "stop", false);
            await(stopEntered, "Terminal Stop did not become active");

            submit(controller, prematureStart, () -> true, false, false, "start", true);
            await(prematureStart.finished, "Premature Start rejection was not reported");
            assertFalse("Start must not enter ahead of an active terminal Stop", prematureStart.value());
            assertFalse("Original Start must be cancelled", firstStart.value());

            stopRelease.countDown();
            await(stop.finished, "Terminal Stop did not finish");
            submit(controller, retryStart, () -> true, false, false, "start", true);
            await(retryStart.finished, "New Start after Stop did not finish");
            assertTrue("Start should be admitted after Stop releases the gate", retryStart.value());
        } finally {
            stopRelease.countDown();
            controller.shutdown();
        }
    }

    @Test
    public void duplicateTerminalStopIsRejectedWhileFirstStopIsActive() throws Exception {
        JitiRuntimeController controller = newController();
        CountDownLatch stopEntered = new CountDownLatch(1);
        CountDownLatch stopRelease = new CountDownLatch(1);
        ListenerResult firstStop = new ListenerResult();
        ListenerResult duplicateStop = new ListenerResult();
        try {
            submit(controller, firstStop, () -> {
                stopEntered.countDown();
                await(stopRelease, "First Stop release timed out");
                return true;
            }, true, true, "stop", false);
            await(stopEntered, "First terminal Stop did not enter");
            submit(controller, duplicateStop, () -> true, true, true, "stop", false);
            await(duplicateStop.finished, "Duplicate Stop rejection was not reported");
            assertFalse("A duplicate terminal Stop must be rejected while the first is active",
                    duplicateStop.value());
            stopRelease.countDown();
            await(firstStop.finished, "First terminal Stop did not finish");
            assertTrue("First terminal Stop should complete", firstStop.value());
        } finally {
            stopRelease.countDown();
            controller.shutdown();
        }
    }

    @Test
    public void userStartPreemptsMonitorAndRunsOnlyAfterMonitorCallback() throws Exception {
        JitiRuntimeController controller = newController();
        CountDownLatch monitorEntered = new CountDownLatch(1);
        CountDownLatch monitorInterrupted = new CountDownLatch(1);
        ListenerResult monitor = new ListenerResult();
        ListenerResult start = new ListenerResult();
        try {
            submit(controller, monitor, interruptibleWork(monitorEntered, monitorInterrupted),
                    false, false, "monitor", false);
            await(monitorEntered, "Monitor worker did not enter");
            submit(controller, start, () -> {
                assertTrue("Queued Start must wait for Monitor completion", monitor.finished.getCount() == 0);
                return true;
            }, false, false, "start", true);

            await(monitor.finished, "Superseded Monitor callback did not finish");
            await(start.finished, "Queued Start did not run");
            assertFalse("Monitor must be cancelled by user Start", monitor.value());
            assertTrue("Monitor worker must be interrupted", monitorInterrupted.getCount() == 0);
            assertTrue("Queued Start should complete", start.value());
        } finally {
            controller.shutdown();
        }
    }

    @Test
    public void profileRestartPreemptsStartAndBlocksAnotherStartUntilRestartCompletes() throws Exception {
        JitiRuntimeController controller = newController();
        CountDownLatch startEntered = new CountDownLatch(1);
        CountDownLatch startInterrupted = new CountDownLatch(1);
        CountDownLatch restartEntered = new CountDownLatch(1);
        CountDownLatch restartRelease = new CountDownLatch(1);
        ListenerResult start = new ListenerResult();
        ListenerResult restart = new ListenerResult();
        ListenerResult duplicateStart = new ListenerResult();
        try {
            submit(controller, start, interruptibleWork(startEntered, startInterrupted),
                    false, false, "start", true);
            await(startEntered, "Start worker did not enter");
            submit(controller, restart, () -> {
                restartEntered.countDown();
                await(restartRelease, "Profile Restart release timed out");
                return true;
            }, true, false, "stop", false);
            await(restartEntered, "Queued profile Restart did not run");

            submit(controller, duplicateStart, () -> true, false, false, "start", true);
            await(duplicateStart.finished, "Start rejection during Restart was not reported");
            assertFalse("New Start must wait until profile Restart completes", duplicateStart.value());
            assertFalse("Original Start must be cancelled by Restart", start.value());

            restartRelease.countDown();
            await(restart.finished, "Profile Restart callback did not finish");
            assertTrue("Profile Restart should complete", restart.value());
        } finally {
            restartRelease.countDown();
            controller.shutdown();
        }
    }

    @Test
    public void exceptionReleasesControllerAdmissionAndAllowsStartRetry() throws Exception {
        JitiRuntimeController controller = newController();
        ListenerResult failed = new ListenerResult();
        ListenerResult retry = new ListenerResult();
        try {
            submit(controller, failed, () -> { throw new IOException("injected test failure"); },
                    false, false, "start", true);
            await(failed.finished, "Exception callback did not finish");
            assertFalse("Exception path must report failure", failed.value());

            submit(controller, retry, () -> true, false, false, "start", true);
            await(retry.finished, "Retry Start callback did not finish");
            assertTrue("Gate must be released after exception so retry can run", retry.value());
        } finally {
            controller.shutdown();
        }
    }

    @Test
    public void monitorCanBeCancelledByTerminalStop() throws Exception {
        JitiRuntimeController controller = newController();
        CountDownLatch monitorEntered = new CountDownLatch(1);
        CountDownLatch monitorInterrupted = new CountDownLatch(1);
        CountDownLatch stopEntered = new CountDownLatch(1);
        ListenerResult monitor = new ListenerResult();
        ListenerResult stop = new ListenerResult();
        try {
            submit(controller, monitor, interruptibleWork(monitorEntered, monitorInterrupted),
                    false, false, "monitor", false);
            await(monitorEntered, "Monitor worker did not enter");
            submit(controller, stop, () -> {
                stopEntered.countDown();
                return true;
            }, true, true, "stop", false);

            await(monitor.finished, "Cancelled Monitor callback did not finish");
            await(stopEntered, "Terminal Stop did not run after Monitor cancellation");
            await(stop.finished, "Terminal Stop callback did not finish");
            assertFalse("Monitor must be cancelled by Stop", monitor.value());
            assertTrue("Monitor worker must be interrupted", monitorInterrupted.getCount() == 0);
            assertTrue("Stop must complete after Monitor exits", stop.value());
        } finally {
            controller.shutdown();
        }
    }

    private static JitiRuntimeController newController() {
        Context context = InstrumentationRegistry.getInstrumentation().getTargetContext().getApplicationContext();
        return new JitiRuntimeController(context);
    }

    private static WorkBody interruptibleWork(CountDownLatch entered, CountDownLatch interrupted) {
        return () -> {
            entered.countDown();
            try {
                new CountDownLatch(1).await();
                return true;
            } catch (InterruptedException cancelled) {
                interrupted.countDown();
                throw cancelled;
            }
        };
    }

    private static void submit(JitiRuntimeController controller, JitiRuntimeController.Listener listener,
                               WorkBody body, boolean stopOperation, boolean terminalStop,
                               String operationKind, boolean priorityStart) throws Exception {
        Class<?> workType = Class.forName(JitiRuntimeController.class.getName() + "$Work");
        InvocationHandler handler = (proxy, method, args) -> {
            if ("run".equals(method.getName())) return body.run();
            if ("toString".equals(method.getName())) return "LifecycleIntegrationTestWork";
            return null;
        };
        Object work = Proxy.newProxyInstance(workType.getClassLoader(), new Class<?>[]{workType}, handler);
        Method submit = JitiRuntimeController.class.getDeclaredMethod("submitInternal",
                JitiRuntimeController.Listener.class, workType, boolean.class, boolean.class,
                String.class, boolean.class);
        submit.setAccessible(true);
        submit.invoke(controller, listener, work, stopOperation, terminalStop, operationKind, priorityStart);
    }

    private static void await(CountDownLatch latch, String message) throws InterruptedException {
        assertTrue(message, latch.await(WAIT_SECONDS, TimeUnit.SECONDS));
    }

    private interface WorkBody {
        boolean run() throws Exception;
    }

    private static final class ListenerResult implements JitiRuntimeController.Listener {
        final CountDownLatch finished = new CountDownLatch(1);
        final AtomicReference<Boolean> result = new AtomicReference<>(false);
        final AtomicBoolean called = new AtomicBoolean(false);

        @Override public void onProgress(String message) { }

        @Override public void onFinished(boolean success) {
            result.set(success);
            called.set(true);
            finished.countDown();
        }

        boolean value() {
            return called.get() && Boolean.TRUE.equals(result.get());
        }
    }
}
