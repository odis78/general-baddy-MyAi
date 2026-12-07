# Buddy internal tunnel recovery plan

Status: implementation baseline, not a claim of end-to-end tunnel readiness.

## Non-negotiable boundaries

- Development is isolated in `feature/buddy-internal-tunnels-recovery-20261207`.
- Never modify `main` or the historical `odis78/Buddy-MyAI` repository.
- Preserve the four existing ChatGPT tunnel IDs. Do not recreate connectors or rotate credentials as part of routine recovery.
- Do not store bearer tokens, control-plane keys, or other credentials in Git, APK assets, logs, or diagnostics.
- The Codex remote-control path is separate and is not the ChatGPT-to-Buddy transport.

## Required services and preserved tunnel IDs

| Service | Existing tunnel ID | Required role |
|---|---|---|
| Buddy-MyAI | `tunnel_6b02e7e420948191a1829df4a5373d20` | Android screen/actions and phone shell |
| REA-Termux-Android | `tunnel_6b0070cbe1508191b1b1463fa6ffeaa2` | REA 6.5.0 public MCP catalog |
| REA-Termux-Bridge 0.1.3 | `tunnel_6ae28b8f01788191b42901f090964502` | Bridge tools |
| DroidMCP-Filesystem 0.4.0 | `tunnel_6af1637e86788191aa429d5518d41938` | Read-only filesystem tools |

REA Doctor's historical count is 208 tools / 6 prompts. A later public tools/list probe expected 207 public tools. These counts must remain separately verified; no synthetic tool may be added to make the count match.

## Current source facts

- Buddy's in-app Alpine/PRoot runtime is exposed through `Linux.builder()`.
- `BuddyService.onServiceConnected()` starts `McpServer`.
- The recovery branch uses loopback port 8766 as the primary Buddy MCP endpoint and retains 8765 as a compatibility listener. Both feed the same authenticated handler.
- Historical ChatGPT Buddy tunnel profile targeted `http://127.0.0.1:8766/mcp`; this target and its connector ID are preserved.
- Current Linux helper assets do not include Tunnel Client 0.0.19, REA 6.5.0, Bridge 0.1.3, or DroidMCP 0.4.0. They cannot be assumed installed in Buddy's Alpine image.
- Existing app startup is tied to the AccessibilityService connection. App launch alone does not prove that the service is connected or that Android will permit a background process to run.

## Implemented in this branch

- Added authenticated `GET /readyz` to Buddy MCP. It is handled only after the loopback HTTP server has accepted a request, so it is stronger than checking for a process/PID. It reports the current in-app MCP port and endpoint.
- Existing `/health` behavior remains unchanged. `/readyz` reports the port that accepted the request.
- Added RFC 9728 protected-resource metadata endpoints required by Tunnel Client 0.0.19. The `resource` value matches the accepting loopback port, and unauthenticated origin/MCP requests return a `WWW-Authenticate` discovery challenge. MCP calls still require the existing bearer token.

## Tunnel Client v0.0.19 compatibility findings

The recovered runtime logs show two independent prerequisites for the Buddy tunnel:
the saved target must accept connections at port 8766, and Tunnel Client 0.0.19
must complete protected-resource discovery before MCP initialization. Earlier
attempts failed with connection refused or with
`protected resource metadata missing resource`. The branch now addresses both
source-level compatibility issues, but the updated build must still prove that
the client completes discovery, initialize, and tools/list.

## Required supervisor behavior

1. Start only after Linux is installed and Buddy MCP is actually listening.
2. Probe authenticated `/readyz`; do not infer readiness from process existence.
3. Start each MCP child with its own profile, PID/process ownership, log, and health check.
4. Preserve independent tunnel IDs and profile separation.
5. Apply bounded exponential backoff with jitter; prevent duplicate child processes.
6. On network loss, pause/retry without deleting profile state or changing credentials.
7. On Buddy process restart, reconcile stale PID files against actual process identity before starting anything.
8. Keep tokens out of command-line arguments and logs; use protected app storage/environment injection.
9. Expose a local diagnostic summary that redacts all secret values.
10. Stop only processes owned by the supervisor; never kill arbitrary Termux or Android processes.

## Acceptance tests

- Buddy MCP binds and authenticated `/readyz` returns 200 with the expected port.
- `initialize`, `notifications/initialized`, `tools/list`, and `tools/call` follow the MCP transport behavior expected by ChatGPT.
- All four existing Tunnel IDs reconnect without creating new ChatGPT connectors.
- Each service recovers after its own process is killed, after temporary network loss, and after Buddy process restart.
- A failed service does not restart or corrupt the other three.
- ChatGPT ordinary chat can call Buddy `read_screen`, request a harmless phone status action, and receive the result in that same chat.
- REA Doctor reports 208 / 6, and the public REA catalog count is independently recorded.
- Reboot test confirms automatic recovery subject to Android background/Accessibility permissions.

## Current blockers before claiming completion

- Recover and validate the actual 0.0.19 ARM64 Tunnel Client binary and all four existing profile files from the user's established local recovery archive.
- Recover the exact REA 6.5.0 runtime/package and its dependencies.
- Resolve the 8765 vs 8766 compatibility mismatch without breaking existing ChatGPT connector configuration.
- Confirm the Android lifecycle entry point and required user-granted background permissions on the target device.
- Run a real device build and end-to-end ChatGPT tunnel test. A GitHub Actions APK artifact alone is not proof of working connectivity.
