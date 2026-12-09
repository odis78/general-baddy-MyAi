# GT Control Center port and conflict audit

Date: 2026-12-09
Candidate branch: feature/buddy-gt-control-center-port-20261209
Audited candidate source baseline: 0b6ad1590f2fca9465ec777b544f64d800e860db
Reference GT source: odis78/Buddy-MyAI, project/jiti-control-center

Status: evidence reconciliation in progress. This document is not an authorization to delete user data, legacy app data, credentials, or rollback files.

## 1. Historical GT topology recovered from source

The old GT Control Center is a four-profile controller, not merely a three-profile helper launcher:

| Logical profile | Remote tunnel ID | Historical Termux config | Historical health URL file | Historical PID file |
|---|---|---|---|---|
| Buddy | tunnel_6b02e7e420948191a1829df4a5373d20 | ~/.config/tunnel-client-buddy/buddy-myai.yaml | ~/.config/tunnel-client-buddy/health.url | ~/.config/tunnel-client-buddy/buddy-myai.pid |
| Bridge | tunnel_6ae28b8f01788191b42901f090964502 | ~/.config/tunnel-client-bridge-013/bridge-013.yaml | ~/.local/state/tunnels/bridge-013.health.url | ~/.local/state/tunnels/bridge-013.pid |
| DroidMCP | tunnel_6af1637e86788191aa429d5518d41938 | ~/droidmcp-stage-v0.4.0/profile-dedicated/droidmcp-filesystem.yaml | ~/.local/state/tunnels/droidmcp.health.url | ~/.local/state/tunnels/droidmcp.pid |
| REA Android | tunnel_6b0070cbe1508191b1b1463fa6ffeaa2 | ~/.config/rea-tunnel/profile/rea-android.yaml | ~/.local/state/tunnels/rea-android.health.url | ~/.local/state/tunnels/rea-android.pid |

Historical helper launch order in ~/bin/tunnels is Bridge -> DroidMCP -> REA Android. Shutdown is reverse order. This is an operational launch sequence, not proof of hard dependency edges. Buddy is separately started after its local MCP readiness check.

The exact profile command contract differs: Buddy and Bridge use --config; REA Android uses --profile-file. DroidMCP uses --config and has no env file. Bridge historically reads ~/.config/termux-bridge/runtime.env; REA Android reads ~/.config/rea-tunnel/runtime.env. Those two control-plane key values were explicitly different in the historical audit and must never be substituted for one another.

## 2. Local endpoints and port identity

| Endpoint | Port | Meaning | Candidate handling |
|---|---:|---|---|
| Buddy MCP primary | 8766 | Authenticated local HTTP MCP listener | Canonical target for Buddy profile |
| Buddy MCP compatibility | 8765 | Compatibility listener using same handler | Secondary compatibility only; not tunnel target |
| Buddy old Tunnel Client health | 39073 | Historical health URL observed in 22-Nov runbook | Must not be hard-coded as a current health endpoint |
| Buddy SSH | 8767 | Optional Buddy Linux SSH service | Not a tunnel MCP endpoint |
| Bridge legacy health conflict | 18080 | Legacy Termux Bridge health listener | Conflict detector only; not the new MCP endpoint |
| DroidMCP legacy conflict set | 33395, 38879, 44611 | Legacy Termux DroidMCP ports | Conflict detector only; not new MCP endpoints |
| REA Android legacy conflict | 41145 | Legacy Termux REA health/listener conflict | Must be absent before enabling a replacement REA route |

Important: historical GT Termux health probes read each profile's health URL from its own URL file. The candidate YAML examples use listen_addr 127.0.0.1:0, which asks the OS for an ephemeral port. Therefore 39073/18080/33395/38879/44611/41145 are not a valid universal hard-coded port map for the new internal profiles. The implementation must read the generated health URL, validate loopback address and port, and probe that exact URL. The Buddy MCP target remains explicitly 127.0.0.1:8766/mcp; 8765 is compatibility only.

Bridge, DroidMCP and REA are stdio MCP command profiles. They do not require inventing separate fixed local TCP MCP ports. Their Tunnel Client health endpoints are independently allocated and recorded in their profile-specific health URL files.

## 3. Confirmed architectural conflict in candidate baseline

