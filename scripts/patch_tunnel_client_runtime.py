#!/usr/bin/env python3
"""Apply the audited Buddy runtime hardening patch to the pinned Tunnel Client checkout."""
from pathlib import Path
import sys

root = Path(sys.argv[1]).resolve()
target = root / "cmd/client-runtime"
main = target / "main.go"
if not main.is_file():
    raise SystemExit("Tunnel Client runtime entrypoint not found")

source = main.read_text(encoding="utf-8")
needle = "func main() {\n"
injected = """func main() {
    if err := hardenProcess(); err != nil {
        fmt.Fprintln(os.Stderr, "runtime process hardening failed")
        os.Exit(1)
    }
"""
if "hardenProcess()" not in source:
    if source.count(needle) != 1:
        raise SystemExit("unexpected runtime entrypoint shape; refusing to patch")
    source = source.replace(needle, injected, 1)
    main.write_text(source, encoding="utf-8")

bundle = Path(__file__).resolve().parent / "tunnel-client-runtime"
for name in ("dumpable_linux.go", "dumpable_other.go", "dumpable_linux_test.go"):
    src = bundle / name
    if not src.is_file():
        raise SystemExit("missing hardening source: " + name)
    dst = target / name
    content = src.read_text(encoding="utf-8")
    if dst.exists() and dst.read_text(encoding="utf-8") != content:
        raise SystemExit("refusing to overwrite unexpected source: " + str(dst))
    dst.write_text(content, encoding="utf-8")
fifo_test = Path(__file__).resolve().parent / "tunnel-client-runtime" / "file_reference_fifo_test.go"
fifo_target = root / "pkg/runtimeconfig" / "buddy_file_reference_fifo_test.go"
if not fifo_test.is_file():
    raise SystemExit("missing FIFO reference test")
fifo_content = fifo_test.read_text(encoding="utf-8")
if fifo_target.exists() and fifo_target.read_text(encoding="utf-8") != fifo_content:
    raise SystemExit("refusing to overwrite unexpected FIFO test")
fifo_target.write_text(fifo_content, encoding="utf-8")

# Exercise the exact --config file-profile secret resolution path used by Buddy.
profile_fifo_test = bundle / "file_config_fifo_test.go"
profile_fifo_target = root / "pkg/runtimeconfig" / "buddy_file_config_fifo_test.go"
if not profile_fifo_test.is_file():
    raise SystemExit("missing file-profile FIFO test")
profile_fifo_content = profile_fifo_test.read_text(encoding="utf-8")
if profile_fifo_target.exists() and profile_fifo_target.read_text(encoding="utf-8") != profile_fifo_content:
    raise SystemExit("refusing to overwrite unexpected file-profile FIFO test")
profile_fifo_target.write_text(profile_fifo_content, encoding="utf-8")

# P1-5A: install an independent, passive observer for canonical REA stdio.
def replace_once(path: Path, old: str, new: str) -> None:
    content = path.read_text(encoding="utf-8")
    if new in content:
        return
    count = content.count(old)
    if count != 1:
        preview = old[:160].replace("\\", "\\\\").replace("\n", "\\n").replace("\t", "\\t")
        raise SystemExit(
            f"unexpected source shape in {path}: expected one anchor, found {count}; "
            f"anchor={preview!r}; replacement_present={new in content}"
        )
    path.write_text(content.replace(old, new, 1), encoding="utf-8")


def install_exact(source_path: Path, destination: Path) -> None:
    if not source_path.is_file():
        raise SystemExit("missing REA observer source: " + str(source_path))
    content = source_path.read_text(encoding="utf-8")
    if destination.exists() and destination.read_text(encoding="utf-8") != content:
        raise SystemExit("refusing to overwrite unexpected source: " + str(destination))
    destination.parent.mkdir(parents=True, exist_ok=True)
    destination.write_text(content, encoding="utf-8")


install_exact(bundle / "rea_channel_observation.go", root / "pkg/mcpclient" / "rea_channel_observation.go")
install_exact(bundle / "rea_channel_observation_test.go", root / "pkg/mcpclient" / "rea_channel_observation_test.go")

replace_once(
    root / "pkg/mcpclient/protocol_observation.go",
    "// ProtocolObservation owns bounded passive discovery evidence for the main\n// channel. It is shared by the actual child owner, forwarding path, and health\n// provider; reading it never creates a connection or sends a protocol message.\n",
    "// ProtocolObservation owns bounded passive discovery evidence for one\n// configured channel. Each channel uses an independent observer instance; it is\n// shared by that channel's child owner, forwarding path, and health provider.\n// Reading it never creates a connection or sends a protocol message.\n",
)

