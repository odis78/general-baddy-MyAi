# Buddy 2.7.28 runtime failure analysis

Date: 2026-12-25
Scope: read-only source analysis plus two narrow 2.7.28 fail-closed corrections.
No APK was built or installed. No phone runtime, key, profile YAML, or user preference was changed on the device.

## Executive findings

| Symptom | Confirmed source finding | Root cause status | 2.7.28 action |
|---|---|---|---|
| Buddy Tunnel showed READY while MCP was unknown | Android health parser explicitly accepted `http-streamable + unsupported_transport + startup_probe=succeeded` as MCP discovery when expected tool count was zero | False-positive readiness is confirmed | Removed this exception; now NOT_READY and fail-fast |
| Old accepted delivery could outlive a new stdio discovery snapshot | Remote readiness previously checked only `accepted >= 1` and a parseable timestamp, without comparing it to the current tools/list observation | Stale-delivery acceptance window is confirmed in the Android validator | Now require `last_accepted >= tools_list.observed_at`; exact child-generation response evidence remains a future Tunnel Client enhancement |
| Node `ResetStdio` assertion | Node aborts in its native stdio reset path at the `fcntl(F_GETFL)` check; Tunnel Client owns the child stdin/stdout pipes and forwards stderr | Exact trigger remains unproven | No speculative stdio change; isolate PRoot/Node pipe shutdown |
| Bridge supervisor exits after Node abort | Tunnel Client v0.0.19 stdio child lifecycle treats child loss according to configured failure policy; Buddy sets policy to `exit` | Failure chain is plausible and consistent with source; causal ordering needs a correlated device trace | Keep fail-closed `exit` policy until reproduction proves safe alternative |
| Buddy MCP intermittent connection refusal on 8766 | Authenticated probe is strict and uses 700 ms connect / 1500 ms read timeouts; endpoint identity and catalog checks are separate | Service lifecycle/port owner cause not established | Preserve strict probe; add per-attempt timing and lifecycle correlation before tuning |
| PID identity mismatch | Controller checks PID, /proc start time, executable, UID, cmdline and config path; it refuses to signal when identity is unverifiable | Specific mismatch field not captured in current generic failure message | Preserve refusal; improve field-by-field diagnostic without weakening checks |
| DroidMCP blocked | Startup sequence gates DroidMCP on full Bridge READY | This is correct dependency behavior, not a bug | Preserve Bridge prerequisite |

## 1. Buddy Tunnel: confirmed false-positive readiness

### Source evidence

The 2.7.27 Android `RuntimeHealthProbe.isMcpComponent` had a special branch for `http-streamable`. It returned true when all of the following were true:

- expected tool count was zero;
- MCP state was `unknown/not_observed`;
- evidence was `unsupported_transport`;
- the independent startup probe reported `succeeded`.

That branch promoted a reachable/authenticated HTTP endpoint into MCP discovery even though initialize/server-discover/tools/list had not been observed on the active Tunnel Client session. This matches the 2026-12-25 device report: transport `http-streamable`, MCP `unknown/not_observed`, evidence `unsupported_transport`, startup probe succeeded, delivery accepted.

The pinned Tunnel Client v0.0.19 source confirms why: `ProtocolObservation` is a passive same-child observer. Its constructor sets `unsupported_transport` for non-stdio transport. The startup probe is deliberately a separate signal. The health model comment says discovery is historical evidence from forwarded traffic, not an active MCP probe.

Source references:
- https://github.com/openai/tunnel-client/blob/v0.0.19/pkg/mcpclient/protocol_observation.go
- https://github.com/openai/tunnel-client/blob/v0.0.19/pkg/healthstate/mcp.go
- https://github.com/openai/tunnel-client/blob/v0.0.19/pkg/mcpclient/transport_provider.go

### Correction committed

- The HTTP Streamable exception was removed from Android `isMcpComponent`.
- A dedicated `isMcpTransportUnsupported` predicate recognizes the explicit unsupported state.
- `awaitReady` now records NOT_READY immediately with a message that endpoint startup is not MCP readiness.
- A regression test covers successful startup probe plus unobserved MCP state.

This is a correctness fix, not a transport implementation. Buddy Tunnel will now honestly remain NOT_READY until Tunnel Client can expose a real protocol observation for the active HTTP Streamable session.

### Required next implementation

Extend the pinned Tunnel Client's observation layer to record, for the active HTTP Streamable session:
- a stable session/generation identity;
- initialize or modern server/discover evidence;
- complete tools/list traversal with names/count and pagination completion;
- the same-session relationship for each observation;
- an accepted terminal tools/call response for the same session.

This was the provisional session-oriented design before inspection of Buddy's actual host. It is superseded by the sessionless-host correction below: do not invent `same_session`; use `same_endpoint`, with a local endpoint observation epoch and exact request/response correlation. Keep startup probe, MCP discovery and Control Plane delivery separate. Test endpoint-generation replacement, stale observations, partial pagination and accepted responses from an older epoch.

## 2. Node ResetStdio assertion and Bridge exit chain

### What the assertion means

The captured log says Node failed in `node::ResetStdio()` at `node.cc:683` with errno 9 (EBADF). In the Node source corresponding to this code path, ResetStdio:
1. inspects descriptors 0, 1 and 2 with `fstat`;
2. if the descriptor still appears to be the original file, calls `fcntl(fd, F_GETFL)`;
3. aborts if that `fcntl` fails.

Therefore this is a native file-descriptor failure during Node's stdio reset, not a JavaScript exception thrown by the Bridge handler. A successful `fstat` followed by EBADF from `fcntl` is consistent with the descriptor becoming invalid between those operations or with an OS/PRoot descriptor emulation issue. The log alone does not distinguish those causes.

The same Node source also shows that POSIX `SignalExit` calls `ResetStdio()` from the signal handler before re-raising the signal. Tunnel Client v0.0.19's `stdioCommandTransport.stop()` closes its parent-side stdin/stdout pipe handles and then sends SIGTERM to the child; `retireChild()` uses the same close-then-signal order. This makes shutdown ordering a credible reproduction target, but closing the parent's pipe ends does not itself close the child's descriptor table. Therefore it is not proof that this ordering caused EBADF. The test must distinguish EOF, SIGTERM, PRoot tracing and Node's own teardown.

Source reference:
- https://github.com/nodejs/node/blob/v26.13.1/src/node.cc

### Tunnel Client child lifecycle

Pinned v0.0.19 source shows:
- `stdio_command.go` creates a child with `exec.Command`;
- it obtains `StdinPipe` and `StdoutPipe`;
- child stderr is assigned to the Tunnel Client's stderr;
- when the child is lost, the client closes its pipe handles and follows the configured stdio failure policy;
- Buddy explicitly sets `MCP_STDIO_FAILURE_POLICY=exit`.

This makes the observed chain plausible:
Node aborts → Tunnel Client observes the stdio child exit → configured exit policy shuts down the Tunnel Client supervisor → Buddy records the supervisor as exited.

The source does not prove what first invalidated the Node descriptor. Do not change `exit` to `restart` merely to hide the failure. A restart loop would mask the crash and could leave the profile flapping.

Source reference:
- https://github.com/openai/tunnel-client/blob/v0.0.19/pkg/mcpclient/stdio_command.go

### Bridge script review

The embedded Bridge handler reads newline-delimited JSON-RPC from `process.stdin` and writes responses to stdout. The inspected entrypoint does not explicitly close descriptors 0/1/2. That makes a deliberate close in the Bridge request handler less likely, but does not rule out an indirect library, PRoot, signal or process-lifecycle interaction.

### Reproduction required before a fix

Add a controlled test matrix using the exact pinned Alpine Node binary and the exact PRoot command shape:
1. Node process with ordinary stdin/stdout pipes, no PRoot.
2. Same Node process under PRoot, with stdin/stdout pipes.
3. Same process with stdout/stderr redirected exactly as Tunnel Client does.
4. Normal EOF shutdown.
5. SIGTERM shutdown while the pipes remain open.
6. SIGTERM after parent-side pipe closure.
7. Repeated start/stop cycles with child PID, exit status, signal and bounded stderr captured.

Record the exact command, Node version, PRoot version, fd state, process start identity, exit code/signal and timestamps. Do not use a production Bridge process as a destructive experiment. The first failing matrix row will identify whether the fault is PRoot, Node, or lifecycle ordering.

## 3. Buddy MCP port 8766 intermittent refusal

The source probe does more than test whether the port is open:
- POST initialize with Bearer authentication;
- verify server identity and app version;
- paginate tools/list up to 32 pages;
- compare the full base catalog;
- perform authenticated ping.

The current network timeouts are 700 ms connect and 1500 ms read. A refusal is not the same as a timeout. It can mean the listener is not bound yet, the Accessibility host/service has restarted, or another lifecycle event temporarily removed the listener. The current report does not include enough correlated service/port-owner evidence to choose among these.

Next diagnostic:
- timestamp service onCreate/onDestroy and listener bind/unbind;
- record probe start/end, stage, exception class and elapsed time;
- capture whether port 8766 is listening at the exact failed probe instant;
- preserve authenticated identity/catalog checks;
- do not restart Buddy or rebind the port from a failed read-only probe.

## 4. PID identity mismatch

The process ownership implementation is intentionally strict:
- saved PID;
- /proc process start time;
- executable canonical path;
- UID;
- command line arguments;
- exact config path.

A PID that exists is not automatically considered owned. The controller refuses SIGTERM if the recorded identity cannot be re-established. This is correct safety behavior.

The current helper collapses several causes into a generic null/mismatch result. The next safe improvement is a structured read-only identity diagnostic with distinct codes:
- PID marker missing/malformed;
- identity marker missing/malformed;
- PID differs between markers;
- /proc PID missing;
- UID mismatch;
- executable mismatch;
- process start time mismatch (PID reuse);
- argv/config path mismatch;
- /proc data unreadable.

The diagnostic must never delete markers, signal the process, or accept a partial match. Preserve the existing strict matcher.

## 5. DroidMCP

DroidMCP launch is correctly withheld unless Bridge reaches full READY. The 2026-12-25 report had Bridge NOT_READY and DroidMCP STOPPED. This is a dependency block, not a reason to bypass the gate.

After Bridge is proven stable, verify:
- all seven expected tools;
- both configured roots;
- read-only behavior;
- sensitive-path and symlink rejection;
- root boundaries after canonical path resolution.

## 6. 2.7.28 code changes already committed

- `16af50a9b7e6d83fc13f2eb502c0e10f376b7683`: automatic recovery defaults to OFF on fresh install; explicit saved preference remains authoritative.
- `065e49b4906f2e3703e8cce582e7ee53717f6664`: HTTP Streamable without protocol observation is no longer MCP-ready; unsupported transport can be identified explicitly.
- `8a277b942cafb90b3b7e41ada2f04ba09f63907b`: fail-fast NOT_READY handling in the lifecycle wait.
- `3abd753a59e4f606de814ddbab549747c414f53e` and `4e01114d09e020883ca98d17cffc4f79bf664e70`: regression test for HTTP startup probe versus MCP readiness.
- `624d62d76dd3262606398179032b1f9357c6d2af`: default auto-recovery test.
- `e21f49440e2f1d5b14f9d32db64d3f29468d3d53`: require accepted delivery to be timestamped at or after the current tools/list observation.
- `33bf1585a35a676eab70fc78f36be204c7c7c6f8`: positive/negative delivery-freshness regression tests.
- `94db6490fe28f61d87c8741499d03039a03093c6` and later documentation commits: updated consolidation and runtime-failure ledgers.
- `27830fbffcf74198a7fb3b73a0f6ee2ec8292c55`: branch-scoped targeted unit-test workflow; `9779c6338f07a27fda9b1808606368bd4d4b4dd2` adds signing inputs; `2e39b61ee1ea76119ec3f753291306d3e8a54000` adds retries for transient Maven Central 429 responses.

Tests are committed. The draft PR Build workflow run #51800569517 passed APK assembly and F-Droid reproducibility for the earlier PR head `e3664bfb3134b72b9e7467fe2793d06edae8a66e`; that artifact predates the delivery-freshness correction and is not a 2.7.28 release APK. It did not execute unit tests. The branch-scoped unit workflow's first run was blocked by Maven Central HTTP 429 while resolving JUnit and org.json, not by a Java compile/test assertion. The rerun reached 126 unit tests. Four pre-existing assertions failed because they expected the old unsafe behavior: HTTP startup-probe success was treated as MCP READY, or an accepted response without a current tools/list timestamp was treated as connected. The implementation behaved fail-closed as intended. Those four tests were updated to assert the new contract, and a fresh targeted run #51801573624 is pending. The later targeted run #51801628398 completed successfully at head 91e3384d4ac3f0e175a5dbb1d8ebf84cce9d8ca6. PR Build #51801635374 also completed successfully (helper-tests and apk). These results do not prove physical-device readiness.

## 7. Release gate

Do not call 2.7.28 stable until:
- Android unit tests and pinned Tunnel Client tests pass;
- the HTTP Streamable protocol observer proves initialize/discover/tools/list and accepted delivery on one live session;
- Bridge survives the controlled Node/PRoot stdio reproduction and repeated physical-device start/stop;
- Buddy MCP passes authenticated 47/47 checks during repeated lifecycle probes;
- Bridge passes 6/6 and DroidMCP passes 7/7 plus both roots;
- all profiles reach READY in one physical-device run with process identity verified;
- APK package identity and permanent signing certificate are unchanged and verified;
- auto-recovery remains OFF unless explicitly enabled by the user.

## Follow-up audit: HTTP delivery correlation

The v0.0.19 dispatcher forwardResponses path validates the terminal JSON-RPC response ID against the request ID before posting it. The existing Buddy patch only records accepted disposition for REA stdio, not the HTTP main channel. Do not infer a live HTTP session from the startup probe, a matching timestamp, or an arbitrary accepted upload. The next implementation must first identify the actual HTTP session lifecycle and ensure that observation and delivery disposition refer to the same session and request; if the transport cannot expose that identity, keep readiness false. No HTTP observer implementation or physical-device fix is claimed here.

### HTTP lifecycle findings (SDK v1.7.0)

The SDK's `mcp/streamable_client.go` documents that each Connect creates a connection, initialize captures the server-assigned Mcp-Session-Id, and Close sends DELETE when a session exists. Sessionless servers are also supported. POST responses can be JSON or SSE; standalone SSE is separate. The tunnel's `pkg/mcpclient/forwarding_transport_impl.go` delegates Connect/Write/Read/Close to the SDK; `pkg/dispatcher/internal/processor.go` checks the terminal response ID before posting it. Therefore a per-command connection or a timestamp is not sufficient evidence of a persistent live session. In particular, a sessionless server needs a separately defined evidence contract, not a fabricated session ID.

Implementation gate: first verify the actual Buddy MCP host's session behavior with a controlled integration test. Then bind observations to the real session lifecycle, invalidate on termination, and correlate the accepted disposition with the exact terminal request. Do not persist raw session IDs or payloads. Include tests for different sessions, termination, stale responses, sessionless behavior, and JSON/SSE. No observer implementation or device validation has been completed by this audit.

Sources: https://github.com/modelcontextprotocol/go-sdk/blob/v1.7.0/mcp/streamable_client.go and https://github.com/openai/tunnel-client/blob/v0.0.19/pkg/mcpclient/forwarding_transport_impl.go .


### Buddy HTTP host inspection (2026-12-25)

Inspected the actual candidate-branch source `app/src/main/java/app/buddy/assistant/McpServer.java` (blob `d02a03a4af7a75a84ff1c70dcdd907a0b4339b85`). This resolves the previously open question about server-side session semantics:

- `serveMcp` accepts MCP JSON-RPC through independent HTTP POST requests and returns JSON for ordinary replies.
- `initialize` returns protocolVersion, capabilities, serverInfo and instructions, but does not issue `Mcp-Session-Id`.
- `tools/list` is handled independently on a later POST; there is no server-side session object tying it to initialize.
- `DELETE` returns HTTP 200 without session lookup or teardown. The implementation does not maintain MCP session state.
- The socket handler closes each accepted TCP connection in its `finally` block. HTTP keep-alive is not used.
- The implementation can emit SSE for the special tools-changed path, but ordinary MCP replies are JSON. It is not a general persistent SSE response stream.

Conclusion: Buddy's current HTTP endpoint is intentionally **sessionless/stateless**, not a stateful Streamable HTTP session. Requiring a stable `Mcp-Session-Id` would be the wrong readiness criterion and would incorrectly reject this host. Conversely, a successful TCP/HTTP probe still proves nothing about MCP protocol readiness.

The correct evidence contract for this implementation is request/response based:
1. Observe an authenticated successful `initialize` response with the expected Buddy server identity and negotiated protocol version.
2. Observe a subsequent authenticated successful `tools/list` response with a complete catalog.
3. Correlate each response to the exact request ID and transport connection/request context; reject mismatched IDs, errors, notifications, incomplete bodies, and stale observations.
4. Mark the observation epoch invalid when the tunnel child/process generation changes or the observer loses its connection to the active forwarding path.
5. Require an accepted delivery disposition for the exact observed `tools/list` response (not merely a later timestamp or an unrelated accepted request).

No persistent session ID should be fabricated or persisted. The server's no-op DELETE is compatible with a sessionless endpoint, but does not provide session-termination evidence. A sessionless observer therefore needs an explicit local endpoint observation epoch, created for the active forwarding-transport instance and invalidated when that transport is rebuilt or the observer is detached, plus exact request/response ID correlation. Do not describe this epoch as a child/process generation. If the forwarding layer cannot expose that relationship, readiness must remain false.

Still not implemented or validated: the observer hook in Tunnel Client's active HTTP forwarding path, request-ID delivery correlation from that hook into Buddy health, and a live integration test exercising the real host and forwarding path. The source inspection is static evidence only; it is not a runtime test.


### Tunnel Client HTTP interception-point audit (2026-12-25)

Inspected the pinned v0.0.19 ChannelTransportFactory, dispatcher binding construction, forwarding interfaces, and processor path.

**Confirmed insertion point:** pkg/mcpclient/channel_transport_factory.go, specifically runtimeHTTPClientForBinding and the HTTP client's Transport (http.RoundTripper). The factory creates and caches one HTTP client per channel, then passes it to the selected Streamable HTTP SDK transport. This is the narrowest passive interception point for the actual HTTP request and response bytes. It is upstream of the SDK's JSON/SSE decoding and does not require changing Buddy's HTTP server.

**Important distinction:** this HTTP path is not the stdio path. newProcessorChannelBindings wraps stdio with the serialized forwarding transport and attaches the existing observer only to the canonical stdio channel. HTTP receives NewForwardingTransport(binding.Transport) but does not receive that serialized wrapper or the stdio child-generation token. The current REA observation patch therefore cannot simply be enabled for HTTP by changing a channel condition.

**What a correct HTTP observer would need to do:**
- Wrap the existing RoundTripper without replacing its proxy, TLS, mTLS, redirect, timeout, or metrics behavior.
- Inspect only bounded, authenticated MCP POSTs for the configured Buddy channel. Preserve request and response bodies byte-for-byte for the SDK; do not log credentials or payloads.
- Parse bounded JSON response bodies (and correctly handle supported SSE responses) only after the underlying RoundTrip completes. Verify JSON-RPC version, response ID equality, no JSON-RPC error, HTTP success, and complete body before recording evidence.
- Record initialize identity/protocol evidence and a later complete tools/list catalog as separate request/response observations. Never infer one from a port probe.
- Carry an opaque local observation epoch and exact request ID through to the dispatcher's terminal response upload path. The current HTTP forwarding connection does not expose a stdio-like physical child generation, so the epoch must be invalidated when the configured transport/client is rebuilt or the observer is detached.
- Mark delivery accepted only for the exact tools/list request whose response was observed and whose matching terminal response was confirmed accepted by the Control Plane. A later accepted tools/call, timestamp ordering, or unrelated response is not equivalent.

