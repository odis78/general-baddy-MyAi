#!/usr/bin/env node
import assert from "node:assert/strict";
import fs from "node:fs";
import path from "node:path";
import { spawn } from "node:child_process";
import { createInterface } from "node:readline";

const [mode, script, root] = process.argv.slice(2);
assert.ok(["bridge", "droidmcp"].includes(mode), "mode must be bridge or droidmcp");
assert.ok(script && root, "script and root paths are required");

const env = { ...process.env };
if (mode === "bridge") {
  env.BUDDY_BRIDGE_REA_ROOT = root;
  env.BUDDY_ANDROID_PACKAGE = "app.buddy.assistant.internal";
} else {
  env.DROIDMCP_ROOT = root;
}

const smokeFixture = fs.mkdtempSync(path.join(root, ".buddy-mcp-smoke-"));
fs.mkdirSync(path.join(smokeFixture, "secrets"));
fs.writeFileSync(path.join(smokeFixture, "secrets", "notes.txt"), "secret=must-not-leak\\n");
fs.symlinkSync("secrets", path.join(smokeFixture, "safe-alias"), "dir");
const parentSymlinkPath = path.relative(root, path.join(smokeFixture, "safe-alias", "notes.txt"));
const sensitiveFixtures = [
  [".ssh", "authorized_keys"],
  [".git", "config"],
  [".npmrc"],
  [".netrc"],
  [".git-credentials"],
  ["credentials.json"],
  ["private.pem"],
  ["access-token.txt"]
];
const sensitivePaths = sensitiveFixtures.map(parts => {
  const target = path.join(smokeFixture, ...parts);
  fs.mkdirSync(path.dirname(target), { recursive: true });
  fs.writeFileSync(target, "must-not-leak\\n");
  return path.relative(root, target);
});
const smokeFixturePath = path.relative(root, smokeFixture);

const child = spawn(process.execPath, [script], { env, stdio: ["pipe", "pipe", "pipe"] });
let stderr = "";
child.stderr.on("data", chunk => { stderr = (stderr + chunk.toString()).slice(-8000); });
const lines = createInterface({ input: child.stdout });
const pending = new Map();
lines.on("line", line => {
  let message;
  try { message = JSON.parse(line); } catch { return; }
  if (message?.id !== undefined && pending.has(message.id)) {
    const item = pending.get(message.id);
    pending.delete(message.id);
    clearTimeout(item.timer);
    item.resolve(message);
  }
});
const exited = new Promise(resolve => child.once("exit", (code, signal) => resolve({ code, signal })));

function request(id, method, params = {}) {
  return new Promise((resolve, reject) => {
    const timer = setTimeout(() => {
      pending.delete(id);
      reject(new Error(`Timed out waiting for ${method}; stderr=${stderr}`));
    }, 5000);
    pending.set(id, { resolve, reject, timer });
    child.stdin.write(JSON.stringify({ jsonrpc: "2.0", id, method, params }) + "\n");
  });
}
function notify(method) {
  child.stdin.write(JSON.stringify({ jsonrpc: "2.0", method }) + "\n");
}
function textJson(response) {
  assert.ok(response?.result?.content?.[0]?.text, "MCP tool returned no text content");
  return JSON.parse(response.result.content[0].text);
}

