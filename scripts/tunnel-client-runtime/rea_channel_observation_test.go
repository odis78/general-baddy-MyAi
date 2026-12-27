package mcpclient

import (
    "encoding/json"
    "testing"
    "time"

    "github.com/modelcontextprotocol/go-sdk/jsonrpc"
    "github.com/openai/tunnel-client/pkg/healthstate"
    "github.com/openai/tunnel-client/pkg/runtimeconfig"
    "github.com/openai/tunnel-client/pkg/types"
)

func readyREA(t *testing.T) (*REAChannelObservation, string) {
    t.Helper()
    cfg := &runtimeconfig.MCPConfig{ChannelBindings: []runtimeconfig.MCPChannelBinding{{
        Channel: types.Channel("rea"), TransportKind: runtimeconfig.MCPTransportStdio,
    }}}
    observation := NewREAChannelObservation(cfg)
    generation := observation.ProtocolObservation.beginChild()
    observation.ProtocolObservation.childStarted(generation)
    observedAt := time.Now().UTC()
    observation.ProtocolObservation.mu.Lock()
    observation.ProtocolObservation.details.Initialize = healthstate.MCPInitialize{
        OK: true, IdentityComplete: true, ObservedAt: &observedAt,
    }
    observation.ProtocolObservation.details.ToolsList = healthstate.MCPToolsList{
        OK: true, Complete: true, RetainedCount: reaExpectedToolCount, ObservedAt: &observedAt,
    }
    observation.ProtocolObservation.state = "discovered"
    observation.ProtocolObservation.mu.Unlock()
    return observation, generation
}

func TestREAChannelObservationIsIndependentAndNeverReadyWithoutDelivery(t *testing.T) {
    observation := NewREAChannelObservation(&runtimeconfig.MCPConfig{ChannelBindings: []runtimeconfig.MCPChannelBinding{{
        Channel: types.Channel("rea"), TransportKind: runtimeconfig.MCPTransportStdio,
    }}})
    if observation.Name() != "mcp-rea" { t.Fatalf("name=%q", observation.Name()) }
    snapshot := observation.Snapshot(time.Now())
    if snapshot.Status != healthstate.StatusUnknown { t.Fatalf("initial status=%q", snapshot.Status) }
    details := snapshot.Details.(healthstate.MCPDetails)
    if details.Channel != "rea" || details.Transport != "stdio" || details.ChildState != "not_started" {
        t.Fatalf("details=%+v", details)
    }
}

func TestREAChannelObservationDoesNotBorrowMainBinding(t *testing.T) {
    observation := NewREAChannelObservation(&runtimeconfig.MCPConfig{ChannelBindings: []runtimeconfig.MCPChannelBinding{{
        Channel: types.DefaultChannel, TransportKind: runtimeconfig.MCPTransportStdio,
    }}})
    snapshot := observation.Snapshot(time.Now())
    if snapshot.Status != healthstate.StatusDisabled || snapshot.State != "disabled" {
        t.Fatalf("status/state=%q/%q", snapshot.Status, snapshot.State)
    }
    details := snapshot.Details.(healthstate.MCPDetails)
    if details.Channel != "rea" || details.Evidence != "not_configured" {
        t.Fatalf("details=%+v", details)
    }
}

func TestREAChannelObservationHTTPTransportRequiresActiveEpoch(t *testing.T) {
    observation := NewREAChannelObservation(&runtimeconfig.MCPConfig{ChannelBindings: []runtimeconfig.MCPChannelBinding{{
        Channel: types.Channel("rea"), TransportKind: runtimeconfig.MCPTransportHTTPStreamable,
    }}})
    snapshot := observation.Snapshot(time.Now())
    if snapshot.Status != healthstate.StatusUnknown || snapshot.ReasonCode != "rea_transport_not_running" {
        t.Fatalf("status/reason=%q/%q", snapshot.Status, snapshot.ReasonCode)
    }
    details := snapshot.Details.(healthstate.MCPDetails)
    if details.TransportState != "not_started" || details.TransportEpoch != "" ||
        details.ChildState != "" || details.ChildGeneration != "" {
        t.Fatalf("HTTP transport details=%+v", details)
    }
}

