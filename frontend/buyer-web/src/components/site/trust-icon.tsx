/** 保障信息图标（首页保障条、详情页购买区共用；线性图标，装饰性）。 */
export const TRUST_ICONS = {
  truck: "M3 7h11v9H3zM14 10h4l3 3v3h-7M7 19a2 2 0 1 0 0-.1M17 19a2 2 0 1 0 0-.1",
  returns: "M4 12a8 8 0 1 0 2.3-5.7M4 4v4h4",
  lock: "M6 11h12v9H6zM8 11V8a4 4 0 0 1 8 0v3",
  help: "M4 5h16v11H8l-4 4z",
  shield: "M12 3l8 3v6c0 4.5-3.5 8-8 9c-4.5-1-8-4.5-8-9V6z",
  box: "M4 8l8-4 8 4v8l-8 4-8-4zM4 8l8 4 8-4M12 12v8",
  badge: "M12 3l2.4 2.2 3.2-.3.6 3.2 2.8 1.7-1.4 2.9 1.4 2.9-2.8 1.7-.6 3.2-3.2-.3L12 21l-2.4-2.2-3.2.3-.6-3.2L3 14.2l1.4-2.9L3 8.4l2.8-1.7.6-3.2 3.2.3zM9 12l2 2 4-4",
  check: "M5 12.5l4.5 4.5L19 7.5",
} as const;

export function TrustIcon({ d, size = 22 }: { d: string; size?: number }) {
  return (
    <svg width={size} height={size} viewBox="0 0 24 24" fill="none" stroke="currentColor" strokeWidth="1.8" strokeLinecap="round" strokeLinejoin="round" aria-hidden="true" focusable="false">
      <path d={d} />
    </svg>
  );
}