**Current limitation / design decision:** the dispatcher validates the terminal JSON-RPC response ID before posting, but the current Buddy delivery-disposition hook is attached to the stdio serialized connection and records tools/call. The HTTP path needs a separate request-scoped evidence carrier between the RoundTripper observer and processJsonRpcCommand's response-post completion. A global last-observed-request variable would be unsafe under concurrent HTTP commands and must not be used. Prefer a bounded concurrency-safe map keyed by an opaque per-command correlation token, with strict single-consumption and expiry, or an explicit context-carried observation handle if the SDK/transport API can preserve context across Connect/Write/Read. This requires a focused concurrency test before implementation.

**Audit conclusion:** there is a feasible passive interception point, but no verified exact request-scoped bridge from that point to the accepted upload yet. No code was changed for this finding. Keep Buddy HTTP readiness fail-closed until that bridge and integration tests exist. This is static source analysis, not a runtime validation.


### HTTP observer correlation design refinement (2026-12-25)

A deeper inspection of pinned Tunnel Client v0.0.19 narrowed the correlation problem and changed the preferred design. The existing forwarding layer already creates a fresh `internal.HeaderCarrier` inside `forwardingConnection.Write` via `internal.ContextWithHeaders(ctx, header)`. That carrier is attached to the request context passed into the underlying MCP SDK connection. The HTTP forwarding RoundTripper retrieves that exact carrier using `CarrierFromContext(req.Context())`. It is therefore request-scoped rather than a global last-request slot.

The current `HeaderCarrier` records status and response headers for every response, but captures a bounded body only for non-2xx responses (100 KiB limit). A successful Buddy initialize/tools/list response is consequently decoded by the SDK without an equivalent bounded raw-body evidence capture. The least invasive design to investigate is:

1. Extend the existing carrier with a bounded, tee-style response-body capture for successful JSON responses too. The wrapper must preserve the original stream exactly for the SDK, cap retained bytes, record read errors/truncation, and never block waiting for the body to be consumed.
2. Add a narrow public observation accessor on the forwarding result/connection rather than exposing the internal package or storing a global request map. The accessor should reference the same carrier created for that one Write lifecycle; the processor can inspect it only after `conn.Read` returns the matching terminal JSON-RPC response.
3. In `forwardResponses`, retain the per-command carrier handle, verify response.ID == req.ID (existing check), validate the captured HTTP body independently, then call the existing Control Plane post. Only after that exact post succeeds may the observer mark the corresponding discovery evidence as delivered.
4. Tie the observer token to a local transport-observation epoch and invalidate it on factory/transport rebuild or observer detach. Since Buddy is stateless, do not require or fabricate `Mcp-Session-Id`.

This design avoids the previously considered global map and its cross-request race. It also avoids assuming `Write` has consumed the response body: the carrier remains mutable and synchronized while the SDK's `Read` path consumes the response; the processor reads the final capture after the matching response has been returned. This timing assumption still needs a focused test against the exact go-sdk v1.7.0 Streamable HTTP implementation.

**Outstanding proof obligations before implementation:** (a) confirm the SDK passes the `Write` context through to the HTTP RoundTripper for the POST response; (b) prove response body tee capture completes before the matching `Read` result is returned for JSON responses; (c) prove the capture cannot consume, truncate, deadlock, or alter the SDK stream; (d) verify parallel commands receive distinct carriers; (e) verify pagination and SSE behavior; (f) verify successful Control Plane post is the only event that marks delivery accepted. No code change or runtime test is claimed in this refinement.



### SDK request-context and response-read ordering proof (2026-12-25)

Inspected the exact pinned dependency source at `modelcontextprotocol/go-sdk` tag `v1.7.0`, files `mcp/streamable.go` and `mcp/streamable_client.go` (the latter documents the transport lifecycle; the implementation is in the former).

**Proof obligation (a), POST context propagation: confirmed for this SDK version.** `streamableClientConn.Write(ctx, msg)` constructs the POST with `http.NewRequestWithContext(ctx, http.MethodPost, ...)` and passes it to `c.client.Do(req)`. The request context, including values installed by Tunnel Client's `ContextWithHeaders`, therefore reaches the configured HTTP RoundTripper. This confirms that the per-Write HeaderCarrier can be retrieved at the actual HTTP interception point for that POST.

**Proof obligation (b), JSON response read ordering: confirmed, with an important boundary.** For `application/json`, SDK `Write` starts `go c.handleJSON(...)` and returns without synchronously consuming the body. `handleJSON` then calls `io.ReadAll(resp.Body)`, closes the body, decodes the JSON-RPC message, and only then sends that message to `c.incoming`. SDK `Read` returns the message only after receiving it from `c.incoming`. Consequently, if the RoundTripper installs a tee that records every body byte synchronously as the SDK reads it, the capture is complete before the corresponding JSON response can be returned by SDK `Read`. This is a source-level ordering proof for the JSON path, not a runtime test.

**Important boundary: SSE is not covered by that completion guarantee.** The SDK starts a separate `handleSSE` goroutine. It parses and sends individual events as they arrive, and `Read` may return an event before the entire HTTP response stream ends. A whole-body capture cannot be assumed complete at the first matching `Read`. Buddy's ordinary initialize/tools/list responses are JSON, but the inspected host has a special SSE tools-changed path. Do not treat arbitrary SSE events as completed discovery evidence. Either exclude SSE from the discovery contract and fail closed for those responses, or design and test a separate bounded event-level observer with exact event/request correlation.

**Proof obligation (c), stream preservation: not yet proven.** A tee wrapper can preserve bytes in principle, but the actual implementation still needs tests for partial reads, short reads, EOF, read errors, close-before-EOF, cap overflow, and exact byte-for-byte equivalence between the bytes observed by the SDK and the bytes retained by the observer. The wrapper must never pre-read or wait for SDK consumption.

**New implementation constraint discovered in the Tunnel Client wrapper:** `forwardingConnection.Write` creates the carrier and passes its context into `c.base.Write`, but the current `ForwardingWriteResult` exposes only timestamps, HTTP status/headers and preserved protocol errors. It does not expose the carrier or a request-scoped observation handle. Therefore the carrier's existence and SDK context propagation do **not** by themselves give `forwardResponses` a handle it can retain until the matching `Read` and accepted Control Plane post. A minimal explicit handle must be threaded through the forwarding result/processor lifecycle (or an equivalent typed request-scoped mechanism); a global mutable slot remains unsafe. This is the remaining key API seam to design and test.

**Updated conclusion:** context propagation and JSON body-read ordering are now source-confirmed for the pinned SDK. This materially reduces uncertainty, but does not yet complete the request-scoped carrier handoff, prove tee safety, handle SSE, or prove accepted-delivery correlation. No source code was changed and no tests or runtime validation were executed for this audit step. Keep Buddy HTTP readiness fail-closed.



### Processor-to-observer handoff: concrete seam found (2026-12-25)

A focused trace of pinned Tunnel Client v0.0.19 `pkg/dispatcher/internal/processor.go` resolves where a request-scoped observer handle can travel without a global registry.

**The handle already has a natural owner and lifetime:**
- The command processor calls `writeResult, err := conn.Write(ctx, headers, req)` before it enters `forwardResponses`.
- The same `writeResult` remains in scope through status/header handling and is available at the exact call to `forwardResponses(..., writeResult.StartedAt)`.
- `ForwardingWriteResult` is therefore the narrowest existing return channel for an opaque, per-Write observation handle. A future additive field/interface can carry that handle from `forwardingConnection.Write` to the processor. The processor can pass it as an additional argument to `forwardResponses`, which retains it for the duration of the one command's response loop.
- The terminal response loop already validates response ID equality, encodes the response, calls `postTunnelResponse`, and has a single success branch after that post. That success branch is the correct point to mark the matching observation delivered. A failed post, timeout, malformed response, mismatched ID, or generated terminal transport error must never mark discovery evidence accepted.

This gives a direct chain without a map:
`Write → ForwardingWriteResult.observationHandle → forwardResponses → matching response ID → successful postTunnelResponse → mark exact evidence accepted`.

**Important correction to the earlier “per-connection” wording:** the carrier must be per `Write`/HTTP POST, not merely per `ForwardingConnection`. The public interface explicitly allows concurrent `Write` calls. Even if current processor usage typically has one command per connection, the observer contract must not rely on that assumption. The handle in the returned `ForwardingWriteResult` naturally scopes evidence to the individual write.

**API design constraints:**
1. Keep the concrete `internal.HeaderCarrier` private. Expose a narrow public interface or opaque handle with read-only bounded accessors, not mutable raw headers or credentials.
2. Keep the handle out of JSON/logging and do not serialize it.
3. Ensure the result handle is associated with the exact request ID and HTTP request that created the carrier; independently parse the captured body and verify JSON-RPC 2.0 plus matching ID and method-specific result shape.
4. For `tools/list`, record only a complete catalog traversal. Pagination requires separate correlation for every page request/response, not merely the first page. The SDK may issue these as multiple writes; each result handle must be processed independently.
5. The processor must consume the handle exactly once at the matching terminal response. Do not mark accepted in `Write`, on a status/header observation, on an intermediate notification, or after a generated error response.
6. Keep the public interface backward-compatible where possible: an optional capability interface is safer than making every external `ForwardingConnection` implementation satisfy a newly expanded mandatory method. The `ForwardingWriteResult` field itself is additive, but tests and alternate implementations must verify nil means “no evidence”, never “assume success”.

**Pagination clarification:** the SDK source inspection documented below resolves the fan-out question: `tools/list` pagination is performed by later JSON-RPC commands, not automatically inside one SDK `Write`. Therefore the per-Write result handle is sufficient for each page, while a separate bounded epoch accumulator aggregates successfully delivered pages. OAuth retry and redirects remain multiple HTTP RoundTripper invocations for one logical Write and need dedicated correlation tests.

**Audit status:** the processor handoff seam is source-confirmed and materially simpler than a global map. The pagination fan-out question is resolved at the SDK transport layer. No source code or tests were changed in this audit step; no runtime validation is claimed. Keep HTTP readiness fail-closed.


### Pagination and per-command HTTP request count (SDK v1.7.0) (2026-12-25)

Inspected the complete `streamableClientConn.Write` implementation in the pinned SDK `mcp/streamable.go`.

**Confirmed transport behavior:** one SDK `Write(ctx, msg)` encodes one JSON-RPC message and performs one HTTP POST through `doRequest`. The Streamable HTTP transport does not itself follow MCP `nextCursor` values or automatically issue additional `tools/list` pages. Pagination is expressed as later JSON-RPC `tools/list` requests by the MCP client/caller. Each such request reaches the Tunnel Client processor as its own command and has its own `conn.Write` / `ForwardingWriteResult` lifecycle.

**Exception to “one Write, one POST”:** when OAuth authorization is configured, an initial 401/403 may trigger an authorization flow and a second call to `doRequest` from the same `Write`. Same-origin redirects may also cause additional RoundTripper invocations under the HTTP client. These are transport retries/hops for one logical JSON-RPC request, not additional MCP pagination pages. An observer must not count them as separate tools/list pages or accept an unauthenticated/failed first attempt as discovery evidence. The final successful response must be tied to the exact logical request and matching JSON-RPC response.

**Pagination evidence contract:** accumulate page observations across distinct command lifecycles in one local discovery epoch. For each page:
- require authenticated HTTP success and a complete JSON-RPC response;
- require exact request/response ID match and method `tools/list`;
- parse the result's `tools` and optional `nextCursor` with strict bounds;
- reject repeated cursors, cycles, duplicate/invalid page transitions, truncation, parse errors and excessive page counts;
- only mark a page delivered after its matching terminal response has been successfully posted to the Control Plane;
- declare the catalog complete only after a successfully delivered page with no `nextCursor`.

The observer should retain only bounded catalog metadata needed for readiness (for example, tool names/count, page count, completion flag and epoch), not raw request/response bodies, authorization headers, or session secrets. Since each page is a separate command, the `ForwardingWriteResult` handle is a good per-page carrier; the epoch-level accumulator is separate and must be invalidated when the active HTTP transport/client is rebuilt or the observer is detached.

**Updated design conclusion:** the proposed additive opaque handle on `ForwardingWriteResult`, passed by the processor into `forwardResponses`, is sufficient for per-command request/response correlation. No global per-request map is needed for normal JSON page handling. A separate bounded epoch accumulator is still needed to aggregate delivered pages into a complete catalog. OAuth retry and redirect behavior require dedicated tests to ensure one logical request produces at most one accepted evidence event.

No source code or tests were changed in this audit step. This is static source analysis only; no runtime validation is claimed. Keep Buddy HTTP readiness fail-closed.


### HeaderCarrier attempt semantics: retry/redirect stale-body hazard (2026-12-25)

Inspected pinned v0.0.19 `pkg/mcpclient/internal/context.go`, `roundtripper.go`, and `roundtripper_test.go`.

**Confirmed:** `ContextWithHeaders` creates one fresh `HeaderCarrier` per `forwardingConnection.Write`, and its mutex protects status, headers, body capture and transport error. This supports concurrent command isolation when each Write result retains its own handle. Existing tests verify non-success body capture/replay and explicitly verify that successful bodies are not currently captured.

**New correctness hazard:** `HeaderCarrier.StoreResponse` replaces status and response headers but does not clear `responseBody`, `responseBodyCaptured`, `responseBodyTooLarge` or `responseBodyReadErr`. One logical SDK Write can execute `doRequest` more than once for OAuth retry, and the HTTP client can call the RoundTripper more than once for redirects. In that case, a non-success first response may populate the body capture, while a later successful response overwrites status/headers but leaves the earlier body capture intact. An observer that reads only the final status/headers plus the carrier's body could accidentally validate stale bytes from an earlier attempt. The inverse issue can also occur if later attempt capture state is not represented explicitly.

**Required correction before observer implementation:** treat each RoundTripper invocation as an attempt with a distinct bounded capture state, or make `StoreResponse` atomically reset all body-capture fields before recording a new response. The observer must then identify the final response accepted by the SDK, not simply read whichever body was captured last. A robust design should track a monotonically increasing attempt sequence within the carrier and expose a final-attempt snapshot only after the SDK's `Write` has completed its HTTP status/auth/redirect handling. If OAuth retries, the SDK's successful final JSON body is the one eligible for MCP evidence; a 401/403 challenge body is never eligible. For redirects, the configured same-origin policy still applies, but intermediate 3xx bodies must never be treated as MCP JSON-RPC responses.

**Tests required:** (1) 401 challenge with captured body followed by authorized 200 JSON response; (2) same-origin 3xx followed by 200 JSON; (3) multiple redirects; (4) transport error after an earlier response attempt; (5) concurrent Writes with independent attempt sequences; (6) ensure final response headers/status/body all come from the same attempt. Existing tests do not cover these cases, and no tests were run in this audit.

This finding strengthens the reason to expose an opaque finalized observation snapshot rather than the mutable `HeaderCarrier` itself. No source code was changed. Keep HTTP readiness fail-closed.


### OAuth retry and redirect execution trace (Tunnel Client v0.0.19 + SDK v1.7.0) (2026-12-25)

The retry concern is now source-confirmed at the exact call sites, rather than inferred from the presence of OAuth support.

**SDK OAuth retry sequence:** in modelcontextprotocol/go-sdk v1.7.0, streamableClientConn.Write defines doRequest around http.Client.Do. It calls doRequest once. If the returned response is 401 or 403 and an OAuth handler exists, it calls oauthHandler.Authorize(ctx, req, resp). If authorization succeeds, the same Write calls doRequest a second time and uses that second response for the normal response check and JSON/SSE handling. The second call creates a new HTTP request, but it carries the same Write context. Therefore Tunnel Client's per-Write HeaderCarrier is reused across both RoundTripper invocations.

**Direct stale-capture proof:** Tunnel Client's ForwardingRoundTripper.RoundTrip calls StoreResponse for each successful RoundTrip result, then captures a body for non-success statuses. HeaderCarrier.StoreResponse replaces status and headers but does not clear a prior response-body capture. Thus the concrete sequence 401 + captured challenge body → successful OAuth authorization → 200 JSON response leaves final status/headers from 200 and body-capture bytes from 401 unless the carrier is corrected. The SDK's Authorize receives the original response body; the forwarding wrapper's capture/replay path preserves that body for it, but does not solve the stale state.

**Redirect policy:** the runtime streamable HTTP client is a shallow copy of the channel's shared HTTP client with withRuntimeMCPRedirectPolicy installed. It checks every redirect hop against the configured MCP origin and blocks cross-origin destinations. Same-origin redirects remain allowed under Go's standard maximum of ten hops, unless a prior policy imposes a stricter rule. Every redirect hop invokes the same underlying forwarding RoundTripper with the request context, so it also reuses the same per-Write carrier. A 3xx response is recorded by StoreResponse; because 3xx is outside the non-success capture condition (the wrapper captures only status below 200 or at least 300), the final response can be 200 while intermediate status may be overwritten. This means attempt identity still matters even where no stale body was captured. OAuth discovery uses the shared client directly and intentionally retains its own redirect policy; do not conflate discovery traffic with runtime MCP POST evidence.

**Error boundary:** if a later OAuth retry RoundTrip returns a transport error, the SDK's second doRequest returns an error and Write fails before a JSON-RPC response can be delivered. That must never create accepted MCP evidence. StoreTransportError currently records an error but does not reset earlier status/body fields, so a finalized observation API must report the final Write outcome explicitly and treat any failed final attempt as ineligible. Do not infer success from leftover carrier status.

**Implementation consequence:** a simple reset inside StoreResponse is necessary to prevent stale body state, but it is not sufficient to describe the logical request outcome. The carrier should record attempt sequence and immutable per-attempt status/headers/body/error metadata; the forwarding result should expose a finalized per-Write snapshot only after the SDK response lifecycle has resolved. The snapshot must identify the final response actually consumed by the SDK, and fail closed if an attempt sequence is ambiguous, a transport error occurred, the final status is not 2xx, the body is truncated/incomplete, or the response media type is not the supported JSON discovery format. Intermediate OAuth challenge and redirect responses must not be interpreted as MCP messages or pagination pages.

**Focused test matrix, now tied to the exact source sequence:**
1. OAuth disabled: one POST, one 200 JSON response, one eligible attempt.
2. OAuth enabled: 401 challenge then authorization success then 200 JSON; only final 200 is eligible and challenge bytes cannot leak into its snapshot.
3. OAuth authorization failure/cancellation: no accepted evidence and no retry response.
4. OAuth retry's second RoundTrip fails: no accepted evidence despite the first 401 response being present.
5. One same-origin redirect then 200: final 200 only; redirect is not a second MCP response/page.
6. Multiple same-origin redirects up to policy limit; over-limit and cross-origin redirect rejection remain fail-closed.
7. Redirect response followed by transport error: no accepted evidence.
8. Concurrent Write calls: independent carriers, attempt counters and final snapshots.
9. Verify request headers remain restricted to configured origin on every hop and no authorization material enters logs or observer metadata.

**Status:** exact SDK OAuth retry and runtime redirect behavior are source-confirmed. This remains a static audit. No Tunnel Client source was modified, no tests were executed, and no physical-device validation was performed. The next implementation gate is a small isolated testable attempt-snapshot design in the pinned Tunnel Client, followed by its targeted tests before wiring any Buddy readiness signal. Keep Buddy HTTP readiness fail-closed.

Sources:
- https://github.com/modelcontextprotocol/go-sdk/blob/v1.7.0/mcp/streamable.go
- https://github.com/openai/tunnel-client/blob/v0.0.19/pkg/mcpclient/channel_transport_factory.go
- https://github.com/openai/tunnel-client/blob/v0.0.19/pkg/mcpclient/internal/roundtripper.go
- https://github.com/openai/tunnel-client/blob/v0.0.19/pkg/mcpclient/internal/context.go


