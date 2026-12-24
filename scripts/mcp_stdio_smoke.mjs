#!/usr/bin/env node
import assert from "node:assert/strict";
import fs from "node:fs";
import path from "node:path";
import { spawn } from "node:child_process";
import { createInterface } from "node:readline";

const [mode, script, root, buddyRoot] = process.argv.slice(2);
assert.ok(["bridge", "droidmcp", "droidmcp-missing-buddy"].includes(mode), "mode must be bridge, droidmcp or droidmcp-missing-buddy");
assert.ok(script && root, "script and root paths are required");

const env = { ...process.env };
if (mode === "bridge") {
  env.BUDDY_BRIDGE_REA_ROOT = root;
  env.BUDDY_ANDROID_PACKAGE = "app.buddy.assistant.internal";
} else {
  env.DROIDMCP_ROOT = root;
  if (mode === "droidmcp-missing-buddy") env.DROIDMCP_BUDDY_WORK_ROOT = buddyRoot || "/tmp/buddy-droidmcp-missing-workspace";
  else if (buddyRoot) env.DROIDMCP_BUDDY_WORK_ROOT = buddyRoot;
}

const largeFixture = mode === "bridge" ? null : path.join(root, "large-smoke.txt");
if (largeFixture) fs.writeFileSync(largeFixture, Buffer.alloc(300 * 1024, 0x61));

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
  // The pinned Tunnel Client first attempts modern self-contained discovery.
  // Exercise that exact path before the legacy initialize compatibility path.
  const discovered = await request(100, "server/discover");
  assert.equal(discovered.jsonrpc, "2.0");
  assert.equal(discovered.result?.resultType, "complete");
  assert.ok(discovered.result?.supportedVersions?.includes("2026-07-28"), "modern MCP version was not advertised");
  assert.deepEqual(discovered.result?.capabilities, { tools: {} });
  const modernInfo = discovered.result?._meta?.["io.modelcontextprotocol/serverInfo"];
  assert.ok(modernInfo?.name, "modern server identity missing");
  assert.equal(modernInfo?.version, mode === "bridge" ? "0.1.3" : "0.4.0");
  const modernListed = await request(101, "tools/list");
  assert.ok((modernListed?.result?.tools ?? []).length > 0, "modern discovery was not followed by a usable tools/list");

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
    console.log("Buddy Bridge MCP stdio smoke passed: 6 tools, root available, both action gates enforced.");
  } else if (mode === "droidmcp-missing-buddy") {
    assert.equal(tools.length, 7, "DroidMCP missing-workspace mode changed tool count");
    const androidLineRead = textJson(await request(6, "tools/call", { name: "read_file_lines", arguments: { path: "smoke.txt", start: 1, end: 1 } }));
    assert.ok(androidLineRead.content.includes("buddy-smoke-ok"), "Missing Buddy workspace disrupted Android line reads");
    const androidStat = textJson(await request(7, "tools/call", { name: "stat", arguments: { path: "smoke.txt" } }));
    assert.equal(androidStat.type, "file");
    const androidRead = textJson(await request(3, "tools/call", { name: "read_file", arguments: { path: "smoke.txt" } }));
    assert.ok(androidRead.content.includes("buddy-smoke-ok"), "Missing Buddy workspace disrupted Android root");
    const missingBuddy = textJson(await request(4, "tools/call", { name: "list_directory", arguments: { path: ".", root: "buddy-work" } }));
    assert.equal(missingBuddy.ok, false, "DroidMCP accepted a missing Buddy workspace");
    const androidAgain = textJson(await request(5, "tools/call", { name: "list_directory", arguments: { path: "." } }));
    assert.ok(androidAgain.entries.some(entry => entry.name === "smoke.txt"), "Android root failed after missing Buddy workspace request");
    console.log("DroidMCP missing-workspace smoke passed: Buddy root fails per-call while Android root remains available.");
  } else {
    assert.equal(tools.length, 7, "DroidMCP tool catalog count changed");
    for (const name of ["list_directory", "read_file", "read_file_lines", "stat", "search_files", "directory_tree", "get_file_info"]) {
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
    const directSsh = textJson(await request(8, "tools/call", { name: "read_file", arguments: { path: ".ssh/notes.txt" } }));
    assert.equal(directSsh.ok, false, "DroidMCP exposed a file inside .ssh");
    const intermediateSymlink = textJson(await request(9, "tools/call", { name: "read_file", arguments: { path: "alias-to-ssh/notes.txt" } }));
    assert.equal(intermediateSymlink.ok, false, "DroidMCP followed an intermediate symlink into .ssh");
    const sshDirectory = textJson(await request(10, "tools/call", { name: "list_directory", arguments: { path: ".ssh" } }));
    assert.equal(sshDirectory.ok, false, "DroidMCP listed .ssh directly");
    const tree = textJson(await request(11, "tools/call", { name: "directory_tree", arguments: { path: "." } }));
    assert.equal(tree.entries.some(entry => entry.path === ".ssh"), false, "DroidMCP exposed the .ssh directory in its tree");
    const searchSsh = textJson(await request(12, "tools/call", { name: "search_files", arguments: { query: "private-fixture", path: ".ssh" } }));
    assert.equal(searchSsh.ok, false, "DroidMCP searched inside .ssh");
    const infoSsh = textJson(await request(13, "tools/call", { name: "get_file_info", arguments: { path: ".ssh/notes.txt" } }));
    assert.equal(infoSsh.ok, false, "DroidMCP exposed metadata for a file inside .ssh");
    for (const item of tools) {
      assert.deepEqual(item.inputSchema.properties.root.enum, ["android", "buddy-work"], `Root selector missing or invalid on ${item.name}`);
      assert.equal(item.inputSchema.required.includes("root"), false, `Root selector must remain optional on ${item.name}`);
    }
    const buddyListing = textJson(await request(14, "tools/call", { name: "list_directory", arguments: { path: ".", root: "buddy-work" } }));
    assert.equal(buddyListing.rootName, "buddy-work");
    assert.ok(buddyListing.entries.some(entry => entry.name === "buddy-work.txt"), "Buddy workspace fixture was not listed");
    for (const blocked of ["chats", "incoming", "sub-agents", "team-012345abcdef"]) {
      assert.equal(buddyListing.entries.some(entry => entry.name === blocked), false, `Buddy private directory leaked: ${blocked}`);
    }
    const buddyRead = textJson(await request(15, "tools/call", { name: "read_file", arguments: { path: "buddy-work.txt", root: "buddy-work" } }));
    assert.equal(buddyRead.rootName, "buddy-work");
    assert.ok(buddyRead.content.includes("buddy-work-fixture-ok"));
    const buddySearch = textJson(await request(16, "tools/call", { name: "search_files", arguments: { query: "buddy-work-fixture-ok", root: "buddy-work" } }));
    assert.ok(buddySearch.matches.some(match => match.path === "buddy-work.txt"));
    const buddyTree = textJson(await request(17, "tools/call", { name: "directory_tree", arguments: { path: ".", root: "buddy-work" } }));
    for (const entry of buddyTree.entries) assert.equal(["chats", "incoming", "sub-agents", "team-012345abcdef"].includes(entry.path.split("/")[0]), false, "Buddy private directory leaked into tree");
    const buddyInfo = textJson(await request(18, "tools/call", { name: "get_file_info", arguments: { path: "buddy-work.txt", root: "buddy-work" } }));
    assert.equal(buddyInfo.rootName, "buddy-work");
    const buddyAliasCalls = await Promise.all([
      request(27, "tools/call", { name: "list_directory", arguments: { path: "alias-to-ssh", root: "buddy-work" } }),
      request(28, "tools/call", { name: "read_file", arguments: { path: "alias-to-ssh/notes.txt", root: "buddy-work" } }),
      request(29, "tools/call", { name: "search_files", arguments: { query: "private-fixture", path: "alias-to-ssh", root: "buddy-work" } }),
      request(30, "tools/call", { name: "directory_tree", arguments: { path: "alias-to-ssh", root: "buddy-work" } }),
      request(31, "tools/call", { name: "get_file_info", arguments: { path: "alias-to-ssh/notes.txt", root: "buddy-work" } }),
      request(33, "tools/call", { name: "stat", arguments: { path: "alias-to-ssh/notes.txt", root: "buddy-work" } })
    ]);
    for (const response of buddyAliasCalls) assert.equal(textJson(response).ok, false, "A Buddy-work symlink alias exposed a private target");
    const buddyTreeNoAlias = textJson(await request(32, "tools/call", { name: "directory_tree", arguments: { path: ".", root: "buddy-work" } }));
    assert.equal(buddyTreeNoAlias.entries.some(entry => entry.path === "alias-to-ssh"), false, "Buddy-work tree exposed a symlink alias");
    const privateCalls = await Promise.all([
      request(19, "tools/call", { name: "list_directory", arguments: { path: "chats", root: "buddy-work" } }),
      request(20, "tools/call", { name: "read_file", arguments: { path: "incoming/private.txt", root: "buddy-work" } }),
      request(21, "tools/call", { name: "search_files", arguments: { query: "private", path: "sub-agents", root: "buddy-work" } }),
      request(22, "tools/call", { name: "directory_tree", arguments: { path: "team-012345abcdef", root: "buddy-work" } }),
      request(23, "tools/call", { name: "get_file_info", arguments: { path: "chats/private.txt", root: "buddy-work" } }),
      request(34, "tools/call", { name: "stat", arguments: { path: "chats/private.txt", root: "buddy-work" } }),
      request(40, "tools/call", { name: "read_file_lines", arguments: { path: "incoming/private.txt", start: 1, root: "buddy-work" } })
    ]);
    for (const response of privateCalls) assert.equal(textJson(response).ok, false, "A Buddy-private directory was accessible");
    const [androidParallel, buddyParallel] = await Promise.all([
      request(24, "tools/call", { name: "read_file", arguments: { path: "smoke.txt" } }),
      request(25, "tools/call", { name: "read_file", arguments: { path: "buddy-work.txt", root: "buddy-work" } })
    ]);
    assert.ok(textJson(androidParallel).content.includes("buddy-smoke-ok"), "Parallel Android root request crossed roots");
    assert.ok(textJson(buddyParallel).content.includes("buddy-work-fixture-ok"), "Parallel Buddy root request crossed roots");
    const invalidRoot = textJson(await request(26, "tools/call", { name: "list_directory", arguments: { path: ".", root: "unexpected" } }));
    assert.equal(invalidRoot.ok, false, "DroidMCP accepted an unknown root selector");
    const byteRange = textJson(await request(35, "tools/call", { name: "read_file", arguments: { path: "smoke.txt", offset: 0, length: 8 } }));
    assert.ok(byteRange.content.includes("buddy-sm"), "DroidMCP byte-range read failed");
    assert.equal(byteRange.bytes, 8);
    const largeByteRange = textJson(await request(41, "tools/call", { name: "read_file", arguments: { path: "large-smoke.txt", offset: 0, length: 8 } }));
    assert.equal(largeByteRange.content, "aaaaaaaa", "DroidMCP did not honor bounded reads on a large file");
    assert.equal(largeByteRange.bytes, 8);
    assert.equal(largeByteRange.totalBytes, 300 * 1024);
    const largeFullRead = textJson(await request(42, "tools/call", { name: "read_file", arguments: { path: "large-smoke.txt" } }));
    assert.equal(largeFullRead.ok, false, "DroidMCP allowed an unbounded large file read");
    const largeLineRead = textJson(await request(43, "tools/call", { name: "read_file_lines", arguments: { path: "large-smoke.txt", start: 1 } }));
    assert.equal(largeLineRead.ok, false, "DroidMCP allowed an oversized line read");
    const lineRange = textJson(await request(36, "tools/call", { name: "read_file_lines", arguments: { path: "smoke.txt", start: 1, end: 1 } }));
    assert.ok(lineRange.content.includes("buddy-smoke-ok"), "DroidMCP line-range read failed");
    const metadata = textJson(await request(37, "tools/call", { name: "stat", arguments: { path: "smoke.txt" } }));
    assert.equal(metadata.type, "file");
    assert.ok(metadata.size > 0);
    const buddyLineRange = textJson(await request(38, "tools/call", { name: "read_file_lines", arguments: { path: "buddy-work.txt", root: "buddy-work", start: 1, end: 1 } }));
    assert.ok(buddyLineRange.content.includes("buddy-work-fixture-ok"), "DroidMCP Buddy-root line read failed");
    const buddyMetadata = textJson(await request(39, "tools/call", { name: "stat", arguments: { path: "buddy-work.txt", root: "buddy-work" } }));
    assert.equal(buddyMetadata.rootName, "buddy-work");
    assert.equal(buddyMetadata.type, "file");
    console.log("DroidMCP MCP stdio smoke passed: 7 read-only tools, byte/line reads, metadata, both roots, private Buddy exclusions, parallel isolation and path-security guards verified.");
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
  if (largeFixture) {
    try { fs.rmSync(largeFixture, { force: true }); } catch { /* Temporary fixture cleanup is best effort. */ }
  }
}
