package app.buddy.assistant;

import android.content.Context;

import java.io.File;
import java.util.concurrent.TimeUnit;

/** Owns one exact Process handle; it never kills a process by a stale PID alone. */
final class RuntimeSupervisor {
    private static final long START_TIMEOUT_MS = 30000;
    private static final long POLL_INTERVAL_MS = 500;
    private static final long STOP_TIMEOUT_MS = 5000;

    interface Starter { Process start() throws Exception; }

    private final Context app;
    private final RuntimeStateMachine machine = new RuntimeStateMachine();
    private final Starter starter;
    private final boolean requireBuddyMcp;
    private Process tunnelProcess;
    private File runtimeDir;
    private String lastError = "";
    private long buddyMcpProbeAtMs;
    private boolean buddyMcpProbeDone;
    private boolean buddyMcpProbeResult;

    RuntimeSupervisor(Context context) {
        this(context, new File(context.getApplicationContext().getFilesDir(), "runtime/tunnel-client"),
                () -> RuntimeProcessLauncher.startConfigured(context.getApplicationContext()), true);
    }

    RuntimeSupervisor(Context context, File runtimeDirectory, Starter processStarter, boolean requiresBuddyMcp) {
        this.app = context.getApplicationContext();
        if (runtimeDirectory == null || processStarter == null) {
            throw new IllegalArgumentException("Runtime supervisor inputs are incomplete");
        }
        this.runtimeDir = runtimeDirectory;
        this.starter = processStarter;
        this.requireBuddyMcp = requiresBuddyMcp;
    }

    synchronized boolean start() throws Exception {
        if (machine.state() == RuntimeStateMachine.State.READY
                && tunnelProcess != null && tunnelProcess.isAlive()
                && (!requireBuddyMcp || isBuddyMcpReady())
                && RuntimeHealthProbe.isReady(new File(runtimeDir, "health.url"))) {
            return true;
        }
        if (machine.state() == RuntimeStateMachine.State.READY
                || machine.state() == RuntimeStateMachine.State.UNHEALTHY
                || machine.state() == RuntimeStateMachine.State.STARTING) {
            if (machine.state() != RuntimeStateMachine.State.UNHEALTHY) {
                machine.transition(RuntimeStateMachine.State.UNHEALTHY);
            }
            stopInternal();
        } else if (machine.state() == RuntimeStateMachine.State.STOPPING) {
            stopInternal();
        }

        machine.transition(RuntimeStateMachine.State.STARTING);
        if (requireBuddyMcp && !isBuddyMcpReady()) {
            boolean listenerOccupied = RuntimeHealthProbe.isLoopbackPortOpen(McpServer.PORT);
            lastError = listenerOccupied
                    ? "Buddy MCP port " + McpServer.PORT + " is occupied by a different Buddy build; release the old listener before cutover"
                    : "Buddy MCP initialize/tools/list/ping probe failed on 127.0.0.1:" + McpServer.PORT;
            machine.transition(RuntimeStateMachine.State.UNHEALTHY);
            stopInternal();
            return false;
        }
        try {
            tunnelProcess = starter.start();
            long deadline = System.currentTimeMillis() + START_TIMEOUT_MS;
            while (System.currentTimeMillis() < deadline) {
                if (tunnelProcess == null || !tunnelProcess.isAlive()) break;
                if (RuntimeHealthProbe.isReady(new File(runtimeDir, "health.url"))) {
                    RuntimeProcessLauncher.cleanupSecretFiles(runtimeDir);
                    machine.transition(RuntimeStateMachine.State.READY);
                    lastError = "";
                    return true;
                }
                Thread.sleep(POLL_INTERVAL_MS);
            }
            lastError = tunnelProcess != null && !tunnelProcess.isAlive()
                    ? "Tunnel Client exited before readiness" : "Tunnel Client readiness timeout";
            machine.transition(RuntimeStateMachine.State.UNHEALTHY);
            stopInternal();
            return false;
        } catch (Exception e) {
            lastError = safeMessage(e);
            if (machine.state() == RuntimeStateMachine.State.STARTING) {
                machine.transition(RuntimeStateMachine.State.UNHEALTHY);
            }
            stopInternal();
            throw e;
        }
    }

