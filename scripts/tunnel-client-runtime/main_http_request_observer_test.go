package mcpclient

import (
    "context"
    "encoding/json"
    "net/http"
    "net/http/httptest"
    "testing"
    "time"

    "github.com/modelcontextprotocol/go-sdk/jsonrpc"
	"github.com/modelcontextprotocol/go-sdk/mcp"
    "github.com/openai/tunnel-client/pkg/healthstate"
    "github.com/openai/tunnel-client/pkg/runtimeconfig"
    "github.com/openai/tunnel-client/pkg/types"
)

func newMainHTTPObservation() *ProtocolObservation {
    cfg := &runtimeconfig.MCPConfig{ChannelBindings: []runtimeconfig.MCPChannelBinding{{
        Channel: types.DefaultChannel, TransportKind: runtimeconfig.MCPTransportHTTPStreamable,
    }}}
    return NewProtocolObservation(cfg, nil)
}

func deliverMainHTTPObservation(t *testing.T, observation *ProtocolObservation, method string, params json.RawMessage, result any, accepted bool) bool {
    t.Helper()
    id := mustMakeID(t, "main-http-"+method)
    request := &jsonrpc.Request{ID: id, Method: method, Params: params}
    handle := observation.beginHTTPRequest(observation.details.ChildGeneration, request, "2025-11-25")
    if handle == nil { t.Fatalf("no request handle for %s", method) }
    payload, err := json.Marshal(result)
    if err != nil { t.Fatal(err) }
    response := &jsonrpc.Response{ID: id, Result: payload}
    observation.observeHTTPMessage(observation.details.ChildGeneration, handle, response)
    return observation.acceptHTTPResponse(handle, method, id, id, accepted)
}

func TestMainHTTPObserverUsesSDKAndAcceptedControlPlaneReceipt(t *testing.T) {
    server := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
        if r.Method == http.MethodGet { w.WriteHeader(http.StatusMethodNotAllowed); return }
        if r.Method == http.MethodDelete { w.WriteHeader(http.StatusNoContent); return }
        method, id, err := readREAHTTPRequest(r)
        if err != nil { http.Error(w, err.Error(), http.StatusBadRequest); return }
        switch method {
        case "initialize":
            writeREAHTTPJSON(w, id, map[string]any{
                "protocolVersion": "2025-11-25",
                "capabilities": map[string]any{"tools": map[string]any{}},
                "serverInfo": map[string]any{"name": "buddy-phone", "version": "2.7.29"},
            })
        case "tools/list":
            writeREAHTTPJSON(w, id, map[string]any{"tools": reaHTTPTools(t)})
        default:
            http.Error(w, "unexpected method", http.StatusBadRequest)
        }
    }))
    defer server.Close()

    observation := newMainHTTPObservation()
    base := NewForwardingTransport(&mcp.StreamableClientTransport{Endpoint: server.URL, HTTPClient: server.Client()})
    transport := ObserveHTTPStreamableForwardingTransport(base, observation)
    conn, err := transport.Connect(context.Background())
    if err != nil { t.Fatal(err) }
    defer conn.Close()

    initializeID := reaHTTPTestID(t, "buddy-main-initialize")
    initializeRequest := &jsonrpc.Request{ID: initializeID, Method: "initialize", Params: json.RawMessage(`{
        "protocolVersion":"2025-11-25","capabilities":{},"clientInfo":{"name":"buddy-main-test","version":"1"}
    }`)}
    if _, err := conn.Write(context.Background(), nil, initializeRequest); err != nil { t.Fatal(err) }
    ctx, cancel := context.WithTimeout(context.Background(), 3*time.Second)
    defer cancel()
    initializeMessage, err := conn.Read(ctx)
    if err != nil { t.Fatal(err) }
    initializeResponse, ok := initializeMessage.(*jsonrpc.Response)
    if !ok || initializeResponse.ID != initializeID { t.Fatalf("initialize response=%#v", initializeMessage) }
    conn.(interface { RecordAcceptedControlPlaneResponse(string, jsonrpc.ID, jsonrpc.ID, bool) }).
        RecordAcceptedControlPlaneResponse("initialize", initializeID, initializeResponse.ID, true)

    listID := reaHTTPTestID(t, "buddy-main-tools-list")
    if _, err := conn.Write(context.Background(), nil, &jsonrpc.Request{ID: listID, Method: "tools/list", Params: json.RawMessage("{}")}); err != nil {
        t.Fatal(err)
    }
    listMessage, err := conn.Read(ctx)
    if err != nil { t.Fatal(err) }
    listResponse, ok := listMessage.(*jsonrpc.Response)
    if !ok || listResponse.ID != listID { t.Fatalf("tools/list response=%#v", listMessage) }
    if observation.Snapshot(time.Now()).State == "discovered" {
        t.Fatal("tools/list became discovery evidence before Control Plane accepted it")
    }
    conn.(interface { RecordAcceptedControlPlaneResponse(string, jsonrpc.ID, jsonrpc.ID, bool) }).
        RecordAcceptedControlPlaneResponse("tools/list", listID, listResponse.ID, true)

    snapshot := observation.Snapshot(time.Now())
    details := snapshot.Details.(healthstate.MCPDetails)
    if snapshot.State != "discovered" || !details.Initialize.OK || !details.ToolsList.Complete {
        t.Fatalf("main HTTP discovery failed: state=%q details=%+v", snapshot.State, details)
    }
    if details.TransportState != "running" || details.TransportEpoch == "" ||
        details.RequestResponse == nil || !details.RequestResponse.Accepted ||
        details.RequestResponse.TransportEpoch != details.TransportEpoch ||
        details.RequestResponse.CatalogRevision != details.CatalogRevision {
        t.Fatalf("main HTTP receipt not correlated: %+v", details)
    }
}

