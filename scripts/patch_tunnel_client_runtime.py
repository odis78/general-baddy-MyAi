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

# Install the Android system-resolver adapter into the pinned static Linux runtime.
# It is inert on ordinary Linux and activates only when Android is positively detected,
# /etc/resolv.conf is absent, and the Android dnsproxyd socket accepts connections.
androiddns = bundle / "androiddns"
androiddns_target = target / "androiddns"
androiddns_target.mkdir(parents=True, exist_ok=True)
for name in ("androiddns.go", "resolver.go", "auto.go", "androiddns_test.go"):
    src = androiddns / name
    if not src.is_file():
        raise SystemExit("missing Android DNS source: " + name)
    dst = androiddns_target / name
    content = src.read_text(encoding="utf-8")
    if dst.exists() and dst.read_text(encoding="utf-8") != content:
        raise SystemExit("refusing to overwrite unexpected source: " + str(dst))
    dst.write_text(content, encoding="utf-8")

# Ensure the optional adapter's init hook is linked into the runtime binary.
import_line = '\t_ "github.com/openai/tunnel-client/cmd/client-runtime/androiddns"\n'
import_needle = "import (\n"
if import_line not in source:
    if source.count(import_needle) != 1:
        raise SystemExit("unexpected runtime import block; refusing to patch")
    source = source.replace(import_needle, import_needle + import_line, 1)
    main.write_text(source, encoding="utf-8")

print("Applied runtime hardening and Android DNS resolver patches")
