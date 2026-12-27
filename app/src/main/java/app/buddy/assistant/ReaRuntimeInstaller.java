package app.buddy.assistant;

import android.content.Context;
import android.content.res.AssetManager;
import android.os.StatFs;
import android.util.Log;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.security.MessageDigest;

/** First-run installer for the isolated REA 6.5.0 MCP runtime inside Buddy's Alpine rootfs. */
final class ReaRuntimeInstaller {
    private static final String TAG = "BuddyReaInstaller";
    static final String VERSION = "6.5.0";
    static final String NODE_VERSION = "v26.13.1";
    static final String NODE_APK_VERSION = "26.13.1-r0";
    static final int EXPECTED_TOOLS = 207;
    static final int EXPECTED_PROMPTS = 6;
    static final String PACKAGE_ASSET = "runtime/rea-agents-6.5.0.tgz";
    static final String PACKAGE_SHA256 = "531717a06e92ca651aab52691190f916fac044272c01f875e22c5e293218e699";
    static final String REA_LOCK_ASSET = "runtime/rea-package-lock.json";
    static final String REA_LOCK_SHA256 = "0482085372c563c99b32519f51339eb280adc2bd83efdba6a8efd7cd4a49e9f0";
    static final String BRIDGE_ASSET = "runtime/termux-bridge-0.1.3.mjs";
    static final String BRIDGE_SHA256 = "468f8363685282b9ae273782fc37a724d05e30eeb21c116f9a9f0c6d684d829b";
    static final String DROIDMCP_ASSET = "runtime/droidmcp-filesystem-0.4.0.mjs";
    static final String DROIDMCP_SHA256 = "337b3b4bdc7ce69663458dd675b099ca8272b16b07a2930665d271b095d35490";
    static final String REA_PROBE_ASSET = "runtime/rea_tools_list_probe.mjs";
    static final String REA_PROBE_SHA256 = "f07c976c693e933a7c8b7e418fb609e1c4f7be231c0381bc81f31e5aa5368ec4";
    static final String REA_SOURCE_COMMIT = "3b79af28e80785afce9f5998d8f03289402a1847";
    private static volatile String verifiedRuntimeMarker;
    private static volatile String lastProbeFailure = "";
    private static volatile String repairAttemptedForMarker;

    interface ProgressListener {
        void onProgress(String message);
    }

    private ReaRuntimeInstaller() { }

    static synchronized void ensureReady(Context context, ProgressListener progress) throws Exception {
        Context app = context.getApplicationContext();
        Linux.install(app);
        if (isInstalled(app)) {
            ensureBundledSkill(app);
            ensureReaProbeInstalled(app);
            if (verifyReaMcpRuntime(app)) {
                if (!runtimeMarkerContents().equals(readRuntimeMarker(app))) publishRuntimeMarker(app);
                verifiedRuntimeMarker = readRuntimeMarker(app);
                return;
            }
            String expectedMarker = runtimeMarkerContents();
            if (expectedMarker.equals(repairAttemptedForMarker)) {
                throw new IOException("REA MCP probe still fails after one staged repair; refusing repeated runtime backups: "
                        + diagnosticTail(lastProbeFailure));
            }
            repairAttemptedForMarker = expectedMarker;
        }

        File root = Linux.root(app);
        StatFs stat = new StatFs(root.getAbsolutePath());
        if (stat.getAvailableBytes() < 500L * 1024L * 1024L) {
            throw new IOException("At least 500 MB of free app storage is required for the REA runtime");
        }

        if (progress != null) progress.onProgress("Preparing Alpine Node.js 26 runtime");
        File packageFile = new File(root, "tmp/rea-agents-6.5.0.tgz");
        File lockFile = new File(root, "tmp/rea-package-lock.json");
        File probeFile = new File(root, "tmp/rea_tools_list_probe.mjs");
        copyVerifiedAsset(app.getAssets(), PACKAGE_ASSET, packageFile, PACKAGE_SHA256);
        copyVerifiedAsset(app.getAssets(), REA_LOCK_ASSET, lockFile, REA_LOCK_SHA256);
        copyVerifiedAsset(app.getAssets(), REA_PROBE_ASSET, probeFile, REA_PROBE_SHA256);

        if (progress != null) progress.onProgress("Installing the original REA 6.5.0 runtime");
        String command = buildInstallCommand();
        String output = Linux.exec(app, command, 600);
        if (!output.trim().endsWith("[exit 0]") || !output.contains("REA_MCP_READY=207/207;6/6")
                || !output.contains("REA_MCP_TOOLS_READY=207/207")
                || !output.contains("REA_RUNTIME_INSTALL_COMMITTED=1")
                || !output.contains("PREVIOUS_RUNTIME_BACKUP=")) {
            throw new IOException("REA bootstrap failed: " + tail(output));
        }

        packageFile.delete();
        lockFile.delete();
        probeFile.delete();
        ensureBundledSkill(app);
        ensureReaProbeInstalled(app);
        if (!verifyReaMcpRuntime(app, true)) {
            throw new IOException("Installed REA MCP did not pass the live 207-tool startup probe: "
                    + diagnosticTail(lastProbeFailure));
        }
        publishRuntimeMarker(app);
        verifiedRuntimeMarker = readRuntimeMarker(app);
    }

    /**
     * Install the workflow shipped inside the pinned REA package into the
     * standard user-level agent skills directory. Keep any previous copy as
     * a rollback snapshot; publish the staged replacement with a directory
     * rename so an interrupted copy is never visible as the active skill.
     */
    private static void ensureBundledSkill(Context context) throws Exception {
        String output = Linux.exec(context, buildBundledSkillInstallCommand(), 45);
        if (!output.contains("REA_SKILL_READY=reverse-engineer-anything")
                || !output.trim().endsWith("[exit 0]")) {
            throw new IOException("REA bundled workflow installation failed: " + tail(output));
        }
    }

