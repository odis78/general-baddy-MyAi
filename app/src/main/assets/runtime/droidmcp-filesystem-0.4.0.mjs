#!/usr/bin/env node
import fs from "node:fs";
import path from "node:path";

const VERSION = "0.4.0";
const ROOTS = Object.freeze({
  android: path.resolve(process.env.DROIDMCP_ROOT || "/storage/emulated/0"),
  "buddy-work": path.resolve(process.env.DROIDMCP_BUDDY_WORK_ROOT || "/root/.buddy/work")
});
const MAX_READ_BYTES = 256 * 1024;
const MAX_SEARCH_FILE_BYTES = 512 * 1024;
const MAX_RESULTS = 100;
const MAX_TREE_ENTRIES = 500;
const SENSITIVE = /(^|\/)(\.env([^/]*)?|\.npmrc|\.netrc|\.git-credentials|id_rsa|id_ed25519|[^/]+\.(pem|key|p12|pfx)|credentials?([^/]*)?|secrets?([^/]*)?|runtime\.env|[^/]*token[^/]*)(\/|$)/i;
const SKIP_DIRS = new Set([".git", "node_modules", ".cache", ".npm", ".ssh"]);
const BUDDY_PRIVATE_TOP_LEVEL = new Set(["chats", "incoming", "sub-agents"]);

