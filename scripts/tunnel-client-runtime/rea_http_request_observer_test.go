package mcpclient

import (
	"context"
	"encoding/json"
	"fmt"
	"io"
	"net/http"
	"net/http/httptest"
	"strings"
	"sync"
	"testing"
	"time"

	"github.com/modelcontextprotocol/go-sdk/jsonrpc"
	"github.com/modelcontextprotocol/go-sdk/mcp"
	"github.com/openai/tunnel-client/pkg/healthstate"
	"github.com/openai/tunnel-client/pkg/runtimeconfig"
	"github.com/openai/tunnel-client/pkg/types"
)

func reaHTTPTestID(t *testing.T, value string) jsonrpc.ID {
	t.Helper()
	id, err := jsonrpc.MakeID(value)
	if err != nil {
		t.Fatal(err)
	}
	return id
}

func newREAHTTPTestConnection(t *testing.T, server *httptest.Server) (*REAChannelObservation, ForwardingConnection) {
	t.Helper()
	cfg := &runtimeconfig.MCPConfig{ChannelBindings: []runtimeconfig.MCPChannelBinding{{
		Channel: types.Channel("rea"), TransportKind: runtimeconfig.MCPTransportHTTPStreamable,
	}}}
	observation := NewREAChannelObservation(cfg)
	base := NewForwardingTransport(&mcp.StreamableClientTransport{Endpoint: server.URL, HTTPClient: server.Client()})
	transport := ObserveHTTPStreamableForwardingTransport(base, observation)
	conn, err := transport.Connect(context.Background())
	if err != nil {
		t.Fatal(err)
	}
	t.Cleanup(func() { _ = conn.Close() })
	return observation, conn
}

func reaHTTPInitialize(t *testing.T, conn ForwardingConnection) jsonrpc.ID {
	t.Helper()
	id := reaHTTPTestID(t, "rea-initialize")
	request := &jsonrpc.Request{ID: id, Method: "initialize", Params: json.RawMessage(`{
		"protocolVersion":"2025-06-18",
		"capabilities":{},
		"clientInfo":{"name":"buddy-http-observer-test","version":"1"}
	}`)}
	if _, err := conn.Write(context.Background(), nil, request); err != nil {
		t.Fatal(err)
	}
	ctx, cancel := context.WithTimeout(context.Background(), 3*time.Second)
	defer cancel()
	message, err := conn.Read(ctx)
	if err != nil {
		t.Fatal(err)
	}
	response, ok := message.(*jsonrpc.Response)
	if !ok || response.ID != id {
		t.Fatalf("initialize response = %#v, want ID %v", message, id)
	}
	conn.(interface {
		RecordAcceptedControlPlaneResponse(string, jsonrpc.ID, jsonrpc.ID, bool)
	}).RecordAcceptedControlPlaneResponse("initialize", id, response.ID, true)
	return id
}

func reaHTTPTools(t *testing.T) []map[string]any {
	t.Helper()
	tools := make([]map[string]any, reaExpectedToolCount)
	for i := range tools {
		tools[i] = map[string]any{
			"name": fmt.Sprintf("rea_tool_%03d", i),
			"description": "bounded observer integration fixture",
			"inputSchema": map[string]any{"type": "object"},
		}
	}
	return tools
}

func writeREAHTTPJSON(w http.ResponseWriter, id json.RawMessage, result any) {
	w.Header().Set("Content-Type", "application/json")
	w.WriteHeader(http.StatusOK)
	_ = json.NewEncoder(w).Encode(map[string]any{"jsonrpc": "2.0", "id": id, "result": result})
}

func readREAHTTPRequest(r *http.Request) (string, json.RawMessage, error) {
	defer r.Body.Close()
	var request struct {
		Method string          `json:"method"`
		ID     json.RawMessage `json:"id"`
	}
	err := json.NewDecoder(r.Body).Decode(&request)
	return request.Method, request.ID, err
}

