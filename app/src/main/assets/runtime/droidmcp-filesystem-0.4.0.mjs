#!/usr/bin/env node
import fs from "node:fs";
import path from "node:path";

const VERSION = "0.4.0";
const ROOT = path.resolve(process.env.DROIDMCP_ROOT || "/root/rea-source");
const MAX_READ_BYTES = 256 * 1024;
const MAX_SEARCH_FILE_BYTES = 512 * 1024;
const MAX_RESULTS = 100;
const MAX_TREE_ENTRIES = 500;
const SENSITIVE = /(^|\/)(\.env([^/]*)?|\.npmrc|\.netrc|\.git|\.ssh|\.git-credentials|id_rsa|id_ed25519|[^/]+\.(pem|key|p12|pfx)|credentials?([^/]*)?|secrets?([^/]*)?|runtime\.env|[^/]*token[^/]*)(\/|$)/i;
const SKIP_DIRS = new Set([".git", "node_modules", ".cache", ".npm", ".ssh"]);

const OPEN_READ_FLAGS = fs.constants.O_RDONLY | fs.constants.O_NOFOLLOW | fs.constants.O_NONBLOCK;
const OPEN_DIRECTORY_FLAGS = OPEN_READ_FLAGS | fs.constants.O_DIRECTORY;

function normalizeRelativePath(relPath, allowRoot = true) {
  if (typeof relPath !== "string" || path.isAbsolute(relPath) || relPath.includes("\0")) {
    throw new Error("Use a relative path inside the configured read-only root.");
  }
  const rawSegments = relPath.split(path.sep);
  if (rawSegments.includes("..")) throw new Error("Parent-directory traversal is blocked.");
  const segments = rawSegments.filter(segment => segment && segment !== ".");
  if (segments.some(segment => SENSITIVE.test(segment))) {
    throw new Error("Path is blocked by the read-only safety policy.");
  }
  if (!allowRoot && segments.length === 0) throw new Error("A file path is required.");
  return segments;
}

function openRootDirectory() {
  const rootReal = fs.realpathSync(ROOT);
  return fs.openSync(rootReal, OPEN_DIRECTORY_FLAGS);
}

function openChild(parentFd, name, directoryOnly = false) {
  if (typeof name !== "string" || !name || name === "." || name === ".."
      || name.includes(path.sep) || SENSITIVE.test(name)) {
    throw new Error("Path component is blocked by the read-only safety policy.");
  }
  const flags = directoryOnly ? OPEN_DIRECTORY_FLAGS : OPEN_READ_FLAGS;
  return fs.openSync(path.join("/proc/self/fd", String(parentFd), name), flags);
}

function openRelative(relPath, options = {}) {
  const allowRoot = options.allowRoot !== false;
  const directoryOnly = options.directoryOnly === true;
  const segments = normalizeRelativePath(relPath, allowRoot);
  let currentFd = openRootDirectory();
  let resultFd = null;
  try {
    for (let i = 0; i < segments.length - 1; i++) {
      const nextFd = openChild(currentFd, segments[i], true);
      fs.closeSync(currentFd);
      currentFd = nextFd;
    }
    if (segments.length === 0) {
      resultFd = currentFd;
      currentFd = null;
    } else {
      resultFd = openChild(currentFd, segments[segments.length - 1], directoryOnly);
      fs.closeSync(currentFd);
      currentFd = null;
    }
    const stat = fs.fstatSync(resultFd);
    if (directoryOnly && !stat.isDirectory()) throw new Error("Path is not a directory.");
    const opened = { fd: resultFd, stat, relative: segments.join(path.sep) || "." };
    resultFd = null;
    return opened;
  } catch (error) {
    if (currentFd !== null) { try { fs.closeSync(currentFd); } catch {} }
    if (resultFd !== null) { try { fs.closeSync(resultFd); } catch {} }
    throw error;
  }
}

function openEntry(parentFd, name) {
  try { return openChild(parentFd, name, false); }
  catch { return null; }
}

