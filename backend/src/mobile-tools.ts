import { Type } from "typebox";
import type { AgentTool } from "@earendil-works/pi-agent-core";
import { ArtemisBridge } from "./artemis.js";

const point = Type.Array(Type.Number({ minimum: 0, maximum: 1000 }), { minItems: 2, maxItems: 2, description: "Coordinate pair [x, y] in 0–1000 scale" });
const observed = { screen_id: Type.String() };
const targeted = {
  ...observed,
  index: Type.Optional(Type.Integer({ minimum: 0, description: "Observed element index from observe_screen" })),
  point: Type.Optional(point),
  target_description: Type.Optional(Type.String()),
};
const pickTarget = (p: any): number | [number, number] => {
  if (typeof p.index === "number") return p.index;
  if (Array.isArray(p.point) && p.point.length === 2) return [Number(p.point[0]), Number(p.point[1])];
  if (typeof p.target === "number") return p.target;
  if (Array.isArray(p.target) && p.target.length === 2) return [Number(p.target[0]), Number(p.target[1])];
  throw Error("Provide either index (observed element index) or point ([x, y] in 0–1000 scale)");
};
const text = (value: unknown): any => ({ content: [{ type: "text", text: typeof value === "string" ? value : JSON.stringify(value) }], details: {} });

const sleep = (ms: number, signal?: AbortSignal) => new Promise<void>((resolve, reject) => {
  const timer = setTimeout(() => { signal?.removeEventListener("abort", onAbort); resolve(); }, ms);
  const onAbort = () => { clearTimeout(timer); reject(Error("Cancelled")); };
  if (signal?.aborted) onAbort(); else signal?.addEventListener("abort", onAbort, { once: true });
});

const formatScreen = (screen: any, note?: string) => {
  const compact: any[] = [];
  for (let index = 0; index < screen.elements.length; index++) {
    const e = screen.elements[index];
    const t = e.password ? "[password]" : (e.text || "").trim();
    const d = (e["content-desc"] || "").trim();
    if (!t && !d && !e.editable) continue;
    const item: any = { index };
    if (t) item.text = t.slice(0, 140);
    if (d && d !== t) item.description = d.slice(0, 140);
    if (e.clickable) item.clickable = true;
    if (e.editable) item.editable = true;
    compact.push(item);
    if (compact.length >= 90) break;
  }
  return {
    ...(note ? { action_result: note } : {}),
    screen_id: screen.id,
    package: screen.package,
    width: screen.width,
    height: screen.height,
    coordinate_scale: "0–1000",
    total_elements: screen.elements.length,
    shown_elements: compact.length,
    elements: compact,
    ...(screen.screenshotError ? { screenshot_error: screen.screenshotError } : {}),
  };
};

