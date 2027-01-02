import { spawn } from "node:child_process";

const ITERATIONS = 20;
const READY_TIMEOUT_MS = 3000;
const EXIT_TIMEOUT_MS = 3000;

async function waitForReady(child, stream, iteration, mode) {
  return new Promise((resolve, reject) => {
    const timer = setTimeout(() => reject(new Error(`Node child ${iteration} (${mode}) did not become ready`)), READY_TIMEOUT_MS);
    child.once("error", (error) => {
      clearTimeout(timer);
      reject(error);
    });
    child.once("exit", (code, signal) => {
      clearTimeout(timer);
      reject(new Error(`Node child ${iteration} (${mode}) exited before readiness: code=${code} signal=${signal}`));
    });
    stream.once("data", () => {
      clearTimeout(timer);
      resolve();
    });
  });
}

async function stopChild(child, iteration, mode) {
  const exited = new Promise((resolve, reject) => {
    const timer = setTimeout(() => reject(new Error(`Node child ${iteration} (${mode}) did not exit after SIGTERM`)), EXIT_TIMEOUT_MS);
    child.once("error", (error) => {
      clearTimeout(timer);
      reject(error);
    });
    child.once("exit", (code, signal) => {
      clearTimeout(timer);
      resolve({ code, signal });
    });
  });

  // Match Tunnel Client stdio shutdown: close the parent ends of the child
  // pipes, then signal Node and wait for its native exit hooks.
  if (child.stdin && !child.stdin.destroyed) child.stdin.end();
  if (child.stdout && !child.stdout.destroyed) child.stdout.destroy();
  if (!child.kill("SIGTERM")) {
    throw new Error(`Could not signal Node child ${iteration} (${mode})`);
  }

  const result = await exited;
  if (result.signal === "SIGABRT" || result.code === 134) {
    throw new Error(`Node child ${iteration} (${mode}) aborted in ResetStdio: ${JSON.stringify(result)}`);
  }
  if (result.signal !== "SIGTERM" && result.code !== 0) {
    throw new Error(`Node child ${iteration} (${mode}) exited unexpectedly: ${JSON.stringify(result)}`);
  }
}

async function verifyPipeShutdown(iteration) {
  const child = spawn(process.execPath, [
    "-e",
    'process.stdout.write("READY\\n"); setInterval(() => {}, 1000);'
  ], { stdio: ["pipe", "pipe", "inherit"] });
  await waitForReady(child, child.stdout, iteration, "open-pipes");
  await stopChild(child, iteration, "open-pipes");
}

async function verifyClosedDescriptorShutdown(iteration) {
  const child = spawn(process.execPath, [
    "-e",
    'const fs = require("node:fs"); fs.closeSync(0); fs.closeSync(1); fs.writeSync(2, "READY\\n"); setInterval(() => {}, 1000);'
  ], { stdio: ["pipe", "pipe", "pipe"] });
  await waitForReady(child, child.stderr, iteration, "closed-fd-0-1");
  await stopChild(child, iteration, "closed-fd-0-1");
}

for (let i = 1; i <= ITERATIONS; i++) {
  await verifyPipeShutdown(i);
  await verifyClosedDescriptorShutdown(i);
}

console.log(`Node stdio shutdown smoke passed: ${ITERATIONS} open-pipe and ${ITERATIONS} closed-FD SIGTERM cycles without ResetStdio abort.`);