func TestREAChannelObservationRequiresAcceptedCurrentToolsList(t *testing.T) {
    observation, generation := readyREA(t)
    observation.ProtocolObservation.mu.Lock()
    observation.ProtocolObservation.details.Transport = string(runtimeconfig.MCPTransportHTTPStreamable)
    observation.ProtocolObservation.details.Evidence = "same_transport"
    observation.ProtocolObservation.mu.Unlock()
    if observation.Snapshot(time.Now()).Status == healthstate.StatusOK {
        t.Fatal("local discovery incorrectly promoted READY")
    }

    id := mustMakeID(t, "tools-list-receipt")
    token := observation.ProtocolObservation.requestWritten(generation, &jsonrpc.Request{ID: id, Method: "tools/list"}, "")
    result, err := json.Marshal(map[string]any{"tools": reaHTTPTools(t)})
    if err != nil { t.Fatal(err) }
    response := &jsonrpc.Response{ID: id, Result: result}
    if !observation.ProtocolObservation.responseAccepted(token, response) { t.Fatal("current tools/list response rejected") }
    if !observation.RecordAcceptedToken(token, true) { t.Fatal("accepted response receipt rejected") }

    snapshot := observation.Snapshot(time.Now())
    if snapshot.Status != healthstate.StatusOK || snapshot.State != "ready" {
        t.Fatalf("status/state=%q/%q", snapshot.Status, snapshot.State)
    }
    details := snapshot.Details.(healthstate.MCPDetails)
    if details.RequestResponse == nil || !details.RequestResponse.Accepted ||
        details.RequestResponse.TransportEpoch != details.TransportEpoch ||
        details.RequestResponse.ChildGeneration != "" ||
        details.RequestResponse.CatalogRevision != details.CatalogRevision {
        t.Fatalf("evidence=%+v details=%+v", details.RequestResponse, details)
    }
}

func TestREAChannelObservationRequiresAcceptedFinalHTTPToolsListPage(t *testing.T) {
    observation := NewREAChannelObservation(&runtimeconfig.MCPConfig{ChannelBindings: []runtimeconfig.MCPChannelBinding{{
        Channel: types.Channel("rea"), TransportKind: runtimeconfig.MCPTransportHTTPStreamable,
    }}})
    generation := observation.ProtocolObservation.beginHTTPTransport()
    observedAt := time.Now().UTC()
    observation.ProtocolObservation.mu.Lock()
    observation.ProtocolObservation.details.Initialize = healthstate.MCPInitialize{OK: true, IdentityComplete: true, ObservedAt: &observedAt, ProtocolVersion: "2025-11-25"}
    observation.ProtocolObservation.mu.Unlock()

    allTools := reaHTTPTools(t)
    firstID := mustMakeID(t, "tools-list-page-one")
    firstToken := observation.ProtocolObservation.requestWritten(generation,
        &jsonrpc.Request{ID: firstID, Method: "tools/list"}, "2025-11-25")
    firstBody, err := json.Marshal(map[string]any{"tools": allTools[:1], "nextCursor": "next-page"})
    if err != nil { t.Fatal(err) }
    if !observation.ProtocolObservation.responseAccepted(firstToken, &jsonrpc.Response{ID: firstID, Result: firstBody}) {
        t.Fatal("first tools/list page was not observed")
    }
    if observation.RecordAcceptedToken(firstToken, true) {
        t.Fatal("accepted first page must not count as a complete catalog receipt")
    }
    if observation.Snapshot(time.Now()).Status == healthstate.StatusOK {
        t.Fatal("partial catalog promoted READY")
    }

    secondID := mustMakeID(t, "tools-list-page-two")
    secondToken := observation.ProtocolObservation.requestWritten(generation,
        &jsonrpc.Request{ID: secondID, Method: "tools/list", Params: json.RawMessage(`{"cursor":"next-page"}`)}, "2025-11-25")
    secondBody, err := json.Marshal(map[string]any{"tools": allTools[1:]})
    if err != nil { t.Fatal(err) }
    if !observation.ProtocolObservation.responseAccepted(secondToken, &jsonrpc.Response{ID: secondID, Result: secondBody}) {
        t.Fatal("final tools/list page was not observed")
    }
    if observation.Snapshot(time.Now()).Status == healthstate.StatusOK {
        t.Fatal("complete but undelivered final page promoted READY")
    }
    if !observation.RecordAcceptedToken(secondToken, true) {
        t.Fatal("accepted final page receipt rejected")
    }
    if observation.Snapshot(time.Now()).Status != healthstate.StatusOK {
        t.Fatal("accepted complete catalog did not promote READY")
    }
}

