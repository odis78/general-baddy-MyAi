# JITI inside Buddy: architecture and recovery contract

Status: additive architecture correction for the embedded Buddy runtime.
Baseline: Buddy Control Center 2.7.5 / VersionCode 428 / commit
`af377f571b851b8f7e4809554bcefcae4994aba2`.
Working line: `feature/jiti-tunnels-recovery-20261214`.

## Objective

Reproduce the verified ChatGPT-to-Buddy MCP behavior recorded in the
2026-11-24 recovery reports, while moving all helper runtime ownership into
Buddy's own Alpine/PRoot and Android app process. Termux is a historical
reference only. Linux tools / phone_shell are not prerequisites for the
MCP tunnel architecture.

## Transport topology

There is no additional generic local MCP router in this design. The pinned
Tunnel Client 0.0.19 is the remote MCP transport and channel host.

Exactly three fixed Tunnel Client profiles are retained:

1. **Buddy main**: preserves the existing Buddy tunnel ID and authenticated
   local MCP endpoint `http://127.0.0.1:8766/mcp`, channel `main`.
   REA 6.5.0 is an optional stdio MCP child on channel `rea` in this same
   Buddy profile, not a fourth profile.
2. **REA Bridge 0.1.3**: its own stable profile/tunnel identity, running the
   pinned helper inside Buddy Alpine/PRoot.
3. **DroidMCP-Filesystem 0.4.0**: its own stable profile/tunnel identity,
   running the pinned read-only filesystem server inside Buddy Alpine/PRoot.

The three profiles are launched and supervised by Buddy's fixed internal
lifecycle controller. No Termux RUN_COMMAND, Termux service, external
shell app, generic command execution, or new Android accessibility service
is part of this design.

## DroidMCP virtual root

DroidMCP receives one stable virtual root:

`/root/droidmcp-root`

with exactly two exposed child roots:

- `buddy/`: a dedicated app-private directory
  `files/droidmcp-share`. Do not bind the entire Buddy `filesDir`, runtime,
  credentials, Keystore material, or application databases.
- `shared/`: Android shared storage `/storage/emulated/0`.

The PRoot bind mounts are scoped to the DroidMCP child process only. The
filesystem server's API remains read-only: it opens files/directories with
read-only and no-follow flags, rejects traversal and sensitive path names,
and exposes no write/delete/move tools. Android all-files access is required
for the shared-storage root. The dedicated Buddy share remains private to
the Buddy application UID.

## Readiness evidence

Do not equate process existence, open ports, notification text, or a static
catalog with end-to-end readiness.

- **Buddy MCP**: authenticated initialize, complete paginated tools/list
  against the expected base catalog, and ping.
- **Each Tunnel Client profile**: verified process identity, dynamic health
  endpoint, complete MCP discovery, and evidence of remote accepted delivery.
- **REA local runtime**: pinned package/source verification, public MCP
  `tools/list` = 207, `prompts/list` = 6, and a harmless
  `binary_session` probe. This local proof does not independently prove
  that the remote `rea` channel child connected; report that distinction.
- **Bridge / DroidMCP**: their own profile health, MCP discovery, and remote
  accepted-delivery checks.

The historical 2026-11-24 report recorded an aggregate REA doctor inventory
of 208 tools. The embedded public MCP contract is intentionally pinned to
207 tools and 6 prompts. Do not add a dummy tool to force the historical
number; compare the catalog names/digest and explain the internal-versus-public
inventory distinction.

## Preservation rules

- Keep the approved baseline and current working branch; do not modify
  `main`, merge the PR, reset, force-push, or rewrite branch history.
- Keep the existing Buddy package identity, signing continuity, current
  application data, MCP token, and Control Plane API Key in Android Keystore.
- Never print, copy into logs, or commit credentials.
- Do not stop/restart a verified running profile merely to run diagnostics.
- Changes are additive and limited to explicitly diagnosed gaps.
- Do not install an APK on the physical phone without separate permission.

## 2026-11-24 historical evidence

The recovery reports record Buddy MCP authentication, 44 advertised Buddy
tools, successful live `device_status` calls, and a read-only
`read_screen(screen="user")` call. They also record Bridge 0.1.3 and
DroidMCP-Filesystem health, plus REA 6.5.0 with 208 doctor-inventory tools
and 6 prompts. These are historical facts, not claims about the current
installed runtime.

References:
- `REA-Termux-Reports/recovery/2026-11-24/BUDDY_JITI_REA_DIAGNOSTIC_2026-11-24.md`
- `REA-Termux-Reports/recovery/2026-11-24/BUDDY_JITI_REA_DIAGNOSTIC_UPDATE_2026-11-24.md`
