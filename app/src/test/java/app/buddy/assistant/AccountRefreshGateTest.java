package app.buddy.assistant;

import org.junit.Test;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.atomic.AtomicInteger;
import static org.junit.Assert.*;

public class AccountRefreshGateTest {
    @Test public void rejectsDuplicateRefreshUntilCurrentCheckFinishes() {
        Account.RefreshGate gate = new Account.RefreshGate();
        assertTrue(gate.tryStart());
        assertFalse(gate.tryStart());
        gate.finish();
        assertTrue(gate.tryStart());
    }

    @Test public void concurrentScreenResumesStartOnlyOneCheck() throws Exception {
        final Account.RefreshGate gate = new Account.RefreshGate();
        final int callers = 24;
        final CountDownLatch ready = new CountDownLatch(callers);
        final CountDownLatch start = new CountDownLatch(1);
        final AtomicInteger accepted = new AtomicInteger();
        List<Thread> threads = new ArrayList<>();
        for (int i = 0; i < callers; i++) {
            Thread thread = new Thread(() -> {
                ready.countDown();
                try {
                    start.await();
                    if (gate.tryStart()) accepted.incrementAndGet();
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
            });
            threads.add(thread);
            thread.start();
        }
        ready.await();
        start.countDown();
        for (Thread thread : threads) thread.join();
        assertEquals(1, accepted.get());
        assertTrue(gate.tryStart() == false);
        gate.finish();
        assertTrue(gate.tryStart());
    }

    @Test public void gateCanBeReusedAfterWorkerFailureCleanup() {
        Account.RefreshGate gate = new Account.RefreshGate();
        assertTrue(gate.tryStart());
        try {
            throw new IllegalStateException("simulated worker failure");
        } catch (IllegalStateException expected) {
            gate.finish();
        }
        assertTrue(gate.tryStart());
    }

    @Test public void finishIsSafeWhenWorkerNeverStarted() {
        Account.RefreshGate gate = new Account.RefreshGate();
        assertTrue(gate.tryStart());
        gate.finish();
        assertFalse(gate.tryStart() == false);
    }
}
