import { QueryClientProvider } from "@tanstack/react-query";
import { App as AntApp, ConfigProvider } from "antd";
import { StrictMode } from "react";
import { createRoot } from "react-dom/client";
import { RouterProvider } from "react-router";
import i18n, { t } from "./i18n";
import { antdLocale } from "./i18n/antd";
import { createSellerQueryClient, QueryErrorNotifier } from "./queryClient";
import { router } from "./router";
import "./global.css";

document.title = t("商家后台");

const queryClient = createSellerQueryClient();

createRoot(document.getElementById("root")!).render(
  <StrictMode>
    <ConfigProvider
      locale={antdLocale(i18n.language)}
      theme={{ cssVar: { key: "shop-seller" }, token: { colorPrimary: "#0B7A73", colorLink: "#0B7A73", colorInfo: "#0B7A73", colorPrimaryBg: "#E8F5F3", colorPrimaryBgHover: "#D5ECE8", colorInfoBg: "#E8F5F3", colorInfoBorder: "#A9D8D2", colorBgLayout: "#F5F6F8", borderRadius: 8 } }}
    >
      <AntApp>
        <QueryClientProvider client={queryClient}>
          <QueryErrorNotifier />
          <RouterProvider router={router} />
        </QueryClientProvider>
      </AntApp>
    </ConfigProvider>
  </StrictMode>,
);
