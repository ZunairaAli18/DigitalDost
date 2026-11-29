#!/usr/bin/env node
/**
 * Lightweight zero-dependency MCP server (stdio JSON-RPC 2.0) for benchmarking and
 * diagnosing DigitalDost's live mobile agent (e.g. mimo-v2.6-flash on OCI).
 *
 * Configure via environment variables (never hardcode tokens):
 *   DOST_API_URL   (e.g. http://130.210.23.227:8787)
 *   DOST_API_TOKEN (Bearer token from state/token.json)
 */
import readline from "node:readline";

const API_URL = (process.env.DOST_API_URL || "http://127.0.0.1:8787").replace(/\/+$/, "");
const API_TOKEN = (process.env.DOST_API_TOKEN || "").trim();

async function api(method, path, body) {
  const headers = { "Content-Type": "application/json" };
  if (API_TOKEN) headers.Authorization = `Bearer ${API_TOKEN}`;
  const res = await fetch(`${API_URL}/api${path}`, {
    method,
    headers,
    body: body !== undefined ? JSON.stringify(body) : undefined,
    signal: AbortSignal.timeout(30_000),
  });
  const text = await res.text();
  let json;
  try { json = JSON.parse(text); } catch { json = { raw: text }; }
  if (!res.ok) throw new Error(json?.error || `HTTP ${res.status}: ${text.slice(0, 200)}`);
  return json;
}

function summarizeTrace(task) {
  const trace = Array.isArray(task.trace) ? task.trace : [];
  const start = task.created || (trace[0]?.time ?? Date.now());
  const steps = trace.map((entry, idx) => {
    const prev = idx === 0 ? start : trace[idx - 1].time;
    return {
      step: idx + 1,
      tool: entry.text,
      deltaMs: Math.max(0, entry.time - prev),
      elapsedMs: Math.max(0, entry.time - start),
    };
  });
  return {
    id: task.id,
    status: task.status,
    totalSteps: task.steps,
    totalDurationMs: Math.max(0, (task.updated || Date.now()) - start),
    error: task.error || null,
    output: (task.output || "").slice(0, 2000),
    steps,
  };
}

const TOOLS = [
  {
    name: "dost_health",
    description: "Check DigitalDost backend model config and live Artemis phone relay health.",
    inputSchema: { type: "object", properties: {} },
  },
  {
    name: "dost_run_mobile_task",
    description: "Run a live mobile task using the backend's configured model (e.g. mimo-v2.6-flash) on the connected phone and return detailed step-by-step latency, tool calls, thinking/output, and errors.",
    inputSchema: {
      type: "object",
      properties: {
        prompt: { type: "string", description: "Task prompt to execute on the phone" },
        timeoutSec: { type: "number", description: "Max seconds to wait (default 90)" },
      },
      required: ["prompt"],
    },
  },
  {
    name: "dost_stop_tasks",
    description: "Stop any currently running mobile tasks and pause the default bot.",
    inputSchema: { type: "object", properties: {} },
  },
  {
    name: "dost_latest_tasks",
    description: "Fetch the most recent mobile tasks with per-step timing deltas and output for diagnosis.",
    inputSchema: {
      type: "object",
      properties: { count: { type: "number", description: "Number of recent tasks (default 3)" } },
    },
  },
];

async function callTool(name, args = {}) {
  if (name === "dost_health") {
    const [health, state] = await Promise.all([api("GET", "/mobile/health"), api("GET", "/state")]);
    const s = state.settings || {};
    return {
      apiUrl: API_URL,
      model: s.model,
      provider: s.provider,
      maxTokens: s.maxTokens,
      botEffort: state.bots?.[0]?.effort,
      mobileHealth: health,
    };
  }
  if (name === "dost_stop_tasks") {
    const tasks = await api("GET", "/mobile/tasks");
    const stopped = [];
    for (const t of tasks) {
      if (["running", "waiting", "queued"].includes(t.status)) {
        await api("POST", `/mobile/tasks/${t.id}/stop`, {}).catch(() => {});
        stopped.push(t.id);
      }
    }
    return { stopped };
  }
  if (name === "dost_latest_tasks") {
    const count = Math.max(1, Math.min(10, Number(args.count || 3)));
    const tasks = await api("GET", "/mobile/tasks");
    return tasks.slice(-count).map(summarizeTrace);
  }
  if (name === "dost_run_mobile_task") {
    const prompt = String(args.prompt || "").trim();
    if (!prompt) throw new Error("prompt is required");
    const timeoutMs = Math.max(15, Math.min(300, Number(args.timeoutSec || 90))) * 1000;
    const created = await api("POST", "/mobile/tasks", { prompt });
    await api("POST", `/mobile/tasks/${created.id}/resume`, {});
    const deadline = Date.now() + timeoutMs;
    let latest = created;
    while (Date.now() < deadline) {
      await new Promise((r) => setTimeout(r, 1500));
      latest = await api("GET", `/mobile/tasks/${created.id}`);
      if (["completed", "failed", "paused", "stopped", "waiting"].includes(latest.status)) break;
    }
    if (latest.status === "running") {
      await api("POST", `/mobile/tasks/${created.id}/stop`, {}).catch(() => {});
      latest = await api("GET", `/mobile/tasks/${created.id}`).catch(() => latest);
      latest.error = latest.error || `Timed out after ${timeoutMs / 1000}s`;
    }
    return summarizeTrace(latest);
  }
  throw new Error(`Unknown tool: ${name}`);
}

const rl = readline.createInterface({ input: process.stdin, crlfDelay: Infinity });
function send(msg) {
  process.stdout.write(JSON.stringify(msg) + "\n");
}

rl.on("line", async (line) => {
  if (!line.trim()) return;
  let req;
  try { req = JSON.parse(line); } catch { return; }
  const { id, method, params } = req;
  if (method === "notifications/initialized") return;
  try {
    if (method === "initialize") {
      send({
        jsonrpc: "2.0",
        id,
        result: {
          protocolVersion: "2024-11-05",
          capabilities: { tools: {} },
          serverInfo: { name: "digitaldost-eval", version: "1.0.0" },
        },
      });
    } else if (method === "tools/list") {
      send({ jsonrpc: "2.0", id, result: { tools: TOOLS } });
    } else if (method === "tools/call") {
      const result = await callTool(params?.name, params?.arguments || {});
      send({
        jsonrpc: "2.0",
        id,
        result: { content: [{ type: "text", text: JSON.stringify(result, null, 2) }] },
      });
    } else if (id !== undefined) {
      send({ jsonrpc: "2.0", id, error: { code: -32601, message: `Method not found: ${method}` } });
    }
  } catch (err) {
    if (id !== undefined) {
      send({
        jsonrpc: "2.0",
        id,
        result: { isError: true, content: [{ type: "text", text: String(err?.message || err) }] },
      });
    }
  }
});
