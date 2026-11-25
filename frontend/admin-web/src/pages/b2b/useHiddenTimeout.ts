import { useEffect, useEffectEvent } from "react";

/** 页面隐藏（切走标签页、锁屏）多久后收起明文联系方式。 */
export const HIDE_PLAIN_AFTER_MS = 10 * 60_000;

/** 页面连续隐藏满 ms 后调一次 fn；后台标签页的定时器会被浏览器推迟，回到前台时再按经过时间补判。 */
export function useHiddenTimeout(ms: number, fn: () => void) {
  const run = useEffectEvent(fn);
  useEffect(() => {
    let since: number | undefined;
    let timer: ReturnType<typeof setTimeout> | undefined;
    const onChange = () => {
      clearTimeout(timer);
      if (document.hidden) {
        since = Date.now();
        timer = setTimeout(() => run(), ms);
      } else if (since !== undefined) {
        if (Date.now() - since >= ms) run();
        since = undefined;
      }
    };
    document.addEventListener("visibilitychange", onChange);
    return () => {
      clearTimeout(timer);
      document.removeEventListener("visibilitychange", onChange);
    };
  }, [ms]);
}