    /** Package-private so the generated POSIX cleanup trap is covered by a host-side shell syntax test. */
    static String buildBundledSkillInstallCommand() {
        return "set -eu; "
                + "src=/root/rea/skills/reverse-engineer-anything; "
                + "dst=/root/.agents/skills/reverse-engineer-anything; "
                + "test -s \"$src/SKILL.md\"; mkdir -p /root/.agents/skills; "
                + "same=0; "
                + "if [ -d \"$dst\" ]; then "
                + "src_hash=\"$(cd \"$src\" && find . -type f -exec sha256sum {} \\; | sort | sha256sum)\"; "
                + "dst_hash=\"$(cd \"$dst\" && find . -type f -exec sha256sum {} \\; | sort | sha256sum)\"; "
                + "if [ \"$src_hash\" = \"$dst_hash\" ]; then same=1; fi; fi; "
                + "backup=\"\"; "
                + "if [ \"$same\" -ne 1 ]; then "
                + "stage=\"\"; backup=\"\"; preserve_stage=0; "
                + "cleanup_skill_stage() { rc=$?; trap - EXIT; "
                + "if [ \"$rc\" -ne 0 ]; then failure=\"$(mktemp /root/.buddy-rea-skill-stage-failure.XXXXXX 2>/dev/null || true)\"; "
                + "if [ -n \"$failure\" ]; then echo \"exit=$rc stage=${stage:-} backup=${backup:-}\" > \"$failure\" || true; fi; fi; "
                + ":; "
                + "if [ -n \"$stage\" ] && [ \"$preserve_stage\" -eq 0 ]; then rm -rf \"$stage\" || true; fi; exit \"$rc\"; }; "
                + "trap cleanup_skill_stage EXIT; "
                + "stage=\"$(mktemp -d /root/.buddy-rea-skill-stage.XXXXXX)\"; "
                + "cp -R \"$src\" \"$stage/reverse-engineer-anything\"; "
                + "if [ -e \"$dst\" ]; then backup=\"$(mktemp -d /root/.buddy-rea-skill-backup.XXXXXX)\"; "
                + "mv \"$dst\" \"$backup/reverse-engineer-anything\"; fi; "
                + "if ! mv \"$stage/reverse-engineer-anything\" \"$dst\"; then "
                + "rollback_failed=0; "
                + "if [ -n \"$backup\" ] && [ -e \"$backup/reverse-engineer-anything\" ]; then "
                + "if ! mv \"$backup/reverse-engineer-anything\" \"$dst\"; then rollback_failed=1; fi; fi; "
                + "if [ \"$rollback_failed\" -ne 0 ]; then preserve_stage=1; fi; exit 1; fi; "
                + "src_hash=\"$(cd \"$src\" && find . -type f -exec sha256sum {} \\; | sort | sha256sum)\"; "
                + "dst_hash=\"$(cd \"$dst\" && find . -type f -exec sha256sum {} \\; | sort | sha256sum)\"; "
                + "if [ \"$src_hash\" != \"$dst_hash\" ]; then "
                + "rollback_failed=0; if [ -e \"$dst\" ] && ! mv \"$dst\" \"$stage/failed-skill\"; then rollback_failed=1; fi; "
                + "if [ -n \"$backup\" ] && [ -e \"$backup/reverse-engineer-anything\" ] "
                + "&& ! mv \"$backup/reverse-engineer-anything\" \"$dst\"; then rollback_failed=1; fi; "
                + "if [ \"$rollback_failed\" -ne 0 ]; then preserve_stage=1; fi; exit 1; fi; fi; "
                + "src_hash=\"$(cd \"$src\" && find . -type f -exec sha256sum {} \\; | sort | sha256sum)\"; "
                + "dst_hash=\"$(cd \"$dst\" && find . -type f -exec sha256sum {} \\; | sort | sha256sum)\"; "
                + "test \"$src_hash\" = \"$dst_hash\"; "
                + "printf '%s\\n' 'REA_SKILL_READY=reverse-engineer-anything'";
    }

    static boolean isInstalled(Context context) {
        File root = Linux.root(context);
        File marker = new File(root, "root/.buddy-rea-runtime-version");
        if (!marker.isFile()) {
            Log.w(TAG, "isInstalled=false: runtime marker missing at " + marker.getAbsolutePath());
            return false;
        }
        try {
            // Accept the previous six-line marker for in-place upgrades; helper/source revisions are repaired separately.
            String[] lines = new String(java.nio.file.Files.readAllBytes(marker.toPath()),
                    java.nio.charset.StandardCharsets.UTF_8).split("\\n");
            boolean markerShape = lines.length == 3 || lines.length == 4 || lines.length == 6;
            boolean markerVersion = markerShape && VERSION.equals(lines[0]);
            boolean markerNode = markerShape && NODE_VERSION.equals(lines[1]);
            boolean markerPackage = markerShape && PACKAGE_SHA256.equals(lines[2]);
            if (!markerShape || !markerVersion || !markerNode || !markerPackage) {
                Log.w(TAG, "isInstalled=false: marker validation failed; lines=" + lines.length
                        + " shape=" + markerShape + " version=" + markerVersion
                        + " node=" + markerNode + " packageHash=" + markerPackage);
                return false;
            }
            // Core readiness must not depend on Android storage grants or an attached ADB device.
            // The original REA workflow requires the adb client binary, not a live device connection.
            String output = Linux.exec(context,
                    "node --version && test -f /root/rea/scripts/rea.mjs && node --check /root/rea/scripts/rea.mjs "
                            + "&& node -e 'const p=require(\"/root/rea/package.json\"); if(p.version!==\"" + VERSION + "\") process.exit(1)' "
                            + "&& test -d /root/rea/node_modules "
                            + "&& test -s /root/rea/skills/reverse-engineer-anything/SKILL.md "
                            + "&& command -v adb >/dev/null "
                            + "&& test \"$(sha256sum /root/rea/package-lock.json | cut -d ' ' -f1)\" = \"" + REA_LOCK_SHA256 + "\"",
                    30);
            boolean nodeOk = output.contains(NODE_VERSION);
            boolean commandOk = output.trim().endsWith("[exit 0]");
            if (!nodeOk || !commandOk) {
                Log.w(TAG, "isInstalled=false: runtime file probe failed; nodeVersionMatch="
                        + nodeOk + " commandExitZero=" + commandOk + " outputChars=" + output.length()
                        + " tail=" + diagnosticTail(output));
                return false;
            }
            Log.i(TAG, "isInstalled=true: marker and pinned runtime file checks passed");
            return true;
        } catch (Exception error) {
            Log.w(TAG, "isInstalled=false: probe threw " + error.getClass().getSimpleName()
                    + ": " + safeDiagnostic(error.getMessage()));
            return false;
        }
    }

