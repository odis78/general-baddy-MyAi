#!/usr/bin/env python3
"""Exercise the pinned PRoot -> Node stdio shutdown shape used by Buddy.

This is a lifecycle integration smoke, not a reproducer for Node's fstat/fcntl
ResetStdio race. It verifies that closing the parent's pipe ends and sending
SIGTERM to PRoot lets a Node stdio child observe EOF, exit, and release PRoot.
"""
import os
import signal
import subprocess
import sys
import shutil
import tempfile
import time
from pathlib import Path


def fail(message, process=None):
    if process is not None and process.poll() is None:
        try:
            os.killpg(process.pid, signal.SIGKILL)
        except ProcessLookupError:
            pass
        try:
            process.wait(timeout=3)
        except subprocess.TimeoutExpired:
            pass
    raise SystemExit(message)


def main():
    if len(sys.argv) != 2:
        raise SystemExit("usage: proot_node_stdio_shutdown_smoke.py /path/to/proot")

    proot = str(Path(sys.argv[1]).resolve())
    if not os.path.isfile(proot) or not os.access(proot, os.X_OK):
        raise SystemExit(f"PRoot executable is missing: {proot}")
    node = shutil.which("node")
    if not node:
        raise SystemExit("Pinned Node executable is not on PATH")
    node = str(Path(node).resolve())
    if not os.path.isfile(node) or not os.access(node, os.X_OK):
        raise SystemExit(f"Pinned Node executable is missing: {node}")

    with tempfile.TemporaryDirectory(prefix="buddy-proot-node-stop-") as temp:
        root = Path(temp)
        ready = root / "node-ready"
        exited = root / "node-exited"
        server = root / "stdio-server.mjs"
        server.write_text(
            """
import fs from 'node:fs';
const ready = process.argv[2];
const exited = process.argv[3];
process.stdin.on('end', () => {
  // Keep the tracee alive briefly so the parent can deliver SIGTERM to PRoot,
  // matching Tunnel Client's close-pipes-then-signal ordering.
  setTimeout(() => {
    fs.writeFileSync(exited, 'stdin-eof');
    process.exit(0);
  }, 300);
});
process.stdin.resume();
fs.writeFileSync(ready, 'ready');
setInterval(() => {}, 1000);
""".strip()
            + "\n",
            encoding="utf-8",
        )

        command = [
            proot,
            "-v",
            "9",
            "--kill-on-exit",
            "-r",
            "/",
            "-w",
            "/",
            node,
            str(server),
            str(ready),
            str(exited),
        ]
        stderr_log = root / "proot-stderr.log"
        stderr_handle = stderr_log.open("wb")
        process = subprocess.Popen(
            command,
            stdin=subprocess.PIPE,
            stdout=subprocess.PIPE,
            stderr=stderr_handle,
            start_new_session=True,
            close_fds=True,
        )
        stderr_handle.close()

        deadline = time.monotonic() + 8
        while time.monotonic() < deadline and not ready.exists():
            if process.poll() is not None:
                try:
                    output, _ = process.communicate(timeout=2)
                except subprocess.TimeoutExpired:
                    output = b""
                stdout_text = output.decode("utf-8", errors="replace")[-4000:]
                stderr_text = stderr_log.read_text(encoding="utf-8", errors="replace")[-8000:]
                fail(
                    f"PRoot exited before Node became ready (exit={process.returncode}); "
                    f"captured stdout={stdout_text!r}; stderr={stderr_text!r}"
                )
            time.sleep(0.025)
        if not ready.exists():
            fail("Node did not become ready inside PRoot", process)

        # Match stdioCommandTransport.stop(): close stdin, close stdout,
        # then send SIGTERM to the PRoot process and wait for its exit.
        process.stdin.close()
        process.stdout.close()
        try:
            os.kill(process.pid, signal.SIGTERM)
        except ProcessLookupError:
            # The tracee may have exited between pipe closure and signal delivery.
            pass

        try:
            exit_code = process.wait(timeout=8)
        except subprocess.TimeoutExpired:
            fail("PRoot did not exit after Node received stdin EOF and SIGTERM was sent", process)

        if not exited.exists():
            stderr_text = stderr_log.read_text(encoding="utf-8", errors="replace")[-8000:]
            fail(
                f"Node did not complete its stdin-EOF shutdown (PRoot exit={exit_code}); "
                f"captured stderr={stderr_text!r}"
            )
        if exit_code != 0:
            stderr_text = stderr_log.read_text(encoding="utf-8", errors="replace")[-8000:]
            fail(f"PRoot returned unexpected exit code {exit_code}; stderr={stderr_text!r}")

    print("PRoot -> Node stdio shutdown integration passed: EOF reached Node, SIGTERM targeted PRoot, and PRoot exited cleanly.")


if __name__ == "__main__":
    main()
