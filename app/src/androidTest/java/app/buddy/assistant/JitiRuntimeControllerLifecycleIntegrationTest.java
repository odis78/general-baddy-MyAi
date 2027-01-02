package app.buddy.assistant;

import static org.junit.Assert.assertEquals;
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


    @Test
    public void unifiedStartRunsTheRealSequenceInDependencyOrder() throws Exception {
        Context context = InstrumentationRegistry.getInstrumentation().getTargetContext().getApplicationContext();
        context.getSharedPreferences("runtime", Context.MODE_PRIVATE).edit()
                .putBoolean("rea_enabled", false).commit();
        FakeStartupHooks hooks = new FakeStartupHooks(false);
        JitiRuntimeController controller = new JitiRuntimeController(context, hooks);
        hooks.controller = controller;
        ListenerResult result = new ListenerResult();
        try {
            controller.startAll(result);
            await(result.finished, "Unified start sequence did not finish");
            assertTrue("All required core profiles should be ready", result.value());
            assertEquals(java.util.Arrays.asList(
                    "buddy-mcp", "control-plane-key", "linux",
                    "start:buddy-tunnel", "node", "helpers",
                    "start:rea-bridge", "start:droidmcp", "final-audit"), hooks.calls);
        } finally {
            controller.shutdown();
            context.getSharedPreferences("runtime", Context.MODE_PRIVATE).edit()
                    .remove("rea_enabled").commit();
        }
    }

    @Test
    public void unifiedStartNeverLaunchesDroidMcpWhenBridgeFails() throws Exception {
        Context context = InstrumentationRegistry.getInstrumentation().getTargetContext().getApplicationContext();
        context.getSharedPreferences("runtime", Context.MODE_PRIVATE).edit()
                .putBoolean("rea_enabled", false).commit();
        FakeStartupHooks hooks = new FakeStartupHooks(false);
        hooks.bridgeReady = false;
        JitiRuntimeController controller = new JitiRuntimeController(context, hooks);
        hooks.controller = controller;
        ListenerResult result = new ListenerResult();
        try {
            controller.startAll(result);
            await(result.finished, "Bridge-failure startup did not finish");
            assertFalse("A failed Bridge must keep unified readiness false", result.value());
            assertFalse("DroidMCP must remain withheld until Bridge READY",
                    hooks.calls.contains("start:droidmcp"));
            assertTrue(hooks.calls.contains("final-audit"));
        } finally {
            controller.shutdown();
            context.getSharedPreferences("runtime", Context.MODE_PRIVATE).edit()
                    .remove("rea_enabled").commit();
        }
    }

    @Test
    public void helperPreparationFailureWithholdsBothDependentProfiles() throws Exception {
        Context context = InstrumentationRegistry.getInstrumentation().getTargetContext().getApplicationContext();
        context.getSharedPreferences("runtime", Context.MODE_PRIVATE).edit()
                .putBoolean("rea_enabled", false).commit();
        FakeStartupHooks hooks = new FakeStartupHooks(false);
        hooks.helpersReady = false;
        JitiRuntimeController controller = new JitiRuntimeController(context, hooks);
        hooks.controller = controller;
        ListenerResult result = new ListenerResult();
        try {
            controller.startAll(result);
            await(result.finished, "Helper-failure startup did not finish");
            assertFalse(result.value());
            assertFalse(hooks.calls.contains("start:rea-bridge"));
            assertFalse(hooks.calls.contains("start:droidmcp"));
            assertTrue(hooks.calls.contains("final-audit"));
        } finally {
            controller.shutdown();
            context.getSharedPreferences("runtime", Context.MODE_PRIVATE).edit()
                    .remove("rea_enabled").commit();
        }
    }

    @Test
    public void enabledReaWithoutAcceptedChannelReceiptDoesNotBecomeReady() throws Exception {
        Context context = InstrumentationRegistry.getInstrumentation().getTargetContext().getApplicationContext();
        context.getSharedPreferences("runtime", Context.MODE_PRIVATE).edit()
                .putBoolean("rea_enabled", true).commit();
        FakeStartupHooks hooks = new FakeStartupHooks(true);
        hooks.reaChannelReady = false;
        JitiRuntimeController controller = new JitiRuntimeController(context, hooks);
        hooks.controller = controller;
        ListenerResult result = new ListenerResult();
        try {
            controller.startAll(result);
            await(result.finished, "REA evidence startup did not finish");
            assertFalse("Local REA runtime alone must not be reported as full channel READY", result.value());
            assertEquals(2, count(hooks.calls, "start:buddy-tunnel"));
            assertEquals("AVAILABLE", snapshotStatus(controller, "rea-android"));
            assertTrue(hooks.calls.indexOf("start:rea-bridge") < hooks.calls.indexOf("start:droidmcp"));
        } finally {
            controller.shutdown();
            context.getSharedPreferences("runtime", Context.MODE_PRIVATE).edit()
                    .remove("rea_enabled").commit();
        }
    }

    private static int count(java.util.List<String> values, String expected) {
        int result = 0;
        for (String value : values) if (expected.equals(value)) result++;
        return result;
    }

    private static String snapshotStatus(JitiRuntimeController controller, String id) throws Exception {
        java.lang.reflect.Field field = JitiRuntimeController.class.getDeclaredField("store");
        field.setAccessible(true);
        app.jiti.controlcenter.storage.EventStore store =
                (app.jiti.controlcenter.storage.EventStore) field.get(controller);
        app.jiti.controlcenter.core.RuntimeSnapshot snapshot = store.snapshot(id);
        return snapshot == null ? "MISSING" : snapshot.status.name();
    }

    private static void recordSnapshot(JitiRuntimeController controller, String id,
                                       app.jiti.controlcenter.core.ComponentStatus status) throws Exception {
        java.lang.reflect.Method record = JitiRuntimeController.class.getDeclaredMethod(
                "record", String.class, app.jiti.controlcenter.core.ComponentStatus.class,
                int.class, String.class);
        record.setAccessible(true);
        record.invoke(controller, id, status, 0, "integration-test evidence");
    }

    private static final class FakeStartupHooks implements JitiRuntimeController.StartupHooks {
        final java.util.List<String> calls = new java.util.ArrayList<>();
        final boolean reaEnabled;
        JitiRuntimeController controller;
        boolean bridgeReady = true;
        boolean helpersReady = true;
        boolean reaChannelReady = true;
        boolean droidStarted;

        FakeStartupHooks(boolean reaEnabled) { this.reaEnabled = reaEnabled; }

        @Override public void requireBuddyMcp() { calls.add("buddy-mcp"); }
        @Override public void requireControlPlaneKey() { calls.add("control-plane-key"); }
        @Override public void installLinux() { calls.add("linux"); }
        @Override public boolean isReaEnabled() { return reaEnabled; }
        @Override public boolean hasLegacyReaConflict() { return false; }
        @Override public void ensureReaReady(JitiRuntimeController.StartupProgress progress) {
            calls.add("rea-install");
        }
        @Override public boolean isReaReady() { return true; }
        @Override public void ensureHelperNodeRuntime() { calls.add("node"); }
        @Override public void ensureHelperServers() {
            calls.add("helpers");
            if (!helpersReady) throw new IllegalStateException("injected helper preparation failure");
        }
        @Override public boolean startProfile(String id, JitiRuntimeController.Listener listener) {
            calls.add("start:" + id);
            if ("rea-bridge".equals(id)) return bridgeReady;
            if ("droidmcp".equals(id)) { droidStarted = true; return bridgeReady; }
            return true;
        }
        @Override public void checkAllInternal() {
            calls.add("final-audit");
            try {
                recordSnapshot(controller, "buddy-mcp", app.jiti.controlcenter.core.ComponentStatus.READY);
                recordSnapshot(controller, "buddy-mcp-auth", app.jiti.controlcenter.core.ComponentStatus.READY);
                recordSnapshot(controller, "buddy-tools", app.jiti.controlcenter.core.ComponentStatus.READY);
                recordSnapshot(controller, "buddy-linux", app.jiti.controlcenter.core.ComponentStatus.AVAILABLE);
                recordSnapshot(controller, "buddy-tunnel", app.jiti.controlcenter.core.ComponentStatus.READY);
                recordSnapshot(controller, "rea-bridge", helpersReady && bridgeReady
                        ? app.jiti.controlcenter.core.ComponentStatus.READY
                        : app.jiti.controlcenter.core.ComponentStatus.NOT_READY);
                recordSnapshot(controller, "droidmcp", helpersReady && bridgeReady && droidStarted
                        ? app.jiti.controlcenter.core.ComponentStatus.READY
                        : app.jiti.controlcenter.core.ComponentStatus.NOT_READY);
                recordSnapshot(controller, "rea-android", !reaEnabled
                        ? app.jiti.controlcenter.core.ComponentStatus.STOPPED
                        : reaChannelReady ? app.jiti.controlcenter.core.ComponentStatus.READY
                        : app.jiti.controlcenter.core.ComponentStatus.AVAILABLE);
            } catch (Exception error) {
                throw new AssertionError("Could not write controlled readiness snapshots", error);
            }
        }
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
