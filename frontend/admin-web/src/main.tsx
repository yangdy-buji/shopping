import { QueryClientProvider } from "@tanstack/react-query";
import { App as AntApp, ConfigProvider } from "antd";
import { StrictMode } from "react";
import { createRoot } from "react-dom/client";
import { RouterProvider } from "react-router";
import i18n, { t } from "./i18n";
import { antdLocale } from "./i18n/antd";
import { createAdminQueryClient, QueryErrorNotifier } from "./queryClient";
import { router } from "./router";
import { adminTheme } from "./theme";
import "./global.css";

// 品牌名到 /auth/config 取到后由 BrandMark 补上
document.title = t("管理后台");

const queryClient = createAdminQueryClient();

createRoot(document.getElementById("root")!).render(
  <StrictMode>
    <ConfigProvider locale={antdLocale(i18n.language)} theme={adminTheme} componentSize="middle">
      <AntApp>
        <QueryClientProvider client={queryClient}>
          <QueryErrorNotifier />
          <RouterProvider router={router} />
        </QueryClientProvider>
      </AntApp>
    </ConfigProvider>
  </StrictMode>,
);
