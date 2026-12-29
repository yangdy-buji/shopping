import { useCallback, useLayoutEffect, useRef } from "react";
import { useSearchParams } from "react-router";

/**
 * 把列表的筛选、页码放进地址栏（外部 review 2026-12-19）：刷新、后退、把链接发给同事都能回到同一个结果。
 * - defaults 列出本页管的参数名与缺省值；读的时候地址里没有就用缺省值。
 * - set(patch) 合并写回（replace，不新增历史记录）；undefined、空串、等于缺省值的不写进地址，地址保持干净。
 * - 不在 defaults 里的参数原样保留（同一页面的其他页签、别处带进来的参数互不影响）。
 * - 同一次事件里连续调用多次 set 会叠加（react-router 的 setSearchParams 自己不排队）。
 * 个人信息（邮箱、电话等）不要放进来：地址会进浏览器历史与访问日志。
 */
export function useUrlState<K extends string>(
  defaults: Record<K, string | undefined>,
): [Record<K, string | undefined>, (patch: Partial<Record<K, string | undefined>>) => void] {
  const [params, setParams] = useSearchParams();
  // latest：本次渲染后已知的最新参数（含同一事件里前几次 set 还没渲染出来的结果）；每次渲染后对齐到地址栏
  const latest = useRef(params);
  const defaultsRef = useRef(defaults);
  useLayoutEffect(() => {
    latest.current = params;
    defaultsRef.current = defaults;
  });
  const keys = Object.keys(defaults) as K[];

  const values = {} as Record<K, string | undefined>;
  for (const k of keys) values[k] = params.get(k) || defaults[k];

  const set = useCallback(
    (patch: Partial<Record<K, string | undefined>>) => {
      const next = new URLSearchParams(latest.current);
      for (const [k, v] of Object.entries(patch) as [K, string | undefined][]) {
        if (v === undefined || v === "" || v === defaultsRef.current[k]) next.delete(k);
        else next.set(k, v);
      }
      latest.current = next;
      setParams(next, { replace: true });
    },
    [setParams],
  );
  return [values, set];
}

/** 地址里的页码：不是正整数时按第 1 页。 */
export function pageOf(value: string | undefined): number {
  const n = Number(value);
  return Number.isInteger(n) && n > 0 ? n : 1;
}

/** 页码写回地址：第 1 页不写。 */
export const pageParam = (page: number) => (page > 1 ? String(page) : undefined);
