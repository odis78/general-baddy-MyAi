package mcpclient

import (
    "sync"
    "time"

    "github.com/openai/tunnel-client/pkg/healthstate"
    "github.com/openai/tunnel-client/pkg/runtimeconfig"
    "github.com/openai/tunnel-client/pkg/types"
)

const (
    reaExpectedToolCount = 207
    reaDeliveryFreshness = 10 * time.Minute
)

type REAChannelObservation struct {
    *ProtocolObservation
    deliveryMu sync.Mutex
    acceptedGeneration string
    acceptedMethod string
    acceptedAt *time.Time
    acceptedRevision uint64
}

func NewREAChannelObservation(cfg *runtimeconfig.MCPConfig) *REAChannelObservation {
    observation := &ProtocolObservation{now: time.Now, state: "not_observed"}
    observation.details.Channel = types.Channel("rea").String()
    observation.details.Evidence = "same_child"
    if cfg == nil {
        observation.state = "disabled"
        observation.details.Evidence = "not_configured"
        return &REAChannelObservation{ProtocolObservation: observation}
    }

    var binding *runtimeconfig.MCPChannelBinding
    for i := range cfg.ChannelBindings {
        if cfg.ChannelBindings[i].Channel.Canonical() == types.Channel("rea") {
            binding = &cfg.ChannelBindings[i]
            break
        }
    }
    if binding == nil {
        observation.state = "disabled"
        observation.details.Evidence = "not_configured"
        return &REAChannelObservation{ProtocolObservation: observation}
    }

    kind := binding.TransportKind
    if kind == "" {
        kind = runtimeconfig.MCPTransportHTTPStreamable
    }
    observation.details.Transport = string(kind)
    switch kind {
    case runtimeconfig.MCPTransportStdio:
        observation.details.Evidence = "same_child"
        observation.details.ChildState = "not_started"
    case runtimeconfig.MCPTransportHTTPStreamable:
        observation.details.Evidence = "same_transport"
        observation.details.ChildState = "not_started"
    default:
        observation.details.Evidence = "unsupported_transport"
        observation.reason = "same_transport_evidence_unavailable"
    }
    return &REAChannelObservation{ProtocolObservation: observation}
}

func (o *REAChannelObservation) Name() string { return "mcp-rea" }

func (o *REAChannelObservation) RecordAcceptedResponse(generation, method string, accepted bool) bool {
    if o == nil || o.ProtocolObservation == nil || generation == "" || method != "tools/call" {
        return false
    }
    o.ProtocolObservation.mu.Lock()
    current := generation == o.ProtocolObservation.details.ChildGeneration &&
        o.ProtocolObservation.details.ChildState == "running" &&
        o.ProtocolObservation.details.Transport == string(runtimeconfig.MCPTransportStdio)
    revision := o.ProtocolObservation.catalogRevision
    at := o.ProtocolObservation.now().UTC()
    o.ProtocolObservation.mu.Unlock()
    if !current {
        return false
    }

    o.deliveryMu.Lock()
    defer o.deliveryMu.Unlock()
    if !accepted {
        o.acceptedGeneration = ""
        o.acceptedMethod = ""
        o.acceptedAt = nil
        o.acceptedRevision = 0
        return false
    }
    o.acceptedGeneration = generation
    o.acceptedMethod = method
    o.acceptedAt = &at
    o.acceptedRevision = revision
    return true
}

// RecordAcceptedToken binds an HTTP tools/list receipt to the exact discovery
// epoch and completed catalog revision. An accepted first page is not READY.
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
        o.clearAcceptedResponse()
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

func (o *REAChannelObservation) clearAcceptedResponseForGeneration(generation string) {
    if o == nil || o.ProtocolObservation == nil || generation == "" {
        return
    }
    o.ProtocolObservation.mu.Lock()
    current := generation == o.ProtocolObservation.details.ChildGeneration &&
        o.ProtocolObservation.details.ChildState == "running"
    o.ProtocolObservation.mu.Unlock()
    if current { o.clearAcceptedResponse() }
}

func (o *REAChannelObservation) clearAcceptedResponse() {
    if o == nil { return }
    o.deliveryMu.Lock()
    o.acceptedGeneration = ""
    o.acceptedMethod = ""
    o.acceptedAt = nil
    o.acceptedRevision = 0
    o.deliveryMu.Unlock()
}

