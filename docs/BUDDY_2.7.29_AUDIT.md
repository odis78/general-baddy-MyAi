# Buddy Control Center 2.7.29 audit

## Release target

- Version: 2.7.29
- Version code: 452
- Package: `app.buddy.assistant.internal`
- Working branch: `fix/buddy-2.7.29-full-readiness`
- Previous installed baseline: Buddy 2.7.28, version code 451
- Previous baseline APK SHA-256: `71349deb01c509314f27f764fd139835f025286b3ad21df235ccd66013d2c8a7`
- Previous release certificate SHA-256: `b57f1c4999cae26a97c7cc311330786184fea06722de18cb8df2ec4e34656f71`
- Candidate APK: `Buddy-Control-Center-2.7.29-452.apk`, package `app.buddy.assistant.internal`, versionName `2.7.29`, versionCode `452`.
- Candidate APK SHA-256: `ee20d62ab3c2dcff27e3cb120e10ffa34b92d24857a2c4649a43e980fca55945` (29,843,449 bytes).
- Candidate signing certificate SHA-256: `b57f1c4999cae26a97c7cc311330786184fea06722de18cb8df2ec4e34656f71` (matches approved 2.7.28 signer).
- CI run: `52122474999`; source commit: `847a3ded2ce7738d22c9ba435ea6e0aa29db1cc2`; release artifact ID: `17981895498`.
- Release APK identity, v2 signature, certificate, embedded Tunnel Client hash and REA archive hash verified by CI. Emulator upgrade/persistence regression is still running.
- Pinned Tunnel Client source: `openai/tunnel-client` commit `01d67bb4da0d8359b808b4761f8db171ab682cd7` (upstream version 0.0.19).
- Patched Android ARM64 Tunnel Client SHA-256: `994d542a1c8ed168b59b9b16c9c10f4d732414d9bcc197b355dffd9a43abfd21`.
- Patched static Linux ARM64 Tunnel Client SHA-256: `b48daf8fb38cffede15b8dc2b68c24713bbcc1a6e9c88848fe1716648afb1774`.

## Non-negotiable safety constraints

- Preserve the existing package, signing identity, user data, credentials, tunnel IDs, profile paths and pinned runtime versions.
- Do not reset or clean working runtimes, and do not change tunnel credentials or Control Plane configuration.
- Do not start dependent profiles before their prerequisite reports READY.
- Do not mark a component READY based only on process existence, an open port, or a stale observation.
- Keep all recovery changes staged, bounded and rollback-capable.
- Emulator validation is mandatory; physical Infinix validation remains a separate release gate.

## Confirmed defects and corrective work

### 1. Tunnel Client process identity regression

The 2.7.28 runtime enabled `PR_SET_DUMPABLE=0`, while the Android supervisor still relied on `/proc/<pid>/exe`. That procfs link can be denied to the same-UID parent under this hardening, causing valid Tunnel Client processes to be misidentified.

Correction carried forward from the 2.7.28 repair branch:
- Verify exact argv, UID, kernel process start time and pinned binary path.
- Use one verifier for discovery, orphan adoption and subsequent checks.
- Retain `PR_SET_DUMPABLE=0`.
- Do not weaken process hardening to restore visibility.

### 2. Buddy main HTTP MCP false readiness

The Buddy HTTP MCP endpoint is stateless and does not issue `Mcp-Session-Id`. A persistent session ID is therefore not a valid readiness requirement. Conversely, TCP/HTTP reachability alone is insufficient.

Correction:
- Observe authenticated `initialize` and complete `tools/list` responses.
- Correlate each response to the exact JSON-RPC request ID and request-scoped transport observation.
- Mark discovery delivered only after the exact Control Plane response post is accepted.
- Invalidate evidence on transport close/rebuild and on tools-list changes.
- Do not treat arbitrary SSE events as completed discovery evidence.

### 3. REA source checkout recovery under PRoot

The earlier recovery path copied a Git checkout with `cp -RL`, which can interact badly with PRoot's link-to-symlink layer and Git pack storage. Earlier logs also showed transient DNS failures during clone.

Correction:
- Retry the pinned tag clone a bounded three times.
- Normalize through Git's own object transfer using `git clone --no-hardlinks --no-local`.
- Verify the pinned commit, `git fsck --full`, and a clean worktree before publishing.
- Preserve the previous checkout and restore it if publication fails.
- Add an Alpine ARM64 smoke check for the same normalization operation.