    /** Cheap in-process check used by the supervisor monitor after a successful live probe. */
    static boolean isVerified(Context context) {
        if (verifiedRuntimeMarker == null) return false;
        String markerValue = readRuntimeMarker(context);
        return markerValue != null && markerValue.equals(verifiedRuntimeMarker);
    }

    /** True only when the pinned runtime files exist and this process has passed the live public MCP probe. */
    static String lastProbeFailureSummary() {
        return diagnosticTail(lastProbeFailure);
    }

    static boolean isReady(Context context) {
        return isVerified(context) && isInstalled(context);
    }

    private static String readRuntimeMarker(Context context) {
        File marker = new File(Linux.root(context), "root/.buddy-rea-runtime-version");
        try {
            return new String(java.nio.file.Files.readAllBytes(marker.toPath()),
                    java.nio.charset.StandardCharsets.UTF_8);
        } catch (Exception ignored) {
            return null;
        }
    }

    private static String runtimeMarkerContents() {
        return VERSION + "\n" + NODE_VERSION + "\n" + PACKAGE_SHA256 + "\n" + REA_LOCK_SHA256 + "\n";
    }

    private static void publishRuntimeMarker(Context context) throws IOException {
        File root = Linux.root(context);
        File marker = new File(root, "root/.buddy-rea-runtime-version");
        File markerTemp = new File(root, "root/.buddy-rea-runtime-version.installing");
        try (FileOutputStream out = new FileOutputStream(markerTemp, false)) {
            out.write(runtimeMarkerContents().getBytes(java.nio.charset.StandardCharsets.UTF_8));
            out.getFD().sync();
        }
        File markerBackup = null;
        if (marker.exists()) {
            markerBackup = new File(marker.getParentFile(),
                    marker.getName() + ".backup." + System.currentTimeMillis());
            if (!marker.renameTo(markerBackup)) {
                throw new IOException("Could not preserve the previous REA runtime marker");
            }
        }
        if (!markerTemp.renameTo(marker)) {
            if (markerBackup != null) markerBackup.renameTo(marker);
            throw new IOException("Could not atomically publish the REA runtime marker");
        }
        verifiedRuntimeMarker = null;
        repairAttemptedForMarker = readRuntimeMarker(context);
    }

    static synchronized boolean verifyReaMcpRuntime(Context context) {
        return verifyReaMcpRuntime(context, false);
    }

    /** Allows a missing marker only immediately after the pinned installer has committed a fresh runtime. */
    static synchronized boolean verifyReaMcpRuntime(Context context, boolean allowMissingMarker) {
        lastProbeFailure = "";
        Context app = context.getApplicationContext();
        File marker = new File(Linux.root(app), "root/.buddy-rea-runtime-version");
        String markerValue;
        try {
            markerValue = new String(java.nio.file.Files.readAllBytes(marker.toPath()),
                    java.nio.charset.StandardCharsets.UTF_8);
        } catch (java.nio.file.NoSuchFileException error) {
            if (!allowMissingMarker) {
                verifiedRuntimeMarker = null;
                lastProbeFailure = "runtime marker unreadable: " + error.getClass().getSimpleName();
                Log.w(TAG, "REA live probe skipped: " + diagnosticTail(lastProbeFailure));
                return false;
            }
            markerValue = markerValueForProbe(null, true);
            lastProbeFailure = "";
            Log.i(TAG, "REA live probe is validating a freshly committed runtime before its version marker is published");
        } catch (Exception error) {
            verifiedRuntimeMarker = null;
            lastProbeFailure = "runtime marker unreadable: " + error.getClass().getSimpleName();
            Log.w(TAG, "REA live probe skipped: " + diagnosticTail(lastProbeFailure));
            return false;
        }
        if (markerValue.equals(verifiedRuntimeMarker)) {
            Log.i(TAG, "REA live probe accepted cached verification for unchanged marker");
            return true;
        }
        long startedNanos = System.nanoTime();
        try {
            String output = Linux.exec(app,
                    "cd /root/rea && REA_ROOT=/root/rea "
                            + "REA_MCP_INPUT_SCHEMA_PROFILE=compact REA_MCP_OUTPUT_SCHEMA_PROFILE=off "
                            + "REA_MCP_MAX_RESPONSE_BYTES=10485760 "
                            + "node scripts/rea_tools_list_probe.mjs scripts/rea.mjs "
                            + "> /tmp/buddy-rea-startup-probe.json "
                            + "&& test -s /tmp/buddy-rea-startup-probe.json "
                            + "&& echo REA_MCP_RUNTIME_READY=207/207",
                    90);
            long elapsedMs = (System.nanoTime() - startedNanos) / 1_000_000L;
            boolean readyMarker = output.contains("REA_MCP_RUNTIME_READY=207/207");
            boolean exitZero = output.trim().endsWith("[exit 0]");
            if (readyMarker && exitZero) {
                verifiedRuntimeMarker = markerValue;
                lastProbeFailure = "";
                Log.i(TAG, "REA live probe passed: elapsedMs=" + elapsedMs
                        + " outputChars=" + output.length());
                return true;
            }
            lastProbeFailure = diagnosticTail(output);
            Log.w(TAG, "REA live probe failed: elapsedMs=" + elapsedMs
                    + " readyMarker=" + readyMarker + " exitZero=" + exitZero
                    + " outputChars=" + output.length() + " tail=" + lastProbeFailure);
        } catch (Exception error) {
            long elapsedMs = (System.nanoTime() - startedNanos) / 1_000_000L;
            lastProbeFailure = safeDiagnostic(error.getClass().getSimpleName() + ": " + error.getMessage());
            Log.w(TAG, "REA live probe threw: elapsedMs=" + elapsedMs + " detail="
                    + diagnosticTail(lastProbeFailure));
        }
        verifiedRuntimeMarker = null;
        return false;
    }

