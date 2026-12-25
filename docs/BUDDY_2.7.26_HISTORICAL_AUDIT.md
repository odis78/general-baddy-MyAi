# Buddy Control Center 2.7.26 historical audit and validation ledger

Status: audit in progress; runtime changes are deliberately withheld where physical evidence does not establish a source-level root cause.

## Release anchor

- Parent / exact tested source: 2.7.25, versionCode 448
- Parent commit: f47881ea97b2f7dfb33eeabb91a84c94baf41390
- Candidate: 2.7.26, versionCode 449
- Candidate branch: feature/buddy-control-center-2.7.26-audit-stability
- Package identity remains app.buddy.assistant.internal.
- Signing identity to preserve: b57f1c4999cae26a97c7cc311330786184fea06722de18cb8df2ec4e34656f71.
- No signing secrets are stored in this repository or this report.

## Historical source anchors and comparative conclusions

| Version / anchor | Source evidence | Best-use conclusion | Limitation |
|---|---|---|---|
| 2.7.19 / cb36c3fc181e348495b6b5f411f497e2bc423b1 | Pre-2.7.20 source checkpoint | Historical baseline for comparing controller hardening and runtime installer behavior | No exact 2.7.19 physical validation evidence surfaced in the current audit |
| 2.7.20 / 339cf71d30ca206af1f3e3d629f7546c3667c44b | Controller hardening, verified cached READY, recovery model | Strong baseline for process identity, live health and delivery proof | Later launch-order and JITI telemetry changes not yet present |
| 2.7.21 / d23ad38822c9350d7352641777ab7eb305301380 | Retains 2.7.20 launch contour | Preserve guarded Android accessibility recovery and controller contracts | No exact physical evidence found in current report set |
| 2.7.22 final / 5677f07586bd39146c839a69b5783526c151f26c | Restored order: main tunnel, REA runtime attempt, shared helper runtime, Bridge, DroidMCP | Preserve audited launch ordering and fixed profile ownership | Intermediate 5b5c224 ordering was reverted by 8a1aaf4; do not resurrect without new dependency evidence |
| 2.7.23 / 0a2d275c03926b39baa52a985069e10572d533d9 | Adds stage events, unified-start panel and Bridge READY gate before DroidMCP | Best JITI startup observability and dependency safety candidate | Historical physical snapshots were stale; CI does not prove phone readiness |
| 2.7.24 / feature/buddy-control-center-2.7.24-consolidation | Signing workflow wiring and bounded/redacted REA probe diagnostics | Preserve four-secret signing fail-closed workflow and sanitized REA diagnostics | Does not establish why phone-side Bridge/DroidMCP stopped |
| 2.7.25 / f47881ea97b2f7dfb33eeabb91a84c94baf41390 | Fresh-install REA marker ordering fix; explicit diagnostic tail; strict normal marker validation | Mandatory latest baseline; retain its narrowly scoped fresh-install exception and strict 207-tool probe | Physical report shows tunnel/Bridge/DroidMCP failures still open; new fix does not imply those are resolved |

## Component transfer matrix

| Component | Selected implementation | Evidence | 2.7.26 disposition |
|---|---|---|---|
| Runtime Controller | 2.7.22 final, carried forward through 2.7.25 | Single lifecycle owner; fixed operations; PID + start-time + executable + config identity; bounded recovery and circuit-breaker probes | Preserve; no weakening or lifecycle rewrite |
| JITI Control Center | 2.7.23+ | Stage/event panel and original control surface retained; CI instrumentation tests | Preserve UI and controls |
| Buddy-MyAI MCP | Current 2.7.25 | 47/47 base tools, authenticated identity, ping, tools/list observed passing at 11:40:38 | Preserve; intermittent 8766 refusal at 11:37:37 remains a live reliability issue |
| Tunnel Client | pinned 0.0.19 | SHA-256 pin checked by embedded workflow; profile uses original Buddy tunnel ID and 8766 MCP path | Preserve exact binary/config contract |
| Buddy Tunnel | current controller + Tunnel Client | Prior READY record lacked initialize/discovery evidence; later physical snapshot STOPPED with supervisor exited | UNKNOWN root cause; no false READY |
| REA Runtime / MCP | REA 6.5.0 pinned, 207 tools / 6 prompts | 2.7.25 fixes post-install marker/probe ordering; local 207/6 probe later passed in report | Preserve strict probe; current report says local REA MCP AVAILABLE, not remote channel READY |
| REA Bridge | pinned 0.1.3 stdio profile | Earlier historical short-lived 6/6 tools and delivery evidence; later snapshots STOPPED / supervisor exited | Not READY; root cause UNKNOWN without child stderr and full MCP initialize trace |
| DroidMCP | pinned 0.4.0 | Expected 7 tools, all-files permission, separate Buddy and shared Android storage roots; launch is gated by Bridge READY | Preserve root separation and Bridge gate; current state STOPPED |
| Termux Bridge | historical reference only | Embedded architecture explicitly does not use Termux RUN_COMMAND for internal process ownership | Do not reintroduce as parallel runtime |
| Alpine / PRoot | current embedded Buddy Linux | CI validates native and Alpine ARM64 prerequisites | Physical report marks Buddy Linux AVAILABLE; retain |
| Android integration | BuddyService is the sole Android/MCP host | Existing accessibility recovery is guarded and must not enable a user-disabled service | Preserve; physical E2E still required |
| Signing/update | project permanent signing identity | 2.7.20/2.7.23 embedded build evidence and 2.7.25 workflow require permanent secrets | Must verify actual release APK certificate and package before declaring update-ready |