function fdPath(fd) {
  return path.join("/proc/self/fd", String(fd));
}
function textResult(value) {
  return { content: [{ type: "text", text: JSON.stringify(value, null, 2) }] };
}
function tool(name, description, properties = {}, required = []) {
  return { name, description, inputSchema: { type: "object", properties, required, additionalProperties: false } };
}
const TOOLS = [
  tool("list_directory", "List immediate entries in a directory under the configured read-only root.", {
    path: { type: "string", description: "Relative directory path; use . for the allowed root." }
  }, ["path"]),
  tool("read_file", "Read a UTF-8 regular file under the configured read-only root. Supports bounded byte ranges. Symlinks and sensitive files are blocked.", {
    path: { type: "string", description: "Relative file path." },
    offset: { type: "integer", minimum: 0, description: "Byte offset; defaults to 0." },
    length: { type: "integer", minimum: 0, description: "Maximum bytes to read; 0 means to end of file." }
  }, ["path"]),
  tool("read_file_lines", "Read a 1-indexed inclusive range of lines from a UTF-8 regular file.", {
    path: { type: "string", description: "Relative file path." },
    start: { type: "integer", minimum: 1, description: "First line, 1-indexed." },
    end: { type: "integer", minimum: 0, description: "Last line, inclusive; 0 means to end of file." }
  }, ["path", "start"]),
  tool("stat", "Return metadata for one non-sensitive regular file or directory under the allowed root.", {
    path: { type: "string", description: "Relative file or directory path." }
  }, ["path"]),
  tool("search_files", "Search file names and bounded UTF-8 text contents recursively under the allowed root.", {
    query: { type: "string", description: "Case-insensitive text to find." },
    path: { type: "string", description: "Optional relative starting directory; defaults to ." },
    max_results: { type: "integer", minimum: 1, maximum: 100, description: "Maximum number of matches." }
  }, ["query"]),
  tool("directory_tree", "Return a bounded read-only directory tree; hidden secret files and symlinks are omitted.", {
    path: { type: "string", description: "Relative starting directory; defaults to ." },
    max_depth: { type: "integer", minimum: 1, maximum: 6, description: "Maximum recursion depth." }
  }),
  tool("get_file_info", "Return metadata for one non-sensitive regular file or directory under the allowed root.", {
    path: { type: "string", description: "Relative file or directory path." }
  }, ["path"])
];

function listDirectory(args) {
  const { fd, relative } = openRelative(args.path ?? ".", { directoryOnly: true });
  try {
    const entries = [];
    for (const entry of fs.readdirSync(fdPath(fd), { withFileTypes: true })) {
      if (SENSITIVE.test(entry.name)) continue;
      const childFd = openEntry(fd, entry.name);
      if (childFd === null) continue;
      try {
        const info = fs.fstatSync(childFd);
        entries.push({
          name: entry.name,
          type: info.isDirectory() ? "directory" : info.isFile() ? "file" : "other",
          size: info.isFile() ? info.size : null,
          modifiedAt: info.mtime.toISOString()
        });
      } finally {
        fs.closeSync(childFd);
      }
    }
    entries.sort((a, b) => a.type.localeCompare(b.type) || a.name.localeCompare(b.name));
    return { root: ROOT, path: relative, entries };
  } finally {
    fs.closeSync(fd);
  }
}

function readFile(args) {
  const { fd, stat, relative } = openRelative(args.path, { allowRoot: false });
  try {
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
    const buffer = Buffer.alloc(byteCount);
    let bytesRead = 0;
    while (bytesRead < byteCount) {
      const count = fs.readSync(fd, buffer, bytesRead, byteCount - bytesRead, offset + bytesRead);
      if (count === 0) break;
      bytesRead += count;
    }
    const result = buffer.subarray(0, bytesRead);
    return {
      path: relative,
      offset,
      bytes: bytesRead,
      totalBytes: stat.size,
      content: result.toString("utf8")
    };
  } finally {
    fs.closeSync(fd);
  }
}

function readFileLines(args) {
  const { fd, stat, relative } = openRelative(args.path, { allowRoot: false });
  try {
    if (!stat.isFile()) throw new Error("Only regular files can be read.");
    if (stat.size > MAX_READ_BYTES) throw new Error("File exceeds " + MAX_READ_BYTES + " byte read limit.");
    const start = args.start;
    const end = args.end === undefined ? 0 : args.end;
    if (!Number.isSafeInteger(start) || start < 1
        || !Number.isSafeInteger(end) || end < 0) {
      throw new Error("Line range must use a start of at least 1 and a non-negative end.");
    }
    const lines = fs.readFileSync(fd, "utf8").split(/\\r?\\n/);
    const first = start - 1;
    if (first >= lines.length) throw new Error("Start line is beyond end of file.");
    const last = end === 0 ? lines.length : Math.min(end, lines.length);
    if (last < start) throw new Error("End line must be 0 or greater than or equal to start.");
    return {
      path: relative,
      start,
      end: last,
      totalLines: lines.length,
      content: lines.slice(first, last).join("\\n")
    };
  } finally {
    fs.closeSync(fd);
  }
}