### Audit correction: redirect bodies are also captured (2026-12-25)

A final line-by-line recheck found and corrects one inaccurate sentence in the preceding OAuth/redirect section. Tunnel Client v0.0.19 `ForwardingRoundTripper.RoundTrip` captures a response body when `StatusCode < 200 || StatusCode >= 300`. Therefore HTTP 3xx redirect responses ARE in the current non-success capture range; they are not excluded. A 3xx body can populate `HeaderCarrier.responseBody`, and a later same-origin 200 response calls `StoreResponse` without clearing that capture. The stale-body hazard therefore applies to redirects as well as OAuth 401/403 retries, and is stronger than the preceding paragraph stated.

The earlier claim that 3xx is outside the capture condition is withdrawn. The correct sequence is: intermediate 3xx response stores status/headers and captures/replays its body; Go's http.Client follows the allowed redirect and invokes the forwarding RoundTripper again with the same request context; final 200 overwrites status/headers but leaves the 3xx body capture unless explicitly reset or attempt-scoped. The observer must select only the final response consumed by the SDK, never an intermediate redirect body.

A further nuance: `StoreTransportError` records a non-nil error but does not clear status, headers or body from earlier attempts. Therefore a final transport error can coexist with stale prior response metadata. A finalized snapshot must be gated on the actual logical SDK Write outcome, not on the presence of a carrier status or body. Any final Write error makes the observation ineligible.

**Required correction to the design and tests:** retain immutable metadata per RoundTripper attempt (including 3xx body capture where needed for compatibility), and expose an explicit finalized logical-Write outcome. Include 302/307/308 with a non-empty JSON-looking body followed by final 200 JSON; assert the observer sees only the final 200 body. Include OAuth 401→200 and both retry/redirect paths ending in transport errors. The simpler StoreResponse reset remains useful defense-in-depth but is not a sufficient representation of the final logical attempt by itself.

This correction is source-confirmed from the exact predicate in `pkg/mcpclient/internal/roundtripper.go`; no source implementation or tests were changed or executed. Keep Buddy HTTP readiness fail-closed.


### Refined minimal attempt-state design and processor timing (2026-12-25)

A further trace across `forwarding_transport_impl.go`, `forwarding_transport.go`, and `dispatcher/internal/processor.go` narrows the implementation. The previous section correctly requires attempt isolation, but retaining a full immutable history of every redirect/OAuth attempt is not necessarily required for readiness. The attempts within one logical Streamable HTTP SDK Write are sequential: SDK OAuth retry invokes its second `doRequest` only after the first authorization flow completes; Go's `http.Client` follows redirects sequentially before returning the final response from `Do`. The forwarding RoundTripper therefore sees attempts in order for one per-Write carrier.

**Minimal safe state model to prototype:**
1. Keep one carrier per SDK Write, as currently created by `forwardingConnection.Write`.
2. Increment an attempt counter at the start of each `ForwardingRoundTripper.RoundTrip` invocation.
3. On every returned response, atomically replace the current attempt's status/headers and reset all previous body-capture flags, bytes, read errors and transport error state before any new body capture is recorded. This prevents a 401 or 3xx body from surviving into the final 200 response.
4. Capture bounded non-success bodies as today, preserving the original stream. For supported successful JSON responses, add a tee that records only bytes the SDK actually reads, without pre-reading.
5. On a RoundTripper error, mark the current attempt failed and clear response eligibility. Do not leave an earlier response eligible.
6. In `forwardingConnection.Write`, expose an opaque per-Write handle in the returned `ForwardingWriteResult`, but do not expose mutable HeaderCarrier internals or raw request headers.
7. In the dispatcher, retain that handle through the matching `conn.Read` and inspect the finalized response capture only after the matching JSON message is returned. The SDK JSON path reads the full body before emitting that message, so the tee is complete at this point. Require successful Write/Read, exact JSON-RPC ID equality, supported content type, bounded complete capture and valid JSON-RPC result shape.
8. Mark the exact observation delivered only after the matching terminal response post to the Control Plane succeeds. No error branch, notification, preserved upstream error, timeout, or failed post may mark it accepted.

**Timing clarification:** `ForwardingWriteResult.CompletedAt` currently brackets `c.base.Write`, but the SDK's JSON `Write` can return before its background `handleJSON` goroutine consumes the response body. That does not prevent a handle-based design: the same `writeResult` remains in `processJsonRpcCommand`, and the processor next calls `forwardResponses`, which reads the matching response. The handle can remain synchronized/mutable until that `Read` completes. Do not label `CompletedAt` as body-capture completion.

**Concurrency boundary:** `ForwardingConnection.Write` explicitly permits concurrent calls. Each call must retain a distinct carrier, attempt counter and opaque handle. The processor's per-command local `writeResult` is the natural owner. No connection-global mutable `lastCarrier` field, package-global map or shared attempt counter is acceptable.

**Failure cases that still need executable tests:** OAuth 401→200; 302/307/308→200; multiple redirects; final RoundTripper error; redirect-policy rejection; body read error; body cap overflow; SDK Read error; parallel Writes; notification path; JSON-RPC ID mismatch; Control Plane post failure. Also prove that teeing preserves every byte delivered to the SDK and does not pre-read or block.

**Design conclusion:** prototype a resettable, monotonically numbered per-Write current-attempt snapshot rather than prematurely introducing an attempt-history subsystem. Keep a final logical Write/Read success gate and exact accepted-post correlation. This is a proposed design derived from static source inspection, not an implemented or tested change. No source code or device state was changed. Keep Buddy HTTP readiness fail-closed.



### Isolated test harness audit for the HTTP observer (2026-12-25)

The pinned Tunnel Client v0.0.19 already has enough test seams to validate the proposed observer without starting Buddy, touching Android, or changing the running tunnel.

**1. RoundTripper attempt-state tests**

`pkg/mcpclient/internal/roundtripper_test.go` already defines a small `roundTripperFunc` fake and constructs a `HeaderCarrier` directly with `ContextWithHeaders`. This is the lowest-cost place to test attempt replacement and body capture deterministically. Existing coverage includes bounded non-success body capture/replay, oversized bodies, body-read errors, and the explicit fact that successful bodies are not currently captured.

Add table-driven tests with a scripted RoundTripper that returns:
- 401 with challenge JSON, then 200 with a different JSON body;
- 302/307/308 with a JSON-looking body, then 200 with a different JSON body;
- a response followed by a transport error;
- redirect-policy failure and redirect limit failure;
- concurrent requests with independent contexts/carriers.

For every sequence, assert the finalized status, headers, body bytes, attempt number and error all belong to the same final logical attempt. Do not introduce a successful-body tee. Assert that the SDK-decoded `jsonrpc.Response.Result` remains unchanged, is correlated to the matching request ID, and is only committed after Control Plane acceptance. Keep the existing non-success replay tests intact because upstream error preservation is separate behavior.

**2. SDK HTTP integration tests**

`pkg/mcpclient/forwarding_transport_impl_test.go` already uses `httptest.NewServer`, `mcp.StreamableClientTransport`, `NewForwardingTransport` and the real SDK `Write` / `Read` lifecycle. `TestForwardingConnectionPreservesHTTPMCPErrorEndToEnd` is the closest template. Extend this layer for a real same-origin redirect chain and a final JSON response, then verify the SDK receives the exact response and the observer snapshot selects only the terminal response. Test a rejected cross-origin redirect separately.

OAuth is not equivalent to a redirect and must not be simulated by merely returning two scripted RoundTripper responses in a unit test. The unit test proves carrier reset; an SDK-level OAuth test must additionally prove that the configured SDK authorization handler consumes the challenge and retries within one logical `Write`. Its fake authorization endpoint and credentials must be isolated test fixtures, never copied from a real profile. The SDK OAuth handler is injectable through `StreamableClientTransport.OAuthHandler`; the SDK v1.7.0 test suite already demonstrates a mock implementation. The integration test should use that seam rather than leave OAuth retry as an unresolved prerequisite.

**3. Dispatcher delivery tests**

`pkg/dispatcher/internal/processor_test.go` already provides `TestProcessorForwardResponses`, `newRecordingResponder`, `fakePolledCommand` and in-memory MCP transports. Use this seam to verify that the opaque per-Write evidence handle survives through the matching `conn.Read`, and that accepted disposition is recorded only after the matching response has been successfully posted. Required negative cases are mismatched JSON-RPC ID, read failure, notification/no terminal response, generated local error and Control Plane post failure. Existing processor fixtures should be extended rather than creating a parallel fake delivery stack.

**4. Focused command sequence**

The pinned `go.mod` declares Go 1.27 (toolchain 1.27.3). The Makefile's race gate is `go test -race -trimpath ./...` through `make test-go-race`. The narrow pre-merge sequence for the observer work should be:

```sh
go test ./pkg/mcpclient/internal ./pkg/mcpclient ./pkg/dispatcher/internal
go test -race ./pkg/mcpclient/internal ./pkg/mcpclient ./pkg/dispatcher/internal
go test -race -trimpath ./...
```

Run the focused packages after each implementation slice; run the full race gate before proposing a merge. The full command is intentionally last because it covers unrelated packages and should not obscure a narrowly failing test.

**Audit result:** the test harness is already present; no new test framework or Android test fixture is needed. The missing coverage is specifically the HTTP observer wrapper, per-Write observation handles, delivery acceptance gating, sessionless endpoint epochs, OAuth retry/redirect outcomes, and Buddy's tools-changed SSE sequence. Successful-body tee coverage is not required. These tests have not been added or executed. This remains a test-design audit only; no Tunnel Client source, tests, Android runtime, APK or production configuration was changed. HTTP readiness remains NOT_READY until implementation and all relevant tests pass.

Pinned source references:
- https://github.com/openai/tunnel-client/blob/v0.0.19/pkg/mcpclient/internal/roundtripper_test.go
- https://github.com/openai/tunnel-client/blob/v0.0.19/pkg/mcpclient/forwarding_transport_impl_test.go
- https://github.com/openai/tunnel-client/blob/v0.0.19/pkg/dispatcher/internal/processor_test.go
- https://github.com/openai/tunnel-client/blob/v0.0.19/Makefile
- https://github.com/openai/tunnel-client/blob/v0.0.19/go.mod



### OAuth integration fixture clarified (2026-12-25)

The SDK OAuth test seam is confirmed and does not require a live OAuth provider. `mcp.StreamableClientTransport` exposes the `OAuthHandler auth.OAuthHandler` field. The interface requires only `TokenSource(context.Context)` and `Authorize(context.Context, *http.Request, *http.Response)`. The SDK's own v1.7.0 `mcp/streamable_client_test.go` defines a small mock handler with exactly these methods.

Therefore the earlier conditional about possibly being unable to inject an OAuth handler is withdrawn. The repository integration test can define a deterministic local fake:
1. `TokenSource` returns nil before authorization and a static test-only token source after authorization.
2. The `httptest` endpoint returns 401 plus a distinct challenge body when the request is unauthenticated.
3. `Authorize` records the challenge and flips the fake handler into its authorized state, returning nil.
4. The SDK retries the same logical `Write`; the endpoint then returns a 200 JSON-RPC response with a different body and matching request ID.
5. Assert exactly two RoundTripper attempts, only the final 200 response is eligible, the challenge bytes are absent from the final snapshot, the SDK receives the correct JSON-RPC response, and no secret/token value is copied into observer metadata or logs.

Add companion cases where `Authorize` returns an error, the request context is cancelled during authorization, or the second RoundTripper call fails. All must produce no eligible evidence. This proves the complete SDK retry path rather than merely testing a pair of scripted RoundTripper responses.

Sources:
- https://github.com/modelcontextprotocol/go-sdk/blob/v1.7.0/auth/client.go
- https://github.com/modelcontextprotocol/go-sdk/blob/v1.7.0/mcp/streamable.go
- https://github.com/modelcontextprotocol/go-sdk/blob/v1.7.0/mcp/streamable_client_test.go

This closes the OAuth test-harness question at the design level. The fixture and tests have not been implemented or executed; all previous implementation and device-validation gates remain open.


### HTTP observation architecture correction: reuse the existing protocol observer (2026-12-25)

This finding supersedes the earlier proposal to tee successful HTTP response bodies. The pinned source audit found an existing, substantially complete protocol-observation subsystem that is deliberately wired only to stdio. The correct HTTP extension should observe decoded JSON-RPC messages at the forwarding-connection Read boundary, not duplicate the parser or capture successful HTTP bodies in the RoundTripper.

**1. Existing ProtocolObservation already implements the hard protocol work**

Pinned Tunnel Client v0.0.19 contains:
- `pkg/mcpclient/protocol_observation.go`: request tokens, initialize/server-discover receipts, bounded tools/list parsing, cursor-chain validation, page accumulation, list-changed invalidation, stale-token rejection, and privacy-limited health projection.
- `pkg/mcpclient/serialized_forwarding_transport.go`: the existing stdio wrapper calls `requestWritten` only after a successful write, observes matching responses from `Read`, and observes `notifications/tools/list_changed`.
- `pkg/mcpclient/protocol_observation_test.go`: 21 test functions covering lifecycle, legacy and modern discovery, pagination, cursor mismatch/cycles, stale response invalidation, bounds, privacy, Unicode, concurrency, deadline retirement, and response-ID matching.

The parser already retains only bounded tool names and counts. It caps result bytes at 1 MiB, request metadata at 8 KiB, cursors at 4 KiB, traversal at 32 pages, retained names at 256, each name at 128 UTF-8 bytes, and the encoded name array at 16 KiB. It hashes cursors rather than retaining their raw values. Tests assert that private descriptions, schemas, cursor values, and raw error details do not leak into health output.

The gap is explicit in the constructor: `NewProtocolObservation` marks non-stdio transports as `unsupported_transport` with reason `same_child_evidence_unavailable`. `ObserveStdioForwardingTransport` only attaches to the stdio serialized wrapper. In `newProcessorChannelBindings`, stdio receives that wrapper and observer; the main HTTP Streamable transport receives only `NewForwardingTransport(binding.Transport)`. This is the direct source-level reason the HTTP MCP health component remains unknown even when its separate startup probe succeeds.

**2. Successful-body tee is unnecessary**

The SDK's JSON path already reads the complete HTTP body, decodes it into a `jsonrpc.Response`, and places that message on the connection's incoming channel. The existing observer consumes `response.Result` as `json.RawMessage`; its tests also verify that observing the result does not mutate the forwarded bytes.

The SDK's SSE path parses each event and places each decoded JSON-RPC message on the same incoming channel. Therefore a wrapper at `ForwardingConnection.Read` can observe both JSON responses and POST-SSE events without pre-reading, teeing, buffering or changing the HTTP body. It can correlate a response by exact JSON-RPC ID and hand the unchanged decoded response to the existing parser. This also handles the Buddy tools-changed notification at the protocol-message layer.

**3. The actual Buddy host is sessionless, with one important SSE exception**

The candidate branch's `app/src/main/java/app/buddy/assistant/McpServer.java` was re-read directly:
- `initialize` returns protocol version, server identity and capabilities, but does not emit `Mcp-Session-Id`.
- `tools/list` returns the tool array without a `nextCursor` today.
- `serveMcp` accepts POST and DELETE; DELETE returns 200. Other methods, including GET, return 405.
- Each request handler closes its socket in `finally`; ordinary responses include `Connection: close`. No persistent server-side MCP session object is maintained.
- Ordinary POST responses are JSON. However, the source comment saying “JSON responses only” is incomplete: when the Lite tool catalog changes and the client accepts SSE, `toolsChanged` sends a POST response with `Content-Type: text/event-stream`, first emits `notifications/tools/list_changed`, waits up to three seconds for a subsequent tools/list request, then emits the original request's JSON-RPC response.

The SDK v1.7.0 default behavior for Buddy's legacy protocol version may attempt a standalone GET SSE after initialize. The SDK explicitly treats HTTP 405 as “the server does not offer a standalone SSE stream” and closes that response without failing the session. This is compatible with the host's POST-only behavior. The POST-SSE tools-changed path is separate and must still be observed.

This source evidence resolves the earlier open question about Buddy session semantics: no session ID should be invented or persisted. The observer should use a local endpoint observation epoch and label its evidence `same_endpoint`, not `same_child`. It must not claim that a load-balanced endpoint proves one physical server process.

**4. Do not serialize HTTP requests**

The Buddy `toolsChanged` SSE path deliberately waits for a new tools/list request while the original POST response is still open. The follow-up request must be able to reach the server concurrently with the pending SSE response. Wrapping the HTTP transport in `NewSerializedForwardingTransport` would hold a lifecycle slot until the old response completes and could prevent the follow-up tools/list from being processed; the server would then time out and return the old response.

The HTTP observer must therefore be a non-serializing wrapper. It must preserve concurrent HTTP commands and maintain distinct request-scoped state. The existing stdio serialized wrapper remains stdio-only.

**5. Revised minimal architecture**

Reuse `ProtocolObservation` and its parser. Add an HTTP-specific, non-serializing `ForwardingTransport` wrapper for the canonical main HTTP channel:

1. At runtime/transport assembly, create a stable opaque endpoint-generation token. Keep `child_state` and `child_generation` empty for HTTP; expose `evidence: same_endpoint` and, if needed, a separate optional endpoint-generation field. A process restart or transport rebuild creates a new generation and invalidates prior receipts.
2. For each discovery request that receives a final HTTP response, create a distinct opaque observation handle containing the existing protocol token and exact request identity. Return that handle in `ForwardingWriteResult`. Only a final 2xx logical Write can stage a successful receipt; a final non-2xx response creates/fails the attempt so stale evidence is invalidated. If no HTTP response was received, do not fabricate a receipt. OAuth retries and same-origin redirects remain internal HTTP attempts of one logical Write; only the final SDK Write outcome is considered.
3. On `Read`, observe `notifications/tools/list_changed` immediately. For a JSON-RPC response, require the exact matching request ID before passing its unchanged `response.Result` to the existing `ProtocolObservation` parser. Keep the handle alive through response delivery. Read failures, non-2xx outcomes, invalid JSON-RPC results and mismatched IDs fail closed.
4. Add a two-stage publication path for HTTP: stage a bounded parsed candidate on the opaque handle, but do not publish it as accepted discovery evidence yet. Pass the same handle from `processJsonRpcCommand` into `forwardResponses`.
5. Only after `postTunnelResponse` succeeds for the exact matching terminal JSON-RPC response should the dispatcher confirm that handle. The observer then commits that initialize/discover receipt or tools/list page. Preserve the source-response `observed_at` and add a separate per-receipt `delivered_at` (or equivalent explicit accepted flag); do not substitute a global `last_accepted` timestamp. A tools/list traversal is complete only when every page, including the terminal page, has its own confirmed delivery. A generated local error, progress notification, mismatched response, failed post, timeout or unrelated later accepted request must not commit it.
6. Each accepted tools/list page advances the existing bounded cursor accumulator. A page is not counted as delivered until its own exact Control Plane post succeeds. A list-changed notification, reinitialize, bad cursor, new first page or endpoint-generation transition invalidates stale pending handles through the existing revision checks.

The handle belongs in the individual `ForwardingWriteResult`; do not introduce a package-global “last request”, global mutable carrier, or unbounded map. The dispatcher already retains `writeResult` in scope. It currently passes only `writeResult.StartedAt` into `forwardResponses`, so the minimal handoff is to pass the opaque observation handle alongside that timing value and confirm it after the successful post branch. The existing JSON-RPC ID check at `forwardResponses` is the required protocol correlation gate. The health projection should expose per-receipt delivery confirmation/timestamp so Buddy can validate the exact observed-and-accepted receipt rather than compare it with a global last-accepted event.

