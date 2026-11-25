import { chatApi, eventsUrl, isFinal, pollEvery, type ChatMessage, type ChatSession } from "./chatApi";

/** 后端一次最多给的条数；取满说明还有。 */
const PAGE = 200;
export const POLL_MS = 5_000;
/** 已结束的会话没有新消息可等，轮询放慢（买家继续时队列里会出现）。 */
const CLOSED_POLL_MS = 30_000;
/** 服务端 15 秒一次心跳；这么久什么都没收到按断开处理。 */
export const SILENCE_MS = 45_000;
/** 连续失败这么多次改轮询。 */
const MAX_FAILURES = 3;
/** 轮询期间隔这么久再试一次 SSE。 */
export const RETRY_STREAM_MS = 60_000;

export type FeedMode = "loading" | "live" | "reconnecting" | "polling" | "stopped";

export interface FeedHandlers {
  onMessages(items: ChatMessage[]): void;
  /** 已经给过的序号又来了（译文补上后的重推）：内容可能变了，按 seq 覆盖。 */
  onUpdate?(items: ChatMessage[]): void;
  onSession(session: ChatSession): void;
  onMode(mode: FeedMode, error?: unknown): void;
}

/**
 * 一个会话的下行：先取原文，再接 SSE；断线从最后收到的序号续；连续失败改 5 秒轮询，隔一阵再试 SSE。
 * 进度只由下行推进（自己发出的消息不推进），所以重连补齐不会漏掉夹在中间的买家消息；去重由调用方按 seq 做。
 */
export class ChatFeed {
  private readonly id: string;
  private readonly handlers: FeedHandlers;
  private cursor = 0;
  private closedSession = false;
  private failures = 0;
  private stopped = false;
  private source?: EventSource;
  private timer?: ReturnType<typeof setTimeout>;
  private silence?: ReturnType<typeof setTimeout>;
  private pollingSince = 0;

  constructor(id: string, handlers: FeedHandlers) {
    this.id = id;
    this.handlers = handlers;
  }

  start(): void {
    this.handlers.onMode("loading");
    void this.load();
  }

  stop(): void {
    this.stopped = true;
    clearTimeout(this.timer);
    this.disconnect();
  }

  private fail(e: unknown): void {
    this.stop();
    this.handlers.onMode("stopped", e);
  }

  private async load(): Promise<void> {
    try {
      await this.catchUp();
      if (!this.stopped) this.connect();
    } catch (e) {
      if (this.stopped) return;
      if (isFinal(e)) {
        this.fail(e);
        return;
      }
      this.handlers.onMode("reconnecting", e);
      this.later(() => void this.load(), POLL_MS);
    }
  }

  /** 从当前进度取到最新。 */
  private async catchUp(): Promise<void> {
    for (;;) {
      const page = await chatApi.transcript(this.id, this.cursor);
      if (this.stopped) return;
      const items = page.items ?? [];
      this.take(items);
      if (page.session) this.session(page.session);
      if (items.length < PAGE) return;
    }
  }

  private take(items: ChatMessage[]): void {
    const fresh = items.filter((m) => (m.seq ?? 0) > this.cursor);
    const again = items.filter((m) => (m.seq ?? 0) <= this.cursor);
    // 重推不推进进度
    if (again.length) this.handlers.onUpdate?.(again);
    if (!fresh.length) return;
    this.cursor = Math.max(...fresh.map((m) => m.seq ?? 0));
    this.handlers.onMessages(fresh);
  }

  private session(s: ChatSession): void {
    this.closedSession = s.status === "CLOSED";
    this.handlers.onSession(s);
  }

  // ---------------------------------------------------------------- SSE

  private connect(): void {
    if (typeof EventSource === "undefined") {
      this.startPolling();
      return;
    }
    const es = new EventSource(eventsUrl(this.id, this.cursor));
    this.source = es;
    const alive = () => {
      if (this.source !== es || this.stopped) return false;
      this.failures = 0;
      this.watch();
      this.handlers.onMode("live");
      return true;
    };
    const parsed = <T>(e: Event, apply: (v: T) => void) => {
      if (!alive()) return;
      try {
        apply(JSON.parse((e as MessageEvent<string>).data) as T);
      } catch {
        // 不是约定的内容：当作断开，从序号续
        this.broken(es);
      }
    };
    es.addEventListener("message", (e) => parsed<ChatMessage>(e, (m) => this.take([m])));
    es.addEventListener("session", (e) => parsed<ChatSession>(e, (s) => this.session(s)));
    es.addEventListener("ping", alive);
    // 正常结束（10 分钟）、断网、401、429、503 都到这里；不用浏览器自带的重连：它不知道最新的序号，也不会改轮询
    es.onerror = () => this.broken(es);
    this.watch();
  }

  private watch(): void {
    clearTimeout(this.silence);
    const es = this.source;
    this.silence = setTimeout(() => {
      if (es) this.broken(es);
    }, SILENCE_MS);
  }

  private broken(es: EventSource): void {
    if (this.source !== es || this.stopped) return;
    this.disconnect();
    this.failures += 1;
    if (this.failures >= MAX_FAILURES) {
      this.startPolling();
      return;
    }
    this.handlers.onMode("reconnecting");
    this.later(() => this.connect(), 1_000 * this.failures);
  }

  private disconnect(): void {
    clearTimeout(this.silence);
    this.source?.close();
    this.source = undefined;
  }

  // ---------------------------------------------------------------- 轮询

  private startPolling(): void {
    this.pollingSince = Date.now();
    this.handlers.onMode("polling");
    void this.poll();
  }

  private async poll(): Promise<void> {
    try {
      await this.catchUp();
      if (this.stopped) return;
      this.handlers.onMode("polling");
    } catch (e) {
      if (this.stopped) return;
      if (isFinal(e)) {
        this.fail(e);
        return;
      }
      this.handlers.onMode("reconnecting", e);
    }
    if (typeof EventSource !== "undefined" && Date.now() - this.pollingSince >= RETRY_STREAM_MS) {
      // 只给一次机会，不行再轮询
      this.failures = MAX_FAILURES - 1;
      this.connect();
      return;
    }
    this.later(() => void this.poll(), pollEvery(this.closedSession ? CLOSED_POLL_MS : POLL_MS));
  }

  private later(fn: () => void, ms: number): void {
    clearTimeout(this.timer);
    this.timer = setTimeout(() => {
      if (!this.stopped) fn();
    }, ms);
  }
}