    synchronized boolean isMcpDiscovered(int expectedTools) {
        return tunnelProcess != null && tunnelProcess.isAlive()
                && RuntimeHealthProbe.isMcpDiscovered(new File(runtimeDir, "health.url"), expectedTools);
    }

    synchronized boolean isControlPlanePolling(int expectedTools) {
        return tunnelProcess != null && tunnelProcess.isAlive()
                && RuntimeHealthProbe.isControlPlanePolling(new File(runtimeDir, "health.url"), expectedTools);
    }

    synchronized boolean isRemoteConnected(int expectedTools) {
        return tunnelProcess != null && tunnelProcess.isAlive()
                && RuntimeHealthProbe.isRemoteConnected(new File(runtimeDir, "health.url"), expectedTools);
    }

    private synchronized boolean isBuddyMcpReady() {
        if (!requireBuddyMcp) return true;
        long now = System.nanoTime() / 1_000_000L;
        long interval = buddyMcpProbeResult ? 3000L : 500L;
        if (buddyMcpProbeDone && now - buddyMcpProbeAtMs < interval) return buddyMcpProbeResult;
        buddyMcpProbeResult = RuntimeHealthProbe.isBuddyMcpAvailable(app);
        buddyMcpProbeAtMs = now;
        buddyMcpProbeDone = true;
        return buddyMcpProbeResult;
    }

    synchronized boolean isReady() {
        boolean ready = tunnelProcess != null && tunnelProcess.isAlive()
                && (!requireBuddyMcp || isBuddyMcpReady())
                && RuntimeHealthProbe.isReady(new File(runtimeDir, "health.url"));
        if (!ready && machine.state() == RuntimeStateMachine.State.READY) {
            machine.transition(RuntimeStateMachine.State.UNHEALTHY);
            lastError = "Tunnel Client health check failed";
        }
        return ready;
    }

    synchronized void stop() {
        if (machine.state() == RuntimeStateMachine.State.STOPPED) {
            RuntimeProcessLauncher.cleanupSecretFiles(runtimeDir);
            return;
        }
        stopInternal();
    }

    synchronized String diagnosticsSummary() {
        long pid = tunnelProcess != null && tunnelProcess.isAlive() ? RuntimeProcessLauncher.readSupervisorPid(runtimeDir) : -1;
        String localEndpoint = requireBuddyMcp ? " · localMCP=127.0.0.1:" + McpServer.PORT + "/mcp" : "";
        String summary = "PID=" + (pid > 0 ? pid : "not-running")
                + localEndpoint + " · " + RuntimeHealthProbe.diagnostics(new File(runtimeDir, "health.url"));
        if (lastError != null && !lastError.trim().isEmpty()) summary += " · supervisorError=" + lastError;
        return summary;
    }

    synchronized boolean isProcessAlive() { return tunnelProcess != null && tunnelProcess.isAlive(); }

    synchronized RuntimeStateMachine.State state() { return machine.state(); }
    synchronized String lastError() { return lastError; }

    private void stopInternal() {
        RuntimeStateMachine.State current = machine.state();
        if (current != RuntimeStateMachine.State.STOPPING
                && current != RuntimeStateMachine.State.STOPPED) {
            machine.transition(RuntimeStateMachine.State.STOPPING);
        }
        buddyMcpProbeAtMs = 0;
        buddyMcpProbeDone = false;
        buddyMcpProbeResult = false;
        if (tunnelProcess != null) {
            try {
                tunnelProcess.destroy();
                if (!tunnelProcess.waitFor(STOP_TIMEOUT_MS, TimeUnit.MILLISECONDS)) {
                    tunnelProcess.destroyForcibly();
                    tunnelProcess.waitFor(STOP_TIMEOUT_MS, TimeUnit.MILLISECONDS);
                }
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                tunnelProcess.destroyForcibly();
            } catch (Exception ignored) {
                tunnelProcess.destroyForcibly();
            }
            tunnelProcess = null;
        }
        RuntimeProcessLauncher.cleanupSecretFiles(runtimeDir);
        if (machine.state() == RuntimeStateMachine.State.STOPPING) {
            machine.transition(RuntimeStateMachine.State.STOPPED);
        }
    }

    private static String safeMessage(Exception e) {
        String message = e.getMessage();
        if (message == null || message.trim().isEmpty()) return e.getClass().getSimpleName();
        return message.length() > 180 ? message.substring(0, 180) : message;
    }
}
