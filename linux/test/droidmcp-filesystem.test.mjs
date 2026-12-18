#!/usr/bin/env node
import assert from "node:assert/strict";
import { spawnSync } from "node:child_process";
import fs from "node:fs";
import os from "node:os";
import path from "node:path";
import { fileURLToPath } from "node:url";

const here = path.dirname(fileURLToPath(import.meta.url));
const helper = path.resolve(here, "../../app/src/main/assets/runtime/droidmcp-filesystem-0.4.0.mjs");
const root = fs.mkdtempSync(path.join(os.tmpdir(), "droidmcp-test-"));

try {
  const lines = Array.from({ length: 400 }, (_, i) =>
    `line-${String(i + 1).padStart(4, "0")} ${"x".repeat(80)}`);
  const content = lines.join("\n");
  const file = path.join(root, "JITI-diagnostic-test.txt");
  fs.writeFileSync(file, content);
  fs.symlinkSync(file, path.join(root, "diagnostic-link.txt"));

  const requests = [
    { jsonrpc: "2.0", id: 1, method: "tools/list" },
    { jsonrpc: "2.0", id: 2, method: "tools/call", params: {
      name: "read_file", arguments: { path: "JITI-diagnostic-test.txt", offset: 10, length: 32 }
    }},
    { jsonrpc: "2.0", id: 3, method: "tools/call", params: {
      name: "read_file", arguments: { path: "JITI-diagnostic-test.txt" }
    }},
    { jsonrpc: "2.0", id: 4, method: "tools/call", params: {
      name: "read_file_lines", arguments: { path: "JITI-diagnostic-test.txt", start: 3, end: 5 }
    }},
    { jsonrpc: "2.0", id: 5, method: "tools/call", params: {
      name: "stat", arguments: { path: "JITI-diagnostic-test.txt" }
    }},
    { jsonrpc: "2.0", id: 6, method: "tools/call", params: {
      name: "read_file", arguments: { path: "../outside.txt" }
    }},
    { jsonrpc: "2.0", id: 7, method: "tools/call", params: {
      name: "read_file", arguments: { path: "diagnostic-link.txt" }
    }}
  ];
  const run = spawnSync(process.execPath, [helper], {
    encoding: "utf8",
    input: requests.map(x => JSON.stringify(x)).join("\n") + "\n",
    env: { ...process.env, DROIDMCP_ROOT: root },
    maxBuffer: 1024 * 1024
  });
  assert.equal(run.status, 0, run.stderr || "DroidMCP helper did not exit cleanly");
  const responses = run.stdout.trim().split("\n").map(line => JSON.parse(line));
  assert.equal(responses.length, requests.length, run.stdout);
  const byId = new Map(responses.map(response => [response.id, response]));
  const tools = byId.get(1).result.tools.map(tool => tool.name);
  for (const name of ["read_file", "read_file_lines", "stat", "get_file_info"]) {
    assert.ok(tools.includes(name), `missing advertised tool: ${name}`);
  }
  const value = id => JSON.parse(byId.get(id).result.content[0].text);
  const partial = value(2);
  assert.equal(partial.offset, 10);
  assert.equal(partial.bytes, 32);
  assert.equal(partial.content, Buffer.from(content).subarray(10, 42).toString("utf8"));
  const whole = value(3);
  assert.equal(whole.totalBytes, Buffer.byteLength(content));
  assert.equal(whole.bytes, Buffer.byteLength(content));
  assert.equal(whole.content, content);
  const ranged = value(4);
  assert.equal(ranged.start, 3);
  assert.equal(ranged.end, 5);
  assert.equal(ranged.content, lines.slice(2, 5).join("\n"));
  const metadata = value(5);
  assert.equal(metadata.type, "file");
  assert.equal(metadata.size, Buffer.byteLength(content));
  assert.equal(value(6).ok, false, "parent traversal must be rejected");
  assert.equal(value(7).ok, false, "symlink reads must be rejected");
  console.log("DroidMCP read/stat tests passed");
} finally {
  fs.rmSync(root, { recursive: true, force: true });
}