    static String markerValueForProbe(String markerValue, boolean allowMissingMarker) {
        if (markerValue != null) return markerValue;
        if (allowMissingMarker) return runtimeMarkerContents();
        throw new IllegalArgumentException("REA runtime marker is required before the live probe");
    }

    static String diagnosticTail(String output) {
        if (output == null) return "<null>";
        String value = safeDiagnostic(output.trim());
        if (value.length() > 600) value = value.substring(value.length() - 600);
        return value.replace('\n', ' ');
    }

    private static String safeDiagnostic(String value) {
        if (value == null) return "<none>";
        return value.replaceAll("(?i)(authorization\\s*[:=]\\s*(?:bearer\\s+)?|api[_-]?key\\s*[:=]\\s*|token\\s*[:=]\\s*)[^\\s,;]+",
                "$1<redacted>");
    }

    /** Repairs only the pinned source checkout; it never replaces the installed REA runtime. */
    static synchronized void ensureSourceCheckout(Context context) throws Exception {
        String verify = Linux.exec(context,
                "set -eu; test -d /root/rea-source/.git; "
                        + "test \"$(git -C /root/rea-source rev-parse HEAD)\" = \"" + REA_SOURCE_COMMIT + "\"; "
                        + "git -C /root/rea-source fsck --full; "
                        + "test -z \"$(git -C /root/rea-source status --porcelain=v1 --untracked-files=all)\"; "
                        + "echo REA_SOURCE_CHECKOUT_READY",
                45);
        if (verify.contains("REA_SOURCE_CHECKOUT_READY") && verify.trim().endsWith("[exit 0]")) return;

        String output = Linux.exec(context, buildSourceCheckoutRecoveryCommand(), 240);
        if (!output.contains("REA_SOURCE_RECOVERED=" + REA_SOURCE_COMMIT)
                || !output.trim().endsWith("[exit 0]")) {
            throw new IOException("Pinned REA source checkout recovery failed: " + safeDiagnostic(tail(output)));
        }
    }