**6. Error-attempt state remains a separate required fix**

The earlier `HeaderCarrier` stale-body finding still matters for non-2xx error preservation: OAuth/redirect attempts can leave an earlier captured error body beside a later status or transport failure. Keep the bounded non-success body replay behavior, but reset or scope its capture per RoundTripper attempt and make a final transport error ineligible for preserved-MCP-error classification. This is separate from successful discovery observation. Do not add a successful-body tee.

**7. Updated test plan**

Reuse the existing ProtocolObservation tests; do not duplicate parser/pagination tests. Add focused HTTP wrapper and dispatcher integration coverage:
- sessionless initialize followed by tools/list on separate Connect calls; no `Mcp-Session-Id` required and HTTP health evidence is `same_endpoint`;
- complete and empty tools/list results, plus multi-page cursor traversal across separate HTTP commands;
- final OAuth 401-to-200 retry and same-origin redirect-to-200; only the final logical response can stage a receipt;
- failed OAuth, second-attempt transport error, rejected redirect and non-2xx response; no receipt is committed;
- Buddy tools-changed POST-SSE sequence: observe list_changed, allow a concurrent follow-up tools/list request, then ignore the stale response from the earlier SSE request;
- standalone GET returning 405 is non-fatal and does not create MCP discovery evidence;
- mismatched JSON-RPC ID, SDK Read error, malformed/oversized result, Control Plane post failure and local generated error; none commits a receipt;
- concurrent HTTP Writes receive distinct handles, and the HTTP wrapper does not serialize the follow-up list request behind a pending SSE response;
- unexpected `Mcp-Session-Id` response header is rejected for cross-Connect aggregation rather than silently treated as stateless.

The existing test suite already covers most parser, privacy, pagination and stale-token behavior. The new tests should focus on the HTTP lifecycle, endpoint-generation semantics, SSE concurrency, opaque-handle handoff and accepted-post commit.

**Updated audit conclusion:** the HTTP observer is now a concrete, low-surface extension of existing code, not a new parser or a successful-body tee. The Buddy host's sessionless behavior and its POST-SSE invalidation handshake are source-confirmed. The exact accepted-delivery handoff is feasible through `ForwardingWriteResult` and `forwardResponses`, but it is not implemented or tested. No Tunnel Client source, tests, APK, Android runtime or production configuration were changed in this audit. HTTP readiness remains NOT_READY until implementation, targeted/race tests and physical-device validation pass.

Pinned sources:
- https://github.com/openai/tunnel-client/blob/v0.0.19/pkg/mcpclient/protocol_observation.go
- https://github.com/openai/tunnel-client/blob/v0.0.19/pkg/mcpclient/serialized_forwarding_transport.go
- https://github.com/openai/tunnel-client/blob/v0.0.19/pkg/mcpclient/protocol_observation_test.go
- https://github.com/openai/tunnel-client/blob/v0.0.19/pkg/dispatcher/fxmodule.go
- https://github.com/openai/tunnel-client/blob/v0.0.19/pkg/dispatcher/internal/processor.go
- https://github.com/openai/tunnel-client/blob/v0.0.19/pkg/mcpclient/forwarding_transport.go
- https://github.com/modelcontextprotocol/go-sdk/blob/v1.7.0/mcp/streamable.go
- https://github.com/odis78/general-baddy-MyAi/blob/feature/buddy-control-center-2.7.28-evidence-consolidation/app/src/main/java/app/buddy/assistant/McpServer.java


### Android health-validator compatibility audit (2026-12-25)

The Tunnel Client HTTP observer is not the only required change. The Buddy-side validator on the current candidate branch independently hardcodes the stdio evidence contract, so adding `same_endpoint` to Tunnel Client alone would still leave Buddy permanently NOT_READY.

Pinned candidate source: `app/src/main/java/app/buddy/assistant/RuntimeHealthProbe.java` (blob `f32436d2a7143632235b4e6e039f1236ba8e06e9`).

**1. Current validator explicitly rejects HTTP**

- `isMcpComponent` returns false immediately when `transport == "http-streamable"`.
- Its positive path then requires `transport == "stdio"`, `child_state == "running"`, `evidence == "same_child"`, and a non-empty `child_generation`.
- Those are correct requirements for the separate REA stdio channel, but they are not valid requirements for Buddy's sessionless HTTP endpoint.
- `isReaChannelReady` independently checks the REA channel as stdio/same-child. That contract must remain strict; do not weaken it to make the main HTTP channel pass.

**2. Current delivery freshness is temporal, not request-correlated**

`isRemoteSnapshotConnected` currently requires response-delivery status OK, accepted count at least one, valid `last_accepted` and `tools_list.observed_at`, then accepts when the global `last_accepted >= tools_list.observed_at`.

That blocks an old accepted upload from before the latest tools/list observation, but it does not prove that the accepted upload was the response to that tools/list request. An unrelated later tools/call or another command can satisfy the timestamp comparison. The existing `RuntimeHealthProbeDeliveryFreshnessTest` has only two timestamp-order tests (older accepted timestamp rejected, later accepted timestamp accepted); it has no test for an unrelated later accepted response.

**3. Required Buddy-side compatibility change**

Keep the current stdio path unchanged. Add a separate, strict HTTP branch for the main Buddy tunnel that requires:
- `transport == "http-streamable"` and `evidence == "same_endpoint"`;
- a non-empty opaque `endpoint_generation` (additive health field; never a session ID);
- valid initialize or server-discover receipt, plus a complete, non-partial, non-limited tools/list catalog with the expected tool count;
- per-receipt delivery confirmation from the new Tunnel Client observation handle, including a `delivered_at` timestamp that is not earlier than the source response's `observed_at`;
- the response-delivery component still healthy and accepted count positive as a separate delivery-pipeline health signal.

For HTTP, do not use the global `last_accepted` timestamp as a substitute for the per-receipt delivery confirmation. The Tunnel Client must set the per-receipt accepted flag/timestamp only after the exact `postTunnelResponse` for that same observation handle succeeds. A later unrelated upload must not make an unaccepted tools/list receipt ready.

If the endpoint generation changes, or any required receipt is missing, stale, limited, incomplete or unaccepted, the HTTP branch stays NOT_READY. Do not populate `child_state` or `child_generation` with invented process semantics. The existing stdio and REA validation remains exactly as strict as before.

**4. Focused Buddy validator tests**

Extend `RuntimeHealthProbeDeliveryFreshnessTest` and `RuntimeHealthProbeTest` with:
- valid HTTP `same_endpoint` evidence plus a matching per-receipt accepted flag and `delivered_at >= observed_at` succeeds;
- HTTP `same_endpoint` without endpoint generation, without delivery confirmation, or with delivery before observation fails;
- a later global `last_accepted` from an unrelated command does not make an unaccepted tools/list receipt pass;
- old endpoint generation, incomplete/partial/limited catalog, or wrong tool count fails;
- stdio `same_child` still passes its existing contract;
- REA `isReaChannelReady` continues to reject HTTP and require its current child generation.

**Audit conclusion:** the end-to-end change has two distinct implementation layers: (1) Tunnel Client's non-serializing HTTP observer and exact accepted-post receipt; (2) Buddy's explicit `same_endpoint` validator branch and per-receipt delivery check. Changing only one side is insufficient. No Android source or Tunnel Client source was changed in this audit; the finding is based on pinned source and existing tests. The approved 2.7.27 baseline remains untouched, and HTTP readiness remains NOT_READY.

Source references:
- https://github.com/odis78/general-baddy-MyAi/blob/feature/buddy-control-center-2.7.28-evidence-consolidation/app/src/main/java/app/buddy/assistant/RuntimeHealthProbe.java
- https://github.com/odis78/general-baddy-MyAi/blob/feature/buddy-control-center-2.7.28-evidence-consolidation/app/src/test/java/app/buddy/assistant/RuntimeHealthProbeDeliveryFreshnessTest.java
- https://github.com/openai/tunnel-client/blob/v0.0.19/pkg/healthstate/mcp.go



### Android readiness-consumer and JITI propagation audit (2026-12-25)

Inspected the complete candidate-branch call graph in `JitiRuntimeController.java` and the relevant validator methods/tests. This closes the next audit item: where the main HTTP MCP proof is consumed, whether it is isolated from REA, and whether a future transport-specific validator result reaches the actual JITI state machine.

**1. Main Buddy readiness has one central validator path, but several consumers**

The following paths all converge on the same three predicates:
- Cached READY reconciliation in `startProfile`: `isReady`, `isMcpDiscovered`, and `isRemoteConnected` are all rechecked before a persisted READY snapshot is trusted.
- Fresh process startup in `awaitReady`: the same live-health, MCP-discovery and remote-delivery gates are required before recording READY.
- Periodic/manual health reconciliation in `checkProfileState`: the same predicates determine RUNNING, NOT_READY or READY.
- `monitorCycle` calls `checkAllInternal`, which calls `checkProfileState`; it does not have a separate permissive Buddy readiness shortcut.

Therefore a future `same_endpoint` branch in `RuntimeHealthProbe.isMcpComponent` and exact per-receipt validation in `isRemoteSnapshotConnected` will flow through the normal start, cached-state, manual-check and monitor paths. There is no separate JITI path that currently upgrades HTTP startup-probe success directly to READY.

**2. REA remains separately guarded**

The optional REA channel is checked through `isReaChannelReady`, not through the main Buddy HTTP discovery predicate. Its current validator requires:
- channel `rea`;
- transport `stdio`;
- running child and non-empty child generation;
- initialize identity completeness;
- exactly 207 retained tools;
- a confirmed `tools/call` response belonging to the same child generation, with a recent accepted timestamp.

The controller uses this predicate when deciding whether to attach/reconcile REA and when reporting `rea-android` readiness. Keep this path unchanged. Do not let the new HTTP main-channel branch make REA accept HTTP, endpoint-generation-only evidence, or a global delivery timestamp.

**3. The global-delivery timestamp check is shared by Buddy's main profile, not by REA**

`isRemoteSnapshotConnected` is used by the main profile's `isRemoteConnected` path and is combined with `isMcpComponent` for the overall control-plane health gate. REA has its own request-response receipt check. This separation is useful: implement exact HTTP receipt semantics in the main profile validator without replacing or weakening REA's stricter same-child response correlation.

**4. Diagnostics are a consumer that must be updated alongside the validator**

`RuntimeHealthProbe.diagnostics` currently prints transport, child state/generation, evidence, initialize/server-discover state, tools completeness/count, startup probe, Control Plane polling, response-delivery status/count and global last-accepted time. It does not read or display an `endpoint_generation`, nor per-receipt `accepted`/`delivered_at` fields.

When the HTTP evidence schema is implemented, update diagnostics to show the endpoint generation in a short redacted form and the initialize/tools-list receipt delivery state separately. Otherwise a correctly accepted HTTP endpoint may still display `child=unknown/unknown`, hiding the relevant evidence, and operators will be unable to distinguish an unaccepted discovery receipt from a healthy global delivery pipeline. Do not display raw request IDs, session identifiers, tokens, or response payloads.

**5. Schema compatibility and fail-closed boundaries**

The health readers already require schema version 1 for the full control-plane snapshot and tolerate additive detail fields. The new HTTP fields can therefore be additive under schema version 1, provided their absence remains NOT_READY. Do not reinterpret legacy `same_child`, `child_generation`, or global `last_accepted` fields as HTTP evidence. Keep the existing stdio positive path intact and add an explicit transport-specific HTTP path.

**6. Test gaps and required regression coverage**

The current delivery-freshness test proves only timestamp ordering. Add tests at the snapshot-level helper boundary for:
- HTTP main Buddy accepted exact tools/list receipt succeeds;
- missing/mismatched endpoint generation and missing/unaccepted per-receipt delivery fail;
- unrelated later global `last_accepted` cannot satisfy the HTTP receipt;
- diagnostics distinguish HTTP endpoint evidence from child evidence without leaking opaque identifiers;
- stdio same-child path remains green;
- REA still rejects HTTP and continues requiring same-child `tools/call`.

The current `JitiRuntimeController` flow should also be covered by the existing predicate-level/cached-ready tests so the new HTTP result cannot bypass process-identity verification or the separate response-delivery health gate.

**Audit conclusion:** the JITI controller does not need a new parallel readiness state machine. The correct implementation seam is the existing central `RuntimeHealthProbe` predicates, plus its diagnostics projection and focused tests. Main Buddy HTTP and optional REA stdio are already separate at the controller level. No source, test, workflow, APK or device state was changed in this audit; this is static source analysis only. The 2.7.27 approved baseline remains untouched, and PR #25 remains draft.



### Tunnel Client health projection and response-delivery semantics audit (2026-12-25)

Inspected the pinned Tunnel Client v0.0.19 health-state types, component registration, HTTP health handler, protocol observer, dispatcher response path, and control-plane responder. This establishes exactly what the current health JSON proves and, just as importantly, what it does not prove.

**1. `/health/mcp` and `/health/response-delivery` are independent component snapshots**

- `pkg/mcpclient/fxmodule.go` registers one `ProtocolObservation` as the `mcp` runtime-health component.
- `pkg/controlplane/fx/fxmodule.go` separately registers `DeliveryHealth` as `response-delivery`.
- `pkg/runtimehealth/components.go` serves each component directly from its own provider snapshot. `GET /health/mcp` returns the MCP component; `GET /health/response-delivery` returns the delivery component. Neither endpoint triggers discovery or delivery.
- The aggregate `/health?details=true` copies both independent components into the schema-version-1 snapshot. Component payloads are bounded to 24 KiB (including envelope reserve); the aggregate is bounded to 64 KiB and may drop component details and mark them limited when the aggregate exceeds its cap.

This means Android must not infer a per-request relationship merely because both components are present in one aggregate health response. They are independently sampled snapshots, not a transaction or joined receipt.

**2. Current MCP health projection has no HTTP endpoint generation or delivery receipt**

Pinned `pkg/healthstate/mcp.go` exposes transport, child state/generation, evidence, initialize/server-discover receipts, tools/list names/count/completeness and startup-probe status. It has no endpoint-generation field and no per-receipt accepted/delivered timestamp.

Pinned `ProtocolObservation`:
- defaults to `evidence: same_child` only for stdio;
- sets non-stdio transport to `evidence: unsupported_transport` with reason `same_child_evidence_unavailable`;
- creates random child generation only when the stdio child starts;
- records initialize/server-discover/tools/list after successful physical write and matching decoded response;
- validates JSON-RPC response IDs in the stdio observation wrapper before calling the parser;
- keeps bounded names/cursors and invalidates catalog state on reinitialize, list-changed, bad cursor, stale revision, or child closure.

Its published `ObservedAt` means the protocol response was observed by the local tunnel process. It does not mean that the matching response was accepted by the Control Plane. The parser is passive and does not receive a delivery receipt.

**3. Global response-delivery health is deliberately aggregate**

Pinned `pkg/healthstate/operations.go` defines `DeliveryDetails` with aggregate counters and fields: in-progress, last accepted/completed/failure timestamps, disposition, failure category, HTTP status, attempts, retries, accepted, completed and terminal failures. It has no command request ID, JSON-RPC method, channel, response type, or link to an MCP observation token.

Pinned `pkg/controlplane/health.go` increments `Accepted` and updates `LastAccepted` whenever `DeliveryHealth.Finish` receives disposition `accepted`.

Pinned `TunnelServiceClient.PostResponse` assigns disposition `accepted` for HTTP 200 and calls `Finish` for every response payload type. The same responder handles:
- terminal JSON-RPC responses;
- JSON-RPC notifications/progress;
- notification acknowledgements;
- OAuth discovery responses;
- session-termination responses;
- locally generated terminal error responses.

HTTP 404 is reported as `already_fulfilled_or_unknown`, not accepted. A successful 200 upload is a successful upload, but the aggregate health record does not say which MCP command or protocol receipt it delivered.

**Consequence:** `accepted >= 1` and `last_accepted >= tools_list.observed_at` cannot establish that the exact tools/list response was delivered. A later unrelated notification, OAuth response, session-termination acknowledgement, or locally generated error can advance the global timestamp. This is a confirmed semantic limitation of the current health schema, not merely a missing Android condition.

**4. Dispatcher has the exact success boundary, but no receipt handoff yet**

In `pkg/dispatcher/internal/processor.go`:
- `conn.Write` returns `ForwardingWriteResult` with HTTP status/headers and timing only; there is no opaque observation handle.
- `forwardResponses` reads decoded messages, requires a valid terminal JSON-RPC response ID equal to the original request ID, encodes that exact response, then calls `postTunnelResponse`.
- Only after `postTunnelResponse` returns without error does the dispatcher mark the terminal response delivered and return success.
- Notifications are posted independently before the terminal response and can therefore advance aggregate delivery health without satisfying the terminal-response contract.
- Generated transport/protocol errors are also posted through the same responder and can advance aggregate accepted health if the Control Plane returns HTTP 200.

This confirms the minimal integration seam from the previous audit: keep the HTTP observation handle request-scoped from `conn.Write`, correlate it with the matching response in `forwardResponses`, and commit it only after that exact terminal response's `postTunnelResponse` succeeds. Do not infer this from `DeliveryHealth.LastAccepted`.

**5. Concurrency and health snapshot rules**

The existing observer protects its mutable state with a mutex and returns defensive copies from `Snapshot`. Health reads do not perform I/O or wait for fresh evidence. Any HTTP extension should preserve those properties.

However, the current stdio observer's token is tied to one child generation and catalog revision. It is not a suitable cross-request HTTP receipt by itself. The HTTP wrapper needs its own opaque per-write handle and endpoint observation epoch; concurrent HTTP requests must never share a mutable “current request” slot. The final health projection should remain bounded and privacy-limited, exposing only endpoint generation (or a safe digest), receipt method/state, source observation time, and exact delivery confirmation/time. Do not expose raw JSON-RPC IDs, HTTP session IDs, headers, tokens, bodies, or server payloads.

**6. Confirmed implementation contract**

The source audit confirms the following two independent signals must be joined only by the dispatcher-owned opaque receipt handle:
- protocol observation: exact decoded JSON-RPC response, matching request ID, valid parser result, current endpoint generation/revision;
- delivery confirmation: exact terminal response upload returned success from `PostResponse`.

A receipt must not be published as delivered if the response is a notification, a generated local error, an unrelated command, a mismatched response, an HTTP error, a canceled/expired post, or a stale endpoint generation. A complete paginated tools/list catalog is delivered only when every page response in that traversal has its own confirmed delivery.

**Audit conclusion:** the current health architecture is safely passive and bounded, but it exposes only aggregate Control Plane delivery health. It cannot represent request-correlated HTTP discovery acceptance. The exact dispatcher success boundary exists and is suitable for the missing handoff. No Tunnel Client source, tests, Android source, APK, device state, keys or runtime configuration were changed; this section is static source analysis only.

Pinned source references:
- https://github.com/openai/tunnel-client/blob/v0.0.19/pkg/healthstate/mcp.go
- https://github.com/openai/tunnel-client/blob/v0.0.19/pkg/healthstate/operations.go
- https://github.com/openai/tunnel-client/blob/v0.0.19/pkg/mcpclient/protocol_observation.go
- https://github.com/openai/tunnel-client/blob/v0.0.19/pkg/mcpclient/forwarding_transport.go
- https://github.com/openai/tunnel-client/blob/v0.0.19/pkg/mcpclient/forwarding_transport_impl.go
- https://github.com/openai/tunnel-client/blob/v0.0.19/pkg/dispatcher/internal/processor.go
- https://github.com/openai/tunnel-client/blob/v0.0.19/pkg/controlplane/health.go
- https://github.com/openai/tunnel-client/blob/v0.0.19/pkg/controlplane/internal/tunnel_service_client.go
- https://github.com/openai/tunnel-client/blob/v0.0.19/pkg/runtimehealth/components.go


