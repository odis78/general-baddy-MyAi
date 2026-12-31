#!/usr/bin/env python3
"""Install request-scoped HTTP Streamable observation for Buddy main and REA channels."""
from pathlib import Path
import sys

root = Path(sys.argv[1]).resolve()
bundle = Path(__file__).resolve().parent / "tunnel-client-runtime"

def replace_once(path: Path, old: str, new: str) -> None:
    source = path.read_text(encoding="utf-8")
    if new in source:
        return
    count = source.count(old)
    if count != 1:
        raise SystemExit(f"unexpected source shape in {path}: expected one anchor, found {count}")
    path.write_text(source.replace(old, new, 1), encoding="utf-8")

def install(source: str, destination: Path) -> None:
    src = bundle / source
    if not src.is_file():
        raise SystemExit("missing observer source: " + str(src))
    content = src.read_text(encoding="utf-8")
    if destination.exists():
        existing = destination.read_text(encoding="utf-8")
        if existing == content or existing.startswith(content + "\nfunc ObserveHTTPStreamableForwardingTransport"):
            return
        raise SystemExit("refusing to overwrite unexpected source: " + str(destination))
    destination.parent.mkdir(parents=True, exist_ok=True)
    destination.write_text(content, encoding="utf-8")

install("rea_http_request_observer.go", root / "pkg/mcpclient/rea_http_request_observer.go")
install("main_http_request_observer.go", root / "pkg/mcpclient/main_http_request_observer.go")
install("rea_http_request_observer_test.go", root / "pkg/mcpclient/rea_http_request_observer_test.go")
install("main_http_request_observer_test.go", root / "pkg/mcpclient/main_http_request_observer_test.go")

# Expose a distinct HTTP transport epoch and bind receipts to the current catalog revision.
p = root / "pkg/mcpclient/protocol_observation.go"
replace_once(p,
    "details.ToolsList.ObservedAt = copyObservationTime(details.ToolsList.ObservedAt)\n\tsnapshot := healthstate.ComponentSnapshot{",
    """details.ToolsList.ObservedAt = copyObservationTime(details.ToolsList.ObservedAt)
\tdetails.CatalogRevision = o.catalogRevision
\tif details.RequestResponse != nil {
\t\treceipt := *details.RequestResponse
\t\treceipt.AcceptedAt = copyObservationTime(receipt.AcceptedAt)
\t\tdetails.RequestResponse = &receipt
\t}
\tif details.Channel == "main" && details.Transport == string(runtimeconfig.MCPTransportHTTPStreamable) {
\t\tdetails.TransportState = details.ChildState
\t\tdetails.TransportEpoch = details.ChildGeneration
\t\tdetails.ChildState = ""
\t\tdetails.ChildGeneration = ""
\t}
\tsnapshot := healthstate.ComponentSnapshot{""",
)
replace_once(p,
    "o.details.ToolsList = healthstate.MCPToolsList{}\n\to.catalogActive = false",
    "o.details.ToolsList = healthstate.MCPToolsList{}\n\to.details.RequestResponse = nil\n\to.catalogActive = false",
)
replace_once(p,
    "o.catalogRevision++\n\treturn true",
    "o.catalogRevision++\n\to.details.RequestResponse = nil\n\treturn true",
)

# Each connected HTTP transport instance owns a fresh observation epoch. Every logical request
# gets its own handle in forwardingConnection, so parallel POST-SSE cannot
# overwrite a process-wide or transport-wide "last request".
p = root / "pkg/mcpclient/forwarding_transport_impl.go"
replace_once(p, '"net/http"\n\t"time"', '"net/http"\n\t"sync"\n\t"time"')
replace_once(p,
"""type forwardingTransport struct {
	base mcp.Transport
}""",
"""type forwardingTransport struct {
	base mcp.Transport
	httpObservation httpRequestObservation
}""")
replace_once(p,
"""return &forwardingConnection{
		base:            conn,
		generation:      capture.generation,
		generationKnown: capture.known,
	}, nil""",
"""httpGeneration := ""
	if t.httpObservation != nil {
		httpGeneration = t.httpObservation.beginHTTPTransport()
	}
	return &forwardingConnection{
		base:            conn,
		generation:      capture.generation,
		generationKnown: capture.known,
		httpObservation: t.httpObservation,
		httpGeneration:  httpGeneration,
		httpHandles:     make(map[jsonrpc.ID]*reaHTTPResponseHandle),
	}, nil""")
