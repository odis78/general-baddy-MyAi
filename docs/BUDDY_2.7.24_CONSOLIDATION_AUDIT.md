# Buddy Control Center 2.7.24 consolidation audit

Status: Phase 1 in progress. This file records source and CI evidence only. No runtime code, configuration, UI, device state, or signing secrets have been changed by this audit.

## Branch and version anchors

| Anchor | Version | Version code | Commit / evidence |
|---|---:|---:|---|
| 2.7.19 source checkpoint | 2.7.19 | 442 | commit `cb36c3fc181e348495b6b5f411f497e2bc423b1` |
| `feature/buddy-2.7.20-stable-launch` | 2.7.20 | 443 | head `339cf71d30ca206af1f3e3d629f7546c3667c44b` |
| 2.7.21 source checkpoint | 2.7.21 | 444 | commit `d23ad38822c9350d7352641777ab7eb305301380` |
| `feature/buddy-2.7.6-safe-controls` | 2.7.22 | 445 | head `03fcbe0a363e90cc9d6cb779c0e270db593589f4` |
| `fix/unified-launch-order-20261224-final` | 2.7.22 | 445 | head `5677f07586bd39146c839a69b5783526c151f26c` |
| `fix/jiti-readiness-panel-20261225` | 2.7.23 | 446 | head `0a2d275c03926b39baa52a985069e10572d533d9` |

The 2.7.23 branch is based on the 2.7.22 final launch-order branch and contains 14 commits after it. The comparison from the 2.7.22 safe-controls branch to 2.7.23 reports eight commits and changes concentrated in the embedded-build workflow, JITI Control Center UI, Runtime Controller, and its instrumentation test.

## Confirmed source findings

### Runtime Controller and dependency model

- 2.7.19 (versionCode 442) is a source checkpoint immediately before the 2.7.20 version bump. The 2.7.20 branch head (versionCode 443) has additional controller hardening beyond that bump.
- 2.7.20/2.7.21 both attempt REA bootstrap after starting the main Buddy tunnel, but REA failure does not prevent the independent helper chain from being attempted. The shared Node.js/payload prerequisite is still mandatory for Bridge and DroidMCP.
- An intermediate 2.7.22 commit `5b5c224` moved helper preparation and Bridge → DroidMCP ahead of optional REA bootstrap. Commit `8a1aaf4` then restored the audited order: main Buddy tunnel → REA runtime attempt → helper runtime → Bridge → DroidMCP. The final 2.7.22/2.7.23 source uses this order and still attempts Bridge when REA fails; REA failure marks the overall contour incomplete but is not itself the Bridge launch gate.
- The 2.7.23 commit `3404dc9` added the explicit Bridge READY gate before DroidMCP and the stage/event wrapper. This is a valid dependency safeguard, not evidence that REA failure itself caused Bridge to fail.
- In `EmbeddedBuddyRegistry`, `rea-bridge` depends on `buddy-linux`, `tunnel-client`, and `remote-tunnel-bridge`; `droidmcp` depends on `buddy-linux`, `tunnel-client`, and `remote-tunnel-droidmcp`. Neither declares `rea-android` as a direct dependency. This is a material design question, not yet a license to change the order: inspect the actual helper protocol and existing tests before deciding whether REA bootstrap should gate the two independent helper profiles.
- 2.7.22/2.7.23 correctly retain the safety gate that DroidMCP may only launch after Bridge reports READY. The 2.7.23 change makes this dependency block explicit in the event log and panel.
- The 2.7.20+ implementation strengthened cached READY validation: a persisted READY snapshot is not trusted without verified process identity, live health, full MCP discovery, and accepted remote delivery evidence.
- The 2.7.20+ DroidMCP contract expects seven tools, Android all-files access, and separate Buddy/shared-storage roots. Preserve this unless a regression test proves otherwise.

### 2.7.23 UI and startup telemetry

- 2.7.23 adds a unified-start event wrapper, explicit START_STAGE events, and the live “Ход единого запуска” panel. These are useful diagnostics and should be retained.
- The panel's event scan and the controller's stage events require tests for repeated launches, old events, stage ordering, and terminal failure selection. The current report showed the sequence failing at REA and DroidMCP being blocked behind Bridge, which is consistent with the controller's safety gate.
- The 25 Dec device report separately recorded Buddy Linux and Buddy MCP as STALE. This is a runtime observation, not proof that the 2.7.23 source introduced a regression in those components. Investigate with fresh process/health/MCP evidence before assigning a code cause.

## Preliminary component transfer matrix

| Component / capability | Best current source candidate | Evidence and limitation | 2.7.24 disposition |
|---|---|---|---|
| JITI Control Center UI | 2.7.23 | Adds live startup stages and event-backed progress; custom CI emulator UI checks passed. | Preserve intact. |
| Runtime Controller / recovery | 2.7.22 final, carried into 2.7.23 | Exact process identity, stale-PID handling, desired-state recovery, live health/MCP/delivery validation for cached READY. | Preserve; do not weaken. |
| Buddy MCP | 2.7.22/2.7.23 source | Prior phone evidence showed 47/47 tools READY; 2.7.23 report later showed STALE snapshots, not a proven source regression. | Preserve; require fresh phone-side revalidation. |
| Main Tunnel Client | 0.0.19 | Linux ARM64 and Android ARM64 CI builds passed on 2.7.20–2.7.23 workflows. | Preserve exact pinned source, binary hash, and health contract. |
| REA Runtime | REA 6.5.0 | CI Alpine ARM64 doctor/probe reported 207/207 tools and 6/6 prompts; 2.7.23 phone report failed the live startup probe. | Preserve package and strict 207/6 contract; improve failure evidence, then diagnose physical failure. |
| REA Bridge | 0.1.3 | CI stdio smoke: 6 tools, root available, action gates enforced. Physical report did not show READY; exact cause still needs full report evidence. | Preserve; diagnose launch/health/MCP failure. |
| DroidMCP | 0.4.0 | CI stdio smoke: 7 read-only tools, both roots, private Buddy exclusions and path guards. Phone report correctly withheld launch after Bridge was not READY. | Preserve; keep Bridge READY gate and two-root contract. |
| Android Accessibility recovery | 2.7.21+ | BuddyService.restoreAccess uses existing guarded recovery and does not enable a service the user had disabled. | Preserve exact guarded behavior. |
| Alpine / PRoot | 2.7.20–2.7.23 | Native build and emulator tests passed; physical report's Buddy Linux status was STALE. | Preserve; require fresh device identity/health evidence. |
| Signing / update identity | 2.7.20 and 2.7.23 embedded builds | Both verified certificate SHA-256 b57f1c4999cae26a97c7cc311330786184fea06722de18cb8df2ec4e34656f71. | Mandatory: same package app.buddy.assistant.internal, same certificate, versionCode 447. |