function directoryTree(args) {
  const { fd, relative } = openRelative(args.path ?? ".", { directoryOnly: true });
  try {
    const maxDepth = Math.min(6, Math.max(1, Number.isInteger(args.max_depth) ? args.max_depth : 4));
    const entries = [];
    const startParts = relative === "." ? [] : relative.split(path.sep);
    function walk(dirFd, components, depth) {
      if (entries.length >= MAX_TREE_ENTRIES || depth > maxDepth) return;
      for (const entry of fs.readdirSync(fdPath(dirFd), { withFileTypes: true })) {
        if (entries.length >= MAX_TREE_ENTRIES || SENSITIVE.test(entry.name)) continue;
        const childFd = openEntry(dirFd, entry.name);
        if (childFd === null) continue;
        try {
          const info = fs.fstatSync(childFd);
          const childParts = components.concat(entry.name);
          const relativePath = childParts.join(path.sep);
          const isDirectory = info.isDirectory();
          entries.push({
            path: relativePath,
            type: isDirectory ? "directory" : info.isFile() ? "file" : "other",
            size: info.isFile() ? info.size : null
          });
          if (isDirectory && !SKIP_DIRS.has(entry.name)) walk(childFd, childParts, depth + 1);
        } finally {
          fs.closeSync(childFd);
        }
      }
    }
    walk(fd, startParts, 1);
    return { root: ROOT, path: relative, maxDepth, truncated: entries.length >= MAX_TREE_ENTRIES, entries };
  } finally {
    fs.closeSync(fd);
  }
}

function searchFiles(args) {
  const query = typeof args.query === "string" ? args.query.trim().toLowerCase() : "";
  if (!query) throw new Error("A non-empty search query is required.");
  const { fd, relative } = openRelative(args.path ?? ".", { directoryOnly: true });
  try {
    const limit = Math.min(MAX_RESULTS, Math.max(1, Number.isInteger(args.max_results) ? args.max_results : 50));
    const matches = [];
    const startParts = relative === "." ? [] : relative.split(path.sep);
    function walk(dirFd, components, depth) {
      if (matches.length >= limit || depth > 8) return;
      for (const entry of fs.readdirSync(fdPath(dirFd), { withFileTypes: true })) {
        if (matches.length >= limit || SENSITIVE.test(entry.name)) continue;
        const childFd = openEntry(dirFd, entry.name);
        if (childFd === null) continue;
        try {
          const info = fs.fstatSync(childFd);
          const childParts = components.concat(entry.name);
          const relativePath = childParts.join(path.sep);
          if (info.isDirectory()) {
            if (!SKIP_DIRS.has(entry.name)) walk(childFd, childParts, depth + 1);
            continue;
          }
          if (!info.isFile()) continue;
          if (entry.name.toLowerCase().includes(query)) {
            matches.push({ path: relativePath, match: "file_name" });
            continue;
          }
          if (info.size > MAX_SEARCH_FILE_BYTES) continue;
          try {
            const content = fs.readFileSync(childFd, "utf8");
            const index = content.toLowerCase().indexOf(query);
            if (index >= 0) {
              matches.push({
                path: relativePath,
                match: "file_content",
                preview: content.slice(Math.max(0, index - 80), Math.min(content.length, index + query.length + 160))
              });
            }
          } catch { /* Binary or unreadable files are skipped. */ }
        } finally {
          fs.closeSync(childFd);
        }
      }
    }
    walk(fd, startParts, 1);
    return { root: ROOT, query, matches, truncated: matches.length >= limit };
  } finally {
    fs.closeSync(fd);
  }
}

function fileInfo(args) {
  const { fd, stat, relative } = openRelative(args.path, { allowRoot: false });
  try {
    return {
      path: relative,
      type: stat.isDirectory() ? "directory" : stat.isFile() ? "file" : "other",
      size: stat.isFile() ? stat.size : null,
      modifiedAt: stat.mtime.toISOString(),
      mode: (stat.mode & 0o777).toString(8)
    };
  } finally {
    fs.closeSync(fd);
  }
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
  } catch (error) {
    return textResult({ ok: false, error: error.message });
  }
}
function send(message) { process.stdout.write(JSON.stringify(message) + "\n"); }
function handle(message) {
  if (!message || typeof message !== "object") return;
  if (message.method === "notifications/initialized" || message.method?.startsWith("notifications/")) return;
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