    /** Recreates the pinned Git checkout through Git transport to avoid PRoot link2symlink copy corruption. */
    static String buildSourceCheckoutRecoveryCommand() {
        return "set -eu; "
                + "stage=\"$(mktemp -d /root/.buddy-rea-source-stage.XXXXXX)\"; "
                + "normalized=\"$stage/rea-source-normalized\"; backup=\"\"; preserve_stage=0; stage_name=prepare_stage; "
                + "cleanup_source_stage() { rc=$?; trap - EXIT; "
                + "if [ \"$rc\" -ne 0 ]; then printf 'REA_SOURCE_RECOVERY_FAILED stage=%s exit=%s\\n' \"$stage_name\" \"$rc\"; fi; "
                + "if [ \"$preserve_stage\" -eq 0 ]; then rm -rf \"$stage\" || true; fi; exit \"$rc\"; }; "
                + "trap cleanup_source_stage EXIT; "
                + "stage_name=clone; attempt=1; cloned=0; clone_rc=1; : > /tmp/buddy-rea-source-recovery.log; "
                + "while [ \"$attempt\" -le 3 ]; do rm -rf \"$stage/rea-source\" || true; "
                + "if git clone --depth 1 --branch rea-agents-6.5.0 https://github.com/morluto/rea.git \"$stage/rea-source\" >> /tmp/buddy-rea-source-recovery.log 2>&1; then cloned=1; break; else clone_rc=$?; fi; "
                + "if [ \"$attempt\" -lt 3 ]; then sleep $((attempt * 2)); fi; attempt=$((attempt + 1)); done; "
                + "if [ \"$cloned\" -ne 1 ]; then tail -n 40 /tmp/buddy-rea-source-recovery.log; exit \"$clone_rc\"; fi; "
                + "stage_name=verify_staged_commit; "
                + "test \"$(git -C \"$stage/rea-source\" rev-parse HEAD)\" = \"" + REA_SOURCE_COMMIT + "\"; "
                + "stage_name=fsck_staged; "
                + "git -C \"$stage/rea-source\" fsck --full >/tmp/buddy-rea-source-staged-fsck.log 2>&1 "
                + "|| { tail -n 40 /tmp/buddy-rea-source-staged-fsck.log; exit 1; }; "
                + "stage_name=normalize_copy; "
                + "git clone --no-hardlinks --no-local --depth 1 --branch rea-agents-6.5.0 \"$stage/rea-source\" \"$normalized\" "
                + "> /tmp/buddy-rea-source-normalize.log 2>&1 || { tail -n 40 /tmp/buddy-rea-source-normalize.log; exit 1; }; "
                + "git -C \"$normalized\" remote set-url origin https://github.com/morluto/rea.git; "
                + "stage_name=verify_normalized_copy; "
                + "test \"$(git -C \"$normalized\" rev-parse HEAD)\" = \"" + REA_SOURCE_COMMIT + "\"; "
                + "git -C \"$normalized\" fsck --full >/tmp/buddy-rea-source-normalized-fsck.log 2>&1 "
                + "|| { tail -n 40 /tmp/buddy-rea-source-normalized-fsck.log; exit 1; }; "
                + "test -z \"$(git -C \"$normalized\" status --porcelain=v1 --untracked-files=all)\"; "
                + "stage_name=backup_existing; "
                + "if [ -e /root/rea-source ] || [ -L /root/rea-source ]; then "
                + "backup=\"$(mktemp -d /root/.buddy-rea-source-backup.XXXXXX)\"; "
                + "mv /root/rea-source \"$backup/rea-source\"; fi; "
                + "stage_name=publish_normalized_copy; "
                + "if ! mv \"$normalized\" /root/rea-source; then "
                + "if [ -n \"$backup\" ] && [ -e \"$backup/rea-source\" ]; then mv \"$backup/rea-source\" /root/rea-source || preserve_stage=1; fi; exit 1; fi; "
                + "stage_name=verify_installed_checkout; "
                + "if ! test \"$(git -C /root/rea-source rev-parse HEAD)\" = \"" + REA_SOURCE_COMMIT + "\" "
                + "|| ! git -C /root/rea-source fsck --full >/tmp/buddy-rea-source-installed-fsck.log 2>&1 "
                + "|| [ -n \"$(git -C /root/rea-source status --porcelain=v1 --untracked-files=all)\" ]; then "
                + "mv /root/rea-source \"$stage/failed-rea-source\" || preserve_stage=1; "
                + "if [ -n \"$backup\" ] && [ -e \"$backup/rea-source\" ]; then "
                + "mv \"$backup/rea-source\" /root/rea-source || preserve_stage=1; fi; exit 1; fi; "
                + "echo REA_SOURCE_RECOVERED=" + REA_SOURCE_COMMIT;
    }

    /** Reinstalls a missing or altered helper payload without reinstalling REA or its dependencies. */
    static synchronized void ensureReaProbeInstalled(Context context) throws Exception {
        Context app = context.getApplicationContext();
        File root = Linux.root(app);
        File probe = new File(root, "root/tmp/rea_tools_list_probe.mjs");
        copyVerifiedAsset(app.getAssets(), REA_PROBE_ASSET, probe, REA_PROBE_SHA256);
        String command = buildProbeInstallCommand(REA_PROBE_SHA256);
        String output;
        try {
            output = Linux.exec(app, command, 30);
        } finally {
            probe.delete();
        }
        if (!output.contains("REA_PROBE_READY=1") || !output.trim().endsWith("[exit 0]")) {
            throw new IOException("Original REA MCP probe installation failed: " + tail(output));
        }
    }

    /** Package-private so the exact generated POSIX shell is covered by a host-side sh -n regression test. */
    static String buildProbeInstallCommand(String expectedSha256) {
        if (expectedSha256 == null || !expectedSha256.matches("[0-9a-f]{64}")) {
            throw new IllegalArgumentException("Expected SHA-256 must be 64 lowercase hexadecimal characters");
        }
        return "set -eu; mkdir -p /root/rea/scripts; "
                + "src=/root/tmp/rea_tools_list_probe.mjs; dst=/root/rea/scripts/rea_tools_list_probe.mjs; "
                + "expected=" + expectedSha256 + "; "
                + "tmp=\"\"; backup=\"\"; published=0; "
                + "cleanup_probe_install() { rc=$?; trap - EXIT; "
                + "if [ \"$rc\" -ne 0 ]; then if [ \"$published\" -eq 1 ]; then "
                + "if [ -n \"$backup\" ] && [ -f \"$backup\" ]; then cp -p \"$backup\" \"$dst\" || true; "
                + "else rm -f \"$dst\" || true; fi; fi; fi; "
                + "if [ -n \"$tmp\" ]; then rm -f \"$tmp\" || true; fi; exit \"$rc\"; }; "
                + "trap cleanup_probe_install EXIT; "
                + "if [ -L \"$dst\" ]; then echo 'Refusing REA probe symlink'; exit 1; fi; "
                + "if [ -f \"$dst\" ] && [ \"$(sha256sum \"$dst\" | cut -d ' ' -f1)\" = \"$expected\" ]; then "
                + "echo REA_PROBE_READY=1; exit 0; fi; "
                + "tmp=\"$(mktemp \"$dst.installing.XXXXXX\")\"; "
                + "mv \"$tmp\" \"$tmp.mjs\"; tmp=\"$tmp.mjs\"; "
                + "cp \"$src\" \"$tmp\"; node --check \"$tmp\"; "
                + "echo \"$expected  $tmp\" | sha256sum -c >/dev/null; "
                + "if [ -e \"$dst\" ]; then backup=\"$(mktemp \"$dst.backup.XXXXXX\")\"; cp -p \"$dst\" \"$backup\"; fi; "
                + "mv -f \"$tmp\" \"$dst\"; tmp=\"\"; published=1; "
                + "node --check \"$dst\"; "
                + "test \"$(sha256sum \"$dst\" | cut -d ' ' -f1)\" = \"$expected\"; "
                + "echo REA_PROBE_READY=1";
    }

