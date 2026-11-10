"use client";

import { ApiError } from "@yuanyuan/api-client";
import { Button } from "./button";
import { useTranslations } from "next-intl";

/**
 * 错误与加载状态规范（frontend/README.md）：
 * - 加载：路由级用骨架屏（PageSkeleton），按钮提交用 Button loading；不用全屏遮罩
 * - 空数据：EmptyState，给出下一步操作
 * - 错误：ErrorState，展示后端 message（已是面向用户的英文文案）与 traceId；可重试的给重试按钮
 */
export function PageSkeleton() {
  const t = useTranslations("ui.states");
  return (
    <div role="status" aria-label={t("loading")} className="animate-pulse space-y-4">
      <div className="h-8 w-1/3 rounded bg-surface-muted" />
      <div className="h-4 w-2/3 rounded bg-surface-muted" />
      <div className="h-4 w-1/2 rounded bg-surface-muted" />
    </div>
  );
}

export function EmptyState({
  title,
  description,
  action,
}: {
  title: string;
  description?: string;
  action?: { label: string; href: string };
}) {
  return (
    <div className="rounded-lg border border-line p-8 text-center">
      <h2 className="text-lg font-semibold">{title}</h2>
      {description && <p className="mt-2 text-ink-muted">{description}</p>}
      {action && (
        <Button asChild variant="secondary" className="mt-4">
          <a href={action.href}>{action.label}</a>
        </Button>
      )}
    </div>
  );
}

export function ErrorState({ error, onRetry }: { error: unknown; onRetry?: () => void }) {
  const tg = useTranslations("common");
  const t = useTranslations("ui.states");
  const apiError = error instanceof ApiError ? error : undefined;
  const message = apiError?.message ?? tg("genericError");
  return (
    <div role="alert" className="rounded-lg border border-danger-600 p-6">
      <h2 className="text-lg font-semibold text-danger-600">{t("weCouldntLoadThisPage")}</h2>
      <p className="mt-2">{message}</p>
      {apiError?.traceId && <p className="mt-2 text-sm text-ink-muted">{t("reference", { traceId: apiError.traceId })}</p>}
      {onRetry && (
        <Button variant="secondary" className="mt-4" onClick={onRetry}>{t("tryAgain")}</Button>
      )}
    </div>
  );
}