### HTTP forwarding-connection lifecycle, correlation, retries and cancellation audit (2026-12-25)

Inspected the pinned Tunnel Client v0.0.19 processor and forwarding transport, plus the exact dependency version `github.com/modelcontextprotocol/go-sdk v1.7.0` and its `mcp/streamable.go` implementation.

**1. One dispatcher command creates one logical SDK connection**

- `processJsonRpcCommand` calls `channelCfg.transport.Connect(ctx)` for the individual polled JSON-RPC command, then performs that command's `conn.Write` and, for requests with IDs, `forwardResponses` on the returned connection.
- The SDK `StreamableClientTransport.Connect` allocates a fresh `streamableClientConn`, including its own incoming-message channel, cancellation context and session-ID state. It does not itself send an HTTP request.
- Thus separate polled commands, including a tools/list request arriving while a previous POST-SSE response is still open, receive separate logical SDK connections. The default HTTP client may reuse underlying TCP connections, but that is not reuse of the SDK MCP connection or a shared JSON-RPC response queue.
- The forwarding interface explicitly permits concurrent `Write` calls on one connection. The processor's ordinary command path, however, creates a connection per command. Do not infer a single global connection or use a package-global “current request” slot.

**2. The response is correlated by the dispatcher, not by HTTP arrival order**

- SDK v1.7.0 POST writes use the command context, decode the returned JSON or SSE messages, and enqueue decoded JSON-RPC messages on that logical connection's incoming channel.
- `forwardResponses` reads from that connection, validates that the terminal response has a valid ID equal to the original request ID, encodes that response, and posts it to the Control Plane.
- This is the safe correlation chain for a future receipt: per-command opaque handle returned with `ForwardingWriteResult` → same command's `forwardResponses` → exact matching terminal response → successful `postTunnelResponse`. A handle must never be recovered by looking up “latest request” or by matching timestamps.
- The current `ForwardingWriteResult` is a value local to the command path and survives into `forwardResponses`; extending it with an opaque, non-serialized handle is a viable bounded handoff. The current function call already passes its timing fields, so the handle can travel through the same explicit call boundary. No mutable global carrier is needed.

**3. HTTP must remain non-serialized**

- Buddy's host can return a POST response as SSE for a tools-changed notification, then wait for a subsequent tools/list command before emitting the original POST's terminal response.
- That subsequent tools/list is a separate dispatcher command and therefore a separate SDK connection/HTTP POST. It must be allowed to execute while the first command's `forwardResponses` is waiting.
- Wrapping the main HTTP transport in `NewSerializedForwardingTransport` would impose a shared lifecycle slot and can block the follow-up tools/list until the first response finishes, defeating the host's wait-for-refresh behavior. Keep the serialization/deadline-retirement wrappers limited to the shared stdio cases that require them. This is an architectural constraint, not a tuning preference.

**4. OAuth retry and HTTP redirects are distinct attempt layers**

- SDK v1.7.0 performs an explicit second POST after a 401/403 only when an OAuth handler successfully completes `Authorize`. The two POSTs belong to one logical SDK `Write`; only the final successful SDK outcome can be considered a candidate observation.
- The SDK's `http.Client.Do` also follows the configured client's redirect policy. Redirect hops are lower-level HTTP attempts, not independent MCP commands. The standard Go client policy may change POST to GET for 301/302/303, while 307/308 can preserve method/body when replayable; therefore a redirect chain must not be interpreted as a second discovery request. The receipt must be based on the final SDK-decoded response and exact JSON-RPC ID, not on an intermediate RoundTripper callback.
- The Tunnel Client's `HeaderCarrier` captures status/headers/body at the RoundTripper layer. A future observer must scope attempt state so an earlier 401/redirect response cannot leak into the final result. This remains especially important for the separate bounded non-success-body preservation path. Successful-body teeing is still unnecessary because the SDK already decodes the final response and exposes the JSON-RPC message through `Read`.

**5. Cancellation and expiry**

- The SDK creates its connection-lifetime context from a detached copy of `Connect`'s context for background SSE handling. This does not detach the command's POST: each POST request is constructed with the `Write(ctx, ...)` context, and dispatcher response reading is bounded by the command/connection TTL context.
- A cancelled/deadline-expired POST can fail before a decoded terminal response exists; a cancellation during OAuth authorization is explicitly detected by the SDK and fails the logical connection. A later `Read` timeout, malformed response, mismatched ID, or failed Control Plane post also cannot confirm a receipt.
- A candidate handle therefore needs a finite request lifecycle and one-way terminal states (pending → delivered, or invalidated/expired). It must be invalidated on context cancellation, Write failure, no matching terminal response, TTL expiry, failed/cancelled post, connection teardown, or endpoint-generation replacement. No delayed response or later unrelated command may revive it.
- `forwardResponses` can post a locally generated terminal error after read/parse failure. That successful error upload is not delivery of the original discovery response and must not commit the discovery receipt.

**6. Updated implementation seam**

The earlier proposed architecture remains valid, with this lifecycle refinement:
1. Create a stable endpoint-generation value per active HTTP forwarding-transport instance, invalidated on rebuild/detach.
2. On each successful logical discovery `Write`, return a bounded opaque handle tied to that endpoint generation and the exact request identity. Do not publish delivery yet.
3. Keep the handle in the command's local `ForwardingWriteResult` and pass it explicitly into `forwardResponses`.
4. Only after `forwardResponses` validates the matching terminal JSON-RPC response and `postTunnelResponse` returns success, confirm that handle. For paginated tools/list, confirm each page independently and publish complete only after the terminal page is also confirmed.
5. Invalidate rather than confirm on every error/cancellation/expiry path. Do not serialize HTTP; do not attach HTTP evidence to stdio child-generation semantics; do not use aggregate `LastAccepted` as proof.

**Audit conclusion:** the processor and SDK provide a clean request-local handoff without redesigning connection ownership. The main risks are cross-request mutable state, accidental HTTP serialization, and attempt-level status leakage. The precise terminal-response and successful-post boundary is available for a future implementation. This audit changed documentation only; no Tunnel Client source, tests, Android source, workflow, APK, device state, keys or runtime configuration were changed. No tests were run for this documentation-only update.

Pinned source references:
- https://github.com/openai/tunnel-client/blob/v0.0.19/pkg/dispatcher/internal/processor.go
- https://github.com/openai/tunnel-client/blob/v0.0.19/pkg/mcpclient/forwarding_transport.go
- https://github.com/openai/tunnel-client/blob/v0.0.19/pkg/mcpclient/forwarding_transport_impl.go
- https://github.com/openai/tunnel-client/blob/v0.0.19/pkg/dispatcher/fxmodule.go
- https://github.com/modelcontextprotocol/go-sdk/blob/v1.7.0/mcp/streamable.go
- https://github.com/openai/tunnel-client/blob/v0.0.19/go.mod


### HTTP catalog invalidation races and transport-generation ownership audit (2026-12-25)

Inspected the pinned v0.0.19 dispatcher assembly and request path, the current `ProtocolObservation` locking/revision rules, the HTTP forwarding wrapper, and the stdio serialization wrapper. This pass focused on interleavings rather than adding another proposed component.

**1. Endpoint generation belongs to the long-lived transport instance, not a per-command connection**

- `newProcessorChannelBindings` constructs one `ForwardingTransport` wrapper for each configured channel during runtime assembly. The dispatcher then calls that wrapper's `Connect(ctx)` for every individual polled command.
- For the SDK Streamable HTTP transport, each `Connect` returns a new logical `streamableClientConn`; the dispatcher later closes that request's connection after its response lifecycle. This is normal per-command cleanup, not a runtime endpoint replacement.
- Therefore an HTTP endpoint-generation token must be created once for the active main-channel forwarding-transport instance and remain stable across its per-command `Connect`/`Close` cycles. It must change only when that transport/runtime instance is detached, rebuilt, or replaced. Incrementing it on every `Connect` or invalidating it on every connection `Close` would erase valid evidence after every ordinary command.
- The generation owner should be explicit and separate from SDK session IDs, per-request handles, physical TCP connections, and child-process generations. The current health contract must not label it `child_generation` or claim a persistent MCP session.

**2. Existing catalog revision fencing provides a useful race-safe foundation**

`ProtocolObservation` already protects its catalog state with one mutex and a monotonically increasing `catalogRevision`. Each stdio discovery token captures generation, initialize epoch, server-discover epoch and catalog revision. Response publication rechecks those values while holding the mutex. `notifications/tools/list_changed` advances the revision and clears the active catalog.

For the future HTTP observer, the equivalent revision fence must be retained, but the token also needs the HTTP endpoint-generation and request-local delivery handle. The relevant interleavings are:

| Interleaving | Required result |
|---|---|
| list_changed observed before a new tools/list request is written | New request captures the new catalog revision and may proceed. |
| list_changed observed after request write but before response parsing/publication | Old request token is stale; response cannot publish. |
| list_changed observed while a response is being parsed outside the lock | Publication rechecks revision under the lock and rejects the stale result. |
| list_changed observed after a page is published but before health is read | Notification advances revision and marks the catalog partial/incomplete before the next snapshot. |
| Endpoint transport is replaced while a response or Control Plane post is outstanding | Endpoint-generation mismatch rejects both staging and final delivery confirmation. |
| An old page's Control Plane post completes after a newer catalog has started | Its handle cannot commit into the newer revision; it is discarded as stale. |

The parse step should remain outside the observer mutex because JSON parsing is bounded but non-trivial. All final state changes and generation/revision checks must occur inside the mutex. Never hold the observer lock across network I/O or Control Plane posting.

**3. Concurrent catalog requests fail closed, but need explicit policy**

- Two concurrent first-page `tools/list` requests each attempt to start a catalog traversal. The existing revision model naturally makes the earlier token stale when the later traversal advances the revision. This is safe against mixing two catalogs, but can discard a valid earlier result. HTTP implementation should document this as “latest accepted traversal wins” or deliberately reject overlapping discovery attempts; it must not merge pages from both traversals.
- A continuation page is valid only after the prior page's cursor has been accepted into the active traversal. A continuation request that races ahead of its predecessor, uses a cursor from another traversal, or arrives after list_changed must not be stitched into the current catalog.
- A complete tools/list traversal requires every page's exact response to be parsed, its matching Control Plane response post to succeed, and its revision/endpoint generation to remain current. Page 1 delivery alone is not a complete catalog.
- Cursor hashes remain suitable for health projection; raw cursors and request IDs must not be exposed.

**4. POST-SSE ordering and readiness visibility**

- The Buddy host's tools-changed POST-SSE path emits `notifications/tools/list_changed` before it waits for the subsequent `tools/list` command and before it emits the original request's terminal response.
- The SDK decodes SSE events in stream order and places them on that command's private incoming channel. The dispatcher consumes them in order in `forwardResponses`. The observer must process list_changed at the moment it is read, before any subsequent response publication can use the old catalog revision.
- The notification should invalidate local catalog evidence immediately on observation, independently of whether forwarding the notification to the Control Plane succeeds. Delivery of a notification and observation of a notification are separate facts.
- There is an unavoidable interval before the client has actually read the notification from the network. A health snapshot taken before local observation cannot know about an event still in flight. Once observed, invalidation must be immediate and monotonic; no old response or late post may restore the invalidated catalog.

**5. Request-local handle state machine and bounded retention**

A future handle should have a small one-way state machine:
- `pending`: request accepted for observation, exact response not yet delivered;
- `staged`: exact matching response decoded and parsed, awaiting successful Control Plane post;
- `delivered`: exact response post succeeded and the captured endpoint/catalog revision is still current;
- `invalidated`: any error, timeout, cancellation, mismatch, stale revision, endpoint replacement, or failed post.

The transition to `delivered` must be a compare-and-set-like operation under the observer lock that verifies the handle is still pending/staged, the endpoint generation matches, and the catalog revision/epoch matches. A second confirmation, late confirmation, or confirmation after invalidation is a no-op. Handles must be bounded by active command lifetimes and removed/retired on terminal state; no unbounded history map is justified. Health retains only the bounded current receipt projection, not the opaque handles.

**6. Additional audit finding: local observation and remote delivery must be separate stages**

Current stdio `ProtocolObservation.response` publishes as soon as the decoded response is read. That is appropriate for the existing same-child evidence contract, but it is insufficient for the proposed HTTP contract. HTTP must not expose a successful initialize/tools-list receipt as delivered at parse time. Parsing should create only a bounded candidate; successful terminal post should promote it. The health projection should keep source `observed_at` separate from `delivered_at`, and only expose accepted/delivered state after promotion.

This is also why a locally generated terminal error post, progress notification post, notification acknowledgement, or successful post for an unrelated command cannot satisfy an HTTP discovery receipt.

**Audit conclusion:** transport generation must outlive individual HTTP command connections; catalog revision fencing must survive the transition from stdio-only observation to HTTP; and list_changed invalidation must happen on local observation, not after remote notification delivery. These are required race-safety conditions before implementation. This update changed documentation only. No source, tests, workflows, APK, device state, keys or runtime configuration were changed. No tests were run for this documentation-only update.

Additional pinned source references:
- https://github.com/openai/tunnel-client/blob/v0.0.19/pkg/dispatcher/fxmodule.go
- https://github.com/openai/tunnel-client/blob/v0.0.19/pkg/dispatcher/internal/processor.go
- https://github.com/openai/tunnel-client/blob/v0.0.19/pkg/mcpclient/protocol_observation.go
- https://github.com/openai/tunnel-client/blob/v0.0.19/pkg/mcpclient/forwarding_transport_impl.go
- https://github.com/openai/tunnel-client/blob/v0.0.19/pkg/mcpclient/serialized_forwarding_transport.go


### Existing observer race-test coverage and HTTP-specific regression gaps (2026-12-25)

Inspected the pinned v0.0.19 `pkg/mcpclient/protocol_observation_test.go`. Existing tests already provide useful primitives and should be extended rather than replaced:

- `TestProtocolObservationConcurrentInvalidationAndSnapshot` exercises concurrent catalog publication/snapshot copying while the child is closed.
- `TestProtocolObservationStaleCatalogPublication` covers first-page replacement, tools/list_changed, invalid cursor, reinitialize, and child replacement fencing.
- `TestProtocolObservationServerDiscoverStaleResponses` covers newer discovery attempts, legacy initialize superseding modern discovery, and replacement-child fencing.
- `TestProtocolObservationModernCatalogPaginationAndInvalidation` covers cursor pagination, tools/list_changed invalidation, recovery, and privacy of raw cursor values.
- `TestStdioProtocolObservationConcurrentReadBeforeWriteReturns` covers a response being read before the physical write wrapper returns.
- These tests are valuable evidence that the existing observer's revision/epoch pattern is deliberate. They do **not** prove the new HTTP accepted-delivery contract because the observer is currently attached only to stdio and publishes on response observation.

**Required additional HTTP observer tests before implementation can be considered complete**

1. Endpoint-generation ownership:
   - same transport instance across multiple per-command `Connect`/`Close` cycles retains one endpoint generation;
   - runtime transport rebuild changes generation and invalidates all pending/staged receipts;
   - late close from an older per-command connection cannot invalidate the active transport generation.

2. Exact delivery promotion:
   - parsed initialize/tools/list response remains staged and health is NOT_READY before Control Plane post success;
   - matching response ID plus successful post promotes exactly that handle;
   - unrelated command post, notification post, notification acknowledgement, generated terminal error post, and OAuth/session-termination post do not promote it;
   - failed post, timeout, cancellation, or failed `Write` leaves no delivered receipt;
   - duplicate confirmation and late confirmation are idempotent no-ops.

3. Revision and generation races:
   - list_changed between request write and response parse;
   - list_changed between response parse and Control Plane post;
   - list_changed between post start and post completion;
   - old response/post completing after a new first-page traversal begins;
   - endpoint replacement while response is staged or being posted;
   - concurrent first-page requests and out-of-order continuation pages never combine names or cursors across traversals.

4. POST-SSE concurrency:
   - first request emits tools/list_changed and remains open;
   - next polled tools/list proceeds on its own logical SDK connection without waiting for the first command's terminal response;
   - old request's terminal response arriving after catalog revision changes cannot overwrite the new traversal;
   - notification observation invalidates immediately even if notification delivery to Control Plane fails.

5. Attempt and cancellation behavior:
   - 401/403 OAuth challenge followed by successful authorized retry yields one final candidate, not two;
   - OAuth authorization cancellation invalidates candidate;
   - 301/302/303/307/308 redirects cannot promote intermediate attempt data;
   - a transport error after an intermediate non-success response cannot reuse stale captured body/status as a valid MCP receipt;
   - a late HTTP/SSE response after TTL expiry cannot revive a retired handle.

6. Health projection and Android compatibility:
   - HTTP receipt exposes only bounded endpoint-generation digest, method/state, source observed_at, accepted flag and delivered_at;
   - no raw JSON-RPC ID, opaque handle, cursor, session ID, headers, token, body or server payload appears in health;
   - absent fields, old schema snapshots, stale generations, partial/limited catalogs, and unaccepted pages remain NOT_READY;
   - stdio same_child and REA stdio checks retain their existing semantics and regression tests.

**Audit conclusion:** the current observer already tests important epoch/revision races, but HTTP introduces a second commit boundary (remote response delivery) that those tests cannot cover. The test plan must exercise both invalidation before publication and invalidation after staging but before delivery confirmation. This is a coverage plan derived from source inspection, not a claim that these HTTP tests exist or have been run.

Pinned test source:
- https://github.com/openai/tunnel-client/blob/v0.0.19/pkg/mcpclient/protocol_observation_test.go


### Android health-validator boundary, aggregate snapshots and READY promotion audit (2026-12-25)

Inspected the candidate branch's `RuntimeHealthProbe.java`, both health-probe test classes, and the `JitiRuntimeController` startup, cached-READY, periodic-check and monitor paths. This pass focused on whether a future HTTP receipt contract can be consumed without combining unrelated evidence or briefly promoting a partial snapshot.

**1. Current Android behavior is fail-closed for HTTP, but the future HTTP path is not implemented**

- `isMcpComponent` rejects `transport=http-streamable` before evaluating initialize, tools/list or startup-probe fields. Therefore the current Buddy HTTP channel cannot become MCP-discovered or remote-connected through the existing validator.
- `isControlPlaneSnapshotPolling` requires root `schema_version=1`, `live=true`, `ready=true`, a valid MCP component, and a healthy/recent Control Plane polling component. Since it delegates to `isMcpComponent`, it also currently rejects HTTP.
- The current HTTP `unsupported_transport` diagnostic is intentionally narrower: it identifies the explicit unsupported transport/evidence pair. Missing or malformed HTTP evidence remains NOT_READY through the ordinary predicate; it must not be interpreted as a positive startup result.
- The stdio contract remains strict: running child, `same_child`, non-empty `child_generation`, successful initialize or modern server-discover, and complete non-partial/non-limited tools/list with a retained name array matching the retained count and expected count (when configured).

**2. The current delivery freshness comparison is not request correlation**

The existing `isRemoteSnapshotConnected` requires response-delivery status OK and aggregate `accepted >= 1`, then accepts when global `last_accepted >= tools_list.observed_at`. That comparison blocks an accepted timestamp older than the current discovery timestamp, but it does not prove that the accepted upload was the terminal response for that tools/list request. A later accepted notification, progress/acknowledgement, unrelated command response, OAuth/session response, or locally generated error can advance the aggregate timestamp. The current two delivery-freshness tests cover only older-versus-newer timestamps; they do not cover a later unrelated accepted response. This is a confirmed semantic gap, not merely missing test coverage.

**3. Aggregate health is not an atomic cross-component event snapshot**