    /** Ensure the exact Node.js runtime required by the independent Bridge/DroidMCP helpers. */
    static synchronized void ensureHelperNodeRuntime(Context context) throws Exception {
        Context app = context.getApplicationContext();
        String current = Linux.exec(app, "node --version && command -v git", 15);
        if (current.contains(NODE_VERSION) && current.contains("/git") && current.trim().endsWith("[exit 0]")) return;

        String output = Linux.exec(app, buildHelperNodeInstallCommand(), 240);
        if (!output.contains("HELPER_RUNTIME_READY=" + NODE_VERSION)
                || !output.trim().endsWith("[exit 0]")) {
            throw new IOException("Pinned helper Node.js/Git runtime preparation failed: " + tail(output));
        }
    }

    /** Package-manager fallback is bounded to the pinned Node.js and Git prerequisites. */
    static String buildHelperNodeInstallCommand() {
        return "set -eu; "
                + "current=\"$(node --version 2>/dev/null || true)\"; "
                + "if [ \"$current\" != \"" + NODE_VERSION + "\" ] || ! command -v git >/dev/null 2>&1; then "
                + "apk add --no-cache nodejs-current=" + NODE_APK_VERSION + " git"
                + " >/tmp/buddy-node-install.log 2>&1 "
                + "|| { apk update >>/tmp/buddy-node-install.log 2>&1 "
                + "|| { tail -n 40 /tmp/buddy-node-install.log; exit 1; }; "
                + "apk add --no-cache nodejs-current=" + NODE_APK_VERSION + " git"
                + " >>/tmp/buddy-node-install.log 2>&1 "
                + "|| { tail -n 40 /tmp/buddy-node-install.log; exit 1; }; }; fi; "
                + "command -v git >/dev/null; "
                + "actual_node=\"$(node --version)\"; "
                + "test \"$actual_node\" = \"" + NODE_VERSION + "\"; "
                + "printf '%s\\\\n' 'HELPER_RUNTIME_READY=" + NODE_VERSION + "'";
    }

    static synchronized void ensureHelperServers(Context context) throws Exception {
        Context app = context.getApplicationContext();
        File root = Linux.root(app);
        File bridge = new File(root, "root/tmp/termux-bridge-0.1.3.mjs");
        File droid = new File(root, "root/tmp/droidmcp-filesystem-0.4.0.mjs");
        copyVerifiedAsset(app.getAssets(), BRIDGE_ASSET, bridge, BRIDGE_SHA256);
        copyVerifiedAsset(app.getAssets(), DROIDMCP_ASSET, droid, DROIDMCP_SHA256);
        String command = "set -eu; "
                + "mkdir -p /root/bridge/server /root/droidmcp/server /root/droidmcp-root/buddy /root/droidmcp-root/shared; "
                + "temps=\"\"; cleanup_helper_temps() { rc=$?; trap - EXIT; for f in $temps; do rm -f \"$f\" || true; done; exit \"$rc\"; }; trap cleanup_helper_temps EXIT; "
                + "install_helper() { src=\"$1\"; dst=\"$2\"; expected=\"$3\"; backup=\"\"; "
                + "if [ -L \"$dst\" ]; then echo 'Refusing helper symlink'; exit 1; fi; "
                + "if [ -f \"$dst\" ] && [ \"$(sha256sum \"$dst\" | cut -d ' ' -f1)\" = \"$expected\" ]; then return; fi; "
                + "tmp=\"$(mktemp \"$dst.installing.XXXXXX\")\"; temps=\"$temps $tmp\"; "
                + "mv \"$tmp\" \"$tmp.mjs\"; temps=\"$temps $tmp.mjs\"; tmp=\"$tmp.mjs\"; "
                + "cp \"$src\" \"$tmp\"; node --check \"$tmp\"; "
                + "echo \"$expected  $tmp\" | sha256sum -c >/dev/null; "
                + "if [ -e \"$dst\" ]; then backup=\"$(mktemp \"$dst.backup.XXXXXX\")\"; cp -p \"$dst\" \"$backup\"; fi; "
                + "if ! mv -f \"$tmp\" \"$dst\"; then if [ -n \"$backup\" ]; then cp -p \"$backup\" \"$dst\" || true; fi; exit 1; fi; "
                + "if ! node --check \"$dst\" || [ \"$(sha256sum \"$dst\" | cut -d ' ' -f1)\" != \"$expected\" ]; then "
                + "if [ -n \"$backup\" ]; then cp -p \"$backup\" \"$dst\" || true; else rm -f \"$dst\" || true; fi; exit 1; fi; "
                + "}; "
                + "install_helper /root/tmp/termux-bridge-0.1.3.mjs /root/bridge/server/index.mjs " + BRIDGE_SHA256 + "; "
                + "install_helper /root/tmp/droidmcp-filesystem-0.4.0.mjs /root/droidmcp/server/index.mjs " + DROIDMCP_SHA256 + "; "
                + "printf '%s\\n' 'HELPER_SERVERS_READY=bridge-0.1.3;droidmcp-0.4.0'";
        String output;
        try {
            output = Linux.exec(app, command, 45);
        } finally {
            bridge.delete();
            droid.delete();
        }
        if (!output.contains("HELPER_SERVERS_READY=bridge-0.1.3;droidmcp-0.4.0")
                || !output.trim().endsWith("[exit 0]")) {
            throw new IOException("Internal MCP helper repair failed: " + tail(output));
        }
    }