The candidate baseline contains two incompatible topology descriptions:

1. docs/INTERNAL_TUNNEL_RECOVERY.md describes the later internal-runtime design: Buddy + Bridge + DroidMCP Tunnel Client profiles, with REA as a second `rea` channel inside Buddy. REA-Termux-Android is described there as legacy fallback only.
2. app/src/main/java/app/buddy/assistant/gt/ComponentRegistry.java describes four remote profiles, including a separate REA Android tunnel with ID tunnel_6b0070cbe1508191b1b1463fa6ffeaa2.
3. RuntimeProfileWriter.renderBuddyProfile() and RuntimeProcessLauncher.startConfigured() still support launching REA as a channel inside the Buddy profile.
4. BuddyRuntimeService still owns RuntimeSupervisor instances and separate recovery/scheduler paths; GTControlCenter is not yet the process fleet owner.

This is a release blocker. Do not delete or activate either REA route until the selected topology is reconciled against the old GT runbook, historical profile YAML, launcher script, and observed successful ChatGPT/REA operation.

The user's current required target supersedes the historical four-profile layout: Buddy + Bridge + DroidMCP are the three active remote Tunnel Client profiles; REA is the `rea` stdio channel inside the main Buddy profile. The old REA-Termux-Android ID `tunnel_6b0070cbe1508191b1b1463fa6ffeaa2` is retained as reserve-only history and must not be activated as a fourth tunnel. The candidate registry and active profile catalogue were aligned to this target in commits after the audit baseline. This is a topology correction, not deletion of the historical tunnel record or Termux data.

## 4. Process and profile identity requirements

A port-open result or PID file is not proof of ownership. For each Tunnel Client process, the new manager must verify:
- exact executable path and pinned Tunnel Client version/hash;
- exact profile argument and config path (including --profile-file for REA);
- process start-time identity to detect PID reuse;
- the profile-specific health URL file and its loopback host/valid port;
- healthz, readyz, control-plane poll freshness;
- MCP initialize and exact tool catalog where applicable.

Never kill a process solely because it occupies a port. A conflicting listener must be classified by PID/executable/config identity. Stop only a process proven to belong to the candidate package and profile.

## 5. Legacy files and cleanup policy

Do not blindly delete historical Termux files, profile YAML, env files, PID markers, health URL files, logs, source checkouts, or app data. Some are rollback evidence and some contain credentials. They must not be copied into the APK or committed.

At cutover:
- the new app owns only its private runtime directory and processes it created;
- old Termux Tunnel Client processes are stopped only after exact process/profile identity verification and explicit cutover approval;
- legacy REA-Termux-Android and duplicate helper routes must not remain active alongside their replacements;
- stale PID/health files are quarantined or removed only inside a proven owned runtime directory after checking that no process owns them;
- preserve the old Buddy TEST224 app and backup untouched for rollback;
- do not delete Termux itself or user files as a way to hide conflicts.

## 6. Required automated consistency checks before APK release

- Single source of truth for tunnel IDs, MCP target URLs, profile paths, health URL paths, PID paths and command flags.
- Parse each generated YAML and assert exact tunnel ID, channel, MCP URL, auth file references, health URL file, PID file, and command.
- Assert Buddy profile targets 127.0.0.1:8766/mcp, never 8765 or 39073.
- Assert no fixed legacy health port is treated as a new profile's health port when listen_addr is 127.0.0.1:0.
- Assert REA is launched exactly once in the selected topology.
- Assert each remote tunnel ID maps to exactly one active local profile.
- Assert no two active profiles share a PID file, health URL file, profile config, or runtime directory.
- Assert helper launch order Bridge -> DroidMCP -> REA; stop order is reverse; Buddy remains independently gated by authenticated local MCP readiness.
- Assert no Termux package, RUN_COMMAND permission/service, or Termux filesystem path is required by the runtime executor.
- Assert all state transitions and recovery are owned by one GT manager and one scheduler.
- Failure-injection tests: occupied port, stale/reused PID, wrong executable, wrong config path, missing health URL, wrong target port, missing credential, auth rejection, stale control-plane poll, transient network loss, helper crash, process start timeout, reboot/service recreation.
- Android device acceptance: app startup, all profile health checks, no duplicate process/port, reboot/network recovery, ordinary ChatGPT read_screen E2E.

