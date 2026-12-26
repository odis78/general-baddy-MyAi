# Buddy Control Center 2.7.28 evidence-based consolidation

Status: isolated 2.7.28 engineering candidate. The first fail-closed readiness correction and opt-in recovery default are committed; the transport implementation, Node/PRoot root cause and physical-device validation remain open. No 2.7.28 APK exists.

## Branch anchor

- Branch: feature/buddy-control-center-2.7.28-evidence-consolidation
- Parent: 2.7.27 / versionCode 450
- Parent commit: d68e5c08acdfca4d346bbeb9e9fa38b070b2f9be
- Package identity to preserve: app.buddy.assistant.internal
- Signing certificate SHA-256 to preserve: b57f1c4999cae26a97c7cc311330786184fea06722de18cb8df2ec4e34656f71
- No historical branch was rewritten. No APK was built or installed. No phone state, secrets, or runtime configuration was changed.

## Evidence rule

Only capabilities with an observed successful result are candidates for preservation. Source presence, unit tests, CI, emulator tests, and physical-device observations are different evidence classes and must not be conflated.

- Physical-device observation: a specific successful operation was observed on the Infinix NOTE 30 Pro. It does not imply the whole stack was simultaneously READY.
- CI/emulator evidence: the source/build/test contract passed in automation. It does not prove physical-device runtime stability.
- Source-only capability: the implementation exists in a historical commit, but no successful runtime result is established here.
- Unknown: no adequate evidence for success or root cause.

## Version-by-version strengths

### 2.7.19 — pre-hardening baseline
- Exact source checkpoint: cb36c3fc181e348495b6b5f411f497e2bc423b1.
- Its value is as a clean historical comparison point before the 2.7.20 controller-hardening line.
- No exact physical-device success evidence for this version was found in the current evidence set.
- Keep as historical reference only; do not copy it over later controller safeguards.

### 2.7.20 — controller safety foundation
- Exact source anchor: 339cf71d30ca206af1f3e3d629f7546c3667c44b.
- Historical audit documents the stronger cached-READY contract: do not trust a saved READY state without process identity, live health, MCP discovery, and accepted remote delivery evidence.
- Single lifecycle owner, fixed embedded profile operations, process identity checks, bounded recovery cadence and circuit-breaker probing are the core design strengths documented for this line.
- CI run 51648884973 is recorded as passing six embedded-build jobs.
- Evidence limitation: the direct 2.7.19-to-2.7.20 compare contains only version metadata and workflow trigger edits. The controller hardening predates the 2.7.19 checkpoint/branch point; it is not a new code delta introduced by that two-commit compare.
- Physical-device full-stack success is not established.

### 2.7.21 — guarded Android accessibility recovery
- Exact source anchor: d23ad38822c9350d7352641777ab7eb305301380.
- Retains the 2.7.20 controller model according to the historical audit.
- Adds/retains guarded restoration behavior: it must not enable an Accessibility service that the user has explicitly disabled.
- CI run 51655470785 is recorded as passing six embedded-build jobs.
- Evidence limitation: no exact successful physical-device recovery event is established in the current report set. Preserve the guard, not an assumption that recovery was proven end-to-end.

### 2.7.22 final — corrected launch dependency order
- Exact final source anchor: 5677f07586bd39146c839a69b5783526c151f26c.
- Final audited order: main Buddy Tunnel attempt → REA runtime attempt → shared helper runtime → REA Bridge → DroidMCP.
- Important proven source behavior: REA bootstrap failure does not itself prevent attempting the independent Bridge helper chain.
- DroidMCP remains dependent on Bridge READY; this prevents a dependent service from being launched against an unverified prerequisite.
- The intermediate alternative that moved helpers ahead of REA was reverted; do not resurrect that intermediate ordering without new dependency evidence.
- CI run 51660984139 is recorded as passing six jobs.
- Evidence limitation: CI validates build and test contracts, not stable phone-side process lifetime.

