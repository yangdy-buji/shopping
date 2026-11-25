import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import type { ChatMessage } from "./chatApi";
import { ChatFeed, POLL_MS, RETRY_STREAM_MS, SILENCE_MS, type FeedMode } from "./chatFeed";

class FakeEventSource {
  static all: FakeEventSource[] = [];
  readonly listeners = new Map<string, (e: Event) => void>();
  onerror: (() => void) | null = null;
  closed = false;
  readonly url: string;
  constructor(url: string) {
    this.url = url;
    FakeEventSource.all.push(this);
  }
  addEventListener(name: string, fn: (e: Event) => void) {
    this.listeners.set(name, fn);
  }
  close() {
    this.closed = true;
  }
  emit(name: string, data: unknown) {
    this.listeners.get(name)?.({ data: typeof data === "string" ? data : JSON.stringify(data) } as MessageEvent);
  }
  static get last() {
    return FakeEventSource.all[FakeEventSource.all.length - 1];
  }
}

const msg = (seq: number): ChatMessage => ({ seq, sender: "BUYER", text: `m${seq}` });
/** 服务端现在有的消息。 */
let stored: ChatMessage[];
let status: number;
let sessionStatus: string;
let requested: string[];
let seqs: number[];
let modes: FeedMode[];
let feed: ChatFeed;

beforeEach(() => {
  vi.useFakeTimers();
  FakeEventSource.all = [];
  vi.stubGlobal("EventSource", FakeEventSource);
  stored = [msg(1), msg(2)];
  status = 200;
  sessionStatus = "HUMAN_ACTIVE";
  requested = [];
  seqs = [];
  modes = [];
  vi.stubGlobal(
    "fetch",
    vi.fn(async (url: string) => {
      requested.push(url);
      const after = Number(new URL(url, "http://x").searchParams.get("after"));
      const body =
        status === 200
          ? { items: stored.filter((m) => m.seq! > after).slice(0, 200), session: { id: "7", status: sessionStatus, version: 1 } }
          : { code: "X", message: "x" };
      return new Response(JSON.stringify(body), { status, headers: { "content-type": "application/json" } });
    }),
  );
  feed = new ChatFeed("7", { onMessages: (m) => seqs.push(...m.map((x) => x.seq!)), onSession: () => {}, onMode: (m) => modes.push(m) });
});

afterEach(() => {
  feed.stop();
  vi.useRealTimers();
  vi.unstubAllGlobals();
});

const flush = () => vi.advanceTimersByTimeAsync(0);
const mode = () => modes[modes.length - 1];