## 7. Current verified vs unverified

Verified from source:
- Buddy MCP listener constants are 8766 primary and 8765 compatibility.
- Buddy profile fixture targets 8766.
- Historical GT has four remote tunnel IDs and exact profile config/health/PID paths above.
- Old helper launch order is Bridge -> DroidMCP -> REA.
- Candidate RuntimeProcessLauncher starts Buddy, Bridge and DroidMCP; REA remains embedded in Buddy profile.
- Candidate GTProfileSpec now lists only the three active profiles; the legacy REA tunnel ID is retained as reserve-only in ComponentRegistry.
- Candidate ComponentRegistry now models REA as a channel dependent on the Buddy profile.
- Candidate BuddyRuntimeService still contains separate RuntimeSupervisor instances and recovery scheduling.
- Candidate GTControlCenter is not yet wired to drive actual service lifecycle; its presence and unit tests do not prove ownership of runtime execution.

Not yet verified:
- The actual 22-Nov contents of all four live profile YAML files.
- The exact historical contents and env-variable mapping of ~/bin/tunnels, including all start_one/status_one details.
- The precise successful-run mapping of each helper tunnel ID to its old health URL/port.
- Whether all runtime lifecycle decisions have been moved under GTControlCenter; source inspection still shows the service owns process startup/supervisors.
- Actual Android candidate process/port state and ordinary ChatGPT read_screen E2E.
- Current Buddy source lineage: this candidate still needs a deliberate, conflict-aware integration with upstream Buddy 2.8.0; a passing build does not establish that it contains the newest upstream UI/features.
- APK signer continuity with the user's installed Buddy package. The CI APK is a CI-signed preview and is not install-authorized.

No cleanup or destructive migration has been performed as part of this audit.


## 8. Additional historical launch and credential evidence

A deeper read of the old GT source `TermuxCommandSpec.BUDDY_LAUNCH_SCRIPT` confirms the Buddy launcher's concrete contract:

- Tunnel Client binary: `~/tunnel-client-android-build-v0.0.19/bin/tunnel-client-android-arm64`.
- Buddy profile: `~/.config/tunnel-client-buddy/buddy-myai.yaml`.
- Buddy PID and health URL files: `~/.config/tunnel-client-buddy/buddy-myai.pid` and `~/.config/tunnel-client-buddy/health.url`.
- Launch argv: `run --config <buddy-myai.yaml> --pid.file <buddy-myai.pid> --health.url-file <health.url> --log.file <tunnel-client.log>`.
- Buddy's historical launcher reads `CONTROL_PLANE_API_KEY` from `~/.config/termux-bridge/runtime.env`. Buddy MCP auth is resolved separately from `BUDDY_AUTH_HEADER`, `BUDDY_TOKEN`, or the protected `buddy.token` file. It normalizes the MCP header to Bearer format and rejects insecure env/token file permissions and unsupported shell interpolation.
- The old launcher checks the exact executable and `--config` path before accepting an existing PID. It refuses an unrelated process and only removes a stale PID marker after confirming that the PID is absent.

This is stronger evidence than the earlier path-only audit, but it does not reveal the complete helper launcher script. The source's `TUNNELS_SCRIPT_AUDIT` operation reads `~/bin/tunnels` from the live Termux home; that live script was not available through the current GitHub source snapshot in this audit.

## 9. Credential separation is a release blocker

The old GT registry and audit identify separate Bridge and REA runtime environment files, and the historical audit explicitly records that their Control Plane key values differ. The Buddy launch script itself references the Bridge runtime env file for its Control Plane key, while Buddy MCP authentication is a separate credential.

The candidate Android launcher currently obtains one value from `Secrets.get(..., "tunnel_control_plane_api_key")` and passes that same secret to Buddy, Bridge and DroidMCP stdio profiles. A future REA launcher built by copying `startStdioConfigured()` would also inherit that shared key unless deliberately redesigned.

Do not implement REA by simply cloning the Bridge launcher. Before enabling four-profile cutover, define profile-specific credential bindings and migrate each existing credential into Android Keystore under its own alias, preserving the historical distinction. Never copy raw values into source, generated YAML, logs, or CI artifacts. The old Buddy MCP Bearer token remains a distinct secret from every Control Plane key.

