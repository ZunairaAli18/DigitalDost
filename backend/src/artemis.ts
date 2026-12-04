import { createHash, randomUUID } from "node:crypto";
import type { Response } from "express";

export type Target = number | [number, number];
export type Screen = { id: string; captured: number; package: string; width: number; height: number; rotation: number; elements: any[]; screenshot?: string; screenshotError?: string };

interface PendingRelay {
  id: string;
  path: string;
  body?: unknown;
  resolve: (value: any) => void;
  reject: (err: Error) => void;
  timer: ReturnType<typeof setTimeout>;
}

/** Outbound HTTP long-poll hub allowing a remote backend (e.g. OCI) to drive a phone's local Artemis CommandServer. */
export class ArtemisRelayHub {
  private lastPollAt = 0;
  private waiter: { res: Response; timer: ReturnType<typeof setTimeout> } | null = null;
  private queue: PendingRelay[] = [];
  private inflight = new Map<string, PendingRelay>();

  isConnected(): boolean {
    return this.waiter !== null || (Date.now() - this.lastPollAt < 35_000);
  }

  poll(res: Response) {
    this.lastPollAt = Date.now();
    if (this.waiter) {
      clearTimeout(this.waiter.timer);
      try { this.waiter.res.status(204).end(); } catch {}
      this.waiter = null;
    }
    if (this.queue.length > 0) {
      const next = this.queue.shift()!;
      this.inflight.set(next.id, next);
      res.json({ id: next.id, path: next.path, body: next.body });
      return;
    }
    const timer = setTimeout(() => {
      if (this.waiter?.res === res) {
        this.waiter = null;
        try { res.status(204).end(); } catch {}
      }
    }, 25_000);
    this.waiter = { res, timer };
    res.on("close", () => {
      if (this.waiter?.res === res) {
        clearTimeout(this.waiter.timer);
        this.waiter = null;
      }
    });
  }

  complete(id: string, status: number, data: any, error?: string) {
    this.lastPollAt = Date.now();
    const pending = this.inflight.get(id);
    if (!pending) return;
    this.inflight.delete(id);
    clearTimeout(pending.timer);
    if (error) {
      pending.reject(Error(error));
    } else if (status >= 400 || data?.success === false) {
      pending.reject(Error(data?.error || `Android accessibility operation failed (HTTP ${status})`));
    } else {
      pending.resolve(data);
    }
  }

  send(path: string, body?: unknown, signal?: AbortSignal): Promise<any> {
    return new Promise((resolve, reject) => {
      const id = randomUUID();
      const timer = setTimeout(() => {
        this.queue = this.queue.filter(item => item.id !== id);
        this.inflight.delete(id);
        reject(Error("Timed out waiting for phone Artemis relay"));
      }, 20_000);
      const entry: PendingRelay = { id, path, body, resolve, reject, timer };
      if (signal) {
        if (signal.aborted) {
          clearTimeout(timer);
          reject(Error("Aborted"));
          return;
        }
        signal.addEventListener("abort", () => {
          clearTimeout(timer);
          this.queue = this.queue.filter(item => item.id !== id);
          this.inflight.delete(id);
          reject(Error("Aborted"));
        }, { once: true });
      }
      if (this.waiter) {
        const w = this.waiter;
        this.waiter = null;
        clearTimeout(w.timer);
        this.inflight.set(id, entry);
        try {
          w.res.json({ id, path, body });
        } catch (err: any) {
          this.inflight.delete(id);
          clearTimeout(timer);
          reject(Error(err?.message || "Relay poll disconnected"));
        }
      } else {
        this.queue.push(entry);
      }
    });
  }
}

export const artemisRelay = new ArtemisRelayHub();