export function mobileTools(bridge: ArtemisBridge, ask: (question: string, signal?: AbortSignal) => Promise<string>,
  report: (status: "completed" | "failed", summary: string) => Promise<void>): AgentTool<any>[] {
  const actAndObserve = async (note: string, settleMs: number, signal?: AbortSignal) => {
    await sleep(settleMs, signal);
    try {
      const screen = await bridge.observe(signal, false);
      return text(formatScreen(screen, note));
    } catch {
      return text(note + " Call observe_screen to inspect the updated screen.");
    }
  };
  return [
    { name: "open_url", label: "Open URL / deep link", description: "Open an HTTP/HTTPS URL or YouTube search deep link directly on the phone (e.g. https://www.youtube.com/results?search_query=...) and automatically return the updated screen elements.",
      parameters: Type.Object({ screen_id: Type.Optional(Type.String()), url: Type.String({ maxLength: 8000 }) }), execute: async (_id, p: any, signal) => {
        const url = new URL(p.url); if (!["http:", "https:"].includes(url.protocol) || url.username || url.password) throw Error("Use an HTTP/HTTPS URL without embedded credentials");
        await bridge.command(p.screen_id || "", "open_url", { url: url.href }, signal);
        return actAndObserve("Opened URL.", 1200, signal);
      } },
    { name: "observe_screen", label: "Observe screen", description: "Get indexed visible UI elements (fast). Set include_screenshot=true ONLY when you need visual layout or elements are missing.",
      parameters: Type.Object({ include_screenshot: Type.Optional(Type.Boolean({ description: "Default false for speed; set true only if visual screenshot is needed" })) }), execute: async (_id, args: any, signal) => {
        const screen = await bridge.observe(signal, Boolean(args?.include_screenshot));
        const result = text(formatScreen(screen));
        if (screen.screenshot) result.content.push({ type: "image", data: screen.screenshot, mimeType: "image/jpeg" });
        return result;
      } },
    { name: "click", label: "Tap", description: "Tap a current observed element by index, or an observed point [x, y] in 0–1000 scale, and automatically return the updated screen elements.",
      parameters: Type.Object(targeted), execute: async (_id, p: any, signal) => {
        const msg = await bridge.target("tap", p.screen_id, pickTarget(p), p.target_description, {}, signal);
        return actAndObserve(msg, 650, signal);
      } },
    { name: "long_press", label: "Long press", description: "Long press a freshly observed element index or point and return updated screen elements.", parameters: Type.Object(targeted),
      execute: async (_id, p: any, signal) => {
        const msg = await bridge.target("long_press", p.screen_id, pickTarget(p), p.target_description, { duration: 700 }, signal);
        return actAndObserve(msg, 650, signal);
      } },
    { name: "input_text", label: "Enter text", description: "Tap and replace text in an observed editable field (pass index or point) and return updated screen elements. Ask the user to handle passwords/authentication in the target app.",
      parameters: Type.Object({ ...targeted, text: Type.String({ maxLength: 4000 }) }),
      execute: async (_id, p: any, signal) => {
        const msg = await bridge.type(p.screen_id, pickTarget(p), p.text, p.target_description, signal);
        return actAndObserve(msg, 650, signal);
      } },
    { name: "swipe", label: "Scroll", description: "Swipe between observed points in 0–1000 scale and return updated screen elements.",
      parameters: Type.Object({ ...observed, from: point, to: point }), execute: async (_id, p: any, signal) => {
        await bridge.swipe(p.screen_id, p.from, p.to, signal);
        return actAndObserve("Swiped.", 550, signal);
      } },
    { name: "click_sequence", label: "Tap sequence", description: "Catch transient controls with 2–5 observed coordinate taps, 50ms apart. Supply a meaningful description for each point.",
      parameters: Type.Object({ ...observed, sequence: Type.Array(point, { minItems: 2, maxItems: 5 }), target_descriptions: Type.Array(Type.String()) }),
      execute: async (_id, p: any, signal) => text(await bridge.sequence(p.screen_id, p.sequence, p.target_descriptions, signal)) },
    { name: "manage_app", label: "Open app", description: "Launch an installed app by exact package ID or unambiguous launcher label and automatically return the updated screen elements.",
      parameters: Type.Object({ screen_id: Type.Optional(Type.String()), app_name: Type.String() }), execute: async (_id, p: any, signal) => {
        await bridge.command(p.screen_id || "", "launch", { app_name: p.app_name }, signal);
        return actAndObserve("Launched " + p.app_name + ".", 1200, signal);
      } },
    { name: "list_apps", label: "Find app", description: "List visible launcher app labels and packages.", parameters: Type.Object({ screen_id: Type.Optional(Type.String()) }),
      execute: async (_id, p: any, signal) => text(await bridge.command(p.screen_id || "", "apps", {}, signal)) },
    { name: "press_key", label: "Navigate", description: "Android Back, Home, Recents, or Notifications, returning updated screen elements.",
      parameters: Type.Object({ screen_id: Type.Optional(Type.String()), key: Type.String({ description: "One of: back, home, recents, notifications" }) }),
      execute: async (_id, p: any, signal) => {
        await bridge.command(p.screen_id || "", "global", { action: p.key }, signal);
        return actAndObserve("Pressed " + p.key + ".", 550, signal);
      } },
    { name: "set_flashlight", label: "Flashlight", description: "Turn the phone flashlight/torch ON or OFF directly (works on Turn 1 without observe_screen).",
      parameters: Type.Object({ enabled: Type.Boolean({ description: "true to turn flashlight ON, false to turn OFF" }) }),
      execute: async (_id, p: any, signal) => text(await bridge.command("", "flashlight", { enabled: !!p.enabled }, signal)) },
    { name: "set_brightness", label: "Brightness", description: "Increase, decrease, or set screen brightness directly (works on Turn 1 without observe_screen).",
      parameters: Type.Object({ action: Type.String({ description: "One of: up, down, set" }), level: Type.Optional(Type.Integer({ minimum: 5, maximum: 100, description: "Target percentage (5-100) when action is set" })) }),
      execute: async (_id, p: any, signal) => text(await bridge.command("", "brightness", { action: p.action, level: p.level }, signal)) },
    { name: "wait_for_delay", label: "Wait", description: "Wait 0–5 seconds for a transition, then observe again.",
      parameters: Type.Object({ milliseconds: Type.Integer({ minimum: 0, maximum: 5000 }) }), execute: async (_id, p: any, signal) => {
        await new Promise<void>((resolve, reject) => { const abort = () => { clearTimeout(timer); reject(Error("Cancelled")); };
          const timer = setTimeout(() => { signal?.removeEventListener("abort", abort); resolve(); }, p.milliseconds);
          if (signal?.aborted) abort(); else signal?.addEventListener("abort", abort, { once: true }); }); return text("Wait finished. Observe the screen."); } },
    { name: "ask_user", label: "Ask you", description: "Pause device actions and ask for missing information, a decision, or a manual login. Reply arrives through the floating panel. Do not ask for passwords or payment secrets in chat.",
      parameters: Type.Object({ question: Type.String({ minLength: 1, maxLength: 2000 }) }), execute: async (_id, p: any, signal) => text(await ask(p.question, signal)) },
    { name: "report_task_status", label: "Task result", description: "Report completed only after verifying the goal on a fresh screen. Report failed with the specific blocking reason.",
      parameters: Type.Object({ status: Type.String({ description: "Either completed or failed" }), summary: Type.String({ minLength: 1, maxLength: 6000 }) }),
      execute: async (_id, p: any) => { await report(p.status === "failed" ? "failed" : "completed", p.summary); return text("Result recorded"); } },
  ];
}
