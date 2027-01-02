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
        iterations = 25
        for iteration in range(1, iterations + 1):
            case = root / f"case-{iteration:02d}"
            case.mkdir()
            ready = case / "node-ready"
            exited = case / "node-exited"
            stdout_error = case / "node-stdout-error"
            server = case / "stdio-server.mjs"
            server.write_text(
                """
import fs from 'node:fs';
const ready = process.argv[2];
const exited = process.argv[3];
const stdoutError = process.argv[4];
let stopping = false;
const pulse = setInterval(() => {
  if (!stopping) process.stdout.write('x'.repeat(4096));
}, 1);
process.stdout.on('error', (error) => {
  if (error && error.code === 'EPIPE') {
    stopping = true;
    fs.writeFileSync(stdoutError, 'EPIPE');
    clearInterval(pulse);
    return;
  }
  throw error;
});
process.stdin.on('end', () => {
  stopping = true;
  clearInterval(pulse);
  setTimeout(() => {
    fs.writeFileSync(exited, 'stdin-eof');
    process.exit(0);
  }, 25);
});
process.stdin.resume();
fs.writeFileSync(ready, 'ready');
""".strip()
                + "\\n",
                encoding="utf-8",
            )

            command = [
                proot,
                "--kill-on-exit",
                "-r",
                "/",
                "-w",
                "/",
                node,
                str(server),
                str(ready),
                str(exited),
                str(stdout_error),
            ]
            stderr_log = case / "proot-stderr.log"
            with stderr_log.open("wb") as stderr_handle:
                process = subprocess.Popen(
                    command,
                    stdin=subprocess.PIPE,
                    stdout=subprocess.PIPE,
                    stderr=stderr_handle,
                    start_new_session=True,
                    close_fds=True,
                )

            deadline = time.monotonic() + 8
            while time.monotonic() < deadline and not ready.exists():
                if process.poll() is not None:
                    try:
                        output, _ = process.communicate(timeout=2)
                    except subprocess.TimeoutExpired:
                        output = b""
                    stdout_text = output.decode("utf-8", errors="replace")[-2000:]
                    stderr_text = stderr_log.read_text(encoding="utf-8", errors="replace")[-6000:]
                    fail(
                        f"PRoot iteration {iteration} exited before Node became ready "
                        f"(exit={process.returncode}); stdout={stdout_text!r}; stderr={stderr_text!r}"
                    )
                time.sleep(0.01)
            if not ready.exists():
                fail(f"Node iteration {iteration} did not become ready inside PRoot", process)

            # Mirror stdioCommandTransport.stop(): close both parent-side pipes,
            # then signal the PRoot process while Node is actively writing stdout.
            process.stdin.close()
            process.stdout.close()
            try:
                os.kill(process.pid, signal.SIGTERM)
            except ProcessLookupError:
                pass

            try:
                exit_code = process.wait(timeout=8)
            except subprocess.TimeoutExpired:
                fail(f"PRoot iteration {iteration} did not exit after stop sequence", process)

            if not exited.exists():
                stderr_text = stderr_log.read_text(encoding="utf-8", errors="replace")[-6000:]
                fail(
                    f"Node iteration {iteration} did not complete stdin-EOF shutdown "
                    f"(PRoot exit={exit_code}); stderr={stderr_text!r}"
                )
            if exit_code != 0:
                stderr_text = stderr_log.read_text(encoding="utf-8", errors="replace")[-6000:]
                fail(f"PRoot iteration {iteration} returned {exit_code}; stderr={stderr_text!r}")
            if not stdout_error.exists():
                fail(f"Node iteration {iteration} never observed stdout EPIPE after parent closed its reader")

    print(
        f"PRoot -> Node stdio shutdown stress passed: {iterations} cycles with concurrent stdout writes, "
        "parent pipe closure, stdin EOF, SIGTERM to PRoot, and clean Node exit."
    )


if __name__ == "__main__":
    main()
