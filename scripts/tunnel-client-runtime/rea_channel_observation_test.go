package mcpclient
import("testing";"time";"github.com/modelcontextprotocol/go-sdk/jsonrpc";"github.com/openai/tunnel-client/pkg/healthstate";"github.com/openai/tunnel-client/pkg/runtimeconfig";"github.com/openai/tunnel-client/pkg/types")
func readyREA(t *testing.T)(*REAChannelObservation,string){t.Helper();cfg:=&runtimeconfig.MCPConfig{ChannelBindings:[]runtimeconfig.MCPChannelBinding{{Channel:types.Channel("rea"),TransportKind:runtimeconfig.MCPTransportStdio}}};o:=NewREAChannelObservation(cfg);g:=o.ProtocolObservation.beginChild();o.ProtocolObservation.childStarted(g);o.ProtocolObservation.mu.Lock();o.ProtocolObservation.details.Initialize=healthstate.MCPInitialize{OK:true,IdentityComplete:true};o.ProtocolObservation.details.ToolsList=healthstate.MCPToolsList{OK:true,Complete:true,RetainedCount:reaExpectedToolCount};o.ProtocolObservation.state="discovered";o.ProtocolObservation.mu.Unlock();return o,g}
func TestREAChannelObservationIsIndependentAndNeverReadyWithoutDelivery(t *testing.T){o:=NewREAChannelObservation(&runtimeconfig.MCPConfig{ChannelBindings:[]runtimeconfig.MCPChannelBinding{{Channel:types.Channel("rea"),TransportKind:runtimeconfig.MCPTransportStdio}}});if o.Name()!="mcp-rea"{t.Fatalf("name=%q",o.Name())};s:=o.Snapshot(time.Now());if s.Status!=healthstate.StatusUnknown{t.Fatalf("initial status=%q",s.Status)};d:=s.Details.(healthstate.MCPDetails);if d.Channel!="rea"||d.Transport!="stdio"||d.ChildState!="not_started"{t.Fatalf("details=%+v",d)}}
func TestREAChannelObservationDoesNotBorrowMainBinding(t *testing.T){o:=NewREAChannelObservation(&runtimeconfig.MCPConfig{ChannelBindings:[]runtimeconfig.MCPChannelBinding{{Channel:types.DefaultChannel,TransportKind:runtimeconfig.MCPTransportStdio}}});s:=o.Snapshot(time.Now());if s.Status!=healthstate.StatusDisabled||s.State!="disabled"{t.Fatalf("status/state=%q/%q",s.Status,s.State)};d:=s.Details.(healthstate.MCPDetails);if d.Channel!="rea"||d.Evidence!="not_configured"{t.Fatalf("details=%+v",d)}}
func TestREAChannelObservationRejectsNonStdioReadinessEvidence(t *testing.T){o:=NewREAChannelObservation(&runtimeconfig.MCPConfig{ChannelBindings:[]runtimeconfig.MCPChannelBinding{{Channel:types.Channel("rea"),TransportKind:runtimeconfig.MCPTransportHTTPStreamable}}});s:=o.Snapshot(time.Now());if s.Status!=healthstate.StatusUnknown||s.ReasonCode!="rea_unsupported_transport"{t.Fatalf("status/reason=%q/%q",s.Status,s.ReasonCode)}}
func TestREAChannelObservationRequiresAcceptedCurrentToolsCall(t *testing.T){o,g:=readyREA(t);if o.Snapshot(time.Now()).Status==healthstate.StatusOK{t.Fatal("local discovery incorrectly promoted READY")};if !o.RecordAcceptedResponse(g,"tools/call",true){t.Fatal("accepted response rejected")};s:=o.Snapshot(time.Now());if s.Status!=healthstate.StatusOK||s.State!="ready"{t.Fatalf("status/state=%q/%q",s.Status,s.State)};d:=s.Details.(healthstate.MCPDetails);if d.RequestResponse==nil||!d.RequestResponse.Accepted||d.RequestResponse.ChildGeneration!=d.ChildGeneration{t.Fatalf("evidence=%+v",d.RequestResponse)}}
func TestREAChannelObservationRejectsFailedDeliveryAndWrongMethod(t *testing.T){o,g:=readyREA(t);if o.RecordAcceptedResponse(g,"ping",true){t.Fatal("ping counted")};if o.RecordAcceptedResponse(g,"tools/call",false){t.Fatal("failed delivery counted")};if o.Snapshot(time.Now()).Status==healthstate.StatusOK{t.Fatal("failed delivery promoted READY")}}
func TestREAChannelObservationInvalidatesOldGeneration(t *testing.T){o,g:=readyREA(t);if !o.RecordAcceptedResponse(g,"tools/call",true){t.Fatal("initial response rejected")};next:=o.ProtocolObservation.beginChild();o.ProtocolObservation.childStarted(next);if o.RecordAcceptedResponse(g,"tools/call",true){t.Fatal("stale generation accepted")};if o.Snapshot(time.Now()).Status==healthstate.StatusOK{t.Fatal("old evidence survived restart")}}
func TestREAHealthSnapshotDoesNotExposeRawToolNames(t *testing.T){o,_:=readyREA(t);o.ProtocolObservation.mu.Lock();o.ProtocolObservation.details.ToolsList.ToolNames=[]string{"private_tool_name"};o.ProtocolObservation.mu.Unlock();s:=o.Snapshot(time.Now());d:=s.Details.(healthstate.MCPDetails);if len(d.ToolsList.ToolNames)!=0{t.Fatalf("raw names exposed: %v",d.ToolsList.ToolNames)};if d.ToolsList.RetainedCount!=reaExpectedToolCount{t.Fatalf("count=%d",d.ToolsList.RetainedCount)}}

func TestREAControlPlaneDeliveryRequiresMatchingIDAndCurrentGeneration(t *testing.T) {
	o, generation := readyREA(t)
	transport := &serializedForwardingTransport{reaObservation: o, generation: 11, generationKnown: true}
	connection := &serializedForwardingConnection{transport: transport, observationGeneration: generation, physicalGeneration: 11, generationKnown: true}
	requestID, err := jsonrpc.MakeID("rea-call")
	if err != nil { t.Fatal(err) }
	wrongID, err := jsonrpc.MakeID("different-call")
	if err != nil { t.Fatal(err) }
	connection.RecordAcceptedControlPlaneResponse("tools/call", requestID, wrongID, true)
	if o.Snapshot(time.Now()).Status == healthstate.StatusOK { t.Fatal("mismatched JSON-RPC response ID was accepted") }
	connection.RecordAcceptedControlPlaneResponse("tools/call", requestID, requestID, true)
	if o.Snapshot(time.Now()).Status != healthstate.StatusOK { t.Fatal("matching current-generation response was not accepted") }
	nextGeneration := o.ProtocolObservation.beginChild()
	o.ProtocolObservation.childStarted(nextGeneration)
	transport.transitionGeneration(12, true)
	connection.RecordAcceptedControlPlaneResponse("tools/call", requestID, requestID, true)
	if o.Snapshot(time.Now()).Status == healthstate.StatusOK { t.Fatal("stale connection delivery survived generation change") }
}
