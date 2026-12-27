package mcpclient

import (
    "github.com/modelcontextprotocol/go-sdk/jsonrpc"
    "github.com/openai/tunnel-client/pkg/healthstate"
)

// ProtocolObservation implements the same request-scoped observer contract as
// REAChannelObservation for the stateless Buddy HTTP MCP main channel.
func (o *ProtocolObservation) beginHTTPTransport() string {
    if o == nil { return "" }
    generation := o.beginChild()
    o.childStarted(generation)
    o.mu.Lock()
    if generation == o.details.ChildGeneration && o.details.ChildState == "running" {
        o.details.Evidence = "same_transport"
    }
    o.mu.Unlock()
    return generation
}

func (o *ProtocolObservation) closeHTTPTransport(generation string) {
    if o == nil || generation == "" { return }
    o.childClosed(generation, "http_transport_closed")
}

func (o *ProtocolObservation) protocolVersion() string {
    if o == nil { return "" }
    o.mu.Lock()
    defer o.mu.Unlock()
    return o.details.Initialize.ProtocolVersion
}

func (o *ProtocolObservation) beginHTTPRequest(
    generation string,
    req *jsonrpc.Request,
    protocolVersion string,
) *reaHTTPResponseHandle {
    if o == nil || req == nil || !req.ID.IsValid() ||
        (req.Method != "initialize" && req.Method != "tools/list") {
        return nil
    }
    if protocolVersion == "" && req.Method == "tools/list" {
        protocolVersion = o.protocolVersion()
    }
    token := o.requestWritten(generation, req, protocolVersion)
    if token.generation == "" { return nil }
    return &reaHTTPResponseHandle{
        generation: generation,
        method: req.Method,
        requestID: req.ID,
        token: token,
    }
}

func (o *ProtocolObservation) observeHTTPMessage(
    generation string,
    handle *reaHTTPResponseHandle,
    msg jsonrpc.Message,
) {
    if o == nil || msg == nil { return }
    if notification, ok := msg.(*jsonrpc.Request); ok && notification != nil &&
        !notification.ID.IsValid() && notification.Method == "notifications/tools/list_changed" {
        o.listChanged(generation)
        return
    }
    response, ok := msg.(*jsonrpc.Response)
    if !ok || response == nil || handle == nil { return }
    handle.mu.Lock()
    defer handle.mu.Unlock()
    if handle.completed || handle.generation != generation ||
        !response.ID.IsValid() || response.ID != handle.requestID {
        return
    }
    copy := *response
    copy.Result = append([]byte(nil), response.Result...)
    handle.response = &copy
}

func (o *ProtocolObservation) acceptHTTPResponse(
    handle *reaHTTPResponseHandle,
    method string,
    requestID, responseID jsonrpc.ID,
    accepted bool,
) bool {
    if o == nil || handle == nil { return false }
    handle.mu.Lock()
    if handle.completed {
        handle.mu.Unlock()
        return false
    }
    if method != handle.method || !requestID.IsValid() || !responseID.IsValid() ||
        requestID != handle.requestID || responseID != handle.requestID ||
        handle.response == nil || handle.response.ID != handle.requestID {
        handle.mu.Unlock()
        return false
    }
    handle.completed = true
    token := handle.token
    response := handle.response
    handle.mu.Unlock()

    if !accepted {
        if method == "tools/list" {
            o.mu.Lock()
            if o.tokenMatchesLocked(token) { o.details.RequestResponse = nil }
            o.mu.Unlock()
        }
        return false
    }
    if !o.responseAccepted(token, response) { return false }
    if method == "tools/list" {
        o.mu.Lock()
        defer o.mu.Unlock()
        if !o.tokenMatchesLocked(token) ||
            !o.details.ToolsList.OK || !o.details.ToolsList.Complete ||
            o.details.ToolsList.Partial || o.details.ToolsList.Limited ||
            o.details.ToolsList.ObservedAt == nil {
            return false
        }
        at := o.now().UTC()
        o.details.RequestResponse = &healthstate.MCPRequestResponse{
            Accepted: true,
            Method: "tools/list",
            TransportEpoch: token.generation,
            CatalogRevision: token.revision,
            AcceptedAt: &at,
        }
    }
    return true
}
