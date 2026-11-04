"use client";

import { useRef, type ReactNode } from "react";

/**
 * 结果点击计数（查询统计 click_count）：只把查询词发给后端按天汇总，不带 Cookie、不关联买家，不依赖结果卡片是否服务端渲染。
 * 用 keepalive 的 GET：跳转详情页时请求不被取消；后端 CSRF 只豁免 catalog 下的安全方法，sendBeacon 只能 POST 且带不了头。
 */
export function SearchClickTracker({ query, children }: { query: string; children: ReactNode }) {
  const sent = useRef(false);
  const onClick = (e: React.MouseEvent) => {
    const link = (e.target as Element).closest?.('a[href^="/p/"]');
    if (!link || sent.current) return;
    sent.current = true;
    void fetch(`/api/buyer/v1/catalog/search/click?${new URLSearchParams({ q: query })}`, {
      keepalive: true,
      credentials: "omit",
    }).catch(() => undefined);
  };
  return <div onClickCapture={onClick}>{children}</div>;
}
