import { useCallback, useEffect, useMemo, useState } from "react";
import { ChatFeed, type FeedMode } from "./chatFeed";
import type { ChatMessage, ChatSession } from "./chatApi";

/** 按版本取新的那一份；同版本以后到的为准（买家在线变化不加版本）。 */
export function newer(a: ChatSession | undefined, b: ChatSession | undefined): ChatSession | undefined {
  if (!a || !b) return a ?? b;
  return (b.version ?? 0) >= (a.version ?? 0) ? b : a;
}

const hasTranslation = (m: ChatMessage) => Object.keys(m.translations ?? {}).length > 0;

/** 同一条后到的为准；但补译的返回与重推可能先后颠倒，已有的译文不被没有译文的那份盖掉（内容已清除的除外）。 */
function merged(old: ChatMessage | undefined, m: ChatMessage): ChatMessage {
  return old && m.text && hasTranslation(old) && !hasTranslation(m) ? { ...m, translations: old.translations, translationFailed: old.translationFailed } : m;
}

/** 会话的消息与状态（组件按会话 id 设 key，换会话即重建）。 */
export function useChatFeed(id: string) {
  const [bySeq, setBySeq] = useState<ReadonlyMap<number, ChatMessage>>(new Map());
  const [session, setSession] = useState<ChatSession>();
  const [run, setRun] = useState(0);
  const [mode, setMode] = useState<{ mode: FeedMode; error?: unknown }>({ mode: "loading" });

  const add = useCallback((items: ChatMessage[]) => {
    setBySeq((old) => {
      const next = new Map(old);
      items.forEach((m) => next.set(m.seq ?? 0, merged(next.get(m.seq ?? 0), m)));
      return next;
    });
  }, []);
  const update = useCallback((s: ChatSession) => setSession((old) => newer(old, s)), []);

  useEffect(() => {
    const feed = new ChatFeed(id, {
      onMessages: add,
      onUpdate: add,
      onSession: update,
      onMode: (m, error) => setMode((old) => (old.mode === m && old.error === error ? old : { mode: m, error })),
    });
    feed.start();
    return () => feed.stop();
  }, [id, run, add, update]);

  /** 停下（没有权限、会话不存在）之后重新来过。 */
  const restart = useCallback(() => setRun((n) => n + 1), []);
  const messages = useMemo(() => [...bySeq.values()].sort((a, b) => (a.seq ?? 0) - (b.seq ?? 0)), [bySeq]);
  return { messages, session, mode: mode.mode, error: mode.error, add, update, restart };
}