func TestREAChannelObservationRejectsFailedDeliveryAndWrongMethod(t *testing.T) {
    observation, generation := readyREA(t)
    if observation.RecordAcceptedResponse(generation, "ping", true) { t.Fatal("ping counted") }
    if observation.RecordAcceptedResponse(generation, "tools/call", false) { t.Fatal("failed delivery counted") }
    if observation.Snapshot(time.Now()).Status == healthstate.StatusOK { t.Fatal("failed delivery promoted READY") }
}

func TestREAChannelObservationInvalidatesOldGeneration(t *testing.T) {
    observation, generation := readyREA(t)
    observation.ProtocolObservation.mu.Lock()
    observation.ProtocolObservation.details.Transport = string(runtimeconfig.MCPTransportHTTPStreamable)
    observation.ProtocolObservation.mu.Unlock()
    id := mustMakeID(t, "old-list")
    token := observation.ProtocolObservation.requestWritten(generation, &jsonrpc.Request{ID: id, Method: "tools/list"}, "")
    result, err := json.Marshal(map[string]any{"tools": reaHTTPTools(t)})
    if err != nil { t.Fatal(err) }
    if !observation.ProtocolObservation.responseAccepted(token, &jsonrpc.Response{ID: id, Result: result}) {
        t.Fatal("initial response rejected")
    }
    if !observation.RecordAcceptedToken(token, true) { t.Fatal("initial receipt rejected") }
    next := observation.ProtocolObservation.beginChild()
    observation.ProtocolObservation.childStarted(next)
    if observation.RecordAcceptedToken(token, true) { t.Fatal("stale generation accepted") }
    if observation.Snapshot(time.Now()).Status == healthstate.StatusOK { t.Fatal("old evidence survived restart") }
}

func TestREAChannelObservationDoesNotAcceptToolsCallBeforeCatalogComplete(t *testing.T) {
    observation := NewREAChannelObservation(&runtimeconfig.MCPConfig{ChannelBindings: []runtimeconfig.MCPChannelBinding{{
        Channel: types.Channel("rea"), TransportKind: runtimeconfig.MCPTransportStdio,
    }}})
    generation := observation.ProtocolObservation.beginChild()
    observation.ProtocolObservation.childStarted(generation)
    observedAt := time.Now().UTC()
    observation.ProtocolObservation.mu.Lock()
    observation.ProtocolObservation.details.Initialize = healthstate.MCPInitialize{OK: true, IdentityComplete: true, ObservedAt: &observedAt}
    observation.ProtocolObservation.details.ToolsList = healthstate.MCPToolsList{OK: true, Complete: false}
    observation.ProtocolObservation.mu.Unlock()

    if observation.RecordAcceptedResponse(generation, "tools/call", true) {
        t.Fatal("tools/call before complete discovery was accepted as readiness evidence")
    }
    id := mustMakeID(t, "complete-catalog-after-call")
    token := observation.ProtocolObservation.requestWritten(generation, &jsonrpc.Request{ID: id, Method: "tools/list"}, "")
    result, err := json.Marshal(map[string]any{"tools": reaHTTPTools(t)})
    if err != nil { t.Fatal(err) }
    if !observation.ProtocolObservation.responseAccepted(token, &jsonrpc.Response{ID: id, Result: result}) {
        t.Fatal("complete catalog was not observed")
    }
    if observation.Snapshot(time.Now()).Status == healthstate.StatusOK {
        t.Fatal("pre-discovery tools/call receipt promoted READY after catalog completion")
    }
}