## 10. Candidate evidence labels

The candidate registry currently labels the Buddy Tunnel Client profile itself `CONFIRMED_WORKING`, although the current candidate service has not yet demonstrated the profile under GT ownership. That label overstates candidate runtime evidence. The remote tunnel resource ID may remain historically confirmed, but the candidate local profile must be labelled configured/unverified until a live Android health and remote-delivery test proves it.


## 11. Follow-up topology correction and CI evidence (2026-12-09)

The candidate was corrected to match the user's explicit current topology:
- Active remote profiles: Buddy, Bridge and DroidMCP only.
- REA runtime is a channel named `rea` in the Buddy profile. It is not a fourth Tunnel Client profile.
- Legacy REA-Termux-Android tunnel ID remains documented as reserve-only.
- `GTProfileSpec.all()` and `helperLaunchOrder()` now describe only the active profiles and helper order Bridge -> DroidMCP.
- Component registry tests assert three remote profiles, the embedded REA channel, and absence of active `profile-rea` / `remote-rea` entries.
- Static audit now rejects reintroduction of a separate REA profile.

These changes were committed on the isolated candidate branch. The subsequent CI run must pass before this correction is considered build-verified. This correction does not yet wire GTControlCenter into BuddyRuntimeService and does not complete the full GT Control Center port.

Latest inspected successful CI build before the topology correction:
- Workflow run: 48329496765, commit cc7de32201e7b1d32cdd90dcaf4b2e8c29ce3395.
- Source audit, Alpine ARM64 helper smoke, Tunnel Client 0.0.19 ARM64 build, APK build and release gate passed.
- APK package: app.buddy.assistant.internal.
- APK version reported by aapt: 2.7.2-internal, versionCode 421.
- APK SHA-256: c76d2ad759014ce15b5e4d3d6a9a8098511e41353aa5b1eda83b0745863766ff.
- This workflow does not run an Android emulator or real-device end-to-end runtime test. APK signature verification only proves the CI artifact is structurally signed; it does not prove signer continuity with the installed app.
- The build still embeds REA 6.5.0 and Tunnel Client 0.0.19. Newer upstream versions have not been compatibility-tested in this branch.

Therefore the artifact from run 48329496765 is a CI preview only, not a final release APK.


## 12. Regression investigation and corrective work (2026-12-09)

### Confirmed CI regression
- Workflow run 48335553716 failed in `RuntimeProcessLauncherTest.honorsProfileSpecificLaunchFlagAndPidMarker` (83 tests completed, 1 failed).
- The failing test still requested `profile-rea` and expected `--profile-file`, while the intended topology had already been changed to three active profiles.
- Inspection found a real inconsistency: `ComponentRegistry` described three active remote profiles, but `GTProfileSpec` still exposed four, including active `profile-rea`. The earlier static audit checked only the component registry and missed this second source of truth.
- Corrected `GTProfileSpec` to expose exactly Buddy, Bridge and DroidMCP; retained the former REA tunnel ID as `LEGACY_REA_TUNNEL_ID` only. Updated launcher and profile tests and extended static audit to guard both registries.
- This is a source-level correction; it is not yet build-verified until the latest workflow finishes.

### Confirmed startup-order defect
- Source inspection found `BuddyRuntimeService.attemptStart()` returned early while REA was installing or while the legacy REA port was occupied.
- This contradicted the required behavior: the Buddy main tunnel must start independently, while REA remains an optional channel and recovers separately.
- Changed `RuntimeStartupPolicy.deferMainUntilReaReady()` to never defer the main route and updated its unit test to cover REA-not-ready and legacy-conflict cases.
- The caller's existing independent REA retry path remains in place. CI must verify the change.

### REA skill-install rollback hardening
- The device previously reported: `REA bundled workflow installation failed: /bin/sh: backup: parameter not set [exit 2]`.
- The failure is confirmed; its exact shell scope/root cause is not yet proven from the available device log.
- Hardened the EXIT cleanup trap in `ensureBundledSkill()` with safe default expansions for `backup`, `stage` and `preserve_stage`, so cleanup does not fail merely because one of those variables is unset in the trap's shell context.
- Added a static regression assertion. This is a defensive fix awaiting the latest CI and a later live-device runtime test.

