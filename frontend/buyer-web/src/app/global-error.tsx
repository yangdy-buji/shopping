"use client";

import { DEFAULT_LOCALE } from "@/i18n/config";
import "./globals.css";

/**
 * 根布局出错时的兜底页（review 2026-12-19）：error.tsx 只接住页面里的错误，根布局（页头、文案 Provider 等）自己抛错时由这里接住，
 * 否则买家看到的是框架的空白错误页。它替换整个根布局，所以自带 <html><body>，不依赖 next-intl Provider 与站点参数：
 * 文案按构建期站点语言在下面两组里选（不进 messages：这里拿不到 Provider）；样式与 ErrorState 一致。不展示堆栈，只给 digest 便于客服排查。
 */
const TEXT = {
  "en-US": {
    title: "Something went wrong",
    body: "We couldn't load this page. Please try again.",
    reference: "Reference: ",
    retry: "Try again",
    home: "Go to homepage",
  },
  "zh-CN": {
    title: "页面出错了",
    body: "页面加载失败，请重试。",
    reference: "参考编号：",
    retry: "重试",
    home: "返回首页",
  },
} as const;

export default function GlobalError({ error, reset }: { error: Error & { digest?: string }; reset: () => void }) {
  const t = TEXT[DEFAULT_LOCALE] ?? TEXT["en-US"];
  return (
    <html lang={DEFAULT_LOCALE}>
      <body className="flex min-h-screen flex-col bg-surface-muted antialiased">
        <title>{t.title}</title>
        <main className="mx-auto w-full max-w-[1280px] flex-1 px-4 py-6 md:px-6 md:py-8">
          <div role="alert" className="rounded-lg border border-danger-600 p-6">
            <h1 className="text-lg font-semibold text-danger-600">{t.title}</h1>
            <p className="mt-2">{t.body}</p>
            {error.digest && (
              <p className="mt-2 text-sm text-ink-muted">
                {t.reference}
                {error.digest}
              </p>
            )}
            <div className="mt-4 flex flex-wrap gap-3">
              <button
                type="button"
                onClick={reset}
                className="inline-flex min-h-11 items-center justify-center rounded-full border-[1.5px] border-brand-600 bg-surface px-4 text-sm font-bold text-brand-600 transition-colors duration-150 hover:bg-brand-50"
              >
                {t.retry}
              </button>
              {/* 整页跳转：根布局已经出错，不走客户端路由 */}
              {/* eslint-disable-next-line @next/next/no-html-link-for-pages */}
              <a href="/" className="inline-flex min-h-11 items-center justify-center rounded-full px-4 text-sm font-bold text-brand-600 hover:bg-brand-50">
                {t.home}
              </a>
            </div>
          </div>
        </main>
      </body>
    </html>
  );
}
