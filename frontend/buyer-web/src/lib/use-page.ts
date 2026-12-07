"use client";

import { useCallback, useRef, useState } from "react";
import type { PageView } from "./trade";

/**
 * 组件化页面的请求序号与乱序丢弃（专题“结算页与购物车组件化协议”§7）：同一页面的请求串行排队，带递增 requestSeq；
 * 只采用最新序号的响应，丢弃过期响应（购物车按 version 丢弃更旧的结果）。
 *
 * 排队的请求在真正发出时才取版本号（变更 iteration-5 #838）：连点两次时第二个请求排在第一个后面，
 * 点击那一刻的版本号到发出时已经过期，后端会回版本冲突。`run` 的回调第二个参数是发出时的最新版本号。
 */
export function usePage(initial: PageView | null = null) {
  const [page, setPageState] = useState<PageView | null>(initial);
  // 与 state 同步更新的最新页面：排队的请求在 React 重渲染之前就会执行，不能只靠渲染时的 page
  const current = useRef<PageView | null>(initial);
  const seq = useRef(0);
  const latest = useRef(0);
  const queue = useRef<Promise<unknown>>(Promise.resolve());

  const setPage = useCallback((next: PageView | null) => {
    current.current = next;
    setPageState(next);
  }, []);

  const nextSeq = useCallback(() => ++seq.current, []);

  /** 串行执行一次请求；响应序号小于已采用的序号时丢弃。 */
  const run = useCallback(
    <T extends PageView>(call: (requestSeq: number, version: number) => Promise<T>): Promise<T | undefined> => {
      const requestSeq = ++seq.current;
      const p = queue.current.then(async () => {
        const r = await call(requestSeq, current.current?.version ?? 0);
        if (requestSeq >= latest.current) {
          latest.current = requestSeq;
          const prev = current.current;
          setPage(prev && (prev.version ?? 0) > (r.version ?? 0) && r.pageCode === "CART" ? prev : r);
          return r;
        }
        return undefined;
      });
      queue.current = p.catch(() => undefined);
      return p;
    },
    [setPage],
  );

  return { page, setPage, run, nextSeq };
}