### CI state at this audit update
- Run 48340971407 (commit a7a1dcb...) had passed the static source audit; Alpine helper and Tunnel Client jobs were still running when checked.
- Run 48341171086 (commit 372871d...) was queued and includes the startup-policy, three-profile, REA cleanup hardening and added static checks.
- No APK from these changes has yet passed the complete release gate. No phone installation or live runtime mutation was performed.


## 13. Independent helper recovery and current CI checkpoint (2026-12-09)

### Additional startup defect corrected
- Inspection of `BuddyRuntimeService.attemptReaStart()` showed that a failure in `ReaRuntimeInstaller.ensureReady()` escaped to the outer catch and prevented Bridge and DroidMCP startup from being attempted.
- This contradicted the topology: Bridge and DroidMCP are independent helper tunnels and must not be gated by the optional REA channel.
- The service now records the REA install/probe error, leaves the REA channel disabled until verified, and continues into the separate helper asset/source/startup path. Bridge and DroidMCP retain their own health and conflict checks.
- Added static audit assertions for the independent recovery path. The latest source audit has passed with these assertions.

### CI results
- Run 48340971407, commit a7a1dcb07005d89f950c26fb4b3c532a4834b4eb: source audit, Alpine ARM64 REA/helper smoke, Tunnel Client ARM64 build, APK build and release gate all passed.
- Its APK was `app.buddy.assistant.internal`, version `2.7.2-internal`, versionCode 421, SHA-256 `02076f5152df777c7e80664476c9214589879b65570183040b7bc748c45c1f50`.
- That artifact predates the subsequent REA/Bridge/DroidMCP decoupling commit and is retained only as an intermediate CI checkpoint. It is not the latest candidate and must not be installed as the final build.
- Run 48341726862 failed only in the added static audit because the grep pattern for the shell fallback was over-escaped. The pattern was corrected in commit cbd8c23434b998a01a4ed9e755ec6aba78f33014.
- Latest run 48341888505, commit cbd8c23434b998a01a4ed9e755ec6aba78f33014: source audit passed; Alpine REA/helper smoke passed; Tunnel Client ARM64 build was still running at the time of this update. APK build and release gate remain pending.

No phone installation, signing-key change, live app change, API-key change, or tunnel mutation was performed.


## 14. Buddy 2.8.0 source integration (2026-12-09)

- Integrated official Buddy source commit `b6b1e9d98397f412b715fb0e36738a70fbf34a6f` (Buddy 2.8.0) into the isolated branch `feature/buddy-2.8.0-gtcc-integration-20261209`.
- Updated `BuildInfo` to version 2.8.0 / versionCode 428. The internal build suffix remains `-internal` and package ID remains `app.buddy.assistant.internal`.
- Ported upstream chat restoration/draft persistence, voice-bar changes, on-phone device status (including Android version), and the LiteHistory/voice support classes, resources and tests.
- Preserved the internal runtime overlay: authenticated Buddy MCP on 8766 with 8765 compatibility, private FilesProvider authority derived from the actual package name, DroidMCP storage bind, runtime service/boot receiver, credential import and runtime settings screen.
- Preserved the custom internal build pipeline and the runtime-specific UI entry in McpServersActivity. Merged the upstream 2.8.0 strings with all 45 candidate-only strings (including the runtime settings and notifications).
- Tree-level comparison against official 2.8.0: 753 upstream files are all present; there are no upstream-only files left missing. The 73 candidate-only runtime files remain. Exactly nine shared files intentionally differ from upstream because they contain the internal build/runtime overlay: build workflow, app Gradle config, AndroidManifest, BuddyService, FilesProvider, Linux, McpServer, McpServersActivity and default strings.
- Added upstream LiteHistory and voice-rule test scripts to both build workflows.

### CI
- Workflow run for commit `b6de3916eff6f314538dcdc3389b7a9a47407760` is running. Source audit passed, including the new voice and LiteHistory tests; Alpine helper and Tunnel Client ARM64 jobs were still running at the time of this audit update.
- No APK from the 2.8.0 integration branch is considered verified until the complete workflow and release gate pass.
- The previous 2.7.2-internal APK is not the target artifact. No phone installation or live runtime mutation was performed.