func (o *REAChannelObservation) Snapshot(now time.Time) healthstate.ComponentSnapshot {
    if o == nil || o.ProtocolObservation == nil {
        return healthstate.ComponentSnapshot{
            Status: healthstate.StatusUnknown, State: "unavailable",
            ReasonCode: "rea_observer_unavailable", Limited: true,
        }
    }

    snapshot := o.ProtocolObservation.Snapshot(now)
    details, ok := snapshot.Details.(healthstate.MCPDetails)
    if !ok {
        snapshot.Status = healthstate.StatusUnknown
        snapshot.State = "unavailable"
        snapshot.ReasonCode = "rea_health_details_unavailable"
        snapshot.Limited = true
        return snapshot
    }

    details.ToolsList.ToolNames = nil
    o.deliveryMu.Lock()
    generation := o.acceptedGeneration
    method := o.acceptedMethod
    acceptedAt := copyObservationTime(o.acceptedAt)
    acceptedRevision := o.acceptedRevision
    o.deliveryMu.Unlock()

    requiredMethod := "tools/call"
    if details.Transport == string(runtimeconfig.MCPTransportHTTPStreamable) {
        requiredMethod = "tools/list"
    }
    accepted := generation != "" && generation == details.ChildGeneration &&
        method == requiredMethod && acceptedAt != nil &&
        acceptedRevision == details.CatalogRevision &&
        details.ToolsList.ObservedAt != nil && !acceptedAt.Before(*details.ToolsList.ObservedAt)
    details.RequestResponse = &healthstate.MCPRequestResponse{
        Accepted: accepted,
        Method: method,
        ChildGeneration: generation,
        CatalogRevision: acceptedRevision,
        AcceptedAt: acceptedAt,
    }

    finish := func() healthstate.ComponentSnapshot {
        if details.Transport == string(runtimeconfig.MCPTransportHTTPStreamable) {
            details.TransportState = details.ChildState
            details.TransportEpoch = details.ChildGeneration
            details.ChildState = ""
            details.ChildGeneration = ""
            if details.RequestResponse != nil {
                details.RequestResponse.TransportEpoch = generation
                details.RequestResponse.ChildGeneration = ""
            }
        }
        snapshot.Details = details
        return snapshot
    }

    switch snapshot.State {
    case "disabled":
        return finish()
    case "failed", "closed":
        snapshot.Status = healthstate.StatusDegraded
        return finish()
    }

    if details.Channel != "rea" ||
        (details.Transport != string(runtimeconfig.MCPTransportStdio) &&
            details.Transport != string(runtimeconfig.MCPTransportHTTPStreamable)) {
        snapshot.Status = healthstate.StatusUnknown
        snapshot.ReasonCode = "rea_unsupported_transport"
        return finish()
    }
    if details.ChildState != "running" || details.ChildGeneration == "" {
        snapshot.Status = healthstate.StatusUnknown
        if details.Transport == string(runtimeconfig.MCPTransportHTTPStreamable) {
            snapshot.ReasonCode = "rea_transport_not_running"
        } else {
            snapshot.ReasonCode = "rea_child_not_running"
        }
        return finish()
    }
    if !details.Initialize.OK || !details.Initialize.IdentityComplete || details.Initialize.Limited {
        snapshot.Status = healthstate.StatusUnknown
        snapshot.ReasonCode = "rea_initialize_incomplete"
        return finish()
    }
    if !details.ToolsList.OK || !details.ToolsList.Complete || details.ToolsList.Partial ||
        details.ToolsList.Limited || details.ToolsList.RetainedCount != reaExpectedToolCount {
        snapshot.Status = healthstate.StatusUnknown
        snapshot.ReasonCode = "rea_tools_catalog_incomplete"
        return finish()
    }
    if !accepted || acceptedRevision != details.CatalogRevision || acceptedAt == nil ||
        now.Sub(*acceptedAt) < -30*time.Second || now.Sub(*acceptedAt) > reaDeliveryFreshness {
        snapshot.Status = healthstate.StatusUnknown
        snapshot.ReasonCode = "rea_remote_delivery_unconfirmed"
        return finish()
    }

    snapshot.Status = healthstate.StatusOK
    snapshot.State = "ready"
    snapshot.ReasonCode = ""
    snapshot.ObservedAt = acceptedAt
    return finish()
}
