import { spawn } from "node:child_process";

const ITERATIONS = 20;
const READY_TIMEOUT_MS = 3000;
const EXIT_TIMEOUT_MS = 3000;

function wait(ms) {
  return new Promise((resolve) => setTimeout(resolve, ms));
}

async function waitForReady(child, iteration) {
  return new Promise((resolve, reject) => {
    const timer = setTimeout(() => reject(new Error(`Node child ${iteration} did not become ready`)), READY_TIMEOUT_MS);
    child.once("error", (error) => {
      clearTimeout(timer);
      reject(error);
    });
    child.once("exit", (code, signal) => {
      clearTimeout(timer);
      reject(new Error(`Node child ${iteration} exited before readiness: code=${code} signal=${signal}`));
    });
    child.stdout.once("data", () => {
      clearTimeout(timer);
      resolve();
    });
  });
}

async function verifyShutdown(iteration) {
  const child = spawn(process.execPath, [
    "-e",
    'process.stdout.write("READY\\n"); setInterval(() => {}, 1000);'
  ], { stdio: ["pipe", "pipe", "inherit"] });

  await waitForReady(child, iteration);
  const exited = new Promise((resolve, reject) => {
    const timer = setTimeout(() => reject(new Error(`Node child ${iteration} did not exit after SIGTERM`)), EXIT_TIMEOUT_MS);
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
  // pipes, then signal the Node process and wait for its native exit hooks.
  child.stdin.end();
  child.stdout.destroy();
  if (!child.kill("SIGTERM")) {
    throw new Error(`Could not signal Node child ${iteration}`);
  }

  const result = await exited;
  if (result.signal === "SIGABRT" || result.code === 134) {
    throw new Error(`Node child ${iteration} aborted in ResetStdio: ${JSON.stringify(result)}`);
  }
  if (result.signal !== "SIGTERM" && result.code !== 0) {
    throw new Error(`Node child ${iteration} exited unexpectedly: ${JSON.stringify(result)}`);
  }
}

for (let i = 1; i <= ITERATIONS; i++) {
  await verifyShutdown(i);
}

console.log(`Node stdio shutdown smoke passed: ${ITERATIONS} SIGTERM cycles without ResetStdio abort.`);