func TestMainHTTPObservationRequiresAcceptedBuddyInitializeAndCompleteToolsList(t *testing.T) {
    observation := newMainHTTPObservation()
    epoch := observation.beginHTTPTransport()
    if epoch == "" { t.Fatal("missing HTTP transport epoch") }

    initialize := map[string]any{
        "protocolVersion": "2025-11-25",
        "capabilities": map[string]any{"tools": map[string]any{}},
        "serverInfo": map[string]any{"name": "buddy-phone", "version": "2.7.29"},
    }
    if !deliverMainHTTPObservation(t, observation, "initialize", json.RawMessage("{}"), initialize, true) {
        t.Fatal("accepted initialize was not observed")
    }
    tools := map[string]any{"tools": []map[string]any{
        {"name": "read_screen", "inputSchema": map[string]any{"type": "object"}},
        {"name": "tap", "inputSchema": map[string]any{"type": "object"}},
    }}
    if !deliverMainHTTPObservation(t, observation, "tools/list", json.RawMessage("{}"), tools, true) {
        t.Fatal("accepted complete tools/list was not observed")
    }

    snapshot := observation.Snapshot(time.Now())
    details := snapshot.Details.(healthstate.MCPDetails)
    if snapshot.State != "discovered" || !details.Initialize.OK || !details.ToolsList.Complete {
        t.Fatalf("discovery incomplete: state=%q details=%+v", snapshot.State, details)
    }
    if details.TransportState != "running" || details.TransportEpoch != epoch ||
        details.ChildState != "" || details.ChildGeneration != "" {
        t.Fatalf("HTTP epoch was exposed as a child generation: %+v", details)
    }
    if details.RequestResponse == nil || !details.RequestResponse.Accepted ||
        details.RequestResponse.Method != "tools/list" ||
        details.RequestResponse.TransportEpoch != epoch ||
        details.RequestResponse.CatalogRevision != details.CatalogRevision {
        t.Fatalf("accepted discovery receipt is not correlated: %+v", details.RequestResponse)
    }
}