## 2.7.25 physical-device evidence (2026-12-25 11:41 +0300)

Read-only report; no process or configuration changes were made by the export.

Confirmed:
- Buddy Linux AVAILABLE; Tunnel Client AVAILABLE; Buddy MCP READY.
- Buddy MCP authenticated identity and ping passed; tools/list 47 live / 47 unique / 47 expected, no missing base tools.
- REA local runtime AVAILABLE; 207-tool / 6-prompt local probe passed.
- JITI Monitor RUNNING and latest monitor cycle completed.
- Tunnel Client 0.0.19 pinned hash verified; Control Plane credential available from Android Keystore.
- Optional browser_* tools absent, but are not part of the 47-tool base catalog.

Not ready:
- REA Bridge STOPPED; recorded supervisor exited.
- DroidMCP STOPPED; recorded supervisor exited.
- Buddy Tunnel STOPPED; recorded supervisor exited.
- REA Android channel NOT_READY; local REA probe is not proof of remote channel readiness.

Timeline:
- At 11:37:37, Buddy MCP/auth/tools probes failed with ConnectException to 127.0.0.1:8766.
- At 11:40:38, the same checks passed with authenticated identity, ping, and complete 47/47 catalog.
- A historical Buddy Tunnel READY record had mcp=unknown/not_observed, initialize=not-observed, tools=not-observed:0, same_child_evidence_unavailable and unsupported_transport. It is not valid full readiness proof.
- An earlier REA Bridge 6/6 record showed server discovery and delivery, but initialize=not-used; this is partial historical evidence, not the complete contract.
- DroidMCP was withheld after Bridge did not confirm READY. This dependency block is correct and must remain.
- Process identity mismatch guards refused to signal or delete PID markers. Preserve this guard; do not bypass it.

## Root-cause ledger

| Symptom | Evidence | Root cause | Status / next proof |
|---|---|---|---|
| Buddy MCP endpoint intermittently refused 8766 | Failure at 11:37:37; pass at 11:40:38 | UNKNOWN: snapshot does not identify why the local endpoint was absent | Need BuddyService process/lifecycle and port owner timeline correlated with exact failure |
| Buddy Tunnel supervisor exited | STOPPED snapshot; previous READY lacked MCP handshake/discovery | UNKNOWN: exit code, launcher log and tunnel-client log not included in report | Need process exit code and redacted launcher/tunnel logs |
| REA Bridge supervisor exited | STOPPED snapshot; one prior partial 6/6 observation | UNKNOWN: child stderr/exit code and initialize trace absent | Need Bridge launcher log, child exit reason and MCP initialize/discover trace |
| DroidMCP supervisor exited | STOPPED snapshot; correctly gated by Bridge in launch sequence | UNKNOWN: cannot attribute to Bridge or DroidMCP without child evidence | Only test after Bridge passes full READY contract |
| REA Android channel NOT_READY | Local REA 207/6 passed, but remote channel proof absent | Not established as local runtime defect; remote delivery/channel proof is missing | Need main tunnel live channel discovery and accepted delivery evidence |
| PID identity mismatch guard | Explicit BLOCKED events | Guard is functioning as designed; mismatch cause is not established by snapshot alone | Preserve markers and inspect exact /proc identity, start-time, executable, UID and config evidence |

No retry-count increase, marker deletion, guard bypass, synthetic READY state, or unrelated runtime refactor is justified by the evidence currently available.

## Changes in this candidate

- Version metadata advanced to 2.7.26 / versionCode 449.
- Embedded JITI CI workflow now includes this candidate branch in its push trigger.
- No runtime lifecycle code was changed because the available physical report does not yet prove the specific exit cause. This is intentional safety, not a claim that the runtime defects are fixed.
- The 2.7.25 source and signing configuration are preserved as the exact parent baseline.

## Required validation gates

1. Embedded JITI source audit, Linux ARM64 and Android ARM64 Tunnel Client checks, Alpine ARM64 REA/Bridge/DroidMCP checks, signed APK identity checks, and API 37 KVM emulator tests.
2. Generic APK workflow must complete; if it fails due missing permanent signing secrets, report the exact blocked job and do not substitute debug APK.
3. Inspect APK package, versionName, versionCode, SHA-256, signer certificate fingerprint, and update compatibility.
4. Physical Infinix NOTE 30 Pro validation remains mandatory for actual tunnel stability and bidirectional ChatGPT↔Buddy operation.
5. A new read-only device capture must include supervisor exit codes, launcher/tunnel logs, exact process identity evidence, Bridge MCP initialize/discovery/tools, DroidMCP two-root probe, and actual accepted remote delivery.

## Safety invariants

- Preserve app.buddy.assistant.internal and permanent signing identity.
- Preserve 47/47 Buddy MCP base catalog and pinned Tunnel Client 0.0.19.
- Preserve the JITI UI, controls, stage events, and single Runtime Controller process owner.
- Preserve exact process identity guards and Bridge READY prerequisite before DroidMCP.
- Do not claim physical-device READY from CI or a local REA probe.
- Do not overwrite or force-push any historical branch or checkpoint.