The Tunnel Client health endpoint projects MCP, Control Plane and response-delivery as separate component snapshots. The aggregate response is assembled from those independent providers; it does not join their underlying request events. Consequently:
- Do not infer request correlation because MCP and response-delivery appear under the same root JSON object.
- For future HTTP readiness, all protocol-receipt fields needed to prove one discovery result must be contained in the single MCP component snapshot: transport, `same_endpoint`, endpoint generation, initialize/server-discover evidence, complete tools/list traversal, and per-receipt delivery confirmation/timestamp.
- The separate response-delivery component remains a pipeline-health signal only (for example status OK and no delivery backlog/failure condition required by policy). Its aggregate `accepted` counter or `last_accepted` timestamp must never substitute for the per-receipt accepted flag.
- A missing, limited, truncated, partial or malformed MCP component must fail closed even if the root aggregate says `ready=true`. Root readiness is necessary context, not a substitute for the component-specific contract.

**4. Required HTTP validator branch and fail-closed schema rules**

When the Tunnel Client implementation eventually emits the HTTP observer contract, Android should add a distinct HTTP branch rather than weakening the stdio predicate:
- Require root schema version 1, `live=true`, the expected MCP component identity, MCP status OK/state discovered, and component `limited=false`.
- Require `transport=http-streamable`, `evidence=same_endpoint`, and a non-empty opaque `endpoint_generation`. Never require or fabricate `child_state` or `child_generation` for HTTP.
- Require successful initialize or server-discover evidence and a complete tools/list with `partial=false`, `limited=false`, a names array whose length equals retained count, and no duplicate names. Do not impose a brittle single total count: the audited Buddy catalog contains 47 required base tools plus 8 known optional tools (`ToolCatalogTest` asserts 55 total / 47 base / 8 optional). Validate the live names against that canonical catalog: all 47 base names must be present, optional names may be absent or present, and unknown extras must be rejected. This is stronger than the current `expectedTools=0` count-only shortcut and remains stable when optional browser tools are enabled. Keep the separate REA channel's exact 207-tool contract unchanged.
- Require a current per-receipt delivery confirmation in the MCP component itself: `accepted=true`, `delivered_at` valid and recent, `observed_at` valid, and `delivered_at >= observed_at`; require that the receipt belongs to the current endpoint generation and the current complete tools/list traversal. A future implementation may use an explicit receipt state/method field, but it must not expose raw JSON-RPC IDs, opaque handles, HTTP session identifiers, cursors, headers, tokens or bodies.
- Require the independent Control Plane polling and response-delivery pipeline health checks as separate operational gates, without using their aggregate timestamps as protocol proof.
- Missing fields, unknown evidence values, old schema payloads without the new receipt fields, endpoint-generation mismatch, stale/future-invalid timestamps, incomplete pagination, partial/limited data, count mismatch, or unconfirmed receipt all remain NOT_READY. Additive unknown fields may be ignored; absence of required new fields must not fall back to legacy timestamp semantics.
- Keep the REA channel validator unchanged: REA remains stdio, same-child, exact 207-tool catalog and same-child accepted tools/call evidence. The HTTP main-channel extension must not weaken or generalize the REA contract.

**5. Snapshot read sequencing and controller consumers**

- `checkProfileState` checks process identity, then `/readyz`, `/health/mcp`, and `/health?details=true` through separate reads. `startProfile`'s cached-READY reconciliation similarly checks live process identity/readiness and separately calls MCP discovery and remote connectivity.
- The separate MCP discovery read is not itself sufficient for READY: `isRemoteConnected` independently validates the MCP component again inside its own aggregate snapshot before checking Control Plane and delivery. Thus the current sequence does not rely solely on a potentially older standalone MCP read. The `/readyz` read is a separate process-liveness signal, not protocol evidence.
- `awaitReady` also requires the live process to remain alive and both MCP discovery and remote connectivity predicates to pass before recording READY. Periodic `checkAllInternal` re-evaluates the profile; `monitorCycle` only considers recovery after that check and does not skip a failed profile into READY.
- Do not add a synthetic global snapshot ID merely to correlate independent component providers. It would not create event-level correlation. The required per-request delivery proof belongs inside the MCP observer's own snapshot, while process readiness and Control Plane health remain separate gates.
- Diagnostics currently display transport, child identity, initialize/server-discover, tools count/completeness, startup probe, Control Plane status, aggregate delivery count/time, queue and dispatcher. They do not display HTTP endpoint generation or per-receipt delivery state. Add redacted endpoint-generation prefix and receipt state/timestamps only when the source contract exists; never log raw IDs or handles.

**6. Required Android regression matrix before enabling HTTP READY**

1. Valid HTTP `same_endpoint` receipt with current endpoint generation, exact positive catalog count, complete tools/list and recent `delivered_at >= observed_at` passes.
2. Missing endpoint generation, receipt, accepted flag, observed/delivered timestamp, wrong evidence, old schema, limited root/component, partial list, incomplete pagination or wrong tool count fails.
3. An aggregate `last_accepted` later than tools/list observation, while the per-receipt flag is absent/false or receipt is for another method, fails.
4. An endpoint-generation change invalidates prior receipts; a stale receipt cannot restore READY.
5. A separately healthy Control Plane and response-delivery aggregate cannot make an unconfirmed MCP receipt READY.
6. Existing stdio/same-child tests continue to pass unchanged; REA rejects HTTP and still requires its exact 207-tool/same-child tools/call contract.
7. Cached READY reconciliation, fresh `awaitReady`, periodic `checkProfileState` and monitor-driven checks all exercise the same HTTP predicate and cannot preserve a cached READY when the live receipt becomes missing, stale or invalidated.

**Audit conclusion:** the present Android validator is correctly fail-closed for HTTP and its controller consumers re-check remote connectivity before retaining READY. The unresolved weakness is the legacy stdio/global-delivery timestamp comparison, which is not request-correlated, plus the absence of the future HTTP receipt validator and exact positive catalog-count policy. The aggregate JSON envelope must not be mistaken for an atomic event join. This pass changed documentation only; no source, tests, workflow, APK, device state, keys or runtime configuration were changed. No tests were run for this documentation-only update.


### Tunnel Client runtime patcher and bundled Go regression tests audit (2026-12-25)

Inspected the candidate branch's `scripts/patch_tunnel_client_runtime.py` and every bundled Go test/source file installed by that patcher. This was a source-reading audit only; the patcher was not executed and no Tunnel Client checkout was modified.

**1. The current patcher does not implement the Buddy main-channel HTTP observer**

The patcher currently installs:
- process dumpability hardening and its Linux tests;
- a FIFO-backed file-secret reference test;
- a separate `REAChannelObservation` for the REA stdio channel;
- optional Control Plane delivery-disposition reporting, used only for the validated REA JSON-RPC response path;
- tests for the above.

It does **not** install or construct an HTTP observer for Buddy's canonical `main` channel. It does not add endpoint-generation ownership, per-write observation handles, staged HTTP discovery receipts, per-page tools/list delivery confirmation, or HTTP health projection fields such as `same_endpoint`, `endpoint_generation`, `delivered_at` and per-receipt `accepted`. Therefore the Android HTTP readiness design documented above is still a future implementation, not a feature already delivered by this patcher.

**2. The existing delivery-disposition extension is specifically REA-scoped**

- The optional `DeliveryDispositionResponder` preserves the legacy `Responder` interface and makes one logical HTTP POST; the compatibility wrapper delegates to the disposition-aware method rather than posting twice.
- The dispatcher selects this optional interface only for channel `rea` and `ResponseTypeJSONRPCResponse`; other channels and notification acknowledgements retain the legacy path.
- The serialized REA connection records accepted delivery only when method is `tools/call`, request and response JSON-RPC IDs are both valid and equal, the HTTP response is successful, the JSON-RPC response has no protocol error, and the Control Plane disposition is explicitly Accepted.
- The REA observation then requires the accepted receipt to belong to the current running child generation and remain within its ten-minute freshness window. Its health projection suppresses raw tool names and exposes only bounded request/response evidence.
- This is a useful precedent for generation-bound delivery evidence, but it is not reusable as-is for Buddy HTTP: REA uses a serialized stdio child and one accepted `tools/call`, while Buddy HTTP requires concurrent per-request handles and a fully delivered paginated `tools/list` traversal.

**3. Important limits in the bundled REA tests**

The bundled tests cover independent REA observer construction, no implicit READY, transport rejection, accepted versus failed/wrong-method delivery, matching versus mismatched JSON-RPC IDs, child-generation changes, and raw-name suppression. The disposition tests cover HTTP 200 versus 404 classification, exactly one POST, compatibility-wrapper behavior, and keeping non-REA/ack paths on the legacy responder.

They do not establish the Buddy HTTP observer contract. In particular, they do not cover:
- two concurrent HTTP discovery requests or out-of-order page responses;
- endpoint replacement while a response is being parsed or uploaded;
- `notifications/tools/list_changed` invalidation racing with a pending page or completed upload;
- cursor-chain mixing, duplicate/late confirmation, or pagination where only some pages were accepted;
- cancellation, command TTL expiry, OAuth retry and redirect attempt isolation for an HTTP receipt;
- a stale aggregate `last_accepted` being rejected when a later unrelated notification/acknowledgement is uploaded;
- Android parsing of the new HTTP receipt fields and fail-closed behavior on missing/limited data.

The REA observation tests also do not directly exercise its ten-minute freshness boundary or concurrent generation-transition/receipt-recording interleaving. The implementation compares the stored generation with the current generation again during snapshot, which is an important guard, but a focused race test is still warranted for the REA path.

**4. Patcher safety and idempotency observations**

- The patcher uses exact source anchors and refuses unexpected source shapes, which is safer than blind textual replacement.
- Installed source files are copied only when absent or byte-identical; conflicting destinations are rejected. This avoids silently overwriting local modifications.
- Some patch stages are independently idempotent, but the `TunnelServiceClient` stage uses the presence of the string `PostResponseWithDisposition(` as its skip condition. That is a coarse partial-install sentinel: if a checkout contains that symbol but lacks one of the intended companion edits, this stage will skip repair rather than verify the complete transformed structure. Treat a failed/partial patch as requiring a clean disposable checkout and full post-patch diff/test validation, not an automatic rerun that assumes repair.
- The patcher writes source files in place and has no transactional rollback. Its safety depends on running against the exact pinned disposable checkout, checking the pre/post diff, and discarding the checkout if any stage fails. It must not be run against the user's active REA source tree or any production runtime checkout.

**5. Required next implementation boundary**

The next Tunnel Client implementation unit is a separate, non-serializing HTTP observer for the Buddy main channel. It should reuse the existing bounded `ProtocolObservation` parser but add request-scoped opaque handles and a stable endpoint generation. A receipt must remain staged until the dispatcher posts the exact matching terminal JSON-RPC response successfully; every tools/list page in the active cursor traversal must independently receive confirmation. A locally observed `tools/list_changed`, endpoint rebuild, cancellation, timeout, failed post, mismatched response or stale traversal must invalidate the relevant pending receipt. Do not route Buddy HTTP through the REA stdio wrapper and do not use the aggregate delivery timestamp as a substitute.

**Audit conclusion:** the current patcher advances process hardening and REA stdio delivery evidence, but it does not yet bridge Buddy's main HTTP MCP discovery to exact Control Plane delivery. The earlier HTTP observer design remains unimplemented. This pass changed documentation only; no source, tests, patcher execution, Tunnel Client checkout, APK, device state, keys or runtime configuration were changed. No tests were run in this documentation-only pass.


### Exact Tunnel Client HTTP observer integration seam audit (2026-12-25)

Inspected the pinned upstream Tunnel Client v0.0.19 interfaces and dispatcher call path directly:
- `pkg/mcpclient/forwarding_transport.go` (blob `f8e031c26a954bf8215143baf018e2a66f0d7aa6`)
- `pkg/mcpclient/forwarding_transport_impl.go` (blob `2eebd1760bc94e2f1485f019ce8585738a95cf1e`)
- `pkg/mcpclient/serialized_forwarding_transport.go` (blob `6ecfba1a9fd35da4b050c30b40b9f2e3169a9a43`)
- `pkg/dispatcher/internal/processor.go` (blob `0f4a5e0274883ece9d54e098404fdb749d587460`)
- `pkg/dispatcher/fxmodule.go` (blob `da50670546f806b1bf5204b0f0472cd91dac130e`)
- `pkg/mcpclient/fxmodule.go` (pinned v0.0.19 source).

This is a read-only source audit. No upstream or candidate source was edited, no patcher was run, and no tests were executed.

**1. The narrow request-scoped seam already exists**

- `ForwardingTransport.Connect(ctx)` returns one `ForwardingConnection` for the logical command. In `processJsonRpcCommand`, the dispatcher calls `Connect(ctx)`, then exactly one `conn.Write(ctx, headers, req)`; the resulting `ForwardingWriteResult` is retained in that command's stack frame.
- `ForwardingWriteResult` currently contains HTTP status/headers, preserved MCP error, and write start/completion times. It has no observation handle.
- After a successful non-notification write, `processJsonRpcCommand` passes the same connection to `forwardResponses`, along with the original command and write start time. This is the clean request-local handoff. A handle can be added to the result or exposed through a narrow optional interface, then passed as an explicit additional argument to `forwardResponses`. Avoid a package-global map keyed by request ID or a "last observed request" field.
- `forwardResponses` reads decoded messages from that same connection. It forwards notifications separately, requires the terminal `jsonrpc.Response` to have a valid ID equal to the original request ID, encodes that exact response, and calls `postTunnelResponse`. Only after that call returns without error does it set `terminalResponseDelivered=true` and return successful delivery.
- Therefore the correct promotion point is immediately after the successful `postTunnelResponse` for that validated terminal response. The observer confirmation must receive the request-local handle and the exact terminal response context. A successful POST of a notification, notification acknowledgement, generated transport/protocol error, OAuth response or session-termination response is not a discovery receipt.

**2. Important early-return paths must invalidate, not confirm**

The same processor has several paths before the normal terminal response:
- failed `Connect`, failed `Write`, non-success HTTP status and locally preserved MCP error;
- notification requests, which receive an acknowledgement without waiting for a JSON-RPC response;
- response read error, EOF, nil message, non-response message, invalid/mismatched response ID, encoding failure;
- terminal locally generated error response after a read/protocol failure;
- failed or expired Control Plane post, cancellation and connection TTL expiry.

None of these paths may promote an initialize/tools/list observation to delivered. The observer handle needs an explicit bounded terminal state (for example pending/staged/delivered/invalidated/expired), and all exits that do not reach the exact matching terminal-response post-success must leave it unconfirmed or invalidate it. In particular, do not treat `PreservedError` or the generated error-response upload as successful protocol discovery.

**3. HTTP and stdio transport assembly are already deliberately distinct**

- `newProcessorChannelBindings` starts with `NewForwardingTransport(binding.Transport)`.
- The stdio branch wraps it in `NewStdioForwardingTransportWithOptions`; only canonical main stdio receives `ObserveStdioForwardingTransport`.
- Harpoon receives its own serialized wrapper.
- Canonical main HTTP currently remains the plain non-serialized `ForwardingTransport`. This is required for Buddy's POST-SSE behavior: a tools/list_changed notification may be delivered while the first POST remains open and the server waits for a subsequent tools/list request. Do not apply a serialized lifecycle wrapper to main HTTP.
- The HTTP observer should be attached during channel binding/runtime assembly to the canonical main HTTP transport only, with one stable endpoint-generation owner per long-lived wrapper. Per-command `Connect`/connection `Close` must not create or retire endpoint generations.

**4. API compatibility and minimal implementation shape**

The current `ForwardingWriteResult` is a public struct and `ForwardingConnection` is an interface. Adding a field to the result is source-compatible for keyed literals but can break unkeyed composite literals in downstream packages; changing the required methods of `ForwardingConnection` would break every implementation. Before choosing the API shape, search all repository call sites and tests for unkeyed literals and alternate connection implementations.

Preferred low-coupling design:
1. Add an opaque, unexported-to-consumers observation handle field to `ForwardingWriteResult` (or an exported opaque interface with no inspectable payload), created by the HTTP observer for a discovery request.
2. Keep the existing `ForwardingConnection` method set unchanged. Add an optional observer/confirmation interface implemented by the HTTP wrapper or its connection; dispatcher uses a type assertion and no-op fallback for transports without it.
3. Pass the handle explicitly from `writeResult` into `forwardResponses`. Do not retrieve it from mutable connection-global state because concurrent requests may share the same long-lived transport.
4. Stage parsed protocol evidence in the observer when the matching response is read; confirm only after the dispatcher successfully posts the exact terminal response. Keep endpoint generation and catalog revision fencing inside the observer.
5. Keep notification observation immediate: a locally read `notifications/tools/list_changed` invalidates the catalog even if forwarding that notification to the Control Plane later fails.
6. Do not use the stdio serialized wrapper or alter the existing REA observer.

A field addition is likely the smallest data path, but it is not automatically binary/source compatibility safe for external unkeyed struct literals. A private internal carrier or optional interface can avoid changing the public struct if repository-wide call-site review shows a clean route. This compatibility question is now an explicit pre-implementation check, not an assumption.

**5. Required focused tests at the seam**

- Dispatcher test: a successful matching terminal response post confirms exactly once; a failed post does not.
- Dispatcher negative tests: notification ACK, preserved MCP error, generated terminal error, mismatched response ID, read failure, TTL/cancellation and unrelated later post never confirm.
- Concurrency test: two HTTP commands on the same long-lived transport retain distinct handles; interleaved SSE notification and response cannot cross-promote.
- Observer test: endpoint generation survives per-command Connect/Close, changes only on transport rebuild; late confirmation from the old generation is ignored.
- Existing stdio/REA tests remain unchanged and continue to validate their own same-child contracts.
- Android tests remain a separate required layer: the new HTTP receipt must be parsed and checked as `same_endpoint` with per-receipt accepted/delivered timestamps; the dispatcher change alone cannot make Android READY.

**Audit conclusion:** the upstream dispatcher already has the exact correlation and delivery-success boundary needed. The missing piece is a request-local opaque handle carried from `conn.Write` through `forwardResponses`, with observer confirmation immediately after the matching terminal response's successful Control Plane post. The design can be implemented without serializing HTTP or rewriting the existing parser. The public-struct compatibility check and comprehensive early-return invalidation tests are mandatory before source changes. This pass changed documentation only; no source, tests, patcher, Tunnel Client checkout, APK, device state, keys or runtime configuration were changed. No tests were run.


**6. Follow-up compatibility check against pinned in-repository test implementations**

A targeted scan of the pinned v0.0.19 implementations/tests found:
- All visible `ForwardingWriteResult` composite literals in `pkg/dispatcher/internal/processor_test.go` and `pkg/mcpclient/serialized_forwarding_transport_test.go` use keyed fields; the remaining matches are zero-value literals. No unkeyed composite literal was found in the inspected call sites.
- Test connections frequently implement `ForwardingConnection` directly or embed it in wrappers. Adding a required method to that interface would therefore require broad changes across production and test implementations and remains the higher-risk option.
- Adding an optional interface implemented only by the HTTP observer wrapper does not change the required method set and is the safer extension seam.
- Adding an opaque field to the public `ForwardingWriteResult` would not break the keyed literals inspected here, but external consumers may use unkeyed literals and cannot be ruled out from this repository scan. If strict external source compatibility is required, prefer a package-private/internal carrier or an optional request-observation interface that returns a handle from the concrete connection without extending the public result struct. The dispatcher must still capture that handle per logical request before entering `forwardResponses`; it must not read shared mutable "current request" state after another command can run.

This narrows the recommendation: preserve `ForwardingConnection` unchanged; first evaluate a small optional observer interface and explicit per-request handle capture. Only extend `ForwardingWriteResult` if the upstream maintainers accept the public struct compatibility trade-off. This is still an implementation design recommendation, not an applied change.


