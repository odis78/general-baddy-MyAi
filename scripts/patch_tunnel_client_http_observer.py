#!/usr/bin/env python3
"""Install request-scoped HTTP Streamable REA observation into pinned Tunnel Client."""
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
        if existing == content or existing.startswith(content + "\\nfunc ObserveHTTPStreamableForwardingTransport"):
            return
        raise SystemExit("refusing to overwrite unexpected source: " + str(destination))
    destination.parent.mkdir(parents=True, exist_ok=True)
    destination.write_text(content, encoding="utf-8")

install("rea_http_request_observer.go", root / "pkg/mcpclient/rea_http_request_observer.go")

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
	reaObservation *REAChannelObservation
	reaGeneration string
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
		reaObservation:  t.reaObservation,
		reaGeneration:   t.reaGeneration,
		reaHandles:      make(map[jsonrpc.ID]*reaHTTPResponseHandle),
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
	reaObservation  *REAChannelObservation
	reaGeneration   string
	reaMu           sync.Mutex
	reaHandles      map[jsonrpc.ID]*reaHTTPResponseHandle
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
	c.clearREAHandles()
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
		c.reaObservation != nil {
		if request, ok := msg.(*jsonrpc.Request); ok {
			protocolVersion := ""
			if header != nil {
				protocolVersion = header.Get("Mcp-Protocol-Version")
			}
			handle := c.reaObservation.beginHTTPRequest(c.reaGeneration, request, protocolVersion)
			if handle != nil {
				c.reaMu.Lock()
				if c.reaHandles == nil {
					c.reaHandles = make(map[jsonrpc.ID]*reaHTTPResponseHandle)
				}
				c.reaHandles[request.ID] = handle
				c.reaMu.Unlock()
			}
		}
	}
	return result, err
}""")
replace_once(p,
"""	msg, err := c.base.Read(ctx)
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
		c.reaObservation.observeHTTPMessage(nil, notification)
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
		c.reaObservation.observeHTTPMessage(handle, response)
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

# Allow HTTP Streamable as a supported REA evidence transport. HTTP epoch starts
# when the forwarding observer is attached, not on each individual POST.
p = root / "pkg/mcpclient/rea_channel_observation.go"
replace_once(p,
""" if kind==runtimeconfig.MCPTransportStdio{o.details.ChildState="not_started"}else{o.details.Evidence="unsupported_transport";o.reason="same_child_evidence_unavailable"}""",
""" if kind==runtimeconfig.MCPTransportStdio || kind==runtimeconfig.MCPTransportHTTPStreamable{o.details.ChildState="not_started"}else{o.details.Evidence="unsupported_transport";o.reason="same_child_evidence_unavailable"}""")
replace_once(p,
""" if !accepted||method!="tools/call"{o.acceptedGeneration="";o.acceptedMethod="";o.acceptedAt=nil;return false}""",
""" if !accepted||method!="tools/list"{o.acceptedGeneration="";o.acceptedMethod="";o.acceptedAt=nil;return false}""")
replace_once(p,
""" accepted:=generation!=""&&generation==details.ChildGeneration&&method=="tools/call"&&acceptedAt!=nil""",
""" accepted:=generation!=""&&generation==details.ChildGeneration&&method=="tools/list"&&acceptedAt!=nil""")
replace_once(p,
""" if details.Channel!="rea"||details.Transport!=string(runtimeconfig.MCPTransportStdio){snapshot.Status=healthstate.StatusUnknown;snapshot.ReasonCode="rea_unsupported_transport";return snapshot}""",
""" if details.Channel!="rea"||(details.Transport!=string(runtimeconfig.MCPTransportStdio)&&details.Transport!=string(runtimeconfig.MCPTransportHTTPStreamable)){snapshot.Status=healthstate.StatusUnknown;snapshot.ReasonCode="rea_unsupported_transport";return snapshot}""")

