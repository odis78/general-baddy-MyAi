# Buddy internal runtime recovery

Status: implementation in progress on \`feature/buddy-internal-tunnels-recovery-20261207\`.
Draft PR: https://github.com/odis78/general-baddy-MyAi/pull/1

The old repository \`odis78/Buddy-MyAI\` and this repository's \`main\` branch are protected and must not be modified. All candidate work is isolated in this branch. No connector or tunnel CRUD operations are part of this build.

## Target architecture recovered from the working checkpoints

The later internal-runtime design is the target:

- Buddy MCP is the main public ChatGPT route.
- REA 6.5.0 is a second MCP channel named \`rea\` under the existing Buddy main tunnel. It is not a fourth tunnel.
- REA-Termux-Bridge 0.1.3 and DroidMCP-Filesystem 0.4.0 are separate stdio MCP children launched inside Buddy's Alpine/PRoot Linux.
- Tunnel Client 0.0.19 ARM64 owns the main, Bridge and DroidMCP tunnel profiles.
- Termux is used only for the one-time local credential migration and diagnostics. It is not a runtime dependency after cutover.

### Preserved tunnel identities

| Route | Tunnel ID | Internal candidate behavior |
|---|---|---|
| Buddy-MyAI | \`tunnel_6b02e7e420948191a1829df4a5373d20\` | Main HTTP MCP tunnel |
| REA-Termux-Android | \`tunnel_6b0070cbe1508191b1b1463fa6ffeaa2\` | Preserved as legacy fallback; not launched by the internal runtime |
| REA-Termux-Bridge | \`tunnel_6ae28b8f01788191b42901f090964502\` | Bridge stdio MCP tunnel |
| DroidMCP-Filesystem | \`tunnel_6af1637e86788191aa429d5518d41938\` | Read-only DroidMCP stdio MCP tunnel |

Do not create replacement tunnel IDs. Do not stop or alter the existing Termux routes during build and local validation. At cutover, stop the old tunnel-client processes normally so their health ports are released; Buddy detects conflicts and never kills them. The old app and profiles remain available for rollback. The legacy REA-Termux-Android route should not be active alongside the internal \`rea\` channel after cutover, or ChatGPT may show duplicate REA tools.

## Required channel binding for independent helper tunnels

Tunnel Client 0.0.19 requires a local `main` MCP binding for each ordinary tunnel profile. A standalone stdio command is therefore bound to `channel: main`; the profile's distinct `tunnel_id` identifies whether the remote endpoint is Bridge or DroidMCP. The names `bridge` and `droidmcp` remain component/profile labels, not substitutes for the required main channel in separate tunnel instances. REA remains the additional `rea` channel inside the primary Buddy tunnel. This follows the pinned Tunnel Client configuration contract and avoids adding duplicate MCP child processes or changing tunnel identities.

## MCP compatibility

- Primary Buddy MCP endpoint: \`http://127.0.0.1:8766/mcp\`.
- Compatibility listener: \`127.0.0.1:8765\`, retained for newer source compatibility. Failure to bind the compatibility port must not prevent the primary 8766 listener from starting.
- Both listeners use the same authenticated MCP handler.
- \`/readyz\` is authenticated and reports readiness only after the listener accepts requests.
- The internal Tunnel Client main profile targets port 8766. The existing external connector configuration is not changed.

## Runtime payload pins

The candidate embeds and verifies these exact payloads:

| Payload | Pin |
|---|---|
| Tunnel Client | 0.0.19, source commit \`01d67bb4da0d8359b808b4761f8db171ab682cd7\`, ARM64 static executable |
| REA | \`rea-agents@6.5.0\`, SHA-256 \`531717a06e92ca651aab52691190f916fac044272c01f875e22c5e293218e699\` |
| REA package lock | SHA-256 \`0482085372c563c99b32519f51339eb280adc2bd83efdba6a8efd7cd4a49e9f0\` |
| REA tools probe | SHA-256 \`e5c2d2776e6179925da832d7c1176ecd26f0434c3182d9e8686e6bd8f13f469d\` |
| Bridge 0.1.3 | SHA-256 \`de8b033446e82b3e54570d681151cae5a8df2ef16e22f5d9bcc2757ecd0bb292\` |
| DroidMCP 0.4.0 | SHA-256 \`75156254216e1b524d9e5eaac03fe113b432529a9bd1009e8698558c8d03a265\` |
| Tunnel Client executable | SHA-256 generated from audited patched source at build time; verified against the packaged library and injected into `RuntimeBinaryLocator` |

The REA count is intentionally reported as two different interfaces: Doctor = 208 tools / 6 prompts; public MCP \`tools/list\` = 207 tools. The public catalog probe must pass 207/207. Do not add a synthetic tool to make the public list say 208.

## Isolated Android candidate and credentials

The GitHub debug variant uses package ID \`app.buddy.assistant.internal\` so it can be installed alongside the existing Buddy versions. It does not replace Test220/Test224 or the production package.

The existing Buddy MCP bearer token is stored in the old app's \`shared_prefs/buddy.xml\` under the \`token\` key. The candidate's FilesProvider authority is derived from its application ID so it can coexist with the installed Buddy package. The new app's token must be migrated locally so the already-configured ChatGPT connector continues to authenticate. The migration script copies only that preference from a debuggable legacy package; it never prints the token and never modifies the old app.

The Tunnel Client control-plane key is sourced from the existing REA tunnel environment file \`~/.config/rea-tunnel/runtime.env\` or the already-exported \`CONTROL_PLANE_API_KEY\` environment variable. Do not fall back to \`~/.config/termux-bridge/runtime.env\`: its key name was malformed in the historical setup. The script streams it directly into the new app's private files directory. On first Buddy service start or Runtime Settings open, the app imports it into Android Keystore and deletes the one-time file. No credential is copied to shared storage, clipboard, logs, or chat.

One-time sequence after CI produces the APK:

1. Install the \`app.buddy.assistant.internal\` debug APK alongside the existing Buddy app.
2. Keep the new app closed. In Termux, run \`bash scripts/migrate_buddy_runtime_credentials.sh\` from this repository checkout. ADB must be connected. The script refuses to run if the new app is already running.
3. Open Buddy. The private control-plane key is imported automatically. Open Buddy Runtime Settings and confirm the key status is imported.
4. Enable Buddy's Accessibility service for the new package. Grant All files access if DroidMCP requests it.
5. Keep existing Termux routes intact until the internal route is proven healthy.

The migration script prefers the old package \`app.buddy.myai.gt.test224\`, then tries the known Test220/Test227 package variants. If no debuggable legacy package is available, it reports that the token was not migrated without exposing it. The source path for the control-plane key can be overridden with \`CONTROL_PLANE_ENV_FILE\`; the destination package can be overridden with \`NEW_PACKAGE\`.

## Startup and recovery rules

- Buddy's AccessibilityService owns the local MCP server lifecycle.
- BuddyRuntimeService is a foreground service and owns only the child processes it creates.
- BuddyRuntimeBootReceiver requests recovery after boot and package replacement.
- Runtime startup waits for authenticated Buddy MCP readiness before starting the main tunnel.
- REA must pass its live Doctor and public tools/list probes before the \`rea\` channel is advertised.
- Bridge and DroidMCP must pass stdio discovery and their security smoke tests before their tunnels are advertised.
- Legacy process/port conflicts are detected, including REA-Termux-Android port 41145, Bridge port 18080, DroidMCP ports 33395/38879/44611, and older Buddy MCP ports. Buddy must never kill or replace an unrelated Termux process to force startup. The internal REA channel is enabled only after port 41145 is free and the local 207-tool probe has passed.
- Recovery uses bounded retry/backoff. It must not create duplicate child processes.
- Secret FIFOs are private and removed after handoff. HTTP bearer headers are used only for Buddy's HTTP MCP route; stdio children receive only the control-plane credential they need.
- Backup snapshots are retained while a replacement is unverified. Buddy removes only its own known rollback snapshots after the replacement has passed its live MCP probe. Failure snapshots and diagnostic logs remain available for investigation.
- No stale staging directory, duplicate helper payload, or unverified backup is to be left after a successful install.

## Build and verification

Workflow: \`.github/workflows/buddy-runtime-build.yml\`.

It performs:

1. Static source, package, secret-handling and pinned-asset audit.
2. Tunnel Client 0.0.19 ARM64 cross-build and Go package tests.
3. Alpine ARM64 REA 6.5.0 Doctor/public-catalog verification.
4. Bridge and DroidMCP stdio smoke tests, including approval and read-only path-escape checks.
5. Native PRoot build, Android unit tests and isolated debug APK build.
6. APK package identity, signature, embedded payload and SHA-256 verification.
7. A final gate that fails if any upstream job failed.

The regular \`.github/workflows/build.yml\` remains the standard release/F-Droid workflow. Its apksigcopier step now adds Android build-tools to PATH so the pinned \`apksigner\` is discoverable. That workflow must still pass its own reproducibility gate; a produced APK artifact alone is not proof of a successful reproducible build.


## Android DNS compatibility for the static Tunnel Client

The pinned runtime is built as `GOOS=linux GOARCH=arm64 CGO_ENABLED=0`. On Android, that Linux static binary does not use Bionic's resolver. Android does not provide the usual `/etc/resolv.conf`; Go's pure resolver can therefore fall back to `[::1]:53`, which is not a DNS service on the device. This exactly matches the observed `api.openai.com` lookup failure and subsequent Control Plane `network_error` polling.

The candidate build now vendors a narrowly scoped Android DNS adapter based on Tailscale's BSD-3-Clause `androiddns` implementation, with its license retained under `scripts/tunnel-client-runtime/androiddns/LICENSE`. The adapter is linked into the pinned Tunnel Client runtime by the build patch. It activates only when all three conditions hold: the normal resolver file is absent, Android is positively detected through `/dev/__properties__`, and `/dev/socket/dnsproxyd` accepts a connection. It then routes Go resolver queries through Android's system resolver daemon using the `resnsend` protocol. On ordinary Linux, or when the Android socket is unavailable, it leaves the default resolver untouched.

This design deliberately avoids:
- writing or bind-mounting a fake `/etc/resolv.conf`;
- hardcoding public DNS servers;
- changing Android Private DNS, VPN, or network settings;
- changing tunnel IDs, API credentials, MCP channels, or the existing Buddy runtime topology.

The upstream Android resolver path uses the system's default network policy, including per-network DNS and Private DNS handling. Unit tests exercise the dnsproxyd protocol and the Go `net.Resolver` integration with a local fake daemon. CI must pass these tests and rebuild the static ARM64 runtime before any APK is considered for device testing.

A successful local DNS lookup is not itself proof of Control Plane authentication. After the DNS fix is built, remote polling must be observed separately; only then can any subsequent HTTP 401/403 or tunnel authorization error be diagnosed as a credential/permission issue.

## Acceptance criteria before cutover

- CI workflow succeeds and provides the isolated APK artifact.
- Install alongside the old working Buddy package without replacing it.
- Local MCP \`/readyz\` and authenticated \`initialize\` succeed on port 8766.
- Main tunnel connects using the preserved Buddy tunnel ID and its Tunnel Client health evidence confirms the complete 207-tool REA stdio catalog, remote response acceptance and fresh control-plane polling.
- Current Alpine CLI Doctor and public catalog report 207 / 6; the historical 208-count discrepancy remains under investigation.
- Bridge reports 6 tools and passes approval-gate tests.
- DroidMCP reports 5 read-only tools and rejects traversal/symlink escapes.
- Reboot, network-loss and service-reconnect recovery tests pass without duplicate processes.
- A real \`read_screen\` call from an ordinary ChatGPT conversation returns the phone screen in that same conversation.

Until the final ordinary-ChatGPT \`read_screen\` test succeeds, the candidate is not considered operational and the existing working route must remain available.