### HTTP observer regression-test architecture audit (2026-12-25)

Inspected the existing pinned v0.0.19 test harnesses and the relevant dispatcher/transport tests. No source or tests were changed and no tests were run.

**1. Reusable test infrastructure already present**

- `pkg/dispatcher/internal/processor_test.go` has `TestProcessorForwardResponses`, a real in-memory MCP client/server round trip, plus a large deterministic scripted-connection suite. Its `scriptedForwardingConnection` can return ordered messages/errors; `recordingResponder` captures exact Control Plane posts. Existing cases already cover notification forwarding failures, non-response messages, missing IDs and mismatched IDs.
- The processor tests already include controllable deadlines, cancellation, blocking reads, close/retire assertions and responders that can count or fail posts. This is the best home for exact "post success is the only promotion point" tests.
- `pkg/mcpclient/protocol_observation_test.go` has a deterministic observer fixture with a fixed clock, synthetic protocol results, cursor pagination, list_changed invalidation, stale publication, child replacement and concurrency barriers. Reuse its fixtures and patterns, but build a separate HTTP observer fixture rather than weakening the stdio fixture.
- `pkg/mcpclient/forwarding_transport_impl_test.go` uses `httptest.NewServer` and the real SDK Streamable HTTP client for transport-level HTTP behavior. `pkg/mcpclient/fxmodule_test.go` also builds a real StreamableClientTransport against a test HTTP endpoint.
- `pkg/runtimeharpoon/shared_wiring_test.go` demonstrates end-to-end SDK Streamable HTTP tests, including the modern discovery and legacy initialize flows. It is a useful protocol harness pattern, although Harpoon's self-contained request semantics are not the Buddy host's POST-SSE behavior.

**2. A key dispatcher trap: the returned boolean is not sufficient proof**

`forwardResponses` returns `responseDelivered`, but its local `postTerminalErrorResponse` helper also sets that boolean after successfully posting a locally generated terminal error. That is an operationally delivered error, not a delivered MCP discovery result. The preserved-MCP-error branch in `processJsonRpcCommand` also posts and returns before `forwardResponses`.

Therefore:
- Do not confirm an observer receipt from the function's returned boolean.
- Do not confirm from a generic successful `postTunnelResponse` call.
- Confirm only in the narrow branch after the validated matching `jsonrpc.Response` has been encoded and its own `postTunnelResponse` returned without error.
- A matching JSON-RPC response containing `Error` may be a successfully delivered protocol error, but it must not become successful initialize/tools-list evidence. The observer/parser must retain protocol success/failure separately from delivery success.

**3. Preferred handle retrieval without changing the public result struct**

The dispatcher calls `Connect(ctx)` once per logical polled JSON-RPC command and keeps the returned connection in that command's stack frame through `Write` and `forwardResponses`. The long-lived transport is shared, but the SDK connection object is per command.

This permits a narrower compatibility option than extending `ForwardingWriteResult`:
- Implement an optional private observer interface on the HTTP-specific returned connection, with a method that yields the opaque handle for the discovery write on that logical connection.
- Capture the handle immediately after the successful `Write` and pass it explicitly into `forwardResponses`.
- Keep the handle itself request-scoped and immutable outside the observer. The long-lived transport owns endpoint generation and shared catalog revision; it must not own a mutable "current request" handle.
- This is safe for the current dispatcher call path, which performs one command write per newly connected SDK connection. If future callers use multiple concurrent Writes on one returned connection, the interface must instead return a per-Write handle (or the dispatcher must preserve a per-call result); never silently assume a single slot under a concurrent Write contract.
- Leave the required `ForwardingConnection` interface and public `ForwardingWriteResult` unchanged unless a broader compatibility review explicitly approves an API extension.

**4. Focused test layers and exact scenarios**

A. Observer unit tests in `pkg/mcpclient`:
1. Same long-lived HTTP wrapper, multiple per-command Connect/Close calls: endpoint generation remains stable.
2. Rebuild/replacement: generation changes and all staged handles from the old generation become unusable.
3. Per-request handles remain distinct under concurrent initialize/tools/list requests.
4. Parse/stage is not published as delivered before confirmation; exact confirmation publishes once; duplicate/late confirmation is a no-op.
5. list_changed invalidates immediately when read, including while a page is staged or a Control Plane post is pending.
6. Cursor traversal cannot mix concurrent first pages, out-of-order continuation pages or late pages from an older revision.
7. Health projection is bounded and contains no raw IDs, handles, cursor values, HTTP session IDs, headers, credentials or response bodies.

B. Dispatcher tests in `pkg/dispatcher/internal` using the existing scripted connection and recording responder:
1. Matching successful terminal response + successful responder post confirms exactly once.
2. Same response + responder error/timeout/cancellation does not confirm.
3. Notification post success or failure never confirms; a later matching terminal response may still confirm if its own post succeeds. Existing notification-forwarding-failure test is a strong starting point.
4. Locally generated terminal error post success never confirms.
5. Preserved MCP error, failed Write, non-2xx, read EOF/error, nil/non-response message, invalid/mismatched response ID never confirms.
6. Two concurrent Process calls on one shared transport preserve distinct handles even when posts complete in reverse order.
7. A delayed post from a retired endpoint generation cannot confirm after replacement.

C. Real HTTP/SSE integration test using `httptest` and the actual SDK StreamableClientTransport:
1. First POST returns a streamed `notifications/tools/list_changed` event but keeps that response open while waiting for the next tools/list POST.
2. A second command on the same long-lived transport must be able to connect and issue tools/list before the first POST-SSE finishes. This directly detects accidental serialization.
3. Release the second response and then the first response in deliberately reversed order. Verify only the current cursor traversal and its own successful Control Plane post become current evidence.
4. Repeat with failed notification forwarding, failed first/second response post and endpoint replacement while the first POST-SSE is still open.
5. Use bounded channels and explicit barriers rather than sleeps, so the test is deterministic under `go test -race`.

D. Android validator tests remain separate and must consume the exact receipt schema. A passing Go observer/dispatcher test cannot by itself prove Buddy Android READY.

**5. Recommended implementation order**

1. Add observer state-machine unit tests first, using existing protocol-observation helpers and a new endpoint-generation fixture.
2. Add the optional connection interface and request-local handle capture, leaving public interfaces unchanged.
3. Add dispatcher confirmation only in the exact matching-terminal-response successful-post branch, with positive and negative tests.
4. Add the real SDK POST-SSE concurrency integration test before enabling the observer in canonical main HTTP channel binding.
5. Add bounded MCP health projection and schema tests.
6. Only then implement Android HTTP validation/diagnostics and run the complete CI matrix.

**Audit conclusion:** the repository already has most of the test scaffolding needed: deterministic observer fixtures, scripted dispatcher connections, failing/counting responders, deadline barriers and real SDK HTTP integration patterns. The critical uncovered cases are cross-request handle isolation, exact response-post confirmation (not the broad returned delivery boolean), and the real POST-SSE two-command concurrency race. This pass changed documentation only; no source, tests, patcher, Tunnel Client checkout, APK, device state, keys or runtime configuration were changed. No tests were run.


### HTTP observer state-machine, boundedness and recovery audit (2026-12-25)

Inspected the complete pinned v0.0.19 `pkg/mcpclient/protocol_observation.go`, its health projection in `pkg/healthstate/mcp.go`, and the existing observer lifecycle, pagination, invalidation, stale-response and concurrency tests. This was a source audit only; no upstream or Buddy source was changed and no tests were run.

**1. Existing observer fencing and bounded state**

- `ProtocolObservation` has no registry of outstanding request tokens. A token is a small value containing child generation, initialize epoch, server-discover epoch, catalog revision, method, negotiated protocol version and page eligibility. This avoids an unbounded token map, but the token itself does not contain a JSON-RPC request ID; the forwarding layer must continue to enforce exact response-ID matching before calling the observer.
- The observer serializes state transitions with one mutex. Parsing happens before publication; publication rechecks generation/epoch/revision while holding the mutex. Snapshot takes defensive copies of slices and timestamps, then releases the lock before projecting status.
- Catalog retention is bounded: at most 32 pages, 4 KiB cursor input, SHA-256 cursor hashes, 256 tool names, 128 bytes per name and 16 KiB encoded names. The response and params parsing bounds are 1 MiB and 8 KiB respectively. Cursor values themselves are not retained in health.
- There is no TTL or expiry mechanism for existing stdio tokens. Staleness is controlled by generation/epoch/revision changes and the stdio connection's response-deadline retirement. HTTP must not assume these mechanisms automatically bound or expire its additional staged-delivery handles.

**2. Exact state-machine consequence for HTTP**

The existing observer is not directly a two-phase HTTP observer:
- `requestWritten` mutates discovery state at physical write time. A new initialize resets initialize/server-discover/catalog evidence; a new first-page tools/list advances the catalog revision and resets the prior traversal.
- `response` parses and publishes immediately on read. For stdio, that is the intended same-child observation boundary. For HTTP, it is too early because the exact terminal response may still fail, time out or be rejected while being posted to the Control Plane.
- The existing token's generation/epoch/revision checks are reusable, as are the pure bounded parsers, but HTTP must separate parse/stage from publication. Stage the parsed bounded candidate on a request-local handle; only the exact dispatcher confirmation after the matching terminal response post succeeds may call the existing publication path.
- A successful Control Plane post of a JSON-RPC error response is delivery, not successful discovery. The staged protocol candidate must already have passed the method-specific success parser; an error response must invalidate/fail the discovery attempt, never be promoted.
- A delivery failure must not be converted into a successful receipt or use a later aggregate `last_accepted` timestamp. The relevant HTTP catalog remains incomplete until a newly confirmed traversal succeeds.

**3. Concurrency and terminal-state rules**

The source's revision fencing provides a sound base:
- Two cursorless tools/list requests cannot be merged: each valid first page advances the revision, so the earlier token becomes stale.
- A cursor continuation is eligible only when its hashed cursor matches the currently expected cursor and the traversal remains active at the same revision.
- `tools/list_changed` advances the revision, clears the catalog/cursor traversal, marks the list partial, and makes all previously issued page tokens stale. A delayed response cannot republish into that revision.
- Endpoint replacement must add an independent endpoint-generation fence. A response/post from an old transport instance must fail confirmation even if the catalog revision happens to match.
- For HTTP, each request-local handle needs a one-way lifecycle: pending -> staged -> delivered, or pending/staged -> invalidated/expired. Confirmation must be idempotent; duplicate, late, expired or stale-generation confirmation is a no-op. No terminal state can transition back to staged or delivered.
- A handle must be tied to the exact logical command and its exact response ID in dispatcher scope. A notification, notification acknowledgement, generated local error, preserved MCP error, unrelated command or successful post for another response cannot confirm it.

**4. Memory bounds and expiry requirements for the new HTTP layer**

The current observer's bounded catalog does not bound an additional HTTP handle registry. Before implementation, define explicit limits:
- Bound the number of simultaneously outstanding handles globally per long-lived endpoint observer. Reject or mark new evidence limited when the cap is reached; never silently evict an active handle and later accept its confirmation.
- Bound each staged candidate to the already established parser limits and retain parsed projections, not raw response bodies, JSON-RPC IDs, cursor strings, headers or session data.
- Give every handle a finite expiry no later than the owning dispatcher command's maximum response lifetime. Expiry should be enforced on stage/confirm and during bounded registry pruning; do not require one goroutine or timer per handle.
- Remove terminal handles promptly. Prune expired terminal/pending entries before admitting new work; if capacity remains exhausted, report evidence unavailable/limited rather than growing memory.
- Keep the endpoint generation and catalog revision on each handle. A handle's terminal confirmation must recheck both under the observer mutex immediately before publishing.

The exact numeric handle cap and expiry duration should be selected from the actual dispatcher concurrency and command-TTL configuration during implementation, not guessed in this documentation audit. A small fixed cap is preferable to a large speculative allowance because staged candidates are per-request state.

**5. Recovery after tools/list_changed**

The existing behavior is intentionally recoverable without restarting the child or repeating initialize:
1. On reading `notifications/tools/list_changed`, immediately advance catalog revision and clear all accumulated tool names and cursor state.
2. Preserve valid initialize/server-discover identity for the same endpoint generation; restore the protocol state to `initialized` or `server_discovered`, while reporting `tools_list_changed` and a partial/incomplete tools list.
3. Start a fresh cursorless tools/list traversal. Do not reuse a cursor from the invalidated traversal.
4. Stage each page, and only append/advance its cursor after that page's exact terminal response has been successfully delivered to the Control Plane.
5. Mark the catalog complete only after the terminal page is both parsed successfully and confirmed delivered. Any failed page post, invalid cursor, page limit, endpoint replacement or subsequent list_changed leaves the catalog incomplete.
6. If a staged page is invalidated while its Control Plane post is in flight, the later confirmation must fail the revision check. The next fresh traversal, not the old completion, restores readiness.

**6. Test gaps closed by this audit**

Existing tests already cover child replacement, initialize/discover epochs, stale responses, cursor mismatch/cycles, pagination bounds, list_changed invalidation/recovery, defensive snapshot copies and concurrent invalidation. They do not prove the new HTTP delivery state machine. Add explicit tests for:
- handle-cap exhaustion and recovery after expired handles are pruned;
- pending/staged expiry, duplicate confirmation and confirmation racing with list_changed;
- endpoint replacement between stage and successful post;
- a page post failure followed by a fresh cursorless traversal;
- reverse-order confirmations from two traversals, proving old revision cannot publish;
- preserving initialize/server-discover identity while list_changed invalidates only the catalog;
- ensuring the terminal page is not complete until its own exact post is confirmed.

**Audit conclusion:** the existing observer already supplies strong generation/revision fencing, bounded pagination and deterministic list_changed recovery. It does not supply HTTP delivery staging, handle expiry or a bound on concurrent request-local receipts. Reuse its parser and revision model, but implement a separate bounded two-phase HTTP observation layer; do not retrofit delivery semantics into the existing stdio path. This pass changed documentation only. No source, tests, patcher, Tunnel Client checkout, APK, device state, keys or runtime configuration were changed. No tests were run.


### HTTP health-schema and Android validator contract audit (2026-12-25)

Inspected the candidate branch's `RuntimeHealthProbe.java`, `RuntimeHealthProbeTest.java`, `RuntimeHealthProbeDeliveryFreshnessTest.java`, and the pinned Tunnel Client v0.0.19 `healthstate.MCPDetails` projection. This was a read-only source audit; no source or tests were changed and no tests were run.

**1. Current Android behavior is fail-closed for HTTP, but its future contract is not yet defined**

- `isMcpComponent` rejects `transport=http-streamable` unconditionally. The existing `startup_probe` cannot promote the channel to discovered/READY. This is correct for v0.0.19 because that version does not emit HTTP protocol observation.
- The accepted stdio path requires schema version 1, MCP status `ok`, state `discovered`, non-limited details, `transport=stdio`, `child_state=running`, `evidence=same_child`, non-empty `child_generation`, successful initialize or server/discover, and a complete/non-partial/non-limited tools list whose retained names count matches the retained count and optional expected count.
- The current HTTP path has no positive schema branch. A future implementation must add a separate `same_endpoint` branch, not relax or reinterpret the stdio predicates.
- The validator does not currently require `details.channel=main` in the generic MCP predicate. The HTTP branch should require the exact main channel to prevent a different channel's otherwise valid observation from satisfying Buddy readiness.

**2. The current aggregate delivery timestamp is not an exact receipt**

`isRemoteSnapshotConnected` currently requires a healthy response-delivery component, `accepted >= 1`, and `last_accepted >= tools_list.observed_at`. That comparison proves only temporal ordering. It does not identify which response was accepted.

The pinned Tunnel Client delivery component increments aggregate accepted delivery for multiple response types, including notifications/ACKs, OAuth discovery responses, session-termination responses, locally generated terminal errors and terminal JSON-RPC responses. A later unrelated accepted upload can therefore satisfy the timestamp comparison. The existing two freshness tests cover only older-versus-newer timestamps; they do not cover a later unrelated accepted response.

This is a confirmed semantic gap in the aggregate timestamp contract. It must not be used as HTTP catalog proof. The global response-delivery component remains useful as an independent pipeline-health signal, but exact MCP receipt evidence must be projected inside the MCP component itself. REA's separate `request_response` same-child contract remains unchanged.

**3. Proposed additive, versioned MCP evidence contract**

Keep the existing root/component `schema_version=1` during the additive rollout, but add an explicit contract version inside MCP details. The Android HTTP validator must fail closed unless this contract version and every required field are present and valid.

Required MCP details for the HTTP main channel:
- `channel=main`, `transport=http-streamable`, `evidence=same_endpoint`.
- A non-empty opaque `endpoint_generation` identifying one long-lived configured HTTP transport instance. It changes only when that transport is detached/rebuilt/replaced, not on each per-command Connect/Close.
- An explicit `http_observation_contract_version` (initial value 1). Missing, unknown or unsupported versions remain NOT_READY.
- Successful, non-limited initialize or server/discover evidence, with source `observed_at` and its own exact-delivery confirmation. The delivery confirmation must be committed only after the matching terminal JSON-RPC response is successfully posted to the Control Plane.
- A tools/list projection with `ok=true`, `complete=true`, `partial=false`, `limited=false`, retained names/count internally consistent, and a per-traversal delivery summary indicating every page was individually confirmed. Expose bounded page counters (for example observed and delivered page counts) and a terminal `delivery_complete=true` only when all pages, including the terminal page, have exact successful-post confirmations.
- Source observation time and delivery-confirmation time for each readiness-bearing receipt, with `delivered_at >= observed_at`. These timestamps are freshness metadata, not substitutes for exact correlation.
- Keep global `response-delivery` status/counters as a separate independent requirement for overall remote connectivity. It must not be used to manufacture a per-receipt accepted flag.

Do not expose raw JSON-RPC IDs, opaque handles, cursors, HTTP session IDs, headers, credentials, response bodies, server instructions or tool schemas. Endpoint generation may be a random opaque identifier or a one-way digest; it must not encode a PID, path, host credential or other operational secret.

**4. Android validation rules for the new HTTP branch**

The HTTP branch should be evaluated separately from the current stdio branch and should require all of the following:
1. Root snapshot is schema version 1, live, and ready; MCP component is status `ok`, state `discovered`, not limited, and channel is exactly `main`.
2. Transport is exactly `http-streamable`, evidence exactly `same_endpoint`, endpoint generation is present, and observation contract version is supported.
3. Initialize/server-discover is valid and not limited; its own response receipt is accepted and has parseable `observed_at` and `delivered_at`, with delivery not preceding observation.
4. Tools list is valid, complete, not partial/limited, and satisfies the Buddy base-catalog policy: all mandatory base tools present, optional tools only from the known optional set, no unknown names or duplicates. Do not hardcode the current base count as the only valid total because optional tools can be present.
5. The tools-list traversal's observed and delivered page counts are positive and equal; `delivery_complete=true`; terminal receipt timestamps are valid and ordered. A page-count mismatch or missing terminal-page confirmation is NOT_READY.
6. Endpoint generation and catalog revision are current at snapshot publication. The health projection must suppress old-generation or invalidated handles before Android sees them.
7. Control Plane polling is independently healthy/recent, and the global response-delivery component is independently healthy. Neither can replace MCP receipt checks.
8. Any absent field, unknown contract version, stale timestamp, malformed timestamp, unsupported transport/evidence, partial/limited catalog, wrong channel or inconsistent count fails closed.

The existing stdio path must retain its `same_child` and `child_generation` requirements. The REA path remains exactly stdio/same-child, exactly 207 tools and its own accepted `tools/call` response. Do not let the new HTTP schema weaken either path.

**5. Schema compatibility and rollout rules**

