import { QueryClient, QueryClientProvider } from "@tanstack/react-query";
import { App as AntApp, ConfigProvider } from "antd";
import { StrictMode } from "react";
import { createRoot } from "react-dom/client";
import { RouterProvider } from "react-router";
import { ApiError } from "@yuanyuan/api-client";
import i18n, { t } from "./i18n";
import { antdLocale } from "./i18n/antd";
import { router } from "./router";
import { adminTheme } from "./theme";
import "./global.css";

document.title = `VS Mall · ${t("管理后台")}`;

const queryClient = new QueryClient({
  defaultOptions: {
    queries: {
      staleTime: 30_000,
      // 4xx 不重试（业务错误重试无意义），网络错误与 5xx 重试 1 次
      retry: (count, error) => !(error instanceof ApiError && error.status >= 400 && error.status < 500) && count < 1,
    },
  },
});

createRoot(document.getElementById("root")!).render(
  <StrictMode>
    <ConfigProvider locale={antdLocale(i18n.language)} theme={adminTheme} componentSize="middle">
      <AntApp>
        <QueryClientProvider client={queryClient}>
          <RouterProvider router={router} />
        </QueryClientProvider>
      </AntApp>
    </ConfigProvider>
  </StrictMode>,
);