try {
  const initialized = await request(1, "initialize", {
    protocolVersion: "2025-11-25",
    capabilities: {},
    clientInfo: { name: "buddy-217-smoke", version: "1.0.0" }
  });
  assert.equal(initialized.jsonrpc, "2.0");
  notify("notifications/initialized");
  const listed = await request(2, "tools/list");
  const tools = listed?.result?.tools ?? [];
  const names = tools.map(tool => tool.name);

  if (mode === "bridge") {
    for (const name of ["bridge_status", "project_git_status", "diagnose_environment", "read_project_file", "run_allowlisted_command", "launch_android_app"]) {
      assert.ok(names.includes(name), `Bridge tool missing: ${name}`);
    }
    const status = textJson(await request(3, "tools/call", { name: "bridge_status", arguments: {} }));
    assert.equal(status.bridge, "buddy-bridge");
    assert.equal(status.rootExists, true);
    const commandBlocked = textJson(await request(4, "tools/call", { name: "run_allowlisted_command", arguments: { command_id: "node-version" } }));
    assert.equal(commandBlocked.blocked, true, "allowlisted command bypassed approval gate");
    const launchBlocked = textJson(await request(5, "tools/call", { name: "launch_android_app", arguments: {} }));
    assert.equal(launchBlocked.blocked, true, "Android launch bypassed approval gate");
    const parentSymlink = textJson(await request(6, "tools/call", { name: "read_project_file", arguments: { path: parentSymlinkPath } }));
    assert.equal(parentSymlink.ok, false, "Bridge followed a parent symlink into a sensitive directory");
    let sensitiveId = 7;
    for (const sensitivePath of sensitivePaths) {
      const result = textJson(await request(sensitiveId++, "tools/call", { name: "read_project_file", arguments: { path: sensitivePath } }));
      assert.equal(result.ok, false, `Bridge exposed sensitive path: ${sensitivePath}`);
      assert.equal(Object.hasOwn(result, "content"), false, `Bridge returned sensitive content: ${sensitivePath}`);
    }
    console.log("Buddy Bridge MCP stdio smoke passed: 6 tools, action gates, parent-symlink and sensitive metadata guards verified.");
  } else {
    for (const name of ["list_directory", "read_file", "search_files", "directory_tree", "get_file_info"]) {
      assert.ok(names.includes(name), `DroidMCP tool missing: ${name}`);
    }
    assert.equal(names.some(name => /write|delete|move|copy/i.test(name)), false, "DroidMCP exposed a mutating tool");
    const listing = textJson(await request(3, "tools/call", { name: "list_directory", arguments: { path: "." } }));
    assert.ok(JSON.stringify(listing).includes("smoke.txt"), "DroidMCP did not list the fixture file");
    const file = textJson(await request(4, "tools/call", { name: "read_file", arguments: { path: "smoke.txt" } }));
    assert.ok(JSON.stringify(file).includes("buddy-smoke-ok"), "DroidMCP did not read fixture content");
    const traversal = textJson(await request(5, "tools/call", { name: "read_file", arguments: { path: "../etc/passwd" } }));
    assert.equal(traversal.ok, false, "DroidMCP allowed a parent-directory traversal");
    const secret = textJson(await request(6, "tools/call", { name: "read_file", arguments: { path: ".env" } }));
    assert.equal(secret.ok, false, "DroidMCP exposed a dotenv secret file");
    const symlink = textJson(await request(7, "tools/call", { name: "read_file", arguments: { path: "escape-to-etc" } }));
    assert.equal(symlink.ok, false, "DroidMCP followed a symlink outside its root");
    const parentSymlink = textJson(await request(8, "tools/call", { name: "read_file", arguments: { path: parentSymlinkPath } }));
    assert.equal(parentSymlink.ok, false, "DroidMCP followed a parent symlink into a sensitive directory");
    const hidden = textJson(await request(9, "tools/call", { name: "list_directory", arguments: { path: smokeFixturePath } }));
    const hiddenNames = new Set((hidden.entries || []).map(entry => entry.name));
    for (const parts of sensitiveFixtures) {
      const name = parts[parts.length - 1];
      assert.equal(hiddenNames.has(name), false, `DroidMCP listed sensitive entry: ${name}`);
    }
    let sensitiveId = 10;
    for (const sensitivePath of sensitivePaths) {
      const relativePath = path.relative(smokeFixturePath, sensitivePath);
      const result = textJson(await request(sensitiveId++, "tools/call", { name: "read_file", arguments: { path: path.join(smokeFixturePath, relativePath) } }));
      assert.equal(result.ok, false, `DroidMCP exposed sensitive path: ${sensitivePath}`);
      assert.equal(Object.hasOwn(result, "content"), false, `DroidMCP returned sensitive content: ${sensitivePath}`);
    }
    console.log("DroidMCP MCP stdio smoke passed: 5 read-only tools, traversal, symlink, secret and sensitive metadata guards verified.");
  }
} catch (error) {
  child.kill("SIGKILL");
  throw new Error(`${error.message}\nserver stderr:\n${stderr}`);
} finally {
  if (child.exitCode === null && child.signalCode === null) {
    child.kill("SIGTERM");
    const result = await Promise.race([exited, new Promise(resolve => setTimeout(() => resolve(null), 1500))]);
    if (result === null) child.kill("SIGKILL");
  }
  fs.rmSync(smokeFixture, { recursive: true, force: true });
}
