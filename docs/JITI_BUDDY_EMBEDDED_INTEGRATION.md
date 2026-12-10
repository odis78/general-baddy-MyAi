# JITI Control Center embedded in Buddy 2.7.2

Status: integration contract for the isolated Buddy 2.7.2 branch. This document does not claim that the UI, runtime controller, or APK is complete.

## Source of truth

- Buddy base: upstream `ghorbelhamdi/buddy-android`, tag `v2.7.2`, commit `acf6064612cf8f29ee4c6ebc140a385c6c025f79`.
- JITI source: `odis78/Buddy-MyAI`, branch `project/jiti-control-center`, commit `e4db9f24ceed4ac68c4bc93216b78383f305e568`.
- JITI startup/recovery contract: `control-center/docs/STARTUP-AND-RECOVERY.md`.
- JITI Termux security gate: `control-center/docs/TERMUX-INTEGRATION-GATE.md`.
- JITI historical registry and evidence: `control-center/docs/HISTORICAL-INVENTORY.md`.

JITI's core classes and their original regression tests are imported unchanged under `app/src/main/java/app/jiti/controlcenter` and `app/src/test/java/app/jiti/controlcenter`. They are the reference implementation, not yet the live process owner.

## Embedded architecture boundary

The Android app is Buddy. There is no second installed JITI app, no second AccessibilityService, no separate Termux runtime, and no new permission grant that duplicates Buddy's existing phone-control permission.

- Buddy's existing `.BuddyService` remains the single AccessibilityService and the owner of the Buddy MCP listener.
- The JITI screen is an Activity inside Buddy and is reachable from Buddy Settings.
- The embedded runtime controller must own child process handles and their lifecycle inside Buddy's Android service process. A short-lived `Linux.exec()` call is suitable for bounded probes only; it is not a valid owner for long-running tunnel processes.
- The internal process host must use Buddy's private Alpine/PRoot runtime and must never call Termux RUN_COMMAND, start Termux, or silently change Termux settings.
- No generic shell console is exposed. UI actions map to fixed, reviewed operation IDs and fixed argument sets.
- The controller must verify process identity, exact config/profile path, PID start time, health URL and downstream MCP readiness. PID-file existence or an open port alone never means READY.
- Process ownership is strict: stop only a process created and positively identified by this Buddy runtime. Never kill a Termux process or any unrelated process.

## Preserved JITI behavior

The embedded screen must retain the original JITI structure and operational affordances, adapted only where the host app replaces Termux:

1. Whole-system status and diagnostics.
2. Check all, start all, restart all, stop all.
3. Per-component registry with evidence state and last verified detail.
4. Per-component health and MCP catalog information.
5. Bounded event journal with secret redaction.
6. Manual and automatic recovery controls, with auto-recovery opt-in.
7. Dependency-aware forward start and reverse stop.
8. Confirmation and a second process-identity check before group stop/restart.
9. Recovery budget of two attempts per component per cycle, backoff/cooldown and circuit breaker.
10. Authentication/configuration failures do not trigger endless restarts.
11. UI distinguishes confirmed, configured, stopped and unverified evidence. Never claim READY from a PID or listener alone.

The original Termux status/settings card is replaced by a Buddy Internal Runtime card. It must not ask the user to install Termux, enable RUN_COMMAND, or change `allow-external-apps`.

## Selected tunnel topology

The current Buddy integration target is the already selected embedded topology, not a second copy of legacy Termux tunnels:

- Buddy main Tunnel Client profile: `tunnel_6b02e7e420948191a1829df4a5373d20`.
- Bridge Tunnel Client profile: `tunnel_6ae28b8f01788191b42901f090964502`.
- DroidMCP Tunnel Client profile: `tunnel_6af1637e86788191aa429d5518d41938`.
- REA 6.5.0 is the `rea` MCP channel carried by the Buddy main profile. Do not start a separate REA-Termux-Android Tunnel Client profile in parallel; it remains a legacy conflict/reference only.

The Buddy MCP listener remains `127.0.0.1:8766/mcp`; compatibility port `8765` is retained only where the upstream Buddy runtime supports it. Bridge and DroidMCP health ports are dynamic: read the actual health URL files for each profile. Never hard-code historical values such as 18080 or 33395 as current readiness evidence.

Tunnel profile dependencies are distinct from MCP child-process dependencies:
- Buddy tunnel READY requires Buddy's own authenticated MCP listener and remote Control Plane confirmation.
- Bridge tunnel READY requires the Bridge child server, its exact profile identity, health/readiness and MCP discovery.
- DroidMCP tunnel READY requires the read-only DroidMCP child, its exact profile identity, health/readiness and MCP discovery.
- REA is advertised only after the pinned REA runtime passes its live public MCP catalog probe (207 tools and 6 prompts); no synthetic tool is added to force a count.

Start only after each component's prerequisites are ready. Stop in reverse dependency order. A failure in an optional channel must not silently mark the Buddy main tunnel READY or cause a duplicate process.

## Credentials and API Key screen

There are distinct secrets and they must not be conflated:
- Control Plane API key: used by Tunnel Client profiles.
- Buddy MCP bearer token: used by Buddy's local authenticated MCP endpoint.

The in-app credential screen must:
- accept a replacement Control Plane API key through a masked secure input;
- validate basic shape locally without making a secret-bearing log entry;
- write the replacement atomically to the app-private credential handoff;
- import it into Android Keystore-backed storage;
- verify that the stored credential is present without displaying its value;
- remove only the one-time plaintext handoff after successful import;
- keep the previous working credential until the new credential has been safely imported;
- never write the key to Git, shared storage, clipboard, crash logs, diagnostics, screenshots or chat;
- provide a clear status and a safe retry path if import fails.

The existing Buddy MCP bearer token migration is a separate, one-time local operation. It must never be replaced with the Control Plane API key.

## Special access

Buddy's existing AccessibilityService is the only accessibility permission required for phone interaction. The embedded JITI Activity uses the same Buddy app identity and service; it must not declare or request a second accessibility service. Tunnel lifecycle control itself is not granted by Accessibility permission: it is implemented by Buddy's internal runtime controller and ordinary Android service/process ownership.

## Verification gates

Do not produce a phone-test APK until all applicable gates pass:

- upstream Buddy 2.7.2 base and package identity audit;
- imported JITI source provenance and unchanged-source diff;
- JITI core unit tests;
- embedded runtime controller unit tests (process identity, duplicate prevention, bounded recovery, dependency order, stop safety);
- Buddy debug APK compilation;
- static audit proving no runtime Termux RUN_COMMAND dependency;
- runtime asset hashes and package payload audit;
- emulator/device-independent smoke tests for the pinned MCP children;
- APK artifact SHA-256 and package/version metadata.

Physical installation is a separate user test and is not performed automatically. No PR merge, main-branch change, or production credential is authorized by this document.
