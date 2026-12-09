package app.buddy.assistant.gt;
import java.util.*;
/** Three active remote profiles. REA is a stdio channel inside Buddy, never a fourth tunnel. */
public final class GTProfileSpec {
 public static final String LEGACY_REA_TUNNEL_ID="tunnel_6b0070cbe1508191b1b1463fa6ffeaa2";
 public final String id,tunnelId,runtimeDirectory,configFile,healthUrlFile,launcherPidFile,tunnelPidFile,launchFlag,localMcpTarget;
 public final int helperLaunchOrder;
 private GTProfileSpec(String id,String tunnelId,String runtimeDirectory,String configFile,String healthUrlFile,String launcherPidFile,String tunnelPidFile,String launchFlag,String localMcpTarget,int helperLaunchOrder){
  this.id=req(id);this.tunnelId=req(tunnelId);if(!this.tunnelId.matches("tunnel_[a-fA-F0-9]{32}"))throw new IllegalArgumentException("Invalid remote tunnel id for "+id);
  this.runtimeDirectory=rel(runtimeDirectory);this.configFile=rel(configFile);this.healthUrlFile=rel(healthUrlFile);this.launcherPidFile=rel(launcherPidFile);this.tunnelPidFile=rel(tunnelPidFile);
  if(!"--config".equals(launchFlag))throw new IllegalArgumentException("Unsupported launch flag for active profile "+id);
  this.launchFlag=launchFlag;this.localMcpTarget=localMcpTarget;this.helperLaunchOrder=helperLaunchOrder;
  if(helperLaunchOrder<0||helperLaunchOrder>2)throw new IllegalArgumentException("Invalid helper launch order for "+id);
  if(("profile-buddy".equals(id))!=(localMcpTarget!=null))throw new IllegalArgumentException("Only Buddy may declare the local HTTP MCP target");
 }
 private static final List<GTProfileSpec> PROFILES; private static final Map<String,GTProfileSpec> BY_ID;
 static{
  List<GTProfileSpec> p=new ArrayList<>();
  p.add(new GTProfileSpec("profile-buddy","tunnel_6b02e7e420948191a1829df4a5373d20","tunnel-client","buddy-myai.yaml","health.url","buddy-supervisor.pid","tunnel-client.pid","--config","http://127.0.0.1:8766/mcp",0));
  p.add(new GTProfileSpec("profile-bridge","tunnel_6ae28b8f01788191b42901f090964502","bridge-tunnel","stdio-mcp.yaml","health.url","buddy-supervisor.pid","tunnel-client.pid","--config",null,1));
  p.add(new GTProfileSpec("profile-droidmcp","tunnel_6af1637e86788191aa429d5518d41938","droidmcp-tunnel","stdio-mcp.yaml","health.url","buddy-supervisor.pid","tunnel-client.pid","--config",null,2));
  unique(p);PROFILES=Collections.unmodifiableList(p);Map<String,GTProfileSpec> m=new LinkedHashMap<>();for(GTProfileSpec x:p)m.put(x.id,x);BY_ID=Collections.unmodifiableMap(m);
 }
 public static List<GTProfileSpec> all(){return PROFILES;} public static GTProfileSpec get(String id){return BY_ID.get(id);}
 /** Active helper order is Bridge then DroidMCP. REA is embedded in Buddy. */
 public static List<GTProfileSpec> helperLaunchOrder(){List<GTProfileSpec> r=new ArrayList<>();for(GTProfileSpec p:PROFILES)if(p.helperLaunchOrder>0)r.add(p);return Collections.unmodifiableList(r);}
 private static void unique(List<GTProfileSpec> p){Set<String> ids=new HashSet<>(),tunnels=new HashSet<>(),dirs=new HashSet<>(),configs=new HashSet<>(),health=new HashSet<>(),launchers=new HashSet<>(),pids=new HashSet<>();for(GTProfileSpec x:p){if(!ids.add(x.id)||!tunnels.add(x.tunnelId)||!dirs.add(x.runtimeDirectory)||!configs.add(x.runtimeDirectory+"/"+x.configFile)||!health.add(x.runtimeDirectory+"/"+x.healthUrlFile)||!launchers.add(x.runtimeDirectory+"/"+x.launcherPidFile)||!pids.add(x.runtimeDirectory+"/"+x.tunnelPidFile))throw new IllegalArgumentException("Duplicate active profile identity or path: "+x.id);}}
 private static String req(String s){if(s==null||s.trim().isEmpty())throw new IllegalArgumentException("Required profile value");return s;}
 private static String rel(String s){req(s);if(s.startsWith("/")||s.contains("..")||s.indexOf('\\')>=0||s.indexOf('\n')>=0||s.indexOf('\r')>=0)throw new IllegalArgumentException("Unsafe relative profile path");return s;}
}