package app.buddy.assistant;

import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import java.util.concurrent.CancellationException;

import org.junit.Test;

public class LinuxInstallCancellationTest {
    @Test
    public void interruptedWorkerIsCancelledWithoutClearingInterruptFlag() {
        Thread.currentThread().interrupt();
        try {
            Linux.checkInstallCancelled();
            fail("Expected cancellation when the install worker is interrupted");
        } catch (CancellationException expected) {
            assertTrue("Cancellation must preserve the interrupt flag",
                    Thread.currentThread().isInterrupted());
        } finally {
            // Do not leak the test thread's interrupt state into the JUnit runner.
            Thread.interrupted();
        }
    }

    @Test
    public void activeWorkerPassesCancellationCheck() {
        assertTrue("Test starts with a clear interrupt flag",
                !Thread.currentThread().isInterrupted());
        Linux.checkInstallCancelled();
        assertTrue("Cancellation check must not interrupt an active worker",
                !Thread.currentThread().isInterrupted());
    }
}