function rootContext(args = {}) {
  const name = args.root === undefined ? "android" : args.root;
  if (name !== "android" && name !== "buddy-work") throw new Error("root must be android or buddy-work.");
  return Object.freeze({ name, path: ROOTS[name] });
}
function withinRoot(root, candidate) {
  const rel = path.relative(root, candidate);
  return rel === "" || (!rel.startsWith(".." + path.sep) && rel !== ".." && !path.isAbsolute(rel));
}
function isBuddyPrivatePath(ctx, relative) {
  if (ctx.name !== "buddy-work") return false;
  const first = relative.split(path.sep).filter(Boolean)[0] || "";
  return BUDDY_PRIVATE_TOP_LEVEL.has(first) || /^team-[0-9a-f]{12}$/.test(first);
}
function resolvePath(relPath, ctx, allowRoot = true) {
  if (typeof relPath !== "string" || path.isAbsolute(relPath)) throw new Error("Use a relative path inside the allowed root.");
  const normalized = path.normalize(relPath || ".");
  const segments = normalized.split(path.sep).filter(segment => segment && segment !== ".");
  if (segments.includes("..") || segments.some(segment => SENSITIVE.test(segment) || SKIP_DIRS.has(segment))) {
    throw new Error("Path is blocked by the read-only safety policy.");
  }
  if (!allowRoot && segments.length === 0) throw new Error("A file path is required.");
  if (isBuddyPrivatePath(ctx, segments.join(path.sep))) throw new Error("Buddy-managed private directories are not available.");
  const root = ctx.path;
  const full = path.resolve(root, normalized);
  if (!withinRoot(root, full)) throw new Error("Path escapes the configured read-only root.");
  const rootReal = fs.realpathSync(root);
  if (!withinRoot(root, rootReal)) throw new Error("Configured root resolves outside its allowed location.");
  let cursor = rootReal;
  let stat = fs.lstatSync(rootReal);
  for (const segment of segments) {
    cursor = path.join(cursor, segment);
    stat = fs.lstatSync(cursor);
    if (stat.isSymbolicLink()) throw new Error("Symbolic links are not followed.");
    const canonical = fs.realpathSync(cursor);
    if (!withinRoot(rootReal, canonical)) throw new Error("Resolved path escapes the configured read-only root.");
    const canonicalSegments = path.relative(rootReal, canonical).split(path.sep).filter(Boolean);
    if (canonicalSegments.some(part => SENSITIVE.test(part) || SKIP_DIRS.has(part))) {
      throw new Error("Resolved path is blocked by the read-only safety policy.");
    }
  }
  const fullReal = fs.realpathSync(cursor);
  if (!withinRoot(rootReal, fullReal)) throw new Error("Resolved path escapes the configured read-only root.");
  return { full: fullReal, stat };
}
function safeEntry(dir, entry, ctx) {
  if (SENSITIVE.test(entry.name) || SKIP_DIRS.has(entry.name) || entry.isSymbolicLink()) return null;
  const full = path.join(dir, entry.name);
  const relative = path.relative(ctx.path, full);
  if (isBuddyPrivatePath(ctx, relative)) return null;
  const stat = fs.lstatSync(full);
  if (stat.isSymbolicLink()) return null;
  const canonical = fs.realpathSync(full);
  const rootReal = fs.realpathSync(ctx.path);
  if (!withinRoot(rootReal, canonical)) return null;
  const parts = path.relative(rootReal, canonical).split(path.sep).filter(Boolean);
  if (parts.some(part => SENSITIVE.test(part) || SKIP_DIRS.has(part))) return null;
  return { full: canonical, stat, relative };
}
function textResult(value) {
  return { content: [{ type: "text", text: JSON.stringify(value, null, 2) }] };
}
function tool(name, description, properties = {}, required = []) {
  return { name, description, inputSchema: { type: "object", properties: { ...properties, root: { type: "string", enum: ["android", "buddy-work"], description: "Allowed filesystem root. Defaults to android for backward compatibility." } }, required, additionalProperties: false } };
}
const TOOLS = [
  tool("list_directory", "List immediate entries in a directory under the selected read-only root.", {
    path: { type: "string", description: "Relative directory path; use . for the allowed root." }
  }, ["path"]),
  tool("read_file", "Read a UTF-8 regular file under the selected read-only root. Supports bounded byte ranges. Symlinks and sensitive files are blocked.", {
    path: { type: "string", description: "Relative file path." },
    offset: { type: "integer", minimum: 0, description: "Byte offset; defaults to 0." },
    length: { type: "integer", minimum: 0, description: "Maximum bytes to read; 0 means to end of file." }
  }, ["path"]),
  tool("read_file_lines", "Read a 1-indexed inclusive range of lines from a UTF-8 regular file.", {
    path: { type: "string", description: "Relative file path." },
    start: { type: "integer", minimum: 1, description: "First line, 1-indexed." },
    end: { type: "integer", minimum: 0, description: "Last line, inclusive; 0 means to end of file." }
  }, ["path", "start"]),
  tool("stat", "Return metadata for one non-sensitive regular file or directory under the selected root.", {
    path: { type: "string", description: "Relative file or directory path." }
  }, ["path"]),
  tool("search_files", "Search file names and bounded UTF-8 text contents recursively under the selected root.", {
    query: { type: "string", description: "Case-insensitive text to find." },
    path: { type: "string", description: "Optional relative starting directory; defaults to ." },
    max_results: { type: "integer", minimum: 1, maximum: 100, description: "Maximum number of matches." }
  }, ["query"]),
  tool("directory_tree", "Return a bounded read-only directory tree; hidden secret files, private Buddy folders and symlinks are omitted.", {
    path: { type: "string", description: "Relative starting directory; defaults to ." },
    max_depth: { type: "integer", minimum: 1, maximum: 6, description: "Maximum recursion depth." }
  }),
  tool("get_file_info", "Return metadata for one non-sensitive regular file or directory under the selected root.", {
    path: { type: "string", description: "Relative file or directory path." }
  }, ["path"])
];
function listDirectory(args) {
  const ctx = rootContext(args);
  const { full, stat } = resolvePath(args.path ?? ".", ctx);
  if (!stat.isDirectory()) throw new Error("Path is not a directory.");
  const entries = [];
  for (const entry of fs.readdirSync(full, { withFileTypes: true })) {
    const safe = safeEntry(full, entry, ctx);
    if (!safe) continue;
    entries.push({
      name: entry.name,
      type: safe.stat.isDirectory() ? "directory" : safe.stat.isFile() ? "file" : "other",
      size: safe.stat.isFile() ? safe.stat.size : null,
      modifiedAt: safe.stat.mtime.toISOString()
    });
  }
  entries.sort((a, b) => a.type.localeCompare(b.type) || a.name.localeCompare(b.name));
  return { root: ctx.path, rootName: ctx.name, path: path.relative(ctx.path, full) || ".", entries };
}
function readFile(args) {
  const ctx = rootContext(args);
  const { full, stat } = resolvePath(args.path, ctx, false);
  if (!stat.isFile()) throw new Error("Only regular files can be read.");
  const offset = args.offset === undefined ? 0 : args.offset;
  const length = args.length === undefined ? 0 : args.length;
  if (!Number.isSafeInteger(offset) || offset < 0
      || !Number.isSafeInteger(length) || length < 0) {
    throw new Error("Byte offset and length must be non-negative integers.");
  }
  if (offset > stat.size) throw new Error("Byte offset is beyond end of file.");
  const byteCount = length === 0 ? stat.size - offset : Math.min(length, stat.size - offset);
  if (byteCount > MAX_READ_BYTES) throw new Error("Read range exceeds " + MAX_READ_BYTES + " byte limit.");
  const fd = fs.openSync(full, fs.constants.O_RDONLY | fs.constants.O_NOFOLLOW | fs.constants.O_NONBLOCK);
  try {
    const openedStat = fs.fstatSync(fd);
    if (!openedStat.isFile()) throw new Error("Only regular files can be read.");
    if (offset > openedStat.size) throw new Error("Byte offset is beyond end of file.");
    const boundedBytes = length === 0 ? openedStat.size - offset : Math.min(length, openedStat.size - offset);
    if (boundedBytes > MAX_READ_BYTES) throw new Error("Read range exceeds " + MAX_READ_BYTES + " byte limit.");
    const buffer = Buffer.alloc(boundedBytes);
    let bytesRead = 0;
    while (bytesRead < boundedBytes) {
      const count = fs.readSync(fd, buffer, bytesRead, boundedBytes - bytesRead, offset + bytesRead);
      if (count === 0) break;
      bytesRead += count;
    }
    const content = buffer.subarray(0, bytesRead);
    return {
      root: ctx.path,
      rootName: ctx.name,
      path: path.relative(ctx.path, full),
      offset,
      bytes: content.length,
      totalBytes: openedStat.size,
      content: content.toString("utf8")
    };
  } finally {
    fs.closeSync(fd);
  }
}
function readFileLines(args) {
  const ctx = rootContext(args);
  const { full, stat } = resolvePath(args.path, ctx, false);
  if (!stat.isFile()) throw new Error("Only regular files can be read.");
  const fd = fs.openSync(full, fs.constants.O_RDONLY | fs.constants.O_NOFOLLOW | fs.constants.O_NONBLOCK);
  try {
  const openedStat = fs.fstatSync(fd);
  if (!openedStat.isFile()) throw new Error("Only regular files can be read.");
  if (openedStat.size > MAX_READ_BYTES) throw new Error("File exceeds " + MAX_READ_BYTES + " byte read limit.");
  const start = args.start;
  const end = args.end === undefined ? 0 : args.end;
  if (!Number.isSafeInteger(start) || start < 1
      || !Number.isSafeInteger(end) || end < 0) {
    throw new Error("Line range must use a start of at least 1 and a non-negative end.");
  }
  const lines = fs.readFileSync(fd, "utf8").split(/\r?\n/);
  const first = start - 1;
  if (first >= lines.length) throw new Error("Start line is beyond end of file.");
  const last = end === 0 ? lines.length : Math.min(end, lines.length);
  if (last < start) throw new Error("End line must be 0 or greater than or equal to start.");
  return {
    root: ctx.path,
    rootName: ctx.name,
    path: path.relative(ctx.path, full),
    start,
    end: last,
    totalLines: lines.length,
    content: lines.slice(first, last).join("\n")
  };
  } finally {
    fs.closeSync(fd);
  }
}
function directoryTree(args) {
  const ctx = rootContext(args);
  const { full, stat } = resolvePath(args.path ?? ".", ctx);
  if (!stat.isDirectory()) throw new Error("Path is not a directory.");
  const maxDepth = Math.min(6, Math.max(1, Number.isInteger(args.max_depth) ? args.max_depth : 4));
  const entries = [];
  function walk(dir, depth) {
    if (entries.length >= MAX_TREE_ENTRIES || depth > maxDepth) return;
    for (const entry of fs.readdirSync(dir, { withFileTypes: true })) {
      if (entries.length >= MAX_TREE_ENTRIES) return;
      const safe = safeEntry(dir, entry, ctx);
      if (!safe) continue;
      entries.push({ path: safe.relative, type: safe.stat.isDirectory() ? "directory" : safe.stat.isFile() ? "file" : "other", size: safe.stat.isFile() ? safe.stat.size : null });
      if (safe.stat.isDirectory()) walk(safe.full, depth + 1);
    }
  }
  walk(full, 1);
  return { root: ctx.path, rootName: ctx.name, path: path.relative(ctx.path, full) || ".", maxDepth, truncated: entries.length >= MAX_TREE_ENTRIES, entries };
}
function searchFiles(args) {
  const ctx = rootContext(args);
  const query = typeof args.query === "string" ? args.query.trim().toLowerCase() : "";
  if (!query) throw new Error("A non-empty search query is required.");
  const start = resolvePath(args.path ?? ".", ctx);
  if (!start.stat.isDirectory()) throw new Error("Search path is not a directory.");
  const limit = Math.min(MAX_RESULTS, Math.max(1, Number.isInteger(args.max_results) ? args.max_results : 50));
  const matches = [];
  function walk(dir, depth) {
    if (matches.length >= limit || depth > 8) return;
    for (const entry of fs.readdirSync(dir, { withFileTypes: true })) {
      if (matches.length >= limit) return;
      const safe = safeEntry(dir, entry, ctx);
      if (!safe) continue;
      if (safe.stat.isDirectory()) {
        walk(safe.full, depth + 1);
        continue;
      }
      if (!safe.stat.isFile()) continue;
      if (entry.name.toLowerCase().includes(query)) {
        matches.push({ path: safe.relative, match: "file_name" });
        continue;
      }
      if (safe.stat.size > MAX_SEARCH_FILE_BYTES) continue;
      try {
        const content = fs.readFileSync(safe.full, "utf8");
        const index = content.toLowerCase().indexOf(query);
        if (index >= 0) matches.push({ path: safe.relative, match: "file_content", preview: content.slice(Math.max(0, index - 80), Math.min(content.length, index + query.length + 160)) });
      } catch { /* Binary or unreadable files are skipped. */ }
    }
  }
  walk(start.full, 1);
  return { root: ctx.path, rootName: ctx.name, query, matches, truncated: matches.length >= limit };
}
function fileInfo(args) {
  const ctx = rootContext(args);
  const { full, stat } = resolvePath(args.path, ctx, false);
  return {
    root: ctx.path,
    rootName: ctx.name,
    path: path.relative(ctx.path, full),
    type: stat.isDirectory() ? "directory" : stat.isFile() ? "file" : "other",
    size: stat.isFile() ? stat.size : null,
    modifiedAt: stat.mtime.toISOString(),
    mode: (stat.mode & 0o777).toString(8)
  };
}
async function callTool(name, args = {}) {
  try {
    switch (name) {
      case "list_directory": return textResult(listDirectory(args));
      case "read_file": return textResult(readFile(args));
      case "read_file_lines": return textResult(readFileLines(args));
      case "stat": return textResult(fileInfo(args));
      case "search_files": return textResult(searchFiles(args));
      case "directory_tree": return textResult(directoryTree(args));
      case "get_file_info": return textResult(fileInfo(args));
      default: throw new Error("Unknown tool: " + name);
    }
  } catch (error) { return textResult({ ok: false, error: error.message }); }
}
function send(message) { process.stdout.write(JSON.stringify(message) + "\n"); }
function handle(message) {
  if (!message || typeof message !== "object") return;
  if (message.method === "notifications/initialized" || message.method?.startsWith("notifications/")) return;
  if (message.method === "server/discover") return send({ jsonrpc: "2.0", id: message.id, result: {
    resultType: "complete",
    supportedVersions: ["2026-07-28"],
    capabilities: { tools: {} },
    _meta: { "io.modelcontextprotocol/serverInfo": { name: "droidmcp-filesystem", version: VERSION } }
  }});
  if (message.method === "initialize") {
    return send({ jsonrpc: "2.0", id: message.id, result: {
      protocolVersion: message.params?.protocolVersion || "2024-11-05",
      capabilities: { tools: {} },
      serverInfo: { name: "droidmcp-filesystem", version: VERSION }
    }});
  }
  if (message.method === "ping") return send({ jsonrpc: "2.0", id: message.id, result: {} });
  if (message.method === "tools/list") return send({ jsonrpc: "2.0", id: message.id, result: { tools: TOOLS } });
  if (message.method === "tools/call") {
    callTool(message.params?.name, message.params?.arguments || {})
      .then(result => send({ jsonrpc: "2.0", id: message.id, result }))
      .catch(error => send({ jsonrpc: "2.0", id: message.id, error: { code: -32000, message: error.message } }));
    return;
  }
  if (message.id !== undefined) send({ jsonrpc: "2.0", id: message.id, error: { code: -32601, message: "Method not found: " + message.method } });
}
let buffer = "";
process.stdin.setEncoding("utf8");
process.stdin.on("data", chunk => {
  buffer += chunk;
  let newline;
  while ((newline = buffer.indexOf("\n")) >= 0) {
    const line = buffer.slice(0, newline).trim();
    buffer = buffer.slice(newline + 1);
    if (!line) continue;
    try { handle(JSON.parse(line)); }
    catch { send({ jsonrpc: "2.0", id: null, error: { code: -32700, message: "Parse error" } }); }
  }
});