### Historical launch-order decision

The source history contains two deliberate alternatives: an intermediate commit 5b5c224 ran the independent helper chain before optional REA bootstrap; commit 8a1aaf4 restored REA bootstrap before helper preparation. The final 2.7.23 controller still attempts Bridge when REA fails; it only blocks DroidMCP when Bridge itself does not confirm READY. Therefore the device log does **not** prove that REA failure caused Bridge failure. The safest choice is to preserve the final 2.7.23 dependency gate, obtain Bridge's actual failure detail, and only then consider a launch-order change. No launch-order rewrite is included in the current candidate.

### Changes already made on the isolated 2.7.24 branch

- Version set to 2.7.24 / versionCode 447; package identity remains unchanged.
- Generic APK workflow now passes all four permanent signing inputs. This addresses the confirmed PR-build failure BUDDY_KEY_ALIAS is required; it does not change the signing key.
- REA live-probe failure detail is now retained in the exception/event path, bounded to 600 characters and redacted for Authorization/Bearer, API-key, and token values. A regression test covers bounds and redaction. Probe pass/fail criteria are unchanged.
- The 2.7.24 branch is included in the embedded JITI workflow push trigger.

## CI evidence

- Embedded JITI workflow run `51648884973` for 2.7.20 completed successfully across six jobs.
- Embedded JITI workflow run `51655470785` for 2.7.21 completed successfully across six jobs.
- Embedded JITI workflow run `51660984139` for the 2.7.22 safe-controls head completed successfully. Its six jobs included source audit, Linux ARM64 Tunnel Client, Android ARM64 Tunnel Client, Alpine ARM64 REA/Bridge/DroidMCP checks, signed APK build/verification, and Linux x86_64 KVM emulator UI/credential regression.
- Embedded JITI workflow run `51667050105` for the 2.7.23 head also completed successfully across the same six jobs. This validates build-time and emulator contracts, not live readiness on the physical Infinix device.
- The generic PR Build run `51667056059` failed in the APK job because `BUDDY_KEY_ALIAS is required`. The failure is in workflow environment wiring, not a Java/Kotlin compile failure. The embedded JITI build workflow has a separate permanent-signing preparation and certificate verification path. The 2.7.24 pipeline must pass all four signing inputs and verify the installed-project certificate SHA-256 before publishing an installable update.
- The embedded JITI workflow currently lists explicit push branches. The 2.7.24 branch must be added to that trigger (or the workflow must be deliberately dispatched) so the required build and emulator gates actually run.
- The 2.7.20 and 2.7.23 embedded APK jobs both verified the same permanent certificate fingerprint: `b57f1c4999cae26a97c7cc311330786184fea06722de18cb8df2ec4e34656f71`. This is the signing identity to preserve, subject to confirming it matches the currently installed physical-device APK.

## Open audit items

1. Locate any physical-device report/artifact for 2.7.19 and 2.7.21. The source checkpoints and 2.7.21 CI run are now identified; no CI run was returned for the exact 2.7.19 checkpoint.
2. Compare 2.7.20, 2.7.22, and 2.7.23 implementations of `JitiRuntimeController`, `RuntimeHealthProbe`, `RuntimeProcessLauncher`, `ReaRuntimeInstaller`, `BuddyRuntimeAdapter`, and the Android/REA integration.
3. Read the complete 25 Dec diagnostic report and extract all 12 component snapshots and the complete event timeline.
4. Identify why the installed REA MCP failed its live 207-tool startup probe and why REA Bridge did not reach READY. The 2.7.23 report shows DroidMCP was correctly blocked after Bridge failed, but the currently visible excerpt does not contain Bridge's root-cause detail. The successful Alpine ARM64 CI probe is not a substitute for the physical-device probe.
5. Establish the signing certificate fingerprint used by the currently installed 2.7.23 app and verify it matches the permanent CI signing identity. Never change package identity or signing key.
6. Build a component-by-component transfer matrix with source commit, dependencies, proof, risks, and post-transfer tests before making runtime changes.
7. Verify that the 2.7.23 `STALE` Buddy Linux/MCP snapshots are backed by current live evidence; do not treat them as a source regression without a fresh identity/health/MCP probe.

## Non-negotiable safeguards

- Keep the 2.7.23 branch as the source for this isolated consolidation branch; do not rewrite or force-push historical branches.
- Preserve working UI, tabs, MCP tools, app identity, package name `app.buddy.assistant.internal`, and the permanent signing identity.
- Do not claim physical-device READY from CI results.
- Do not weaken readiness checks, skip MCP delivery proof, or start a dependent component after a failed prerequisite.
- Do not publish an APK until its package, version code, signature certificate, native/runtime payload hashes, and CI evidence are verified.