    private static void copyVerifiedAsset(AssetManager assets, String assetName, File target,
                                          String expectedSha256) throws Exception {
        File parent = target.getParentFile();
        if (parent == null || (!parent.isDirectory() && !parent.mkdirs())) {
            throw new IOException("Runtime asset staging directory is unavailable");
        }
        MessageDigest digest = MessageDigest.getInstance("SHA-256");
        try (InputStream in = assets.open(assetName);
             FileOutputStream out = new FileOutputStream(target, false)) {
            byte[] buffer = new byte[65536];
            int count;
            while ((count = in.read(buffer)) != -1) {
                digest.update(buffer, 0, count);
                out.write(buffer, 0, count);
            }
            out.getFD().sync();
        }
        String actual = hex(digest.digest());
        if (!expectedSha256.equals(actual)) {
            target.delete();
            throw new IOException("Bundled runtime asset failed SHA-256 verification: " + assetName);
        }
    }

    static String buildApkBootstrapCommand() {
        return "set -eu; "
                + ": > /tmp/buddy-apk-update.log; : > /tmp/buddy-apk-install.log; "
                + "update_ok=0; attempt=1; "
                + "while [ \"$attempt\" -le 3 ]; do "
                + "if apk update >> /tmp/buddy-apk-update.log 2>&1; then update_ok=1; break; fi; "
                + "echo \"apk update attempt $attempt/3 failed\" >> /tmp/buddy-apk-update.log; "
                + "case \"$attempt\" in 1) sleep 2;; 2) sleep 5;; esac; "
                + "attempt=$((attempt + 1)); done; "
                + "if [ \"$update_ok\" -ne 1 ]; then "
                + "echo 'Fresh Alpine indexes unavailable; validating cached indexes before fallback' >> /tmp/buddy-apk-update.log; "
                + "for pkg in npm python3 make g++ linux-headers git android-tools; do "
                + "if ! apk search -x \"$pkg\" 2>/dev/null | grep -F \"$pkg-\" >/dev/null; then "
                + "echo \"Required package $pkg is absent from cached Alpine indexes\"; "
                + "tail -n 40 /tmp/buddy-apk-update.log; exit 1; fi; done; "
                + "if ! apk search -x nodejs-current 2>/dev/null | grep -F 'nodejs-current-" + NODE_APK_VERSION + "' >/dev/null; then "
                + "echo 'Cached Alpine indexes do not contain the pinned Node.js package " + NODE_APK_VERSION + "'; "
                + "tail -n 40 /tmp/buddy-apk-update.log; exit 1; fi; "
                + "echo 'Cached Alpine indexes contain every required package and the exact pinned Node.js version' "
                + ">> /tmp/buddy-apk-update.log; fi; "
                + "apk add --no-cache nodejs-current=" + NODE_APK_VERSION + " npm python3 make g++ linux-headers git android-tools "
                + ">/tmp/buddy-apk-install.log 2>&1 || { tail -n 50 /tmp/buddy-apk-install.log; exit 1; }; "
                + "actual_node=\"$(node --version)\"; "
                + "if [ \"$actual_node\" != \"" + NODE_VERSION + "\" ]; then "
                + "echo \"Expected Node.js " + NODE_VERSION + ", got $actual_node\"; exit 1; fi; "
                + "actual_npm=\"$(npm --version)\"; "
                + "if [ -z \"$actual_npm\" ]; then echo 'npm version check returned empty output'; exit 1; fi; "
                + "command -v adb >/dev/null; adb version";
    }