/** Artemis helper protocol v2, transported locally or via the outbound phone relay. */
export class ArtemisBridge {
  last?: Screen;
  constructor(private token: string, private base = "http://127.0.0.1:18889") {}
  private async request(path: string, body?: unknown, signal?: AbortSignal) {
    if (artemisRelay.isConnected()) {
      return artemisRelay.send(path, body, signal);
    }
    const response = await fetch(this.base + path, {
      method: body ? "POST" : "GET",
      headers: { "X-Artemis-Token": this.token, "Content-Type": "application/json" },
      body: body ? JSON.stringify(body) : undefined,
      signal: signal ? AbortSignal.any([signal, AbortSignal.timeout(12000)]) : AbortSignal.timeout(12000),
    });
    const value = await response.json() as any;
    if (!response.ok || value.success === false) throw Error(value.error || "Android accessibility operation failed");
    return value;
  }
  async health() {
    try { return { ready: true, ...await this.request("/ping") }; }
    catch { return { ready: false, task_allowed: false, error: "Enable Pocket Agent in Android Accessibility settings" }; }
  }
  async observe(signal?: AbortSignal, includeScreenshot = false): Promise<Screen> {
    const endpoint = includeScreenshot ? "/snapshot?fields=elements" : "/dump?fields=elements";
    const raw = await this.request(endpoint, undefined, signal);
    if (!Number.isFinite(raw.width) || !Number.isFinite(raw.height) || raw.width <= 0 || raw.height <= 0)
      throw Error("Invalid display dimensions from Artemis");
    this.last = { id: randomUUID(), captured: Date.now(), package: raw.package || "", width: raw.width,
      height: raw.height, rotation: raw.rotation, elements: raw.elements || [],
      screenshot: raw.has_screenshot ? raw.screenshot_base64 : undefined, screenshotError: raw.screenshot_error };
    return this.last;
  }
  private signature(element: any) {
    return JSON.stringify([element.package, element["resource-id"], element.class, element.text, element["content-desc"], element.bounds, element.enabled]);
  }
  private fingerprint(screen: any) {
    return createHash("sha256").update(JSON.stringify([screen.package, screen.width, screen.height, screen.rotation,
      (screen.elements || []).map((e: any) => this.signature(e))])).digest("hex");
  }
  private async fresh(screenId: string, signal?: AbortSignal, requireDump = true) {
    if (!this.last || screenId !== this.last.id || Date.now() - this.last.captured > 180000)
      throw Error("Observation expired. Call observe_screen again before acting.");
    // Fast path: skip redundant /dump round-trip when observation is fresh (< 15s)
    if (!requireDump || Date.now() - this.last.captured < 15000) {
      return this.last;
    }
    const current = await this.request("/dump?fields=elements", undefined, signal);
    if (current.package !== this.last.package || current.width !== this.last.width || current.height !== this.last.height)
      throw Error("The foreground app or display changed. Observe again.");
    return current;
  }
  private coordinates(target: Target, current: any, description?: string): [number, number] {
    const screen = this.last!;
    if (typeof target === "number") {
      if (!Number.isInteger(target) || target < 0 || target >= screen.elements.length) throw Error("Invalid element index");
      const element = screen.elements[target];
      if (element.password) throw Error("Use ask_user for passwords or authentication; do not inspect or enter credentials");
      if (!element.enabled || !current.elements.some((e: any) => this.signature(e) === this.signature(element)))
        throw Error("Target changed or is disabled. Observe again.");
      const bounds = element.parsed_bounds;
      if (!bounds || bounds.right <= bounds.left || bounds.bottom <= bounds.top) throw Error("Target has no visible bounds");
      return [(bounds.left + bounds.right) / 2, (bounds.top + bounds.bottom) / 2];
    }
    if (!description?.trim()) throw Error("Coordinate targets need a meaningful target_description");
    if (this.fingerprint(current) !== this.fingerprint(screen)) throw Error("Screen changed. Observe again before using coordinates.");
    if (!Array.isArray(target) || target.length !== 2 || target.some((n) => !Number.isFinite(n) || n < 0 || n > 1000))
      throw Error("Coordinates must be in the 0–1000 scale");
    return [Math.min(screen.width - 1, target[0] * screen.width / 1000), Math.min(screen.height - 1, target[1] * screen.height / 1000)];
  }
  async target(cmd: string, screenId: string, target: Target, description?: string, extra: any = {}, signal?: AbortSignal) {
    const current = await this.fresh(screenId, signal);
    const [x, y] = this.coordinates(target, current, description);
    await this.request("/action", { cmd, x, y, ...extra }, signal);
    this.last = undefined;
    return "Action executed. Call observe_screen to verify its result.";
  }
  async type(screenId: string, target: Target, text: string, description?: string, signal?: AbortSignal) {
    if (text.length > 4000) throw Error("Text is too long");
    await this.target("tap", screenId, target, description, {}, signal);
    await new Promise(r => setTimeout(r, 350));
    await this.request("/action", { cmd: "type", text }, signal);
    return "Text entered. Observe and verify the field.";
  }
  async command(screenId: string, cmd: string, args: any = {}, signal?: AbortSignal) {
    if (!["launch", "open_url", "global", "apps", "flashlight", "brightness"].includes(cmd)) {
      await this.fresh(screenId, signal, false);
    }
    const result = await this.request("/action", { cmd, ...args }, signal);
    this.last = undefined;
    return result;
  }
  async swipe(screenId: string, from: [number, number], to: [number, number], signal?: AbortSignal) {
    const screen = this.last;
    if (!screen || screenId !== screen.id || Date.now() - screen.captured > 180000)
      throw Error("Observation expired. Call observe_screen again before swiping.");
    if (!Array.isArray(from) || from.length !== 2 || !Array.isArray(to) || to.length !== 2)
      throw Error("Swipe from/to must be [x, y] in 0–1000 scale");
    const x1 = Math.min(screen.width - 1, Math.max(0, from[0] * screen.width / 1000));
    const y1 = Math.min(screen.height - 1, Math.max(0, from[1] * screen.height / 1000));
    const x2 = Math.min(screen.width - 1, Math.max(0, to[0] * screen.width / 1000));
    const y2 = Math.min(screen.height - 1, Math.max(0, to[1] * screen.height / 1000));
    const result = await this.request("/action", { cmd: "swipe", x1, y1, x2, y2, duration: 350 }, signal);
    this.last = undefined;
    return result;
  }
  async sequence(screenId: string, points: [number, number][], descriptions: string[], signal?: AbortSignal) {
    if (points.length < 2 || points.length > 5 || descriptions.length !== points.length) throw Error("Use 2–5 described points");
    const current = await this.fresh(screenId, signal);
    const pixels = points.map((point, i) => this.coordinates(point, current, descriptions[i]));
    const result = await this.request("/action", { cmd: "tap_sequence", points: pixels }, signal);
    this.last = undefined; return result;
  }
}