func TestREAChannelObservationInvalidatesAcceptedToolsCallAfterCatalogRefresh(t *testing.T) {
    observation, generation := readyREA(t)
    if !observation.RecordAcceptedResponse(generation, "tools/call", true) {
        t.Fatal("initial tools/call receipt rejected")
    }
    if observation.Snapshot(time.Now()).Status != healthstate.StatusOK {
        t.Fatal("current accepted tools/call did not promote READY")
    }

    id := mustMakeID(t, "refreshed-tools-list")
    token := observation.ProtocolObservation.requestWritten(generation, &jsonrpc.Request{ID: id, Method: "tools/list"}, "")
    result, err := json.Marshal(map[string]any{"tools": reaHTTPTools(t)})
    if err != nil { t.Fatal(err) }
    if !observation.ProtocolObservation.responseAccepted(token, &jsonrpc.Response{ID: id, Result: result}) {
        t.Fatal("refreshed catalog was not observed")
    }
    if observation.Snapshot(time.Now()).Status == healthstate.StatusOK {
        t.Fatal("receipt from the previous catalog revision survived refresh")
    }
}

func TestREAHealthSnapshotDoesNotExposeRawToolNames(t *testing.T) {
    observation, _ := readyREA(t)
    observation.ProtocolObservation.mu.Lock()
    observation.ProtocolObservation.details.ToolsList.ToolNames = []string{"private_tool_name"}
    observation.ProtocolObservation.mu.Unlock()
    snapshot := observation.Snapshot(time.Now())
    details := snapshot.Details.(healthstate.MCPDetails)
    if len(details.ToolsList.ToolNames) != 0 { t.Fatalf("raw names exposed: %v", details.ToolsList.ToolNames) }
    if details.ToolsList.RetainedCount != reaExpectedToolCount { t.Fatalf("count=%d", details.ToolsList.RetainedCount) }
}

func TestREAControlPlaneDeliveryRequiresMatchingIDAndCurrentGeneration(t *testing.T) {
    observation, generation := readyREA(t)
    transport := &serializedForwardingTransport{reaObservation: observation, observation: observation.ProtocolObservation,
        generation: 11, generationKnown: true}
    connection := &serializedForwardingConnection{transport: transport, observationGeneration: generation,
        physicalGeneration: 11, generationKnown: true}
    requestID := mustMakeID(t, "rea-call")
    wrongID := mustMakeID(t, "different-call")
    connection.RecordAcceptedControlPlaneResponse("tools/call", requestID, wrongID, true)
    if observation.Snapshot(time.Now()).Status == healthstate.StatusOK { t.Fatal("mismatched JSON-RPC response ID was accepted") }
    connection.RecordAcceptedControlPlaneResponse("tools/call", requestID, requestID, true)
    if observation.Snapshot(time.Now()).Status != healthstate.StatusOK { t.Fatal("matching current-generation response was not accepted") }
    nextGeneration := observation.ProtocolObservation.beginChild()
    observation.ProtocolObservation.childStarted(nextGeneration)
    transport.transitionGeneration(12, true)
    connection.RecordAcceptedControlPlaneResponse("tools/call", requestID, requestID, true)
    if observation.Snapshot(time.Now()).Status == healthstate.StatusOK { t.Fatal("stale connection delivery survived generation change") }
}
