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
    if len(sys.argv) not in (2, 3):
        raise SystemExit("usage: proot_node_stdio_shutdown_smoke.py /path/to/proot [alpine-rootfs]")

    proot = str(Path(sys.argv[1]).resolve())
    rootfs = Path(sys.argv[2]).resolve() if len(sys.argv) == 3 else None
    if not os.path.isfile(proot) or not os.access(proot, os.X_OK):
        raise SystemExit(f"PRoot executable is missing: {proot}")
    node = "/usr/bin/node" if rootfs else shutil.which("node")
    if not node:
        raise SystemExit("Pinned Node executable is not on PATH")
    if rootfs is None:
        node = str(Path(node).resolve())
        if not os.path.isfile(node) or not os.access(node, os.X_OK):
            raise SystemExit(f"Pinned Node executable is missing: {node}")
    else:
        if not rootfs.is_dir():
            raise SystemExit(f"Alpine rootfs directory is missing: {rootfs}")
        probe = subprocess.run(
            [proot, "--kill-on-exit", "-r", str(rootfs), "-w", "/", node, "--version"],
            check=True,
            capture_output=True,
            text=True,
            timeout=10,
        )
        if probe.stdout.strip() != "v26.13.1":
            raise SystemExit(f"Unexpected Alpine Node version: {probe.stdout.strip()!r}")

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
fs.writeFileSync(ready, 'ready');
const payload = Buffer.alloc(4096);
const waitCell = new Int32Array(new SharedArrayBuffer(4));
for (;;) {
  try {
    fs.writeSync(1, payload);
  } catch (error) {
    if (error && error.code === 'EAGAIN') {
      Atomics.wait(waitCell, 0, 0, 1);
      continue;
    }
    if (!error || error.code !== 'EPIPE') throw error;
    fs.writeFileSync(stdoutError, 'EPIPE');
    break;
  }
}
const input = Buffer.alloc(1);
while (fs.readSync(0, input, 0, 1, null) > 0) {}
fs.writeFileSync(exited, 'stdin-eof');
process.exit(0);
""".strip()
                + "\n",
                encoding="utf-8",
            )

            command = [
                proot,
                "--kill-on-exit",
                "-r",
                str(rootfs) if rootfs else "/",
                "-w",
                "/",
            ]
            if rootfs:
                command.extend(["-b", f"{case}:{case}"])
            guest_case = Path("/tmp") / case.name
            command.extend([
                node,
                str(server) if rootfs is None else str(guest_case / server.name),
                str(ready) if rootfs is None else str(guest_case / ready.name),
                str(exited) if rootfs is None else str(guest_case / exited.name),
                str(stdout_error) if rootfs is None else str(guest_case / stdout_error.name),
            ])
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