- Add the new HTTP fields to the MCP component details only after the Tunnel Client implementation and its tests exist. Do not add Android acceptance based on a speculative schema.
- Old Tunnel Client versions omit the contract version and receipt fields; Android must continue returning NOT_READY for their HTTP channel.
- New Tunnel Client with old Android remains safe because the old validator rejects HTTP. New Android with old Tunnel Client remains safe because required fields are absent.
- Do not infer `same_endpoint` from `same_child`, child generation, startup probe success, global delivery timestamps or matching endpoint URL.
- Do not put request IDs or per-page cursor values into health merely to correlate records. Correlation is performed inside the dispatcher/observer; health exports only the already-validated bounded result.
- Add contract fixtures shared conceptually across Go projection tests and Android parser tests. Include unknown version, absent fields, wrong channel, old endpoint generation, unrelated later global `last_accepted`, page-count mismatch, one unconfirmed page, malformed timestamps, and a terminal page delivered after invalidation.
- Add a negative Android test where global `last_accepted` is newer than `tools_list.observed_at` but the per-receipt delivery flag is false or one page remains unconfirmed. This must remain NOT_READY.
- Keep diagnostics privacy-limited: show transport/evidence, a short redacted endpoint-generation prefix, contract version, receipt state and delivered/observed page counts. Never print handles, IDs, cursor values or payloads.

**Audit conclusion:** the current Android validator correctly blocks HTTP readiness until protocol observation exists, but the positive HTTP contract must be specified before implementation. The global `last_accepted` timestamp is not request-correlated and cannot prove delivery of a discovery response. The safe design is an additive versioned MCP-local receipt projection, with a separate strict `same_endpoint` validator branch and no changes to stdio or REA semantics. This pass changed documentation only; no source, tests, patcher, Tunnel Client checkout, APK, device state, keys or runtime configuration were changed. No tests were run.


### End-to-end health projection and JITI consumer audit (2026-12-25)

This pass traced the proposed HTTP receipt contract across the pinned Tunnel Client health projection, aggregate health endpoint, Android validator and JITI lifecycle consumers. It was source inspection only.

**Pinned source inspected**
- Tunnel Client v0.0.19 `pkg/healthstate/mcp.go`, blob `e268b59307d6f855db5e1dffe5d51ce9fe87c70b`.
- Tunnel Client v0.0.19 `pkg/runtimehealth/components.go`, blob `d05674e821cf1c7e71a5874908a38a42693d8333`.
- Tunnel Client v0.0.19 `pkg/controlplane/health.go`, blob `df6a5bdaa3bcfe26fe2026e6eb7d256d279aa4b9`.
- Tunnel Client v0.0.19 `pkg/healthstate/operations.go`, blob `a2b48c1e85754766cb54e72e37fa4efd4da68ba9`.
- Buddy candidate `RuntimeHealthProbe.java`, blob `f32436d2a7143632235b4e6e039f1236ba8e06e9`.
- Buddy candidate `JitiRuntimeController.java` and its cached-ready/startup paths; the branch's existing controller implementation was inspected without modification.
- Buddy candidate `RuntimeHealthProbeDeliveryFreshnessTest.java`, blob `51c0626fb2bd59fe797284a8e4678f37f33a4c6e`.

**1. Health component ownership is explicit and currently insufficient for HTTP correlation**

The current `MCPDetails` projection owns:
- channel and transport;
- child state/generation and evidence;
- initialize and server-discover observations;
- tools/list names, count, completeness, partial/limited flags and observation time;
- startup-probe state.

It has no endpoint generation, HTTP observation contract version, per-receipt accepted flag, delivered timestamp, or page-level delivery summary. Those additions belong inside the MCP component's own details, because only that observer can atomically validate its local endpoint generation, catalog revision and request-scoped receipt before publishing the projection.

The `response-delivery` component owns aggregate upload counters and timestamps only. Its `accepted` and `last_accepted` values are intentionally global counters, not a receipt for a specific JSON-RPC method or response. `control-plane` independently owns polling health. Neither component can manufacture an MCP receipt.

**2. Aggregate health is bounded but not an atomic cross-component transaction**

The `/health?details=true` handler obtains each component snapshot by iterating the registered components and calling each component's `Snapshot(now)` separately. The same wall-clock `now` is supplied, but component locks are acquired independently. There is no shared transaction or cross-component event sequence. MCP, Control Plane and response-delivery values can therefore reflect different state transitions around the same aggregate response.

This is not a reason to invent a global snapshot ID. Keep every protocol observation and its delivery confirmation together inside the MCP component's own lock-protected snapshot. Treat Control Plane polling and aggregate response-delivery as separate liveness gates only. Android must never infer that values in one aggregate JSON document were updated atomically.

The component and aggregate serializers are size bounded. If one component projection exceeds its budget, its details are removed and the component is marked limited. If the aggregate exceeds its total budget, the handler strips component details and marks them limited until the aggregate fits. Therefore additive HTTP receipts can be omitted under pressure. This is safe only if the Android HTTP branch fails closed whenever details are absent or `limited=true`; no fallback to global timestamps or startup-probe success is permitted. Keep the MCP-local projection compact and bounded, especially tool names and receipt summaries.

**3. The current Android remote predicate has a coupled HTTP blocker**

The current `isControlPlaneSnapshotPolling` first calls `isMcpComponent`. That MCP predicate rejects `http-streamable` unconditionally and accepts only stdio with `same_child` and a non-empty `child_generation`. Consequently, merely adding an HTTP branch to `isRemoteSnapshotConnected` would not work: the earlier control-plane predicate would reject the aggregate before the remote-delivery branch is reached.

When HTTP support is eventually implemented, the validator needs a shared root/control-plane envelope check followed by a transport-specific MCP validation:
- stdio: preserve the existing `same_child` / `child_generation` contract unchanged;
- main HTTP: require the complete versioned `same_endpoint` receipt contract described above;
- REA: keep its independent `mcp-rea` stdio-only, same-child, exact-207-tools and accepted `tools/call` contract.

The HTTP path must also explicitly require `components.mcp.details.channel == "main"`. Do not accidentally accept a non-main channel or use the `mcp-rea` component as main Buddy evidence.

The existing delivery-freshness regression test only compares global `last_accepted` against `tools_list.observed_at`. It proves ordering, not correlation. Add the previously specified negative case where an unrelated later accepted upload advances the global timestamp while the MCP-local tools/list receipt remains unaccepted; HTTP readiness must remain false.

**4. JITI lifecycle does not bypass the validator, but cached READY is only a cache**

The controller's persisted READY path rechecks process identity, `/readyz`, MCP discovery and remote accepted-delivery predicates before trusting the cached state. Fresh startup uses `awaitReady` and requires both MCP discovery and remote connectivity. The existing monitor/manual reconciliation paths route through the same health predicates rather than treating startup-probe success as READY. The explicit unsupported-HTTP branch fails fast with NOT_READY.

Thus the current controller is fail-closed for HTTP, but the validator API shape needs care: `isControlPlaneSnapshotPolling` currently embeds stdio-specific MCP validation. Refactor that dependency only when the new HTTP receipt contract and tests exist. Do not loosen the current stdio predicate as a shortcut.

Current diagnostics display transport, child state/generation, evidence, initialize/server-discover, tools status/count, startup probe, Control Plane status, aggregate delivery counters and global last-accepted time. They do not display endpoint generation or MCP-local receipt delivery state because those fields do not yet exist. When implemented, add only a short redacted endpoint-generation prefix, contract version, receipt state and delivered/observed page counts. Never display raw handles, JSON-RPC IDs, cursors, headers, credentials or payloads.

**5. Correct implementation sequence and gates**

1. Implement and test the HTTP observer's endpoint-generation/revision ownership and request-scoped staged receipts in the pinned Tunnel Client checkout.
2. Confirm only the exact matching terminal JSON-RPC response after its own successful Control Plane post. Keep POST-SSE commands concurrent.
3. Publish compact MCP-local receipt details under the MCP observer's snapshot lock; keep the aggregate delivery component independent.
4. Add aggregate-size/limited projection tests proving missing details fail closed.
5. Refactor Android root/control-plane checks away from the stdio-only MCP predicate, then add a separate main-channel HTTP validator.
6. Add regression tests for unrelated later delivery, mixed component snapshot timing, old endpoint generation, missing/truncated details, page-count mismatch, and preservation of stdio/REA contracts.
7. Exercise cached READY, fresh startup, periodic monitoring and manual reconciliation against the same positive/negative fixtures.
8. Only after Go and Android tests pass, run the real HTTP POST-SSE integration test and then physical-device validation.

**Audit conclusion:** the health projection has a clean ownership boundary for the proposed contract, but the current aggregate is not atomic and may intentionally strip details under size pressure. The Android remote predicate also has an upstream stdio-only dependency that must be separated before HTTP can ever pass. The correct design keeps per-request observation and delivery proof together in MCP details, while treating global Control Plane and response-delivery components as independent health gates. No source, tests, patcher, Tunnel Client checkout, APK, device state, key or runtime configuration was changed in this pass. No tests were run.


### Cross-layer contract test matrix audit (2026-12-25)

This pass compared the existing Android regression suite and pinned Tunnel Client v0.0.19 observer/dispatcher tests against the proposed HTTP receipt contract. It was source-only; no tests were executed and no source/test files were changed.

**Exact inspected test files**
- Buddy `RuntimeHealthProbeTest.java`, blob `08a75cb3b5b1b0a495de256c64092b5d9198d686`.
- Buddy `RuntimeHealthProbeDeliveryFreshnessTest.java`, blob `51c0626fb2bd59fe797284a8e4678f37f33a4c6e`.
- Buddy `JitiRuntimeControllerDefaultsTest.java`, blob `d163a14cb9f6672be631728304cb429cf06cc20a`.
- Buddy `JitiRuntimeController.java`, blob `caca127286b5d27150ec52458171a00cc2a39e02`.
- Tunnel Client v0.0.19 `pkg/mcpclient/protocol_observation_test.go`, blob `e87c7c731384d5f97e4236b1c6c465d13c5e1d43`.
- Tunnel Client v0.0.19 `pkg/dispatcher/internal/processor_test.go`, blob `53c5c7e822a92919d866848c5f3d0361db2d4de1`.

**1. Android tests: what is covered and what is not**

Existing positive/negative coverage includes:
- stdio same-child initialize plus complete tools/list;
- modern server/discover plus complete tools/list;
- rejection of HTTP startup-probe-only evidence;
- rejection of absent accepted-delivery component;
- rejection when aggregate delivery timestamp predates current tools/list observation;
- independent REA stdio evidence with exactly 207 tools and a fresh same-generation accepted `tools/call`;
- Buddy's authenticated base-catalog audit, including missing base and unexpected tool;
- Control Plane polling independently from response delivery;
- diagnostics for unobserved HTTP catalog.

Important naming trap: `requiresAcceptedRemoteResponseForHttpStreamableTunnel` is a negative test despite its name. It asserts false for the currently unsupported HTTP observation. There is no positive HTTP same-endpoint receipt fixture, because the production contract is not implemented.

The two delivery-freshness tests prove only timestamp ordering. They do not prove request correlation. A later unrelated accepted notification, OAuth response, session termination or generated error can still satisfy the current generic stdio remote predicate if its global timestamp is newer. That is a known limitation of the current aggregate timestamp contract, not evidence that the proposed HTTP branch may reuse it.

**2. Tunnel Client tests: reusable fixtures, missing HTTP contract**

The existing ProtocolObservation suite is strong for stdio lifecycle semantics: generation/epoch invalidation, cursor pagination, stale publication, list_changed, bounded inputs/names, concurrency and retired/mismatched responses. It has no endpoint-generation or accepted-delivery receipt state machine.

The dispatcher suite already covers many rejection boundaries needed for the HTTP integration layer: exact response ID mismatch, failed response post, notification ordering, generated terminal errors, cancellation/deadlines, OAuth challenge headers, session termination and POST-SSE notifications before the terminal response. These tests are valuable fixtures, but none proves that an HTTP discovery receipt is committed only after its exact response post succeeds.

No existing test in either pinned upstream file covers the full combination of:
- a long-lived endpoint generation shared across per-command SDK connections;
- distinct per-write opaque handles;
- stage-before-delivery and confirm-after-exact-post;
- endpoint replacement while a response post is outstanding;
- pagination page delivery confirmation;
- POST-SSE tools/list_changed with a concurrent follow-up tools/list;
- bounded pending-handle exhaustion and expiry;
- aggregate projection truncation preserving fail-closed Android behavior.

**3. Required cross-layer test matrix**

The following is the acceptance matrix for the future implementation. Each row is a required independent assertion; one broad happy-path test is insufficient.

| Layer | Scenario | Expected result |
|---|---|---|
| HTTP observer | Same transport, repeated per-command Connect/Close | Endpoint generation remains stable |
| HTTP observer | Transport detach/rebuild | New generation; all old handles invalid |
| HTTP observer | Two discovery requests in flight | Distinct handles; no shared current-request state |
| HTTP observer | Response parsed, Control Plane post pending | Receipt staged, not accepted |
| Dispatcher | Exact matching terminal response post succeeds | Only its own staged receipt becomes delivered |
| Dispatcher | Mismatched response ID | No receipt promotion |
| Dispatcher | JSON-RPC error response | Delivery may be recorded separately; discovery success remains false |
| Dispatcher | Notification/ACK/OAuth/session-termination/local error | Cannot promote initialize or tools/list receipt |
| Dispatcher | Response post fails, times out or is canceled | Receipt remains unaccepted and cannot be revived |
| Observer | tools/list_changed read during POST-SSE | Current catalog invalidated immediately |
| Observer | Old response/post completes after invalidation | Old revision cannot become current |
| Pagination | Any page fails delivery or is missing | Traversal incomplete |
| Pagination | Terminal page delivered after all prior pages | Complete only after terminal confirmation |
| Pagination | Pages from concurrent traversals arrive out of order | Never merge traversals |
| Capacity | Pending-handle limit reached | Explicit limited/evidence-unavailable; no silent eviction or READY |
| Expiry | Handle expires before confirmation | Late confirmation is ignored |
| Health projection | Component or aggregate size limit strips details | `limited=true`; Android rejects |
| Health projection | MCP and delivery snapshots represent different moments | No cross-component correlation inferred |
| Android HTTP | Missing/unknown contract version or endpoint generation | NOT_READY |
| Android HTTP | Wrong channel or evidence other than same_endpoint | NOT_READY |
| Android HTTP | Missing initialize receipt confirmation | NOT_READY |
| Android HTTP | One tools/list page unconfirmed or page counts differ | NOT_READY |
| Android HTTP | Global last_accepted is newer but MCP receipt is false | NOT_READY |
| Android HTTP | Stale endpoint generation, partial, limited or malformed timestamps | NOT_READY |
| Android HTTP | Valid current generation, full catalog and every exact receipt delivered | READY candidate, subject to independent polling/delivery gates |
| Android stdio | Existing same_child fixture | Existing result unchanged |
| Android REA | HTTP transport, wrong generation, wrong method, stale receipt or count != 207 | NOT_READY |
| JITI lifecycle | Cached READY with stale/missing HTTP receipt | Downgrade to NOT_READY |
| JITI lifecycle | Fresh startup with startup probe only | Fail fast NOT_READY |
| JITI lifecycle | Monitor/manual reconciliation sees invalidated generation | Downgrade; no cache bypass |

**4. Specific Android test design gaps**

The next Android test patch should add a small fixture builder for a canonical aggregate health snapshot, rather than duplicate large JSON string concatenations. The fixture should allow independent mutation of:
- MCP channel, transport, evidence and contract version;
- endpoint generation;
- initialize accepted/observed/delivered fields;
- tools-list complete/partial/limited state and catalog names;
- observed/delivered page counts and terminal delivery flag;
- per-receipt observed/delivered timestamps;
- unrelated global response-delivery accepted count/timestamp;
- component/aggregate `limited` flags and missing details.

Required test groups:
1. Valid main HTTP receipt contract passes only when every required field is present and consistent.
2. Each required field removed or malformed independently fails.
3. Global delivery timestamp advanced independently never changes MCP receipt acceptance.
4. Generation replacement and list_changed invalidate old receipt, including cached READY revalidation.
5. Every pagination page must be confirmed, including terminal page.
6. Aggregate truncation and component truncation both fail closed.
7. Existing stdio tests remain byte-for-byte behaviorally equivalent.
8. REA remains separate: `mcp-rea`, stdio, same_child, 207 tools and current-generation `tools/call`.

The current `JitiRuntimeControllerDefaultsTest` has only one test for fresh-install automatic recovery default. There are no direct controller tests in that file for cached READY invalidation, startup fail-fast, or monitor/manual reconciliation. Source paths do revalidate through the shared health predicates, but future changes need explicit controller-level tests or a narrow injectable health-probe seam. Do not rely solely on predicate unit tests to prove cached-state transitions.

**5. Recommended implementation/test order**

1. Add HTTP observer unit tests first: endpoint generation, handles, boundedness, expiry, revision invalidation and pagination.
2. Add dispatcher tests that prove promotion only after the exact matching terminal response's own successful post.
3. Add deterministic real-SDK HTTP/SSE integration with barriers/channels, including concurrent follow-up tools/list while the prior POST-SSE response remains open. Avoid sleeps; run under `go test -race`.
4. Add health projection tests for compact receipts and component/aggregate truncation.
5. Add Android canonical fixture and exhaustive HTTP negative matrix.
6. Add JITI cached READY, fresh startup, periodic monitor and manual reconciliation tests.
7. Run pinned Go tests/race tests and Android targeted tests. Only then proceed to physical-device validation.

**Audit conclusion:** current tests protect the important stdio and fail-closed HTTP behavior, but they do not yet test the proposed HTTP receipt protocol. The highest-risk missing proof is not simple HTTP parsing: it is that an exact discovery response, from the current endpoint/catalog generation, was itself accepted by the Control Plane. The dispatcher has a suitable narrow confirmation seam, but no current test connects that seam to MCP health and Android readiness. No source, tests, patcher, Tunnel Client checkout, APK, device state, key or runtime configuration was changed in this pass. No tests were run.


## Confirmed 2.7.28 process-identity conflict (2026-12-27)

The 2.7.28 Tunnel Client runtime calls `hardenProcess()` before starting its services. On Linux/Android, `dumpable_linux.go` sets `PR_SET_DUMPABLE=0`. The Android owner still used `/proc/<pid>/exe` in initial process discovery, orphan adoption and ongoing identity checks. That procfs symlink is ptrace-protected and becomes inaccessible to the same-UID parent under this setting. The owner can therefore fail to record or re-verify the shared Tunnel Client process.

A local Linux reproduction confirmed the access split for a same-UID parent: `/proc/<pid>/exe` and `environ` returned EACCES, while `cmdline`, `status` and `stat` remained readable.

This is a shared-runtime conflict, not a Bridge- or DroidMCP-specific payload defect: Buddy Tunnel, REA Bridge and DroidMCP all launch the same pinned Tunnel Client binary. It is the first concrete 2.7.28 cross-component regression identified in this audit.

Corrective branch: `fix/buddy-2.7.28-proc-identity`.

- Retain `PR_SET_DUMPABLE=0` and the rest of the 2.7.28 security/readiness work.
- Validate the exact `argv[0]`, `run --config <profile>`, UID and kernel start time.
- Store the canonical path of the checksum-verified pinned binary as the executable identity instead of dereferencing `/proc/<pid>/exe`.
- Use the same verifier for initial launch, orphan adoption and subsequent controller checks.
- Add positive and negative regression tests for the procfs-restricted case.

CI and physical-device validation are pending. This correction does not change the Bridge READY prerequisite for DroidMCP, retry policy, tunnel IDs, credentials, profile paths, package identity or signing identity.