### 2.7.23 — strongest operational visibility
- Exact source anchor: 0a2d275c03926b39baa52a985069e10572d533d9.
- Adds unified-start stage events, explicit START_STAGE telemetry, and the live “Ход единого запуска” panel.
- The UI surfaces dependency blocks and sequence progress rather than hiding the result behind a single start/stop status.
- CI run 51667050105 is recorded as passing six jobs, including emulator UI/credential regression.
- This is the best historical foundation for explaining *where* startup stopped.
- Evidence limitation: stage telemetry does not itself repair a failed child process. The physical-device snapshots around this period included stale states; no whole-stack READY proof.

### 2.7.24 — signing and safe REA diagnostics
- Consolidation branch: feature/buddy-control-center-2.7.24-consolidation; versionCode 447.
- Four permanent signing inputs were wired into the generic APK workflow after a confirmed missing-key-alias workflow failure.
- REA probe failure detail became bounded (600 characters) and redacted for Authorization/Bearer, API-key and token values, with a regression test.
- The embedded workflow and signing certificate verification path are important release safeguards.
- Evidence limitation: signing workflow success is build/release evidence, not proof of phone-side runtime readiness.

### 2.7.25 — strongest REA installer correctness baseline
- Exact source anchor: f47881ea97b2f7dfb33eeabb91a84c94baf41390; versionCode 448.
- Improves fresh-install marker ordering: a fresh installation can run its strict probe before publishing the installed marker, while a missing marker outside that fresh-install path is rejected.
- Preserves strict normal marker validation and the REA 6.5.0 / Node v26.13.1 package identity checks.
- Adds/retains shell-syntax regression tests for generated install/probe/bootstrap scripts, malformed digest rejection, bounded redaction, fresh-install exception and strict cached index fallback.
- The historical device ledger recorded Buddy MCP authenticated initialize/ping and a complete 47/47 base tools catalog at 11:40:38, after an earlier intermittent refusal at 11:37:37.
- It also recorded local REA MCP 207 tools / 6 prompts passing. This is local REA proof only, not remote REA Android channel readiness.
- An earlier Bridge observation was partial; it did not satisfy the full initialize contract. Do not count it as full READY.
- This is the mandatory source baseline for installer behavior; do not replace it with an older installer.

### 2.7.26 — stability hold and evidence discipline
- Exact source anchor: bb23344004a871c6e3332ba43cc85b2ed0dd2075; versionCode 449.
- Keeps the 2.7.25 runtime source unchanged while adding the historical audit ledger and CI branch trigger.
- Its strength is restraint: it does not invent a runtime fix where physical evidence had not established a root cause.
- The ledger correctly separates successful Buddy MCP/local REA probes from failed or unproven Bridge, DroidMCP and Buddy Tunnel states.
- This is the right release-engineering behavior to preserve: unknown causes stay unknown until logs and identity evidence establish them.

### 2.7.27 — improved failure diagnostics
- Exact source anchor: d68e5c08acdfca4d346bbeb9e9fa38b070b2f9be; versionCode 450.
- Adds a bounded, redacted launcher-log tail (maximum 8 KiB) and early process exit-code reporting when the process handle remains available.
- Adds RuntimeLauncherDiagnosticsTest coverage.
- CI run 51763007683 is recorded as passing source audit, ARM64 payloads, signed APK identity checks, and API 37 emulator UI/credential instrumentation.
- The candidate ledger explicitly says this release did not change lifecycle/readiness algorithms.
- This is diagnostic value, not a runtime repair.

## Successful physical-device results that should be retained

The 2026-12-25 device report gives these specific successes, but not all at the same time:

1. Buddy MCP endpoint: authenticated identity and ping passed; 47 unique base tools out of 47 expected were discovered.
2. REA local runtime: local MCP doctor/probe passed with 207 tools and 6 prompts. This is not remote channel readiness.
3. REA Bridge 0.1.3: one historical snapshot reached stdio MCP discovery, same-child evidence, complete 6/6 tools and accepted delivery 6/6. It later stopped; this proves the configuration can work transiently, not stable operation.
4. Buddy Linux/Alpine/PRoot: reported AVAILABLE in the captured runtime view.
5. Tunnel Client 0.0.19: pinned SHA-256 verification passed.
6. Control Plane credential: encrypted credential was readable from Android Keystore.
7. Monitor: a prior snapshot showed RUNNING with zero errors; the later current view showed STOPPED. Treat as a successful prior start, not current availability.