replace_once(p,
"""type forwardingConnection struct {
	base            mcp.Connection
	generation      uint64
	generationKnown bool
}""",
"""type forwardingConnection struct {
	base            mcp.Connection
	generation      uint64
	generationKnown bool
	httpObservation httpRequestObservation
	httpGeneration  string
	httpMu          sync.Mutex
	httpHandles     map[jsonrpc.ID]*reaHTTPResponseHandle
}""")
replace_once(p,
"""func (c *forwardingConnection) Close() error {
	if c.base == nil {
		return nil
	}
	return c.base.Close()
}""",
"""func (c *forwardingConnection) Close() error {
	if c == nil {
		return nil
	}
	c.clearHTTPHandles()
	if c.base == nil {
		if c.httpObservation != nil { c.httpObservation.closeHTTPTransport(c.httpGeneration) }
		return nil
	}
	err := c.base.Close()
	if c.httpObservation != nil { c.httpObservation.closeHTTPTransport(c.httpGeneration) }
	return err
}""")
replace_once(p,
"""	result := ForwardingWriteResult{StartedAt: time.Now()}
	err = c.base.Write(ctxWithHeaders, msg)
	result.CompletedAt = time.Now()
	if carrier != nil {
		result.StatusCode, result.ResponseHeaders = carrier.ResponseStatusAndHeaders()
	}

	if err != nil && shouldCloseAfterForwardingError(c.base, ctx, err) {
		_ = c.base.Close()
	}""",
"""	result := ForwardingWriteResult{StartedAt: time.Now()}
	var requestID jsonrpc.ID
	var handle *reaHTTPResponseHandle
	if request, ok := msg.(*jsonrpc.Request); ok && request != nil && c.httpObservation != nil {
		requestID = request.ID
		handle = c.httpObservation.beginHTTPRequest(c.httpGeneration, request, header.Get("Mcp-Protocol-Version"))
		if handle != nil {
			c.httpMu.Lock()
			c.httpHandles[requestID] = handle
			c.httpMu.Unlock()
		}
	}
	err = c.base.Write(ctxWithHeaders, msg)
	result.CompletedAt = time.Now()
	if carrier != nil {
		result.StatusCode, result.ResponseHeaders = carrier.ResponseStatusAndHeaders()
	}

	if err != nil || (result.StatusCode != 0 && (result.StatusCode < http.StatusOK || result.StatusCode >= http.StatusMultipleChoices)) {
		if handle != nil {
			c.httpMu.Lock()
			delete(c.httpHandles, requestID)
			c.httpMu.Unlock()
		}
		if err != nil && shouldCloseAfterForwardingError(c.base, ctx, err) {
			_ = c.base.Close()
			c.clearHTTPHandles()
			if c.httpObservation != nil { c.httpObservation.closeHTTPTransport(c.httpGeneration) }
		}
	}""",
)

replace_once(p,
"""	msg, err := c.base.Read(ctx)
	if err != nil && shouldCloseAfterForwardingError(c.base, ctx, err) {
		_ = c.base.Close()
	}
	return msg, err""",
"""	msg, err := c.base.Read(ctx)
	if err == nil && msg != nil {
		c.observeHTTPMessage(msg)
	}
	if err != nil && shouldCloseAfterForwardingError(c.base, ctx, err) {
		_ = c.base.Close()
		c.clearHTTPHandles()
		if c.httpObservation != nil { c.httpObservation.closeHTTPTransport(c.httpGeneration) }
	}
	return msg, err""",
)


# Attach the same request-scoped observer to the stateless Buddy main HTTP MCP endpoint.
p = root / "pkg/dispatcher/fxmodule.go"
replace_once(p,
"""			} else if canonical == types.ChannelHarpoon {
				transport = mcpclient.NewSerializedForwardingTransport(transport)
			}""",
"""			} else if canonical == types.DefaultChannel && p.ProtocolObservation != nil &&
				(binding.TransportKind == runtimeconfig.MCPTransportHTTPStreamable || binding.TransportKind == "") {
				transport = mcpclient.ObserveHTTPStreamableForwardingTransport(transport, p.ProtocolObservation)
			} else if canonical == types.Channel("rea") && p.REAObservation != nil &&
				(binding.TransportKind == runtimeconfig.MCPTransportHTTPStreamable || binding.TransportKind == "") {
				transport = mcpclient.ObserveHTTPStreamableForwardingTransport(transport, p.REAObservation)
			} else if canonical == types.ChannelHarpoon {
				transport = mcpclient.NewSerializedForwardingTransport(transport)
			}""",
)

