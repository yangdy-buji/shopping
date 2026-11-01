"use client";

import { useCallback, useRef, useState } from "react";
import type { PageView } from "./trade";

/**
 * 组件化页面的请求序号与乱序丢弃（专题“结算页与购物车组件化协议”§7）：同一页面的请求串行排队，带递增 requestSeq；
 * 只采用最新序号的响应，丢弃过期响应（购物车按 version 丢弃更旧的结果）。
 */
export function usePage(initial: PageView | null = null) {
  const [page, setPage] = useState<PageView | null>(initial);
  const seq = useRef(0);
  const latest = useRef(0);
  const queue = useRef<Promise<unknown>>(Promise.resolve());

  const nextSeq = useCallback(() => ++seq.current, []);

  /** 串行执行一次请求；响应序号小于已采用的序号时丢弃。 */
  const run = useCallback(<T extends PageView>(call: (requestSeq: number) => Promise<T>): Promise<T | undefined> => {
    const requestSeq = ++seq.current;
    const p = queue.current.then(async () => {
      const r = await call(requestSeq);
      if (requestSeq >= latest.current) {
        latest.current = requestSeq;
        setPage((prev) => (prev && (prev.version ?? 0) > (r.version ?? 0) && r.pageCode === "CART" ? prev : r));
        return r;
      }
      return undefined;
    });
    queue.current = p.catch(() => undefined);
    return p;
  }, []);

  return { page, setPage, run, nextSeq };
}
