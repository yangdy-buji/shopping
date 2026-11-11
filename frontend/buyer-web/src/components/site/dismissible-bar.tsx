"use client";

import { useEffect, useState, type ReactNode } from "react";

/** 记住“已关闭”的公告内容（按文本记，公告内容变了会重新出现）。只存本浏览器，属于访客个人偏好。 */
export const ANNOUNCEMENT_DISMISS_KEY = "vs.announcement.dismissed";

function readDismissed(): string | null {
  try {
    return window.localStorage.getItem(ANNOUNCEMENT_DISMISS_KEY);
  } catch {
    return null; // 隐私模式 / 禁用存储：照常显示
  }
}

/**
 * 可关闭的顶部公告条（验收跟进 #687）：服务端照常渲染（无 JS 也能看到），挂载后若本浏览器已关闭过同一内容则隐藏。
 * 文案由服务端组件翻译后传入，本组件不读 i18n 命名空间。
 */
export function DismissibleBar({ text, dismissLabel, children }: { text: string; dismissLabel: string; children: ReactNode }) {
  const [hidden, setHidden] = useState(false);

  useEffect(() => {
    // 挂载后读本浏览器的关闭记录（服务端渲染时没有 localStorage，只能在这里同步一次）
    // eslint-disable-next-line react-hooks/set-state-in-effect
    if (readDismissed() === text) setHidden(true);
  }, [text]);

  if (hidden) return null;

  const dismiss = () => {
    setHidden(true);
    try {
      window.localStorage.setItem(ANNOUNCEMENT_DISMISS_KEY, text);
    } catch {
      // 存不下就只在本次页面内关闭
    }
  };

  return (
    <div className="relative bg-highlight" data-testid="announcement-wrap">
      {children}
      <button
        type="button"
        onClick={dismiss}
        aria-label={dismissLabel}
        className="absolute right-2 top-1/2 flex h-11 w-11 -translate-y-1/2 items-center justify-center rounded-full text-ink hover:bg-black/5"
      >
        <svg width="16" height="16" viewBox="0 0 24 24" fill="none" stroke="currentColor" strokeWidth="2.2" strokeLinecap="round" aria-hidden="true" focusable="false">
          <path d="M6 6l12 12M18 6L6 18" />
        </svg>
      </button>
    </div>
  );
}