# Bind request-scoped observers to the configured main and REA HTTP Streamable transports.
p = root / "pkg/mcpclient/rea_http_request_observer.go"
if "func ObserveHTTPStreamableForwardingTransport(" not in p.read_text(encoding="utf-8"):
    with p.open("a", encoding="utf-8") as f:
        f.write("""
func ObserveHTTPStreamableForwardingTransport(transport ForwardingTransport, observation httpRequestObservation) ForwardingTransport {
	forwarder, ok := transport.(*forwardingTransport)
	if !ok || forwarder == nil || observation == nil {
		return transport
	}
	forwarder.httpObservation = observation
	return transport
}

func (c *forwardingConnection) observeHTTPMessage(msg jsonrpc.Message) {
	if c == nil || c.httpObservation == nil || msg == nil {
		return
	}
	if notification, ok := msg.(*jsonrpc.Request); ok && notification != nil &&
		!notification.ID.IsValid() && notification.Method == "notifications/tools/list_changed" {
		c.httpObservation.observeHTTPMessage(c.httpGeneration, nil, notification)
		return
	}
	response, ok := msg.(*jsonrpc.Response)
	if !ok || response == nil || !response.ID.IsValid() {
		return
	}
	c.httpMu.Lock()
	handle := c.httpHandles[response.ID]
	c.httpMu.Unlock()
	if handle != nil {
		c.httpObservation.observeHTTPMessage(c.httpGeneration, handle, response)
	}
}

func (c *forwardingConnection) RecordAcceptedControlPlaneResponse(method string, requestID, responseID jsonrpc.ID, accepted bool) {
	if c == nil || c.httpObservation == nil || !requestID.IsValid() {
		return
	}
	c.httpMu.Lock()
	handle := c.httpHandles[requestID]
	c.httpMu.Unlock()
	if handle == nil {
		return
	}
	if c.httpObservation.acceptHTTPResponse(handle, method, requestID, responseID, accepted) {
		c.httpMu.Lock()
		delete(c.httpHandles, requestID)
		c.httpMu.Unlock()
		return
	}
	handle.mu.Lock()
	completed := handle.completed
	handle.mu.Unlock()
	if completed {
		c.httpMu.Lock()
		delete(c.httpHandles, requestID)
		c.httpMu.Unlock()
	}
}

func (c *forwardingConnection) clearHTTPHandles() {
	if c == nil {
		return
	}
	c.httpMu.Lock()
	clear(c.httpHandles)
	c.httpMu.Unlock()
}
""")

# The actual receipt is accepted only after Control Plane POST returns the
# explicit Accepted disposition for the exact initialize/tools/list response.
# The runtime patcher may already have installed this same terminal-response hook.
# Recognize that exact state instead of trying to replace the now-absent legacy anchor.
p = root / "pkg/dispatcher/internal/processor.go"
processor_source = p.read_text(encoding="utf-8")
accepted_expression = "accepted := response.Error == nil && responseCode >= http.StatusOK && responseCode < http.StatusMultipleChoices && post.err == nil && post.deliveryDisposition == controlplane.DeliveryDispositionAccepted"
recorder_call = "recorder.RecordAcceptedControlPlaneResponse(req.Method, req.ID, response.ID, accepted)"
disposition_post = "post := p.postTunnelResponseWithDisposition(ttlCtx, cmd.RequestID(), tunnelResponse)"
runtime_hook_installed = (
    accepted_expression in processor_source
    and recorder_call in processor_source
    and disposition_post in processor_source
)
if not runtime_hook_installed:
    legacy_method_only = "accepted := req.Method == \"tools/call\" && response.Error == nil && responseCode >= http.StatusOK && responseCode < http.StatusBadRequest && post.err == nil && post.deliveryDisposition == controlplane.DeliveryDispositionAccepted"
    if legacy_method_only in processor_source:
        processor_source = processor_source.replace(legacy_method_only, accepted_expression, 1)
        p.write_text(processor_source, encoding="utf-8")
    else:
        replace_once(p,
            """\t\ttunnelResponse = withResponseTiming(tunnelResponse, transportKind, startedAt, completedAt)

\t\tpost := p.postTunnelResponse(ttlCtx, cmd.RequestID(), tunnelResponse)
\t\tif post.err != nil {""",
            """\t\ttunnelResponse = withResponseTiming(tunnelResponse, transportKind, startedAt, completedAt)

\t\tpost := p.postTunnelResponseWithDisposition(ttlCtx, cmd.RequestID(), tunnelResponse)
\t\tif recorder, ok := conn.(interface { RecordAcceptedControlPlaneResponse(string, jsonrpc.ID, jsonrpc.ID, bool) }); ok {
\t\t\taccepted := response.Error == nil && responseCode >= http.StatusOK && responseCode < http.StatusMultipleChoices && post.err == nil && post.deliveryDisposition == controlplane.DeliveryDispositionAccepted
\t\t\trecorder.RecordAcceptedControlPlaneResponse(req.Method, req.ID, response.ID, accepted)
\t\t}
\t\tif post.err != nil {""")

# Keep the existing stdio observer lifecycle unchanged; HTTP uses request-scoped handles.
install("rea_http_request_observer_test.go", root / "pkg/mcpclient/rea_http_request_observer_test.go")

print("Installed request-scoped HTTP Streamable REA observer and post-delivery receipt hooks")
