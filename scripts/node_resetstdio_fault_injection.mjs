import { spawnSync } from "node:child_process";
import { resolve } from "node:path";

const [libraryArg] = process.argv.slice(2);
if (!libraryArg) {
  throw new Error("Usage: node_resetstdio_fault_injection.mjs /path/to/libbuddy-resetstdio-inject.so");
}

const library = resolve(libraryArg);
const result = spawnSync(
  process.execPath,
  ["-e", "setTimeout(() => {}, 10);"],
  {
    encoding: "utf8",
    timeout: 10000,
    env: {
      ...process.env,
      LD_PRELOAD: library,
      BUDDY_INJECT_RESETSTDIO_CLOSE: "1",
    },
    stdio: ["ignore", "pipe", "pipe"],
  },
);

if (result.error) {
  throw result.error;
}

const output = `${result.stdout ?? ""}\n${result.stderr ?? ""}`;
const aborted = result.signal === "SIGABRT" || result.status === 134;
if (!aborted || !output.includes("ResetStdio") || !output.includes("Assertion failed")) {
  throw new Error(
    `Expected controlled ResetStdio assertion was not observed. status=${result.status}, signal=${result.signal}, output=${output.slice(-5000)}`,
  );
}

console.log(
  "Controlled ResetStdio fault injection passed: closing stdout immediately before the shutdown F_GETFL call reproduced the expected Node assertion.",
);
