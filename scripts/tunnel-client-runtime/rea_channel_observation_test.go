package mcpclient

import (
	"testing"
	"time"

	"github.com/openai/tunnel-client/pkg/healthstate"
	"github.com/openai/tunnel-client/pkg/runtimeconfig"
	"github.com/openai/tunnel-client/pkg/types"
)

func TestREAChannelObservationIsIndependentAndNeverReady(t *testing.T) {
	cfg := &runtimeconfig.MCPConfig{ChannelBindings: []runtimeconfig.MCPChannelBinding{{
		Channel: types.Channel("rea"), TransportKind: runtimeconfig.MCPTransportStdio,
	}}}
	observation := NewREAChannelObservation(cfg)
	if observation == nil || observation.ProtocolObservation == nil {
		t.Fatal("REA observation was not constructed")
	}
	if observation.Name() != "mcp-rea" {
		t.Fatalf("component name = %q, want mcp-rea", observation.Name())
	}
	snapshot := observation.Snapshot(time.Now())
	if snapshot.Status != healthstate.StatusUnknown {
		t.Fatalf("initial REA status = %q, want unknown", snapshot.Status)
	}
	details, ok := snapshot.Details.(healthstate.MCPDetails)
	if !ok {
		t.Fatalf("details type = %T, want healthstate.MCPDetails", snapshot.Details)
	}
	if details.Channel != "rea" || details.Transport != string(runtimeconfig.MCPTransportStdio) || details.ChildState != "not_started" {
		t.Fatalf("unexpected REA details: channel=%q transport=%q child=%q", details.Channel, details.Transport, details.ChildState)
	}
}

func TestREAChannelObservationDoesNotBorrowMainBinding(t *testing.T) {
	cfg := &runtimeconfig.MCPConfig{ChannelBindings: []runtimeconfig.MCPChannelBinding{{
		Channel: types.DefaultChannel, TransportKind: runtimeconfig.MCPTransportStdio,
	}}}
	observation := NewREAChannelObservation(cfg)
	snapshot := observation.Snapshot(time.Now())
	if snapshot.Status != healthstate.StatusDisabled || snapshot.State != "disabled" {
		t.Fatalf("unconfigured REA channel status/state = %q/%q, want disabled/disabled", snapshot.Status, snapshot.State)
	}
	details := snapshot.Details.(healthstate.MCPDetails)
	if details.Channel != "rea" || details.Evidence != "not_configured" {
		t.Fatalf("REA observer borrowed main binding: %+v", details)
	}
}

func TestREAChannelObservationRejectsNonStdioReadinessEvidence(t *testing.T) {
	cfg := &runtimeconfig.MCPConfig{ChannelBindings: []runtimeconfig.MCPChannelBinding{{
		Channel: types.Channel("rea"), TransportKind: runtimeconfig.MCPTransportHTTPStreamable,
	}}}
	observation := NewREAChannelObservation(cfg)
	snapshot := observation.Snapshot(time.Now())
	if snapshot.Status != healthstate.StatusUnknown || snapshot.ReasonCode != "rea_readiness_evidence_incomplete" {
		t.Fatalf("non-stdio REA status/reason = %q/%q", snapshot.Status, snapshot.ReasonCode)
	}
	details := snapshot.Details.(healthstate.MCPDetails)
	if details.Evidence != "unsupported_transport" {
		t.Fatalf("non-stdio REA evidence = %q, want unsupported_transport", details.Evidence)
	}
}


func TestREAHealthSnapshotDoesNotExposeRawToolNames(t *testing.T) {
	observation := NewREAChannelObservation(&runtimeconfig.MCPConfig{ChannelBindings: []runtimeconfig.MCPChannelBinding{{
		Channel: types.Channel("rea"), TransportKind: runtimeconfig.MCPTransportStdio,
	}}})
	observation.ProtocolObservation.mu.Lock()
	observation.ProtocolObservation.details.ToolsList.ToolNames = []string{"private_tool_name"}
	observation.ProtocolObservation.details.ToolsList.RetainedCount = 1
	observation.ProtocolObservation.mu.Unlock()

	snapshot := observation.Snapshot(time.Now())
	details, ok := snapshot.Details.(healthstate.MCPDetails)
	if !ok {
		t.Fatalf("details type = %T, want healthstate.MCPDetails", snapshot.Details)
	}
	if len(details.ToolsList.ToolNames) != 0 {
		t.Fatalf("REA health exposed raw tool names: %v", details.ToolsList.ToolNames)
	}
	if details.ToolsList.RetainedCount != 1 {
		t.Fatalf("bounded retained count = %d, want 1", details.ToolsList.RetainedCount)
	}
}

func TestStdioFactoryAssignsREAObserverOnlyToREAChild(t *testing.T) {
	observation := NewREAChannelObservation(&runtimeconfig.MCPConfig{ChannelBindings: []runtimeconfig.MCPChannelBinding{{
		Channel: types.Channel("rea"), TransportKind: runtimeconfig.MCPTransportStdio,
	}}})
	mainObservation := NewProtocolObservation(&runtimeconfig.MCPConfig{ChannelBindings: []runtimeconfig.MCPChannelBinding{{
		Channel: types.DefaultChannel, TransportKind: runtimeconfig.MCPTransportStdio,
	}}}, nil)
	factory := newStdioCommandTransportFactory(nil, nil, nil)
	factory.observation = mainObservation
factory.reaObservation = observation

	reaChild := factory.transportForChannel(types.Channel("rea"))
	if reaChild.observation != observation.ProtocolObservation {
		t.Fatal("REA child does not share the REA observer instance")
	}
	mainChild := factory.transportForChannel(types.DefaultChannel)
	if mainChild.observation != mainObservation {
		t.Fatal("main child no longer receives its original main-channel observer")
	}
	if mainChild.observation == reaChild.observation {
		t.Fatal("main and REA unexpectedly share one observer instance")
	}
	if reaChild == mainChild {
		t.Fatal("main and REA unexpectedly share one stdio child")
	}
}