func TestREAHTTPObserverUsesSDK17AndConfirmsInitializeAndToolsListAfterDelivery(t *testing.T) {
	server := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		if r.Method == http.MethodGet { w.WriteHeader(http.StatusMethodNotAllowed); return }
		if r.Method == http.MethodDelete { w.WriteHeader(http.StatusNoContent); return }
		method, id, err := readREAHTTPRequest(r)
		if err != nil {
			http.Error(w, err.Error(), http.StatusBadRequest)
			return
		}
		switch method {
		case "initialize":
			writeREAHTTPJSON(w, id, map[string]any{
				"protocolVersion": "2025-06-18",
				"capabilities": map[string]any{"tools": map[string]any{}},
				"serverInfo": map[string]any{"name": "rea-test", "version": "1"},
			})
		case "tools/list":
			writeREAHTTPJSON(w, id, map[string]any{"tools": reaHTTPTools(t)})
		default:
			http.Error(w, "unexpected method", http.StatusBadRequest)
		}
	}))
	defer server.Close()

	observation, conn := newREAHTTPTestConnection(t, server)
	reaHTTPInitialize(t, conn)
	if got := observation.Snapshot(time.Now()).Status; got == healthstate.StatusOK {
		t.Fatal("initialize alone must not produce READY")
	}

	listID := reaHTTPTestID(t, "rea-tools-list")
	if _, err := conn.Write(context.Background(), nil, &jsonrpc.Request{ID: listID, Method: "tools/list", Params: json.RawMessage("{}")}); err != nil {
		t.Fatal(err)
	}
	ctx, cancel := context.WithTimeout(context.Background(), 3*time.Second)
	defer cancel()
	message, err := conn.Read(ctx)
	if err != nil {
		t.Fatal(err)
	}
	response, ok := message.(*jsonrpc.Response)
	if !ok || response.ID != listID {
		t.Fatalf("tools/list response = %#v, want ID %v", message, listID)
	}
	if got := observation.Snapshot(time.Now()).Status; got == healthstate.StatusOK {
		t.Fatal("observed tools/list must not be published before Control Plane delivery")
	}
	conn.(interface {
		RecordAcceptedControlPlaneResponse(string, jsonrpc.ID, jsonrpc.ID, bool)
	}).RecordAcceptedControlPlaneResponse("tools/list", listID, response.ID, true)

	snapshot := observation.Snapshot(time.Now())
	if snapshot.Status != healthstate.StatusOK || snapshot.State != "ready" {
		t.Fatalf("after accepted Control Plane response status/state=%q/%q reason=%q", snapshot.Status, snapshot.State, snapshot.ReasonCode)
	}
	details := snapshot.Details.(healthstate.MCPDetails)
	if !details.Initialize.OK || !details.ToolsList.Complete || details.ToolsList.RetainedCount != reaExpectedToolCount {
		t.Fatalf("incomplete protocol evidence: %+v", details)
	}
	if details.TransportState != "running" || details.TransportEpoch == "" || details.ChildGeneration != "" ||
		details.RequestResponse == nil || !details.RequestResponse.Accepted ||
		details.RequestResponse.TransportEpoch != details.TransportEpoch ||
		details.RequestResponse.CatalogRevision != details.CatalogRevision {
		t.Fatalf("HTTP transport receipt is not correlated: %+v", details)
	}
	if err := conn.Close(); err != nil { t.Fatal(err) }
	closed := observation.Snapshot(time.Now())
	closedDetails := closed.Details.(healthstate.MCPDetails)
	if closed.State != "closed" || closedDetails.TransportState != "closed" ||
		(closedDetails.RequestResponse != nil && closedDetails.RequestResponse.Accepted) {
		t.Fatalf("closed HTTP transport retained READY evidence: %+v", closedDetails)
	}
}