replace_once(
    root / "pkg/healthstate/mcp.go",
    "// MCPDetails reports observations of the configured main MCP channel. Discovery\n// is historical evidence from forwarded traffic, not an active health probe.\n",
    "// MCPDetails reports bounded observations for one configured MCP channel.\n// The main channel remains the `mcp` component; optional channels use distinct\n// component names. Discovery is historical evidence from forwarded traffic,\n// not an active health probe.\n",
)

replace_once(
    root / "pkg/mcpclient/stdio_command_factory.go",
    "\tobservation *ProtocolObservation\n",
    "\tobservation    *ProtocolObservation\n\treaObservation *REAChannelObservation\n",
)
replace_once(
    root / "pkg/mcpclient/stdio_command_factory.go",
    "\tif canonical == types.DefaultChannel {\n\t\ttransport.observation = f.observation\n\t}\n",
    "\tif canonical == types.DefaultChannel {\n\t\ttransport.observation = f.observation\n\t} else if canonical == types.Channel(\"rea\") && f.reaObservation != nil {\n\t\ttransport.observation = f.reaObservation.ProtocolObservation\n\t}\n",
)
replace_once(
    root / "pkg/mcpclient/transport_provider_fx.go",
    "\tObservation *ProtocolObservation `optional:\"true\"`\n",
    "\tObservation    *ProtocolObservation    `optional:\"true\"`\n\tREAObservation *REAChannelObservation `optional:\"true\"`\n",
)
replace_once(
    root / "pkg/mcpclient/transport_provider_fx.go",
    "\tfactory.observation = p.Observation\n\treturn factory\n",
    "\tfactory.observation = p.Observation\n\tfactory.reaObservation = p.REAObservation\n\treturn factory\n",
)
replace_once(
    root / "pkg/mcpclient/fxmodule.go",
    "\t\tNewProtocolObservation,\n",
    "\t\tNewProtocolObservation,\n\t\tNewREAChannelObservation,\n",
)
replace_once(
    root / "pkg/mcpclient/fxmodule.go",
    "\t\tfx.Annotate(func(observation *ProtocolObservation) healthstate.Component { return observation }, fx.ResultTags(`group:\"runtime_health_components\"`)),\n",
    "\t\tfx.Annotate(func(observation *ProtocolObservation) healthstate.Component { return observation }, fx.ResultTags(`group:\"runtime_health_components\"`)),\n\t\tfx.Annotate(func(observation *REAChannelObservation) healthstate.Component { return observation }, fx.ResultTags(`group:\"runtime_health_components\"`)),\n",
)
replace_once(
    root / "pkg/dispatcher/fxmodule.go",
    "\tProtocolObservation *mcpclient.ProtocolObservation `optional:\"true\"`\n",
    "\tProtocolObservation *mcpclient.ProtocolObservation `optional:\"true\"`\n\tREAObservation      *mcpclient.REAChannelObservation `optional:\"true\"`\n",
)
replace_once(
    root / "pkg/dispatcher/fxmodule.go",
    "\t\t\t\tif canonical == types.DefaultChannel {\n\t\t\t\t\ttransport = mcpclient.ObserveStdioForwardingTransport(transport, p.ProtocolObservation)\n\t\t\t\t}\n",
    "\t\t\t\tif canonical == types.DefaultChannel {\n\t\t\t\t\ttransport = mcpclient.ObserveStdioForwardingTransport(transport, p.ProtocolObservation)\n\t\t\t\t} else if canonical == types.Channel(\"rea\") && p.REAObservation != nil {\n\t\t\t\t\ttransport = mcpclient.ObserveREAStdioForwardingTransport(transport, p.REAObservation)\n\t\t\t\t}\n",
)


