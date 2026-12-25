# Buddy Control Center 2.7.27 candidate ledger

Status: build candidate created from the 2.7.26 audit candidate. This is not a claim that the open physical-device runtime defects are fixed.

## Release identity
- Version: 2.7.27
- versionCode: 450
- Package: app.buddy.assistant.internal
- Parent candidate: 2.7.26 / versionCode 449
- Parent commit: bb23344004a871c6e3332ba43cc85b2ed0dd2075
- Branch: feature/buddy-control-center-2.7.27-stability-candidate
- Preserve permanent signing certificate SHA-256: b57f1c4999cae26a97c7cc311330786184fea06722de18cb8df2ec4e34656f71

## Scope
- Advance the app version metadata only.
- Enable the embedded JITI workflow for this candidate branch.
- Carry forward the 2.7.26 historical audit and its evidence ledger without changing the prior checkpoint.
- No Runtime Controller, Buddy Tunnel, REA Bridge, DroidMCP, process identity, readiness, or UI lifecycle code is changed in this version bump.
- The known 2.7.25 physical-device findings remain open: intermittent Buddy MCP 8766 refusal; Buddy Tunnel, REA Bridge and DroidMCP supervisor exits; REA Android channel not proven READY.

## Required release gates
1. Confirm source audit and all CI jobs pass.
2. Confirm generic release APK workflow completed with permanent project signing secrets.
3. Inspect APK package ID, versionName 2.7.27, versionCode 450, SHA-256 and signer fingerprint.
4. Confirm update compatibility with the installed application signature before offering installation.
5. Physical-device validation on Infinix NOTE 30 Pro is still required for runtime readiness and bidirectional ChatGPT↔Buddy operation.

## Safety
- Do not merge this candidate automatically.
- Do not install an APK until signature and package metadata are verified.
- Do not stop, restart, or otherwise alter the user's phone processes.
- Preserve all historical branches and checkpoints.