Not proven as successful:
- Buddy Tunnel full MCP readiness: the prior READY label lacked initialize/discovery/same-child evidence and was explicitly classified unsupported_transport.
- DroidMCP full readiness: it remained STOPPED/NOT_READY; its launch was correctly blocked when Bridge was not READY.
- REA Android remote channel READY: local 207/6 probe does not establish remote delivery.
- Simultaneous end-to-end READY of all profiles.

## Proposed 2.7.28 consolidation design

The candidate must preserve proven strengths and fix observability gaps before changing lifecycle behavior.

### Preserve unchanged
- One process-wide JitiRuntimeController and single lifecycle executor.
- Fixed allowlisted embedded profiles; no arbitrary shell command execution.
- Process identity checks (PID, start time, executable, UID/config identity) and refusal to signal unknown/mismatched processes.
- Live health + MCP initialize/discovery/tools + same-child evidence + accepted remote delivery as the full READY contract.
- Buddy MCP 47-tool base catalog and authenticated host identity.
- Tunnel Client 0.0.19 pin and existing profile IDs/config identity.
- REA 6.5.0 / Node v26.13.1 installer and strict 207/6 local probe.
- REA Bridge 0.1.3 stdio contract and 6-tool expectation.
- DroidMCP 0.4.0, 7-tool expectation, separate roots, and Bridge READY prerequisite.
- 2.7.23 stage/event UI, 2.7.24 signing/redaction controls, 2.7.25 installer checks, 2.7.27 bounded launcher diagnostics.
- User-controlled auto-recovery setting. Default state must remain as explicitly configured by the user; no automatic enablement.

### Required 2.7.28 engineering work, gated by evidence
1. Add structured per-child termination capture: exit code, signal/termination reason, bounded stderr/stdout tail, process start identity, executable/config fingerprint, timestamps and launch attempt ID. Redact secrets before persistence/export.
2. Correlate controller events, launcher output, Tunnel Client logs and MCP handshake under one launch attempt ID. Do not infer the cause from a generic “supervisor exited”.
3. Diagnose Node ResetStdio assertion on the Bridge child. Add a minimal isolated reproduction/test first; do not blindly change stdio ownership, pipe closure, or process termination semantics.
4. Resolve Buddy Tunnel transport mismatch by proving the exact transport actually exposed by the child and using a transport-specific MCP initialize/discovery probe. Never mark READY from delivery acceptance alone.
5. Keep DroidMCP blocked until Bridge has full same-child READY; then test both expected roots and all seven tools, read-only.
6. Diagnose intermittent Buddy MCP 127.0.0.1:8766 refusal by correlating BuddyService lifecycle, port ownership and endpoint health. Do not restart or rebind blindly.
7. Diagnose PID identity mismatch from captured /proc identity evidence. Preserve the safety refusal; never delete markers or signal a process merely to make startup proceed.
8. Add deterministic tests for repeated launch, rapid restart, stale marker, PID reuse, child early exit, transport mismatch, missing initialize, incomplete tools list, delivery rejection, dependency block, cancellation, and recovery backoff/circuit breaker.
9. Keep CI build/signing/emulator gates, and add tests that explicitly distinguish CI readiness from physical-device readiness.
10. Physical-device release gate: repeat a fresh, timestamped end-to-end test and require all component proofs in one run before declaring the contour stable.

## 2.7.28 acceptance criteria

- No duplicate owned processes; no signal to an unverified PID.
- No READY status without same-child MCP initialize/discovery/tools and accepted delivery.
- Bridge must pass 6/6; DroidMCP must pass 7/7 plus both roots; Buddy MCP must pass 47/47; REA local probe must pass 207 tools / 6 prompts.
- Buddy Tunnel must pass its actual transport-specific MCP contract, not just transport startup or queue delivery.
- Failure events identify the exact stage and child exit evidence, with secrets redacted and bounded logs.
- The dependency order and Bridge READY gate are covered by deterministic tests.
- CI, APK package/version/signature/hash, and physical Infinix validation all pass.
- Auto-recovery remains OFF unless the user explicitly enables it.

## Changes implemented in the 2.7.28 branch so far

