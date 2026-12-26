package mcpclient
import("sync";"time";"github.com/openai/tunnel-client/pkg/healthstate";"github.com/openai/tunnel-client/pkg/runtimeconfig";"github.com/openai/tunnel-client/pkg/types")
const(reaExpectedToolCount=207;reaDeliveryFreshness=10*time.Minute)
type REAChannelObservation struct{*ProtocolObservation;deliveryMu sync.Mutex;acceptedGeneration string;acceptedMethod string;acceptedAt *time.Time}
func NewREAChannelObservation(cfg *runtimeconfig.MCPConfig)*REAChannelObservation{
 o:=&ProtocolObservation{now:time.Now,state:"not_observed"};o.details.Channel=types.Channel("rea").String();o.details.Evidence="same_child"
 if cfg==nil{o.state="disabled";o.details.Evidence="not_configured";return &REAChannelObservation{ProtocolObservation:o}}
 var binding *runtimeconfig.MCPChannelBinding
 for i:=range cfg.ChannelBindings{if cfg.ChannelBindings[i].Channel.Canonical()==types.Channel("rea"){binding=&cfg.ChannelBindings[i];break}}
 if binding==nil{o.state="disabled";o.details.Evidence="not_configured";return &REAChannelObservation{ProtocolObservation:o}}
 kind:=binding.TransportKind;if kind==""{kind=runtimeconfig.MCPTransportHTTPStreamable};o.details.Transport=string(kind)
 if kind==runtimeconfig.MCPTransportStdio || kind==runtimeconfig.MCPTransportHTTPStreamable{o.details.ChildState="not_started"}else{o.details.Evidence="unsupported_transport";o.reason="same_child_evidence_unavailable"}
 return &REAChannelObservation{ProtocolObservation:o}
}
func(o *REAChannelObservation)Name()string{return "mcp-rea"}
func(o *REAChannelObservation)RecordAcceptedResponse(generation,method string,accepted bool)bool{
 if o==nil||o.ProtocolObservation==nil||generation==""||method!="tools/call"{return false}
 o.ProtocolObservation.mu.Lock();current:=generation==o.ProtocolObservation.details.ChildGeneration&&o.ProtocolObservation.details.ChildState=="running"&&o.ProtocolObservation.details.Transport==string(runtimeconfig.MCPTransportStdio);at:=o.ProtocolObservation.now().UTC();o.ProtocolObservation.mu.Unlock()
 if !current{return false}
 o.deliveryMu.Lock();defer o.deliveryMu.Unlock()
 if !accepted{o.acceptedGeneration="";o.acceptedMethod="";o.acceptedAt=nil;return false}
 o.acceptedGeneration=generation;o.acceptedMethod=method;o.acceptedAt=&at;return true
}
func(o *REAChannelObservation)Snapshot(now time.Time)healthstate.ComponentSnapshot{
 if o==nil||o.ProtocolObservation==nil{return healthstate.ComponentSnapshot{Status:healthstate.StatusUnknown,State:"unavailable",ReasonCode:"rea_observer_unavailable",Limited:true}}
 snapshot:=o.ProtocolObservation.Snapshot(now);details,ok:=snapshot.Details.(healthstate.MCPDetails)
 if !ok{snapshot.Status=healthstate.StatusUnknown;snapshot.State="unavailable";snapshot.ReasonCode="rea_health_details_unavailable";snapshot.Limited=true;return snapshot}
 details.ToolsList.ToolNames=nil;o.deliveryMu.Lock();generation:=o.acceptedGeneration;method:=o.acceptedMethod;acceptedAt:=copyObservationTime(o.acceptedAt);o.deliveryMu.Unlock()
 requiredMethod:="tools/call";if details.Transport==string(runtimeconfig.MCPTransportHTTPStreamable){requiredMethod="tools/list"};accepted:=generation!=""&&generation==details.ChildGeneration&&method==requiredMethod&&acceptedAt!=nil
 details.RequestResponse=&healthstate.MCPRequestResponse{Accepted:accepted,Method:method,ChildGeneration:generation,AcceptedAt:acceptedAt};snapshot.Details=details
 switch snapshot.State{case "disabled":return snapshot;case "failed","closed":snapshot.Status=healthstate.StatusDegraded;return snapshot}
 if details.Channel!="rea"||(details.Transport!=string(runtimeconfig.MCPTransportStdio)&&details.Transport!=string(runtimeconfig.MCPTransportHTTPStreamable)){snapshot.Status=healthstate.StatusUnknown;snapshot.ReasonCode="rea_unsupported_transport";return snapshot}
 if details.ChildState!="running"||details.ChildGeneration==""{snapshot.Status=healthstate.StatusUnknown;snapshot.ReasonCode="rea_child_not_running";return snapshot}
 if !details.Initialize.OK||!details.Initialize.IdentityComplete||details.Initialize.Limited{snapshot.Status=healthstate.StatusUnknown;snapshot.ReasonCode="rea_initialize_incomplete";return snapshot}
 if !details.ToolsList.OK||!details.ToolsList.Complete||details.ToolsList.Partial||details.ToolsList.Limited||details.ToolsList.RetainedCount!=reaExpectedToolCount{snapshot.Status=healthstate.StatusUnknown;snapshot.ReasonCode="rea_tools_catalog_incomplete";return snapshot}
 if !accepted||generation!=details.ChildGeneration||acceptedAt==nil||now.Sub(*acceptedAt) < -30*time.Second||now.Sub(*acceptedAt)>reaDeliveryFreshness{snapshot.Status=healthstate.StatusUnknown;snapshot.ReasonCode="rea_remote_delivery_unconfirmed";return snapshot}
 snapshot.Status=healthstate.StatusOK;snapshot.State="ready";snapshot.ReasonCode="";snapshot.ObservedAt=acceptedAt;return snapshot
}