replace_once(
    root / "pkg/mcpclient/serialized_forwarding_transport.go",
    "\tobservation     *ProtocolObservation\n",
    "\tobservation     *ProtocolObservation\n\treaObservation  *REAChannelObservation\n",
)
replace_once(
    root / "pkg/mcpclient/serialized_forwarding_transport.go",
    "func newSerializedForwardingTransport(base ForwardingTransport, retireOnDeadline, ensureInitialized, aliasRetiredResponseIDs bool) ForwardingTransport {",
    """// ObserveREAStdioForwardingTransport binds accepted-delivery evidence to the exact REA child generation.
func ObserveREAStdioForwardingTransport(transport ForwardingTransport, observation *REAChannelObservation) ForwardingTransport {
    if stdio, ok := transport.(*serializedForwardingTransport); ok && stdio.aliasRetiredIDs && observation != nil {
        stdio.observation = observation.ProtocolObservation
        stdio.reaObservation = observation
    }
    return transport
}

func newSerializedForwardingTransport(base ForwardingTransport, retireOnDeadline, ensureInitialized, aliasRetiredResponseIDs bool) ForwardingTransport {""",
)
replace_once(
    root / "pkg/mcpclient/serialized_forwarding_transport.go",
    "func (c *serializedForwardingConnection) observeRead(msg jsonrpc.Message) {",
    """// RecordAcceptedControlPlaneResponse ties a validated tools/call response and its accepted upload to this physical child.
func (c *serializedForwardingConnection) RecordAcceptedControlPlaneResponse(method string, requestID, responseID jsonrpc.ID, accepted bool) {
    if c == nil || c.transport == nil || c.transport.reaObservation == nil || !c.currentGeneration() {
        return
    }
    if method != "tools/call" || !requestID.IsValid() || !responseID.IsValid() || requestID != responseID {
        return
    }
    c.transport.reaObservation.RecordAcceptedResponse(c.observationGeneration, method, accepted)
}

func (c *serializedForwardingConnection) observeRead(msg jsonrpc.Message) {""",
)
replace_once(
    root / "pkg/healthstate/mcp.go",
    "type MCPDetails struct {",
    """type MCPDetails struct {
	TransportState string `json:"transport_state,omitempty"`
	TransportEpoch string `json:"transport_epoch,omitempty"`
	CatalogRevision uint64 `json:"catalog_revision,omitempty"`
	RequestResponse *MCPRequestResponse `json:"request_response,omitempty"`""",
)
replace_once(
    root / "pkg/healthstate/mcp.go",
    "// MCPInitialize contains only the bounded identity and recognized capabilities",
    """// MCPRequestResponse records a successful terminal response accepted by the
// Control Plane for the exact discovery catalog and active transport/child epoch.
type MCPRequestResponse struct {
	Accepted bool `json:"accepted"`
	Method string `json:"method,omitempty"`
	ChildGeneration string `json:"child_generation,omitempty"`
	TransportEpoch string `json:"transport_epoch,omitempty"`
	CatalogRevision uint64 `json:"catalog_revision,omitempty"`
	AcceptedAt *time.Time `json:"accepted_at,omitempty"`
}

// MCPInitialize contains only the bounded identity and recognized capabilities""",
)
# P1-5B: expose explicit Control Plane delivery disposition without changing
# the long-standing Responder interface or issuing a second HTTP POST.
responder_path = root / "pkg/controlplane" / "responder.go"
replace_once(
    responder_path,
    """\tPostResponse(ctx context.Context, requestID types.RequestID, response *types.TunnelResponse) (types.TunnelServiceRequestID, error)
}
""",
    """\tPostResponse(ctx context.Context, requestID types.RequestID, response *types.TunnelResponse) (types.TunnelServiceRequestID, error)
}

// DeliveryDisposition describes what the Control Plane HTTP endpoint confirmed.
// It is deliberately separate from Responder to preserve existing implementations.
type DeliveryDisposition uint8

const (
\tDeliveryDispositionUnknown DeliveryDisposition = iota
\tDeliveryDispositionAccepted
\tDeliveryDispositionAlreadyFulfilledOrUnknown
)

// DeliveryDispositionResponder optionally reports the HTTP delivery disposition.
// Implementations must perform exactly one logical PostResponse operation.
type DeliveryDispositionResponder interface {
\tPostResponseWithDisposition(ctx context.Context, requestID types.RequestID, response *types.TunnelResponse) (types.TunnelServiceRequestID, DeliveryDisposition, error)
}
""",
)