1. `JitiRuntimeController.DEFAULT_AUTO_RECOVERY` is now false and is used as the fallback for both normal controller initialization and boot-resume eligibility. An existing explicit user preference is still respected. This matches the user's required OFF state for fresh installs and does not silently enable background recovery.
2. `RuntimeHealthProbe.isMcpComponent` no longer treats an HTTP Streamable startup probe as MCP discovery. A successful endpoint startup probe is not initialize/server-discover/tools/list evidence.
3. `JitiRuntimeController.awaitReady` now fails fast with an explicit NOT_READY diagnostic when the active profile reports `http-streamable + unsupported_transport`. It no longer waits the full 120-second window and cannot publish READY from endpoint reachability plus delivery acceptance alone.
4. Added a regression test that supplies a successful HTTP startup probe while MCP state remains `unknown/not_observed`, and verifies that the profile is rejected as MCP READY.
5. Added a regression test that verifies automatic recovery remains opt-in by default.
6. Remote readiness now requires the accepted Control Plane delivery timestamp to be at or after the current MCP tools/list observation timestamp. This prevents an old accepted response from a previous discovery snapshot from satisfying the current READY check. It is temporal freshness evidence, not yet an exact same-child response correlation.
7. Added a regression test for stale accepted delivery and a positive test for delivery after the current tools/list snapshot.
8. Added a branch-scoped GitHub Actions workflow for targeted Android unit tests and debug APK compilation.

These changes are deliberately fail-closed. They do not yet add protocol observation for HTTP Streamable; until that is implemented in the pinned Tunnel Client runtime and proven on-device, Buddy Tunnel should remain NOT_READY rather than show a false success.

## Current decision

The 2.7.28 branch now contains three narrow readiness/safety corrections with regression tests. The Node `ResetStdio` abort, Bridge/Tunnel Client termination chain, Buddy HTTP Streamable protocol observation, process identity mismatch, and intermittent Buddy MCP refusal are not yet fixed. Their root causes are not fully established. The next implementation gate is a channel-specific HTTP Streamable MCP observation in the pinned Tunnel Client plus an isolated PRoot/Node stdio reproduction; do not change stdio failure policy or weaken PID identity checks to hide these failures. No APK has been built or installed, and no physical-device runtime change has been made.


## 2026-12-26: HTTP integration seam and isolated test plan

Read-only review of openai/tunnel-client v0.0.19:
- pkg/mcpclient/forwarding_transport.go: ForwardingTransport.Connect returns ForwardingConnection; Write can be concurrent and returns ForwardingWriteResult; Read returns decoded JSON-RPC messages. Keep the existing public interface compatible.
- pkg/mcpclient/forwarding_transport_impl.go: forwardingConnection delegates to SDK connection. An HTTP-specific wrapper can decorate this interface without serializing requests.
- pkg/dispatcher/fxmodule.go: newProcessorChannelBindings constructs the transport and applies the stdio observer only to the default channel. Attach an HTTP observer only to the main HTTP binding, retaining REA and Harpoon behavior.
- pkg/dispatcher/internal/processor.go: processJsonRpcCommand calls Write then forwardResponses. Pass an optional per-write observation handle through this call. Promote only after the matching terminal JSON-RPC response is successfully posted in forwardResponses, not from its generic boolean return. Local error and notification paths also post responses.
- Keep generation at long-lived transport scope, not per Connect. A handle must survive until the exact response post and must not be shared across concurrent commands. Preserve POST-SSE concurrency.

Pinned source blob IDs: forwarding_transport_impl.go 2eebd1760bc94e2f1485f019ce8585738a95cf1e, dispatcher/fxmodule.go da50670546f806b1bf5204b0f0472cd91dac130e, dispatcher/internal/processor.go 0f4a5e0274883ece9d54e098404fdb749d587460.

Proposed isolated harness (not executed): use a disposable checkout of the pinned upstream tag, never the active installation. Start with existing mcpclient and dispatcher fixtures, add a fake concurrent transport and responder with explicit barriers; verify exact post success, failed post, mismatch, notification and local error paths. Then use httptest with the real SDK for POST-SSE list_changed plus concurrent tools/list, and run targeted Go tests with race detection. Project MCP-local health receipts and test truncation before Android integration. No patcher execution, production changes, or device testing in this audit.