func TestREAHTTPObserverKeepsParallelPOSTSSERequestHandlesIndependent(t *testing.T) {
	releaseCall := make(chan struct{})
	var once sync.Once
	server := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		if r.Method == http.MethodGet { w.WriteHeader(http.StatusMethodNotAllowed); return }
		if r.Method == http.MethodDelete { w.WriteHeader(http.StatusNoContent); return }
		method, id, err := readREAHTTPRequest(r)
		if err != nil {
			http.Error(w, err.Error(), http.StatusBadRequest)
			return
		}
		switch method {
		case "initialize":
			writeREAHTTPJSON(w, id, map[string]any{
				"protocolVersion": "2025-06-18", "capabilities": map[string]any{"tools": map[string]any{}},
				"serverInfo": map[string]any{"name": "rea-test", "version": "1"},
			})
		case "tools/list":
			writeREAHTTPJSON(w, id, map[string]any{"tools": reaHTTPTools(t)})
		case "tools/call":
			w.Header().Set("Content-Type", "text/event-stream")
			w.WriteHeader(http.StatusOK)
			flusher, _ := w.(http.Flusher)
			_, _ = io.WriteString(w, "event: message\ndata: {\"jsonrpc\":\"2.0\",\"method\":\"notifications/progress\",\"params\":{}}\n\n")
			if flusher != nil { flusher.Flush() }
			select {
			case <-releaseCall:
			case <-r.Context().Done():
				return
			}
			_, _ = fmt.Fprintf(w, "event: message\ndata: {\"jsonrpc\":\"2.0\",\"id\":%s,\"result\":{\"content\":[]}}\n\n", id)
			if flusher != nil { flusher.Flush() }
		default:
			http.Error(w, "unexpected method", http.StatusBadRequest)
		}
	}))
	defer server.Close()
	defer once.Do(func() { close(releaseCall) })

	observation, conn := newREAHTTPTestConnection(t, server)
	reaHTTPInitialize(t, conn)

	callID := reaHTTPTestID(t, "parallel-tools-call")
	callWriteDone := make(chan error, 1)
	go func() {
		_, err := conn.Write(context.Background(), nil, &jsonrpc.Request{
			ID: callID, Method: "tools/call",
			Params: json.RawMessage(`{"name":"rea_tool_001","arguments":{}}`),
		})
		callWriteDone <- err
	}()
	select {
	case err := <-callWriteDone:
		if err != nil { t.Fatal(err) }
	case <-time.After(3 * time.Second):
		t.Fatal("POST-SSE tools/call Write did not return after headers")
	}

	listID := reaHTTPTestID(t, "parallel-tools-list")
	if _, err := conn.Write(context.Background(), nil, &jsonrpc.Request{ID: listID, Method: "tools/list", Params: json.RawMessage("{}")}); err != nil {
		t.Fatal(err)
	}
	ctx, cancel := context.WithTimeout(context.Background(), 3*time.Second)
	defer cancel()
	var listResponse *jsonrpc.Response
	for listResponse == nil {
		message, err := conn.Read(ctx)
		if err != nil { t.Fatal(err) }
		if response, ok := message.(*jsonrpc.Response); ok && response.ID == listID {
			listResponse = response
		}
	}
	conn.(interface {
		RecordAcceptedControlPlaneResponse(string, jsonrpc.ID, jsonrpc.ID, bool)
	}).RecordAcceptedControlPlaneResponse("tools/list", listID, listResponse.ID, true)
	if observation.Snapshot(time.Now()).Status != healthstate.StatusOK {
		t.Fatal("parallel tools/call SSE blocked or replaced the tools/list delivery receipt")
	}

	once.Do(func() { close(releaseCall) })
	for {
		message, err := conn.Read(ctx)
		if err != nil { t.Fatal(err) }
		if response, ok := message.(*jsonrpc.Response); ok && response.ID == callID {
			break
		}
	}
}

func TestREAHTTPObserverRejectsForeignIDAndFailedControlPlaneDelivery(t *testing.T) {
	tests := []struct {
		name string
		responseID string
		accepted bool
	}{
		{name: "foreign ID", responseID: "different-id", accepted: true},
		{name: "Control Plane POST failed", responseID: "rea-tools-list", accepted: false},
	}
	for _, test := range tests {
		t.Run(test.name, func(t *testing.T) {
			server := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
				if r.Method == http.MethodGet { w.WriteHeader(http.StatusMethodNotAllowed); return }
		if r.Method == http.MethodDelete { w.WriteHeader(http.StatusNoContent); return }
		method, id, err := readREAHTTPRequest(r)
				if err != nil { http.Error(w, err.Error(), http.StatusBadRequest); return }
				switch method {
				case "initialize":
					writeREAHTTPJSON(w, id, map[string]any{"protocolVersion":"2025-06-18","capabilities":map[string]any{"tools":map[string]any{}},"serverInfo":map[string]any{"name":"rea-test","version":"1"}})
				case "tools/list":
					responseID := id
					if test.responseID == "different-id" { responseID = json.RawMessage(`"different-id"`) }
					writeREAHTTPJSON(w, responseID, map[string]any{"tools": reaHTTPTools(t)})
				default:
					http.Error(w, "unexpected method", http.StatusBadRequest)
				}
			}))
			defer server.Close()
			observation, conn := newREAHTTPTestConnection(t, server)
			reaHTTPInitialize(t, conn)
			listID := reaHTTPTestID(t, "rea-tools-list")
			if _, err := conn.Write(context.Background(), nil, &jsonrpc.Request{ID:listID,Method:"tools/list",Params:json.RawMessage("{}")}); err != nil { t.Fatal(err) }
			ctx,cancel:=context.WithTimeout(context.Background(),500*time.Millisecond);defer cancel()
			message,err:=conn.Read(ctx)
			if err==nil {
				if response,ok:=message.(*jsonrpc.Response);ok {
					responseID:=response.ID
					conn.(interface{RecordAcceptedControlPlaneResponse(string,jsonrpc.ID,jsonrpc.ID,bool)}).RecordAcceptedControlPlaneResponse("tools/list",listID,responseID,test.accepted)
				}
			}
			if observation.Snapshot(time.Now()).Status==healthstate.StatusOK { t.Fatal("untrusted response or failed delivery promoted READY") }
		})
	}
}