client_path = root / "pkg/controlplane/internal" / "tunnel_service_client.go"
client_source = client_path.read_text(encoding="utf-8")
if "PostResponseWithDisposition(" not in client_source:
    old_signature = "func (c *TunnelServiceClient) PostResponse(ctx context.Context, requestID types.RequestID, response *types.TunnelResponse) (serviceRequestID types.TunnelServiceRequestID, returnErr error) {"
    new_signature = "func (c *TunnelServiceClient) PostResponseWithDisposition(ctx context.Context, requestID types.RequestID, response *types.TunnelResponse) (serviceRequestID types.TunnelServiceRequestID, deliveryDisposition controlplane.DeliveryDisposition, returnErr error) {"
    if client_source.count(old_signature) != 1:
        raise SystemExit("unexpected TunnelServiceClient.PostResponse signature; refusing to patch")
    start = client_source.index(old_signature)
    end = client_source.find("\nfunc ", start + len(old_signature))
    if end < 0:
        end = len(client_source)
    method = client_source[start:end].replace(old_signature, new_signature, 1)
    replacements = {
        'return "", errors.New("controlplane responder: requestID is required")': 'return "", controlplane.DeliveryDispositionUnknown, errors.New("controlplane responder: requestID is required")',
        'return "", errors.New("controlplane responder: response is required")': 'return "", controlplane.DeliveryDispositionUnknown, errors.New("controlplane responder: response is required")',
        'return "", fmt.Errorf("controlplane responder: %w", err)': 'return "", controlplane.DeliveryDispositionUnknown, fmt.Errorf("controlplane responder: %w", err)',
        'return "", errors.New("controlplane responder: channel is required")': 'return "", controlplane.DeliveryDispositionUnknown, errors.New("controlplane responder: channel is required")',
        'return "", fmt.Errorf("controlplane responder: marshal payload: %w", err)': 'return "", controlplane.DeliveryDispositionUnknown, fmt.Errorf("controlplane responder: marshal payload: %w", err)',
        'return "", fmt.Errorf("controlplane responder: build request: %w", err)': 'return "", controlplane.DeliveryDispositionUnknown, fmt.Errorf("controlplane responder: build request: %w", err)',
        'return "", errors.New("controlplane responder: shard token is required")': 'return "", controlplane.DeliveryDispositionUnknown, errors.New("controlplane responder: shard token is required")',
        'return tunnelServiceRequestID, fmt.Errorf("controlplane responder: replay request body: %w", err)': 'return tunnelServiceRequestID, controlplane.DeliveryDispositionUnknown, fmt.Errorf("controlplane responder: replay request body: %w", err)',
        'return tunnelServiceRequestID, fmt.Errorf("controlplane responder: post response: %w", err)': 'return tunnelServiceRequestID, controlplane.DeliveryDispositionUnknown, fmt.Errorf("controlplane responder: post response: %w", err)',
        'return tunnelServiceRequestID, retryWaitError(ctx)': 'return tunnelServiceRequestID, controlplane.DeliveryDispositionUnknown, retryWaitError(ctx)',
        'return tunnelServiceRequestID, statusErr': 'return tunnelServiceRequestID, controlplane.DeliveryDispositionUnknown, statusErr',
        'return tunnelServiceRequestID, errors.New("controlplane responder: exhausted response retries")': 'return tunnelServiceRequestID, controlplane.DeliveryDispositionUnknown, errors.New("controlplane responder: exhausted response retries")',
    }
    for old, new in replacements.items():
        count = method.count(old)
        if count == 0:
            raise SystemExit("missing expected PostResponse return anchor: " + old)
        method = method.replace(old, new)
    success_return = "return tunnelServiceRequestID, nil"
    if method.count(success_return) != 2:
        raise SystemExit("expected exactly two successful HTTP disposition returns")
    method = method.replace(
        success_return,
        "return tunnelServiceRequestID, controlplane.DeliveryDispositionAccepted, nil",
        1,
    )
    method = method.replace(
        success_return,
        "return tunnelServiceRequestID, controlplane.DeliveryDispositionAlreadyFulfilledOrUnknown, nil",
        1,
    )
    wrapper = """func (c *TunnelServiceClient) PostResponse(ctx context.Context, requestID types.RequestID, response *types.TunnelResponse) (types.TunnelServiceRequestID, error) {
\tid, _, err := c.PostResponseWithDisposition(ctx, requestID, response)
\treturn id, err
}

"""
    client_source = client_source[:start] + wrapper + method + client_source[end:]
    client_path.write_text(client_source, encoding="utf-8")

install_exact(
    bundle / "delivery_disposition_test.go",
    root / "pkg/controlplane/internal" / "buddy_delivery_disposition_test.go",
)