## 2026-12-26: CI and isolated environment check

For commit 56dc0b222569f2edeb68ddaf566e09c4f4997b15, GitHub Actions push run "Buddy 2.7.28 targeted unit validation" completed successfully. Combined commit status returned no statuses; Actions run is separate evidence. This does not validate the proposed HTTP observer or physical device. PR #25 remains draft, mergeable=true at inspection. No merge performed.

Current assistant container has Go 1.23.2, with no modelcontextprotocol module cache found in the default root Go cache. No isolated upstream checkout or test run was created. Before executing the harness, verify upstream go.mod toolchain requirements and dependency availability in a disposable environment. Do not use the phone's active tunnel installation. The existing Buddy targeted workflow is not a substitute for upstream Go integration tests.


## 2026-12-26: local receipt-harness execution and upstream gate

Executed the disposable model harness at `/tmp/buddy-http-lab` in the assistant's isolated container:
- `go version`: go1.23.2 linux/amd64.
- `go test -race -count=1 -v ./...`: PASS.
- Cases passed: matching response; foreign JSON-RPC ID; notification; JSON-RPC error; failed HTTP post; concurrent POST-SSE/tools-list with failed and successful post outcomes.
- This harness uses only the Go standard library and declares `go 1.23`; it verifies the correlation/state-machine model, not Tunnel Client source or the MCP SDK. It must not be represented as upstream integration coverage.

Pinned upstream `openai/tunnel-client@v0.0.19/go.mod` declares `go 1.27` and `toolchain go1.27.3`, with `github.com/modelcontextprotocol/go-sdk v1.7.0`. The current container has Go 1.23.2. Direct network preflight failed because DNS could not resolve `github.com` or `proxy.golang.org`; therefore no upstream checkout, dependency download, or upstream package test was performed.

A fresh PR #25 inspection at head `dd1de2f0865bbb6a988f2f7e42651063aa45cb20` reports open, draft, unmerged, mergeable=true. The push-triggered Buddy Android targeted unit workflow completed successfully, but combined commit statuses are empty. This workflow does not execute Tunnel Client Go tests and is not evidence for HTTP receipt correctness.

Next valid gate: run a disposable CI job with Go 1.27.3 that checks out the pinned upstream tag and executes targeted `pkg/mcpclient` and `pkg/dispatcher/internal` tests, then implement the observer seam in an isolated patch and add the exact-post/POST-SSE tests before claiming integration success. No production checkout, tunnel, keys, APK, device, or user configuration was changed.


## 2026-12-26: pinned upstream Go preflight completed

GitHub Actions run `51904597839` (workflow `Tunnel Client v0.0.19 Go preflight`) completed successfully. Job `upstream-package-tests` passed all steps, including exact tag checkout, Go toolchain verification (`go1.27.3 linux/amd64`), and:

```text
 go test -race -count=1 ./pkg/mcpclient ./pkg/dispatcher/internal
ok github.com/openai/tunnel-client/pkg/mcpclient 4.428s
ok github.com/openai/tunnel-client/pkg/dispatcher/internal 1.152s
```

This proves the unmodified pinned upstream packages pass their existing tests with the race detector. It does NOT prove the proposed HTTP receipt observer exists or passes: these are baseline upstream tests, and no observer patch or new exact-post/POST-SSE regression tests were applied. The model harness remains separate evidence only.

PR #25 at head `91dc8435206f766441083f7fd06c0bb4056d255e` was open, draft, unmerged, and reported `mergeable=true` at this check. A separate Buddy 2.7.28 targeted unit validation run was still in progress; it is unrelated to Tunnel Client HTTP receipt behavior.

Next engineering step is an isolated source patch against a disposable checkout of tag v0.0.19: add a non-serializing HTTP observation wrapper and per-write handle; stage observations on decoded matching responses; confirm only after the exact response's successful tunnel post; add dispatcher tests for foreign IDs, locally generated errors, failed post, notification/ACK, timeout/cancel and concurrent POST-SSE/tools-list; then rerun the same package tests with `-race`. Until that patch is separately reviewed and tested, HTTP receipt delivery remains unimplemented/unverified in upstream.
