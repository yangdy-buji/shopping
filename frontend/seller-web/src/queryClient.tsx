import { QueryClient, useQueryClient, type Query } from "@tanstack/react-query";
import { ApiError, errorMessage } from "@yuanyuan/api-client";
import { App } from "antd";
import { useEffect } from "react";
import { t } from "./i18n";

/**
 * 商家后台的数据层（main.tsx 与测试共用）。4xx 不重试（业务错误重试无意义），网络错误与 5xx 重试 1 次；测试传 retry: false。
 */
export function createSellerQueryClient(options: { retry?: boolean } = {}) {
  return new QueryClient({
    defaultOptions: {
      queries: {
        staleTime: 30_000,
        retry:
          options.retry === false
            ? false
            : (count, error) => !(error instanceof ApiError && error.status >= 400 && error.status < 500) && count < 1,
      },
    },
  });
}

/**
 * 查询失败时是否在全局提示（全局 review，变更 iteration-5 #859）：页面自己显示错误的查询标 meta.silentError；
 * 401 由会话跳转处理、403 由无权限页处理，不提示；没有页面在用的（已卸载）不提示。
 */
export function shouldNotifyQueryError(query: Query, error: unknown): boolean {
  if (query.meta?.silentError) return false;
  if (error instanceof ApiError && (error.status === 401 || error.status === 403)) return false;
  return query.getObserversCount() > 0;
}

/**
 * 查询失败的全局提示：原先约百个页面查询失败只显示空表，看不出是没数据还是没取到。同一文案只显示一条（后端整体不可用时不刷屏）。
 * 放在 antd App 与 QueryClientProvider 之内（用 App 的 message，跟随主题与语言）。
 */
export function QueryErrorNotifier() {
  const client = useQueryClient();
  const { message } = App.useApp();
  useEffect(
    () =>
      client.getQueryCache().subscribe((event) => {
        if (event.type !== "updated" || event.action.type !== "error") return;
        const error = event.action.error;
        if (!shouldNotifyQueryError(event.query, error)) return;
        const text = errorMessage(error, t("加载失败"));
        message.error({ content: text, key: `query-error:${text}` });
      }),
    [client, message],
  );
  return null;
}