# P1-5C: expose delivery disposition only for the validated terminal REA
# JSON-RPC response path. Synthetic errors, notifications, acknowledgements,
# OAuth discovery, and all other channels retain the legacy Responder call.
processor_path = root / "pkg/dispatcher/internal" / "processor.go"
replace_once(
    processor_path,
    """type responsePostResult struct {
	tunnelServiceRequestID types.TunnelServiceRequestID
	err                    error
}
""",
    """type responsePostResult struct {
	tunnelServiceRequestID types.TunnelServiceRequestID
	deliveryDisposition   controlplane.DeliveryDisposition
	err                    error
}
""",
)
replace_once(
    processor_path,
    """func (r responsePostResult) errorAttrs() []any {
	return r.appendTunnelServiceRequestIDAttr([]any{slog.String("error", r.err.Error())})
}""",
    """// postTunnelResponseWithDisposition is reserved for a validated terminal
// JSON-RPC response. Its caller is the single real-response path; this method
// additionally fences the optional protocol to canonical REA and main responses.
func (p *mcpProcessor) postTunnelResponseWithDisposition(ctx context.Context, requestID types.RequestID, response *types.TunnelResponse) responsePostResult {
	ctx, finishTrace := p.startUploadTrace(ctx, response)
	defer finishTrace()
	if response != nil && (response.Channel() == types.Channel("rea") || response.Channel() == types.DefaultChannel) && response.Type() == types.ResponseTypeJSONRPCResponse {
		if responder, ok := p.tunnelResponder.(controlplane.DeliveryDispositionResponder); ok {
			id, disposition, err := responder.PostResponseWithDisposition(ctx, requestID, response)
			if err != nil {
				recordWorkFailure(ctx, err, 0)
			}
			return responsePostResult{tunnelServiceRequestID: id, deliveryDisposition: disposition, err: err}
		}
	}
	id, err := p.tunnelResponder.PostResponse(ctx, requestID, response)
	if err != nil {
		recordWorkFailure(ctx, err, 0)
	}
	return responsePostResult{tunnelServiceRequestID: id, err: err}
}

func (r responsePostResult) errorAttrs() []any {
	return r.appendTunnelServiceRequestIDAttr([]any{slog.String("error", r.err.Error())})
}""",
)
processor_source = processor_path.read_text()
http_accepted_expression = 'accepted := response.Error == nil && responseCode >= http.StatusOK && responseCode < http.StatusMultipleChoices && post.err == nil && post.deliveryDisposition == controlplane.DeliveryDispositionAccepted'
http_recorder_call = 'recorder.RecordAcceptedControlPlaneResponse(req.Method, req.ID, response.ID, accepted)'
http_accepted_variant = http_accepted_expression in processor_source and http_recorder_call in processor_source
if not http_accepted_variant:
    # Older patched source recorded only tools/call. HTTP Streamable readiness
    # requires the Control Plane receipt for tools/list (and accepted initialize
    # evidence); the stdio REA recorder independently filters to tools/call.
    old_method_only = 'accepted := req.Method == "tools/call" && response.Error == nil && responseCode >= http.StatusOK && responseCode < http.StatusMultipleChoices && post.err == nil && post.deliveryDisposition == controlplane.DeliveryDispositionAccepted'
    if old_method_only in processor_source:
        processor_source = processor_source.replace(old_method_only, http_accepted_expression, 1)
        processor_path.write_text(processor_source, encoding="utf-8")
    else:
        replace_once(
            processor_path,
            """		tunnelResponse = withResponseTiming(tunnelResponse, transportKind, startedAt, completedAt)

		post := p.postTunnelResponse(ttlCtx, cmd.RequestID(), tunnelResponse)
		if post.err != nil {""",
            """		tunnelResponse = withResponseTiming(tunnelResponse, transportKind, startedAt, completedAt)

		post := p.postTunnelResponseWithDisposition(ttlCtx, cmd.RequestID(), tunnelResponse)
		if recorder, ok := conn.(interface { RecordAcceptedControlPlaneResponse(string, jsonrpc.ID, jsonrpc.ID, bool) }); ok {
			accepted := response.Error == nil && responseCode >= http.StatusOK && responseCode < http.StatusMultipleChoices && post.err == nil && post.deliveryDisposition == controlplane.DeliveryDispositionAccepted
			recorder.RecordAcceptedControlPlaneResponse(req.Method, req.ID, response.ID, accepted)
		}
		if post.err != nil {""",
        )

install_exact(
    bundle / "dispatcher_delivery_disposition_test.go",
    root / "pkg/dispatcher/internal" / "buddy_delivery_disposition_test.go",
)

print("Applied process hardening and generation-bound REA channel readiness evidence")

# P1-5D: add request-scoped HTTP Streamable observation after the stdio baseline.
import subprocess
subprocess.run(
    [sys.executable, str(Path(__file__).with_name("patch_tunnel_client_http_observer.py")), str(root)],
    check=True,
)
