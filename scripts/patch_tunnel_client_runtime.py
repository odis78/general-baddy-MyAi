#!/usr/bin/env python3
"""Apply the audited Buddy runtime hardening patch to the pinned Tunnel Client checkout."""
from pathlib import Path
import sys

root = Path(sys.argv[1]).resolve()
target = root / "cmd/client-runtime"
main = target / "main.go"
if not main.is_file():
    raise SystemExit("Tunnel Client runtime entrypoint not found")

source = main.read_text(encoding="utf-8")
needle = "func main() {\n"
injected = """func main() {
    if err := hardenProcess(); err != nil {
        fmt.Fprintln(os.Stderr, "runtime process hardening failed")
        os.Exit(1)
    }
"""
if "hardenProcess()" not in source:
    if source.count(needle) != 1:
        raise SystemExit("unexpected runtime entrypoint shape; refusing to patch")
    source = source.replace(needle, injected, 1)
    main.write_text(source, encoding="utf-8")

bundle = Path(__file__).resolve().parent / "tunnel-client-runtime"
for name in ("dumpable_linux.go", "dumpable_other.go", "dumpable_linux_test.go"):
    src = bundle / name
    if not src.is_file():
        raise SystemExit("missing hardening source: " + name)
    dst = target / name
    content = src.read_text(encoding="utf-8")
    if dst.exists() and dst.read_text(encoding="utf-8") != content:
        raise SystemExit("refusing to overwrite unexpected source: " + str(dst))
    dst.write_text(content, encoding="utf-8")
fifo_test = Path(__file__).resolve().parent / "tunnel-client-runtime" / "file_reference_fifo_test.go"
fifo_target = root / "pkg/runtimeconfig" / "buddy_file_reference_fifo_test.go"
if not fifo_test.is_file():
    raise SystemExit("missing FIFO reference test")
fifo_content = fifo_test.read_text(encoding="utf-8")
if fifo_target.exists() and fifo_target.read_text(encoding="utf-8") != fifo_content:
    raise SystemExit("refusing to overwrite unexpected FIFO test")
fifo_target.write_text(fifo_content, encoding="utf-8")

# P1-5A: install an independent, passive observer for canonical REA stdio.
def replace_once(path: Path, old: str, new: str) -> None:
    content = path.read_text(encoding="utf-8")
    if new in content:
        return
    count = content.count(old)
    if count != 1:
        raise SystemExit(f"unexpected source shape in {path}: expected one anchor, found {count}")
    path.write_text(content.replace(old, new, 1), encoding="utf-8")


def install_exact(source_path: Path, destination: Path) -> None:
    if not source_path.is_file():
        raise SystemExit("missing REA observer source: " + str(source_path))
    content = source_path.read_text(encoding="utf-8")
    if destination.exists() and destination.read_text(encoding="utf-8") != content:
        raise SystemExit("refusing to overwrite unexpected source: " + str(destination))
    destination.parent.mkdir(parents=True, exist_ok=True)
    destination.write_text(content, encoding="utf-8")


install_exact(bundle / "rea_channel_observation.go", root / "pkg/mcpclient" / "rea_channel_observation.go")
install_exact(bundle / "rea_channel_observation_test.go", root / "pkg/mcpclient" / "rea_channel_observation_test.go")

replace_once(
    root / "pkg/mcpclient/protocol_observation.go",
    "// ProtocolObservation owns bounded passive discovery evidence for the main\n// channel. It is shared by the actual child owner, forwarding path, and health\n// provider; reading it never creates a connection or sends a protocol message.\n",
    "// ProtocolObservation owns bounded passive discovery evidence for one\n// configured channel. Each channel uses an independent observer instance; it is\n// shared by that channel's child owner, forwarding path, and health provider.\n// Reading it never creates a connection or sends a protocol message.\n",
)

replace_once(
    root / "pkg/healthstate/mcp.go",
    "// MCPDetails reports observations of the configured main MCP channel. Discovery\n// is historical evidence from forwarded traffic, not an active health probe.\n",
    "// MCPDetails reports bounded observations for one configured MCP channel.\n// The main channel remains the `mcp` component; optional channels use distinct\n// component names. Discovery is historical evidence from forwarded traffic,\n// not an active health probe.\n",
)

replace_once(
    root / "pkg/mcpclient/stdio_command_factory.go",
    "\tobservation *ProtocolObservation\n",
    "\tobservation    *ProtocolObservation\n\treaObservation *REAChannelObservation\n",
)
replace_once(
    root / "pkg/mcpclient/stdio_command_factory.go",
    "\tif canonical == types.DefaultChannel {\n\t\ttransport.observation = f.observation\n\t}\n",
    "\tif canonical == types.DefaultChannel {\n\t\ttransport.observation = f.observation\n\t} else if canonical == types.Channel(\"rea\") && f.reaObservation != nil {\n\t\ttransport.observation = f.reaObservation.ProtocolObservation\n\t}\n",
)
replace_once(
    root / "pkg/mcpclient/transport_provider_fx.go",
    "\tObservation *ProtocolObservation `optional:\"true\"`\n",
    "\tObservation    *ProtocolObservation    `optional:\"true\"`\n\tREAObservation *REAChannelObservation `optional:\"true\"`\n",
)
replace_once(
    root / "pkg/mcpclient/transport_provider_fx.go",
    "\tfactory.observation = p.Observation\n\treturn factory\n",
    "\tfactory.observation = p.Observation\n\tfactory.reaObservation = p.REAObservation\n\treturn factory\n",
)
replace_once(
    root / "pkg/mcpclient/fxmodule.go",
    "\t\tNewProtocolObservation,\n",
    "\t\tNewProtocolObservation,\n\t\tNewREAChannelObservation,\n",
)
replace_once(
    root / "pkg/mcpclient/fxmodule.go",
    "\t\tfx.Annotate(func(observation *ProtocolObservation) healthstate.Component { return observation }, fx.ResultTags(`group:\"runtime_health_components\"`)),\n",
    "\t\tfx.Annotate(func(observation *ProtocolObservation) healthstate.Component { return observation }, fx.ResultTags(`group:\"runtime_health_components\"`)),\n\t\tfx.Annotate(func(observation *REAChannelObservation) healthstate.Component { return observation }, fx.ResultTags(`group:\"runtime_health_components\"`)),\n",
)
replace_once(
    root / "pkg/dispatcher/fxmodule.go",
    "\tProtocolObservation *mcpclient.ProtocolObservation `optional:\"true\"`\n",
    "\tProtocolObservation *mcpclient.ProtocolObservation `optional:\"true\"`\n\tREAObservation      *mcpclient.REAChannelObservation `optional:\"true\"`\n",
)
replace_once(
    root / "pkg/dispatcher/fxmodule.go",
    "\t\t\t\tif canonical == types.DefaultChannel {\n\t\t\t\t\ttransport = mcpclient.ObserveStdioForwardingTransport(transport, p.ProtocolObservation)\n\t\t\t\t}\n",
    "\t\t\t\tif canonical == types.DefaultChannel {\n\t\t\t\t\ttransport = mcpclient.ObserveStdioForwardingTransport(transport, p.ProtocolObservation)\n\t\t\t\t} else if canonical == types.Channel(\"rea\") && p.REAObservation != nil {\n\t\t\t\t\ttransport = mcpclient.ObserveStdioForwardingTransport(transport, p.REAObservation.ProtocolObservation)\n\t\t\t\t}\n",
)

print("Applied PR_SET_DUMPABLE hardening and isolated passive REA observer wiring")