## Historical runtime evidence

The 2026-12-19 JITI diagnostic distinguishes several failures that had previously been grouped together:

- The REA source checkout did not merely suffer transient DNS. Its installed Git database also failed `git fsck` with invalid `HEAD` and tag pointers, an invalid reflog entry, a corrupt index cache-tree pointer and a missing blob. This is direct evidence of local checkout/object-store corruption in addition to intermittent GitHub DNS failures.
- The Buddy main tunnel process had previously been reported as READY while its MCP catalog was still `tools=not-observed`. Process/health availability was therefore being promoted too early.
- The DroidMCP process could be present while its live catalog remained `tools=0`; process existence was not sufficient for readiness.
- The local authenticated Buddy MCP probe independently returned its base catalog, showing that the local Buddy MCP host and the remote tunnel/discovery path must be diagnosed separately.

These findings are why the 2.7.29 work treats Git integrity, process identity, MCP discovery and accepted remote delivery as separate evidence gates.

### 4. Alpine root replacement safety

The former install path could delete an existing Alpine root before the replacement archive had been downloaded and verified.

Correction:
- Download and verify into a staging directory first.
- Refuse replacement while any managed or legacy tunnel process may still be alive.
- Move the old root to a timestamped rollback backup only after staging is ready.
- Publish the new root by rename and restore the backup on validation or publication failure.
- Keep the previous root backup instead of deleting it automatically.

### 5. Missing diagnostic evidence

Profile log-tail and REA probe-failure helpers existed but were not surfaced consistently in component status.

Correction:
- Include bounded, redacted launcher-log tails when profile health, MCP discovery or accepted delivery is incomplete.
- Surface the redacted REA local probe failure summary.
- Never expose API keys, tokens or secret payloads.

## Historical failures not yet reproduced

- `ERR_UNKNOWN_FILE_EXTENSION`: earlier installation logs did not preserve enough stack trace to identify the exact file and loader. The Bridge and DroidMCP entrypoints in the current source are self-contained `.mjs` scripts; this alone does not prove the historical failure is resolved. New bounded launcher diagnostics are intended to capture the full cause on the next runtime attempt.
- `backup: parameter not set`: current REA install and recovery shell commands initialize `backup` before their cleanup traps. Shell syntax tests cover the generated commands. The historical runtime error still requires a current-device confirmation.
- Node/PRoot `ResetStdio` / `EBADF`: not reproduced in the available current audit evidence. No stdio restart-policy change is made without a reproducible trace.

## Readiness contract retained

- Buddy main HTTP: authenticated initialize + complete tools/list + exact accepted Control Plane delivery.
- REA stdio: complete 207-tool / 6-prompt discovery plus an accepted real `tools/call` response for the active generation.
- DroidMCP: remains gated behind REA Bridge READY; expected catalog remains 7/7 tools.
- No relaxation of the Bridge READY prerequisite or automatic recovery policy.

## Validation record

This document is updated as CI and emulator evidence becomes available.

- [x] Source audit and patcher idempotence (CI source-audit job passed).
- [x] Tunnel Client unit and race tests, including HTTP JSON response correlation, pagination, stale response fencing and transport invalidation (Go test stage passed; a later job failure was only stale expected binary hashes, now updated).
- [x] REA source checkout shell syntax and Alpine ARM64 Git normalization smoke test.
- [x] Android unit tests, including procfs identity and live-process root-preservation tests (CI audit job passed).
- [ ] Signed release APK identity: version 2.7.29 / code 452.
- [ ] Release signing certificate matches the 2.7.28 baseline certificate.
- [ ] Emulator UI, credential and startup regressions.
- [ ] Emulator package update from signed 2.7.28 / code 451 to signed 2.7.29 / code 452.
- [ ] SharedPreferences and Android Keystore persistence verified across that update.
- [ ] Physical Infinix validation of the installed candidate, including Buddy MCP, REA Bridge, DroidMCP, tunnel delivery and ordered startup.

## Release sign-off

No production promotion, PR merge or claim of full readiness until all mandatory CI and emulator gates pass. Physical-device validation is still required before 2.7.29 becomes the approved checkpoint.