func TestMainHTTPObservationRejectsWrongIdentityAndUnacceptedCatalog(t *testing.T) {
    observation := newMainHTTPObservation()
    observation.beginHTTPTransport()
    wrongIdentity := map[string]any{
        "protocolVersion": "2025-11-25",
        "capabilities": map[string]any{"tools": map[string]any{}},
        "serverInfo": map[string]any{"name": "not-buddy", "version": "2.7.29"},
    }
    if !deliverMainHTTPObservation(t, observation, "initialize", json.RawMessage("{}"), wrongIdentity, true) {
        t.Fatal("initialize response should be observed even when identity is wrong")
    }
    tools := map[string]any{"tools": []map[string]any{{"name": "read_screen"}}}
    if deliverMainHTTPObservation(t, observation, "tools/list", json.RawMessage("{}"), tools, false) {
        t.Fatal("unaccepted tools/list response created a delivery receipt")
    }
    snapshot := observation.Snapshot(time.Now())
    details := snapshot.Details.(healthstate.MCPDetails)
    if details.RequestResponse != nil && details.RequestResponse.Accepted {
        t.Fatalf("unaccepted catalog was marked delivered: %+v", details.RequestResponse)
    }
}

func TestMainHTTPObservationInvalidatesReceiptWhenTransportCloses(t *testing.T) {
    observation := newMainHTTPObservation()
    firstEpoch := observation.beginHTTPTransport()
    initialize := map[string]any{
        "protocolVersion": "2025-11-25",
        "capabilities": map[string]any{"tools": map[string]any{}},
        "serverInfo": map[string]any{"name": "buddy-phone", "version": "2.7.29"},
    }
    if !deliverMainHTTPObservation(t, observation, "initialize", json.RawMessage("{}"), initialize, true) {
        t.Fatal("initialize not observed")
    }
    tools := map[string]any{"tools": []map[string]any{{"name": "read_screen"}}}
    if !deliverMainHTTPObservation(t, observation, "tools/list", json.RawMessage("{}"), tools, true) {
        t.Fatal("tools/list not observed")
    }
    if observation.Snapshot(time.Now()).Details.(healthstate.MCPDetails).RequestResponse == nil {
        t.Fatal("accepted receipt missing before close")
    }

    observation.closeHTTPTransport(firstEpoch)
    closed := observation.Snapshot(time.Now()).Details.(healthstate.MCPDetails)
    if closed.TransportState != "closed" || closed.RequestResponse != nil {
        t.Fatalf("transport close did not invalidate evidence: %+v", closed)
    }

    secondEpoch := observation.beginHTTPTransport()
    if secondEpoch == "" || secondEpoch == firstEpoch {
        t.Fatalf("new connection reused stale epoch: first=%q second=%q", firstEpoch, secondEpoch)
    }
    restarted := observation.Snapshot(time.Now()).Details.(healthstate.MCPDetails)
    if restarted.TransportState != "running" || restarted.TransportEpoch != secondEpoch ||
        restarted.RequestResponse != nil || restarted.Initialize.OK || restarted.ToolsList.Complete {
        t.Fatalf("new transport inherited old discovery evidence: %+v", restarted)
    }
}

func TestMainHTTPObservationInvalidatesReceiptOnCatalogRefresh(t *testing.T) {
    observation := newMainHTTPObservation()
    observation.beginHTTPTransport()
    initialize := map[string]any{
        "protocolVersion": "2025-11-25",
        "capabilities": map[string]any{"tools": map[string]any{}},
        "serverInfo": map[string]any{"name": "buddy-phone", "version": "2.7.29"},
    }
    if !deliverMainHTTPObservation(t, observation, "initialize", json.RawMessage("{}"), initialize, true) {
        t.Fatal("initialize not observed")
    }
    tools := map[string]any{"tools": []map[string]any{{"name": "read_screen"}}}
    if !deliverMainHTTPObservation(t, observation, "tools/list", json.RawMessage("{}"), tools, true) {
        t.Fatal("initial tools/list not observed")
    }
    before := observation.Snapshot(time.Now()).Details.(healthstate.MCPDetails)
    if before.RequestResponse == nil || !before.RequestResponse.Accepted {
        t.Fatal("initial receipt missing")
    }

    id := mustMakeID(t, "main-http-refresh")
    token := observation.requestWritten(observation.details.ChildGeneration,
        &jsonrpc.Request{ID: id, Method: "tools/list"}, "2025-11-25")
    if token.generation == "" { t.Fatal("refresh request not correlated") }
    after := observation.Snapshot(time.Now()).Details.(healthstate.MCPDetails)
    if after.RequestResponse != nil && after.RequestResponse.Accepted {
        t.Fatalf("old receipt survived catalog refresh: %+v", after.RequestResponse)
    }
}
