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
install("main_http_request_observer.go", root / "pkg/mcpclient/main_http_request_observer.go")

# One stable epoch belongs to the cached HTTP transport. Every logical request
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
	httpGeneration string
}""")
replace_once(p,
"""return &forwardingConnection{
		base:            conn,
		generation:      capture.generation,
		generationKnown: capture.known,
	}, nil""",
"""return &forwardingConnection{
		base:            conn,
		generation:      capture.generation,
		generationKnown: capture.known,
		httpObservation: t.httpObservation,
		httpGeneration:  t.httpGeneration,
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
		return nil
	}
	return c.base.Close()
}""")
replace_once(p,
"""	if result.StatusCode != 0 && (result.StatusCode < http.StatusOK || result.StatusCode >= http.StatusMultipleChoices) {
		preserved, responseErr := preservedMCPError(msg, carrier)
		if preserved != nil {
			result.PreservedError = preserved
			return result, nil
		}
		if responseErr != nil {
			return result, responseErr
		}
	}

	return result, err
}""",
"""	if result.StatusCode != 0 && (result.StatusCode < http.StatusOK || result.StatusCode >= http.StatusMultipleChoices) {
		preserved, responseErr := preservedMCPError(msg, carrier)
		if preserved != nil {
			result.PreservedError = preserved
			return result, nil
		}
		if responseErr != nil {
			return result, responseErr
		}
	}

	if err == nil && result.PreservedError == nil &&
		(result.StatusCode == 0 || result.StatusCode >= http.StatusOK && result.StatusCode < http.StatusMultipleChoices) &&
		c.httpObservation != nil {
		if request, ok := msg.(*jsonrpc.Request); ok {
			protocolVersion := ""
			if header != nil {
				protocolVersion = header.Get("Mcp-Protocol-Version")
			}
			handle := c.httpObservation.beginHTTPRequest(c.httpGeneration, request, protocolVersion)
			if handle != nil {
				c.httpMu.Lock()
				if c.httpHandles == nil {
					c.httpHandles = make(map[jsonrpc.ID]*reaHTTPResponseHandle)
				}
				c.httpHandles[request.ID] = handle
				c.httpMu.Unlock()
			}
		}
	}
	return result, err
}""")
replace_once(p,
"""	msg, err := c.base.Read(ctx)
	if err == nil && msg != nil {
		c.observeHTTPMessage(msg)
	}
	if err != nil && shouldCloseAfterForwardingError(c.base, ctx, err) {""",
"""	msg, err := c.base.Read(ctx)
	if err == nil && msg != nil {
		c.observeREAHTTPMessage(msg)
	}
	if err != nil && shouldCloseAfterForwardingError(c.base, ctx, err) {""")

# Bind the REA observer only to its configured HTTP Streamable forwarding transport.
p = root / "pkg/mcpclient/rea_http_request_observer.go"
if "func ObserveHTTPStreamableForwardingTransport(" not in p.read_text(encoding="utf-8"):
    with p.open("a", encoding="utf-8") as f:
        f.write("""
func ObserveHTTPStreamableForwardingTransport(transport ForwardingTransport, observation *REAChannelObservation) ForwardingTransport {
	forwarder, ok := transport.(*forwardingTransport)
	if !ok || forwarder == nil || observation == nil {
		return transport
	}
	forwarder.reaObservation = observation
	forwarder.reaGeneration = observation.beginHTTPTransport()
	return transport
}

func (c *forwardingConnection) observeREAHTTPMessage(msg jsonrpc.Message) {
	if c == nil || c.reaObservation == nil || msg == nil {
		return
	}
	if notification, ok := msg.(*jsonrpc.Request); ok && notification != nil &&
		!notification.ID.IsValid() && notification.Method == "notifications/tools/list_changed" {
		c.reaObservation.observeHTTPMessage(c.reaGeneration, nil, notification)
		return
	}
	response, ok := msg.(*jsonrpc.Response)
	if !ok || response == nil || !response.ID.IsValid() {
		return
	}
	c.reaMu.Lock()
	handle := c.reaHandles[response.ID]
	c.reaMu.Unlock()
	if handle != nil {
		c.reaObservation.observeHTTPMessage(c.reaGeneration, handle, response)
	}
}

func (c *forwardingConnection) RecordAcceptedControlPlaneResponse(method string, requestID, responseID jsonrpc.ID, accepted bool) {
	if c == nil || c.reaObservation == nil || !requestID.IsValid() {
		return
	}
	c.reaMu.Lock()
	handle := c.reaHandles[requestID]
	c.reaMu.Unlock()
	if handle == nil {
		return
	}
	if c.reaObservation.acceptHTTPResponse(handle, method, requestID, responseID, accepted) {
		c.reaMu.Lock()
		delete(c.reaHandles, requestID)
		c.reaMu.Unlock()
		return
	}
	handle.mu.Lock()
	completed := handle.completed
	handle.mu.Unlock()
	if completed {
		c.reaMu.Lock()
		delete(c.reaHandles, requestID)
		c.reaMu.Unlock()
	}
}

func (c *forwardingConnection) clearREAHandles() {
	if c == nil {
		return
	}
	c.reaMu.Lock()
	clear(c.reaHandles)
	c.reaMu.Unlock()
}
""")

# REAChannelObservation is installed from the complete source bundle above.

# Dispatcher attaches the non-serializing HTTP observer. HTTP POST-SSE requests
# remain concurrent; stdio retains its existing serialized lifecycle wrapper.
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
			}""")

# The actual receipt is accepted only after Control Plane POST returns the
# explicit Accepted disposition for the exact initialize/tools/list response.
p = root / "pkg/dispatcher/internal/processor.go"
replace_once(p,
"""				accepted := req.Method == "tools/call" && response.Error == nil && responseCode >= http.StatusOK && responseCode < http.StatusBadRequest && post.err == nil && post.deliveryDisposition == controlplane.DeliveryDispositionAccepted
				recorder.RecordAcceptedControlPlaneResponse(req.Method, req.ID, response.ID, accepted)""",
"""				accepted := post.err == nil &&
					post.deliveryDisposition == controlplane.DeliveryDispositionAccepted &&
					responseCode >= http.StatusOK && responseCode < http.StatusMultipleChoices &&
					(req.Method == "initialize" || req.Method == "tools/list" || (req.Method == "tools/call" && response.Error == nil))
				recorder.RecordAcceptedControlPlaneResponse(req.Method, req.ID, response.ID, accepted)""")

# Keep the existing stdio observer lifecycle unchanged; HTTP uses request-scoped handles.
install("rea_http_request_observer_test.go", root / "pkg/mcpclient/rea_http_request_observer_test.go")

print("Installed request-scoped HTTP Streamable REA observer and post-delivery receipt hooks")