# Dispatcher attaches the non-serializing HTTP observer. HTTP POST-SSE requests
# remain concurrent; stdio retains its existing serialized lifecycle wrapper.
p = root / "pkg/dispatcher/fxmodule.go"
replace_once(p,
"""			} else if canonical == types.ChannelHarpoon {
				transport = mcpclient.NewSerializedForwardingTransport(transport)
			}""",
"""			} else if canonical == types.Channel("rea") && binding.TransportKind == runtimeconfig.MCPTransportHTTPStreamable && p.REAObservation != nil {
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
"""				accepted := (req.Method == "initialize" || req.Method == "tools/list") &&
					responseCode >= http.StatusOK && responseCode < http.StatusMultipleChoices &&
					post.err == nil && post.deliveryDisposition == controlplane.DeliveryDispositionAccepted
				recorder.RecordAcceptedControlPlaneResponse(req.Method, req.ID, response.ID, accepted)""")

# For the stdio path, stage a response on its own logical connection and publish
# it only after the same Control Plane delivery callback. Keep staged receipt
# fields outside clearLifecycleStateLocked so the processor can acknowledge after
# Read has released the serialized lifecycle slot.
p = root / "pkg/mcpclient/serialized_forwarding_transport.go"
replace_once(p,
"""	observationWriteReady bool
}""",
"""	observationWriteReady bool
	pendingObservationResponse *jsonrpc.Response
	pendingObservationToken protocolObservationToken
	pendingObservationMethod string
	pendingObservationCallerID jsonrpc.ID
	pendingObservationExpectedID jsonrpc.ID
	pendingObservationGeneration string
}""")
replace_once(p,
"""    if method != "tools/call" || !requestID.IsValid() || !responseID.IsValid() || requestID != responseID {
        return
    }
    c.transport.reaObservation.RecordAcceptedResponse(c.observationGeneration, method, accepted)
}""",
"""    if (method != "initialize" && method != "tools/list") || !requestID.IsValid() || !responseID.IsValid() || requestID != responseID {
        return
    }
    c.stateMu.Lock()
    matched := c.pendingObservationResponse != nil &&
        c.pendingObservationMethod == method &&
        c.pendingObservationCallerID == requestID &&
        c.pendingObservationExpectedID.IsValid() &&
        c.pendingObservationResponse.ID == c.pendingObservationExpectedID
    token := c.pendingObservationToken
    response := c.pendingObservationResponse
    generation := c.pendingObservationGeneration
    if matched {
        c.pendingObservationResponse = nil
        c.pendingObservationToken = protocolObservationToken{}
        c.pendingObservationMethod = ""
        c.pendingObservationCallerID = jsonrpc.ID{}
        c.pendingObservationExpectedID = jsonrpc.ID{}
        c.pendingObservationGeneration = ""
    }
    c.stateMu.Unlock()
    if !matched || !c.currentGeneration() {
        return
    }
    if !accepted {
        if method == "tools/list" {
            c.transport.reaObservation.RecordAcceptedResponse(generation, method, false)
        }
        return
    }
    if !c.transport.observation.responseAccepted(token, response) {
        return
    }
    if method == "tools/list" {
        c.transport.reaObservation.RecordAcceptedResponse(generation, method, true)
    }
}""")
replace_once(p,
"""	if request, ok := msg.(*jsonrpc.Request); ok && request != nil && !request.ID.IsValid() && request.Method == "notifications/tools/list_changed" {
		c.transport.observation.listChanged(c.observationGeneration)
		return
	}""",
"""	if request, ok := msg.(*jsonrpc.Request); ok && request != nil && !request.ID.IsValid() && request.Method == "notifications/tools/list_changed" {
		c.transport.observation.listChanged(c.observationGeneration)
		if c.transport.reaObservation != nil {
			c.transport.reaObservation.RecordAcceptedResponse(c.observationGeneration, "tools/list", false)
		}
		return
	}""")
replace_once(p,
"""	if matched {
		c.transport.observation.response(token, response)
	}
}""",
"""	if matched {
		c.stateMu.Lock()
		c.pendingObservationResponse = response
		c.pendingObservationToken = token
		c.pendingObservationMethod = c.requestMethod
		c.pendingObservationCallerID = c.callerID
		c.pendingObservationExpectedID = c.expectedID
		c.pendingObservationGeneration = c.observationGeneration
		c.stateMu.Unlock()
	}
}""")

# Unit-level request-scoped observer tests are included in the bundle.
install("rea_http_request_observer_test.go", root / "pkg/mcpclient/rea_http_request_observer_test.go")

print("Installed request-scoped HTTP Streamable REA observer and post-delivery receipt hooks")