    static String buildInstallCommand() {
        return "set -eu; "
                + "stage=\"$(mktemp -d /root/.buddy-runtime-stage.XXXXXX)\"; "
                + "backup=\"\"; "
                + "preserve_stage=0; stage_name=initialize; "
                + "cleanup_stage() { rc=$?; trap - EXIT; "
                + "if [ \"$rc\" -ne 0 ]; then failure=\"$(mktemp /root/.buddy-runtime-stage-failure.XXXXXX 2>/dev/null || true)\"; "
                + "if [ -n \"$failure\" ]; then echo \"exit=$rc stage=$stage stage_name=$stage_name backup=${backup:-}\" > \"$failure\" || true; fi; fi; "
                + "if [ \"$rc\" -ne 0 ] && [ -n \"$backup\" ] && [ -d \"$backup\" ] && [ -z \"$(ls -A \"$backup\" 2>/dev/null)\" ]; then rmdir \"$backup\" || true; fi; "
                + "if [ \"$preserve_stage\" -eq 0 ]; then rm -rf \"$stage\" || true; fi; exit \"$rc\"; }; "
                + "trap cleanup_stage EXIT; "
                + "backup=\"$(mktemp -d /root/.buddy-runtime-backup.XXXXXX)\"; "
                + "mkdir -p \"$stage/new/rea\"; " + "stage_name=apk_bootstrap; "
                + buildApkBootstrapCommand() + "; "
                + "stage_name=extract_package; " + "tar -xzf /tmp/rea-agents-6.5.0.tgz -C \"$stage/new/rea\" --strip-components=1; "
                + "cp /tmp/rea-package-lock.json \"$stage/new/rea/package-lock.json\"; "
                + "cp /tmp/rea_tools_list_probe.mjs \"$stage/new/rea/scripts/rea_tools_list_probe.mjs\"; "
                + "cd \"$stage/new/rea\"; "
                + "stage_name=verify_package_metadata; " + "node -e 'const p=require(\"./package.json\"); const l=require(\"./package-lock.json\"); "
                + "if(p.name!==\"rea-agents\" || p.version!==\"" + VERSION + "\" || l.name!==\"rea-agents\" "
                + "|| l.version!==\"" + VERSION + "\" || l.lockfileVersion!==3) process.exit(2);'; "
                + "stage_name=npm_ci; " + "npm ci --omit=dev --no-audit --no-fund >/tmp/buddy-rea-npm.log 2>&1 "
                + "|| { tail -n 50 /tmp/buddy-rea-npm.log; exit 1; }; "
                + "stage_name=mcp_doctor; "
                + "if ! REA_MCP_INPUT_SCHEMA_PROFILE=compact REA_MCP_OUTPUT_SCHEMA_PROFILE=off "
                + "REA_MCP_MAX_RESPONSE_BYTES=10485760 node scripts/rea.mjs mcp doctor --format json "
                + "> .buddy-mcp-doctor.json 2>/tmp/buddy-rea-doctor.stderr.log; then "
                + "cp .buddy-mcp-doctor.json /tmp/buddy-rea-mcp-doctor-failure.json 2>/dev/null || true; "
                + "cp /tmp/buddy-rea-doctor.stderr.log /tmp/buddy-rea-doctor-stderr-failure.log 2>/dev/null || true; "
                + "echo 'REA_MCP_DOCTOR_COMMAND_FAILED' >&2; cat /tmp/buddy-rea-doctor.stderr.log >&2 || true; exit 1; fi; "
                + "stage_name=verify_mcp_doctor; "
                + "if ! node -e 'const fs=require(\"fs\"); const r=JSON.parse(fs.readFileSync(\".buddy-mcp-doctor.json\",\"utf8\")); "
                + "const t=r.inventory?.tools??{}; const p=r.inventory?.prompts??{}; "
                + "if(!r.healthy || t.expected!==" + EXPECTED_TOOLS + " || t.observed!==" + EXPECTED_TOOLS
                + " || p.expected!==" + EXPECTED_PROMPTS + " || p.observed!==" + EXPECTED_PROMPTS
                + ") { console.error(JSON.stringify({healthy:r.healthy,tools:t,prompts:p,server:r.server??null})); process.exit(2); } "
                + "console.log(\"REA_MCP_READY=207/207;6/6\");'; then "
                + "node -e 'const fs=require(\"fs\"); try { const r=JSON.parse(fs.readFileSync(\".buddy-mcp-doctor.json\",\"utf8\")); "
                + "const t=r.inventory?.tools??{}; const p=r.inventory?.prompts??{}; "
                + "console.log(JSON.stringify({healthy:r.healthy,tools:{expected:t.expected,observed:t.observed,missing:t.missing,unexpected:t.unexpected,duplicates:t.duplicates},"
                + "prompts:{expected:p.expected,observed:p.observed,missing:p.missing,unexpected:p.unexpected,duplicates:p.duplicates},server:r.server??null},null,2)); "
                + "} catch(e) { console.log(JSON.stringify({parseError:String(e)})); }' "
                + "> /tmp/buddy-rea-mcp-doctor-failure.json 2>/dev/null || true; "
                + "echo 'REA_MCP_DOCTOR_CONTRACT_FAILED' >&2; exit 1; fi; "
                + "stage_name=tools_probe; "
                + "if ! REA_ROOT=\"$stage/new/rea\" node scripts/rea_tools_list_probe.mjs scripts/rea.mjs "
                + "> .buddy-rea-tools-probe.json 2>/tmp/buddy-rea-tools-probe.stderr.log; then "
                + "head -c 12000 .buddy-rea-tools-probe.json > /tmp/buddy-rea-tools-probe-failure.json 2>/dev/null || true; "
                + "head -c 6000 /tmp/buddy-rea-tools-probe.stderr.log > /tmp/buddy-rea-tools-probe-stderr-failure.log 2>/dev/null || true; "
                + "echo 'REA_MCP_TOOLS_PROBE_FAILED' >&2; cat /tmp/buddy-rea-tools-probe.stderr.log >&2 || true; exit 1; fi; "
                + "if [ ! -s .buddy-rea-tools-probe.json ]; then echo 'REA tools-list probe output was empty' > /tmp/buddy-rea-tools-probe-failure.json; exit 1; fi; "
                + "printf '%s\\n' 'REA_MCP_TOOLS_READY=207/207'; "
                + "stage_name=verify_prerequisites; node --version; npm --version; adb version; "
                + "stage_name=backup_current_runtime; if [ -e /root/rea ]; then "
                + "if ! mv /root/rea \"$backup/rea\"; then exit 1; fi; fi; "
                + "stage_name=publish_runtime; if ! mv \"$stage/new/rea\" /root/rea; then "
                + "rollback_failed=0; "
                + "if [ -e /root/rea ] && ! mv /root/rea \"$stage/failed-rea\"; then rollback_failed=1; fi; "
                + "if [ -e \"$backup/rea\" ] && ! mv \"$backup/rea\" /root/rea; then rollback_failed=1; fi; "
                + "if [ \"$rollback_failed\" -ne 0 ]; then preserve_stage=1; fi; exit 1; fi; "
                + "stage_name=commit_runtime; if [ -z \"$(ls -A \"$backup\" 2>/dev/null)\" ]; then rmdir \"$backup\" || true; backup=none; fi; "
                + "printf '%s\\n' 'REA_RUNTIME_INSTALL_COMMITTED=1' "
                + "'PREVIOUS_RUNTIME_BACKUP='\"$backup\"";
    }

    private static String tail(String value) {
        if (value == null) return "unknown error";
        String trimmed = value.trim();
        return trimmed.length() <= 1200 ? trimmed : trimmed.substring(trimmed.length() - 1200);
    }

    private static String hex(byte[] bytes) {
        StringBuilder out = new StringBuilder(bytes.length * 2);
        for (byte value : bytes) out.append(String.format(java.util.Locale.US, "%02x", value & 0xff));
        return out.toString();
    }
}