describe("ChatFeed", () => {
  it("先取原文（取满一页继续取），再从最后的序号接 SSE", async () => {
    stored = Array.from({ length: 201 }, (_, i) => msg(i + 1));
    feed.start();
    await flush();
    expect(seqs).toHaveLength(201);
    expect(requested.map((u) => new URL(u, "http://x").searchParams.get("after"))).toEqual(["0", "200"]);
    expect(FakeEventSource.last.url).toBe("/api/admin/v1/chat/sessions/7/events?after=201");
    FakeEventSource.last.emit("session", { id: "7", status: "HUMAN_ACTIVE" });
    expect(mode()).toBe("live");
    FakeEventSource.last.emit("message", msg(202));
    // 重复推送不重复给
    FakeEventSource.last.emit("message", msg(202));
    expect(seqs.slice(-1)).toEqual([202]);
    expect(seqs).toHaveLength(202);
  });

  it("译文补上后的重推：按序号给更新，不推进也不倒退进度", async () => {
    const updated: ChatMessage[] = [];
    feed.stop();
    feed = new ChatFeed("7", {
      onMessages: (m) => seqs.push(...m.map((x) => x.seq!)),
      onUpdate: (m) => updated.push(...m),
      onSession: () => {},
      onMode: (m) => modes.push(m),
    });
    feed.start();
    await flush();
    FakeEventSource.last.emit("message", { ...msg(1), translations: { zh: "一" } });
    expect(updated).toEqual([{ ...msg(1), translations: { zh: "一" } }]);
    expect(seqs).toEqual([1, 2]);
    FakeEventSource.last.onerror!();
    await vi.advanceTimersByTimeAsync(1_000);
    expect(FakeEventSource.last.url).toContain("after=2");
  });

  it("断开后从最后收到的序号重连；正常的 10 分钟结束不算失败", async () => {
    feed.start();
    await flush();
    for (let i = 0; i < 5; i++) {
      const es = FakeEventSource.last;
      es.emit("message", msg(3 + i));
      es.onerror!();
      expect(es.closed).toBe(true);
      expect(mode()).toBe("reconnecting");
      await vi.advanceTimersByTimeAsync(1_000);
      expect(FakeEventSource.last.url).toContain(`after=${3 + i}`);
    }
    expect(mode()).toBe("reconnecting");
    FakeEventSource.last.emit("ping", {});
    expect(mode()).toBe("live");
  });

  it("连续三次连不上改 5 秒轮询，按序号补齐不重不漏，过一阵再试 SSE", async () => {
    feed.start();
    await flush();
    FakeEventSource.last.onerror!();
    await vi.advanceTimersByTimeAsync(1_000);
    FakeEventSource.last.onerror!();
    await vi.advanceTimersByTimeAsync(2_000);
    FakeEventSource.last.onerror!();
    await flush();
    expect(mode()).toBe("polling");
    expect(FakeEventSource.all).toHaveLength(3);
    stored.push(msg(3), msg(4));
    await vi.advanceTimersByTimeAsync(POLL_MS);
    expect(seqs).toEqual([1, 2, 3, 4]);
    // 轮询出错继续轮询
    status = 503;
    await vi.advanceTimersByTimeAsync(POLL_MS);
    expect(mode()).toBe("reconnecting");
    status = 200;
    stored.push(msg(5));
    await vi.advanceTimersByTimeAsync(POLL_MS);
    expect(mode()).toBe("polling");
    await vi.advanceTimersByTimeAsync(RETRY_STREAM_MS);
    expect(FakeEventSource.all).toHaveLength(4);
    expect(FakeEventSource.last.url).toContain("after=5");
    // 再失败一次立即回到轮询
    FakeEventSource.last.onerror!();
    await flush();
    expect(mode()).toBe("polling");
    expect(seqs).toEqual([1, 2, 3, 4, 5]);
  });

  it("一直没有心跳按断开处理（代理攒着不发、半开连接）", async () => {
    feed.start();
    await flush();
    const es = FakeEventSource.last;
    es.emit("ping", {});
    await vi.advanceTimersByTimeAsync(SILENCE_MS - 1);
    expect(es.closed).toBe(false);
    await vi.advanceTimersByTimeAsync(1);
    expect(es.closed).toBe(true);
    await vi.advanceTimersByTimeAsync(1_000);
    expect(FakeEventSource.all).toHaveLength(2);
  });

  it("没有 EventSource 的环境直接轮询；已结束的会话放慢", async () => {
    vi.stubGlobal("EventSource", undefined);
    sessionStatus = "CLOSED";
    feed.start();
    await flush();
    expect(mode()).toBe("polling");
    const n = requested.length;
    await vi.advanceTimersByTimeAsync(POLL_MS);
    expect(requested).toHaveLength(n);
    await vi.advanceTimersByTimeAsync(25_000);
    expect(requested).toHaveLength(n + 1);
  });

  it("看不到（403 / 404）就停下，不反复请求；服务异常则重试", async () => {
    status = 404;
    feed.start();
    await flush();
    expect(mode()).toBe("stopped");
    await vi.advanceTimersByTimeAsync(60_000);
    expect(requested).toHaveLength(1);

    status = 502;
    feed = new ChatFeed("7", { onMessages: (m) => seqs.push(...m.map((x) => x.seq!)), onSession: () => {}, onMode: (m) => modes.push(m) });
    feed.start();
    await flush();
    expect(mode()).toBe("reconnecting");
    status = 200;
    await vi.advanceTimersByTimeAsync(POLL_MS);
    expect(seqs).toEqual([1, 2]);
  });

  it("停下后不再有任何请求与回调", async () => {
    feed.start();
    await flush();
    const es = FakeEventSource.last;
    feed.stop();
    expect(es.closed).toBe(true);
    const before = modes.length;
    es.emit("message", msg(9));
    es.onerror!();
    await vi.advanceTimersByTimeAsync(120_000);
    expect(modes).toHaveLength(before);
    expect(FakeEventSource.all).toHaveLength(1);
    expect(seqs).toEqual([1, 2]);
  });
});
