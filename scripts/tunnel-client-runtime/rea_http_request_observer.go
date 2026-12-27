package mcpclient

import (
	"sync"

	"github.com/modelcontextprotocol/go-sdk/jsonrpc"
)

// reaHTTPResponseHandle is scoped to one JSON-RPC request on one forwarding
// connection. It is never stored as a transport-wide "last request".
type httpRequestObservation interface {
    beginHTTPTransport() string
    closeHTTPTransport(string)
    protocolVersion() string
    beginHTTPRequest(string, *jsonrpc.Request, string) *reaHTTPResponseHandle
    observeHTTPMessage(string, *reaHTTPResponseHandle, jsonrpc.Message)
    acceptHTTPResponse(*reaHTTPResponseHandle, string, jsonrpc.ID, jsonrpc.ID, bool) bool
}

type reaHTTPResponseHandle struct {
	mu        sync.Mutex
	generation string
	method    string
	requestID jsonrpc.ID
	token     protocolObservationToken
	response  *jsonrpc.Response
	completed bool
}

func (o *REAChannelObservation) beginHTTPTransport() string {
	if o == nil || o.ProtocolObservation == nil {
		return ""
	}
	generation := o.ProtocolObservation.beginChild()
	o.ProtocolObservation.childStarted(generation)
	o.ProtocolObservation.mu.Lock()
	if generation == o.ProtocolObservation.details.ChildGeneration && o.ProtocolObservation.details.ChildState == "running" {
		o.ProtocolObservation.details.Evidence = "same_transport"
	}
	o.ProtocolObservation.mu.Unlock()
	return generation
}

func (o *REAChannelObservation) closeHTTPTransport(generation string) {
    if o == nil || o.ProtocolObservation == nil || generation == "" { return }
    o.ProtocolObservation.mu.Lock()
    current := generation == o.ProtocolObservation.details.ChildGeneration
    o.ProtocolObservation.mu.Unlock()
    if !current { return }
    o.ProtocolObservation.childClosed(generation, "http_transport_closed")
    o.clearAcceptedResponse()
}

func (o *REAChannelObservation) protocolVersion() string {
	if o == nil || o.ProtocolObservation == nil {
		return ""
	}
	o.ProtocolObservation.mu.Lock()
	defer o.ProtocolObservation.mu.Unlock()
	return o.ProtocolObservation.details.Initialize.ProtocolVersion
}

func (o *REAChannelObservation) beginHTTPRequest(generation string, req *jsonrpc.Request, protocolVersion string) *reaHTTPResponseHandle {
	if o == nil || o.ProtocolObservation == nil || req == nil || !req.ID.IsValid() {
		return nil
	}
	if req.Method != "initialize" && req.Method != "tools/list" {
		return nil
	}
	if protocolVersion == "" && req.Method == "tools/list" {
		protocolVersion = o.protocolVersion()
	}
	token := o.ProtocolObservation.requestWritten(generation, req, protocolVersion)
	if token.generation == "" {
		return nil
	}
	return &reaHTTPResponseHandle{
		generation: generation,
		method: req.Method,
		requestID: req.ID,
		token: token,
	}
}

func (o *REAChannelObservation) observeHTTPMessage(generation string, handle *reaHTTPResponseHandle, msg jsonrpc.Message) {
	if o == nil || o.ProtocolObservation == nil || msg == nil {
		return
	}
	if notification, ok := msg.(*jsonrpc.Request); ok && notification != nil &&
		!notification.ID.IsValid() && notification.Method == "notifications/tools/list_changed" {
		o.ProtocolObservation.listChanged(generation)
		o.clearAcceptedResponseForGeneration(generation)
		return
	}
	response, ok := msg.(*jsonrpc.Response)
	if !ok || response == nil || handle == nil {
		return
	}
	handle.mu.Lock()
	defer handle.mu.Unlock()
	if handle.completed || handle.generation != generation || !response.ID.IsValid() || response.ID != handle.requestID {
		return
	}
	copy := *response
	copy.Result = append([]byte(nil), response.Result...)
	handle.response = &copy
}