func TestREAHTTPObserverCancellationAndIncompleteSSENeverProduceReceipt(t *testing.T) {
	tests := []struct{name string; closeStream bool}{
		{name:"cancelled POST-SSE",closeStream:false},
		{name:"incomplete POST-SSE",closeStream:true},
	}
	for _, test := range tests {
		t.Run(test.name,func(t *testing.T){
			server:=httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter,r *http.Request){
				if r.Method==http.MethodGet{w.WriteHeader(http.StatusMethodNotAllowed);return}
				if r.Method==http.MethodDelete{w.WriteHeader(http.StatusNoContent);return}
				method,id,err:=readREAHTTPRequest(r);if err!=nil{http.Error(w,err.Error(),400);return}
				if method=="initialize"{writeREAHTTPJSON(w,id,map[string]any{"protocolVersion":"2025-06-18","capabilities":map[string]any{"tools":map[string]any{}},"serverInfo":map[string]any{"name":"rea-test","version":"1"}});return}
				w.Header().Set("Content-Type","text/event-stream");w.WriteHeader(http.StatusOK)
				_,_=io.WriteString(w,"event: message\ndata: {\"jsonrpc\":\"2.0\",\"method\":\"notifications/progress\",\"params\":{}}\n\n")
				if f,ok:=w.(http.Flusher);ok{f.Flush()}
				if test.closeStream{return}
				<-r.Context().Done()
			}))
			defer server.Close()
			observation,conn:=newREAHTTPTestConnection(t,server);reaHTTPInitialize(t,conn)
			listID:=reaHTTPTestID(t,"cancelled-tools-list")
			ctx,stop:=context.WithCancel(context.Background())
			if _,err:=conn.Write(ctx,nil,&jsonrpc.Request{ID:listID,Method:"tools/list",Params:json.RawMessage("{}")});err!=nil{t.Fatal(err)}
			if test.closeStream { 
				readCtx,cancel:=context.WithTimeout(context.Background(),2*time.Second);defer cancel()
				_,_=conn.Read(readCtx)
			}else{
				stop()
				readCtx,cancel:=context.WithTimeout(context.Background(),500*time.Millisecond);defer cancel()
				_,_=conn.Read(readCtx)
			}
			stop()
			if observation.Snapshot(time.Now()).Status==healthstate.StatusOK{t.Fatal("cancelled or incomplete SSE produced READY")}
		})
	}
}

func TestREAHTTPObserverListChangedInvalidatesPendingCatalogReceipt(t *testing.T) {
	observation, generation := readyREA(t)
	observation.ProtocolObservation.mu.Lock()
	observation.ProtocolObservation.details.Transport = string(runtimeconfig.MCPTransportHTTPStreamable)
	observation.ProtocolObservation.details.Evidence = "same_transport"
	observation.ProtocolObservation.mu.Unlock()
	id := reaHTTPTestID(t,"list-changed-fixture")
	token := observation.ProtocolObservation.requestWritten(generation,&jsonrpc.Request{ID:id,Method:"tools/list"},"")
	result,err := json.Marshal(map[string]any{"tools":reaHTTPTools(t)})
	if err != nil { t.Fatal(err) }
	if !observation.ProtocolObservation.responseAccepted(token,&jsonrpc.Response{ID:id,Result:result}) { t.Fatal("fixture response rejected") }
	if !observation.RecordAcceptedToken(token,true) { t.Fatal("fixture receipt rejected") }
	observation.observeHTTPMessage(generation,nil,&jsonrpc.Request{Method:"notifications/tools/list_changed"})
	if observation.Snapshot(time.Now()).Status==healthstate.StatusOK{t.Fatal("tools/list_changed failed to invalidate catalog readiness")}
	if strings.TrimSpace(observation.Snapshot(time.Now()).ReasonCode)==""{t.Fatal("invalidation reason missing")}
}
