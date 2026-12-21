package mcpclient

import (
	"time"

	"github.com/openai/tunnel-client/pkg/healthstate"
	"github.com/openai/tunnel-client/pkg/runtimeconfig"
	"github.com/openai/tunnel-client/pkg/types"
)

// REAChannelObservation is a separate, passive observation owner for the
// configured REA stdio channel. It deliberately reuses the bounded protocol
// observation implementation while keeping an independent state object,
// generation, mutex, catalog revision, and health component name.
//
// This first integration stage reports observed protocol traffic only. It does
// not assert REA readiness: prompts/list, binary_session identity, and accepted
// Control Plane delivery receipts are not yet part of this evidence contract.
type REAChannelObservation struct {
	*ProtocolObservation
}

// NewREAChannelObservation constructs an independent observer for canonical
// channel "rea". It never falls back to the main channel configuration.
func NewREAChannelObservation(cfg *runtimeconfig.MCPConfig) *REAChannelObservation {
	observation := &ProtocolObservation{now: time.Now, state: "not_observed"}
	observation.details.Channel = types.Channel("rea").String()
	observation.details.Evidence = "same_child"

	if cfg == nil {
		observation.state = "disabled"
		observation.details.Evidence = "not_configured"
		return &REAChannelObservation{ProtocolObservation: observation}
	}

	binding := cfg.ChannelBindingFor(types.Channel("rea"))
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
	if kind == runtimeconfig.MCPTransportStdio {
		observation.details.ChildState = "not_started"
	} else {
		observation.details.Evidence = "unsupported_transport"
		observation.reason = "same_child_evidence_unavailable"
	}
	return &REAChannelObservation{ProtocolObservation: observation}
}

// Name keeps REA evidence separate from the existing /health/mcp component.
func (o *REAChannelObservation) Name() string { return "mcp-rea" }

// Snapshot is intentionally never StatusOK for this incomplete evidence stage.
// The observer is diagnostic only until all REA readiness gates are implemented.
func (o *REAChannelObservation) Snapshot(now time.Time) healthstate.ComponentSnapshot {
	if o == nil || o.ProtocolObservation == nil {
		return healthstate.ComponentSnapshot{
			Status: healthstate.StatusUnknown,
			State: "unavailable",
			ReasonCode: "rea_observer_unavailable",
			Limited: true,
		}
	}
	snapshot := o.ProtocolObservation.Snapshot(now)
	// REA health is a diagnostic projection, not a catalog export. Keep the
	// bounded count/completeness metadata but never expose raw tool names.
	if details, ok := snapshot.Details.(healthstate.MCPDetails); ok {
		details.ToolsList.ToolNames = nil
		snapshot.Details = details
	} else {
		snapshot.Status = healthstate.StatusUnknown
		snapshot.State = "unavailable"
		snapshot.ReasonCode = "rea_health_details_unavailable"
		snapshot.Limited = true
		return snapshot
	}
	switch snapshot.State {
	case "disabled":
		return snapshot
	case "failed", "closed":
		snapshot.Status = healthstate.StatusDegraded
		return snapshot
	default:
		snapshot.Status = healthstate.StatusUnknown
		snapshot.ReasonCode = "rea_readiness_evidence_incomplete"
		return snapshot
	}
}