func (o *REAChannelObservation) clearAcceptedResponseForGeneration(generation string) {
	if o == nil || o.ProtocolObservation == nil || generation == "" {
		return
	}
	o.ProtocolObservation.mu.Lock()
	current := generation == o.ProtocolObservation.details.ChildGeneration && o.ProtocolObservation.details.ChildState == "running"
	o.ProtocolObservation.mu.Unlock()
	if current {
		o.clearAcceptedResponse()
	}
}

func (o *REAChannelObservation) clearAcceptedResponse() {
	if o == nil {
		return
	}
	o.deliveryMu.Lock()
	o.acceptedGeneration = ""
	o.acceptedMethod = ""
	o.acceptedAt = nil
	o.deliveryMu.Unlock()
}

// acceptHTTPResponse publishes protocol evidence only after the exact terminal
// response has been accepted by the Control Plane. A failed, cancelled,
// incomplete, or mismatched request can never produce a receipt.
func (o *REAChannelObservation) acceptHTTPResponse(
	handle *reaHTTPResponseHandle,
	method string,
	requestID, responseID jsonrpc.ID,
	accepted bool,
) bool {
	if o == nil || o.ProtocolObservation == nil || handle == nil {
		return false
	}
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
			o.ProtocolObservation.mu.Lock()
			current := o.ProtocolObservation.tokenMatchesLocked(token)
			o.ProtocolObservation.mu.Unlock()
			if current { o.clearAcceptedResponse() }
		}
		return false
	}
	if !o.ProtocolObservation.responseAccepted(token, response) {
		return false
	}
	if method == "tools/list" {
		return o.RecordAcceptedToken(token, true)
	}
	return true
}

 
// responseAccepted publishes only a response whose request token still belongs
// to the active transport epoch and discovery revision. It prevents a late
// response from an earlier initialize/tools/list sequence from refreshing READY.
func (o *ProtocolObservation) responseAccepted(token protocolObservationToken, response *jsonrpc.Response) bool {
	if o == nil || response == nil {
		return false
	}
	o.mu.Lock()
	current := o.tokenMatchesLocked(token)
	o.mu.Unlock()
	if !current {
		return false
	}
	o.response(token, response)
	o.mu.Lock()
	defer o.mu.Unlock()
	if !o.tokenMatchesLocked(token) {
		return false
	}
	switch token.method {
	case "initialize":
		return o.details.Initialize.OK && !o.details.Initialize.Limited
	case "tools/list":
		return o.details.ToolsList.OK && o.details.ToolsList.Complete && !o.details.ToolsList.Partial && !o.details.ToolsList.Limited && o.details.ToolsList.ObservedAt != nil
	default:
		return false
	}
}

 
// RecordAcceptedToken binds the Control Plane receipt to the exact discovery
// epoch and catalog revision, not merely to a channel generation or method.
func (o *REAChannelObservation) RecordAcceptedToken(token protocolObservationToken, accepted bool) bool {
	if o == nil || o.ProtocolObservation == nil || token.method != "tools/list" {
		if o != nil { o.clearAcceptedResponse() }
		return false
	}
	if !accepted {
		o.clearAcceptedResponse()
		return false
	}
	o.ProtocolObservation.mu.Lock()
	if !o.ProtocolObservation.tokenMatchesLocked(token) ||
		!o.ProtocolObservation.details.ToolsList.OK ||
		!o.ProtocolObservation.details.ToolsList.Complete ||
		o.ProtocolObservation.details.ToolsList.Partial ||
		o.ProtocolObservation.details.ToolsList.Limited ||
		o.ProtocolObservation.details.ToolsList.ObservedAt == nil {
		o.ProtocolObservation.mu.Unlock()
		return false
	}
	at := o.ProtocolObservation.now().UTC()
	o.deliveryMu.Lock()
	o.acceptedGeneration = token.generation
	o.acceptedMethod = token.method
	o.acceptedAt = &at
	o.acceptedRevision = token.revision
	o.deliveryMu.Unlock()
	o.ProtocolObservation.mu.Unlock()
	return true
}
