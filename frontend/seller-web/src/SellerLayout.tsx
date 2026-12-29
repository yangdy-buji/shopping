import { useQueryClient } from "@tanstack/react-query";
import { ApiError } from "@yuanyuan/api-client";
import { Alert, Flex, Layout, Menu, Result, Spin } from "antd";
import { Link, Navigate, Outlet, useLocation } from "react-router";
import { sellerApi } from "./api";
import i18n, { switchLocale, t } from "./i18n";
import { PERM, useSession } from "./session";
import { Button } from "./ui/async";

const MENU: { path: string; label: string; need?: string; china?: boolean }[] = [
  { path: "/", label: t("首页") },
  { path: "/products", label: t("商品管理"), need: PERM.PRODUCT },
  { path: "/deliveries", label: t("发货"), need: PERM.ORDER_SHIP },
  { path: "/orders", label: t("订单"), need: PERM.ORDER_READ },
  { path: "/aftersales", label: t("售后"), need: PERM.AFTERSALE },
  { path: "/settlement", label: t("货款与账单"), need: PERM.SETTLEMENT },
  { path: "/invoices", label: t("开票"), need: PERM.SETTLEMENT, china: true },
  { path: "/shipping", label: t("发货设置"), need: PERM.ORDER_SHIP },
  { path: "/staff", label: t("员工"), need: PERM.STAFF },
  { path: "/profile", label: t("店铺资料"), need: PERM.PROFILE },
];

export function LocaleSwitch() {
  const chinese = i18n.language === "zh-CN";
  return (
    <Button type="text" onClick={() => switchLocale(chinese ? "en-US" : "zh-CN")}>
      {chinese ? "English" : t("中文")}
    </Button>
  );
}

export function SellerLayout() {
  const session = useSession();
  const client = useQueryClient();
  const { pathname, search } = useLocation();
  if (session.isPending) return <Spin fullscreen />;
  if (session.error instanceof ApiError && session.error.status === 401) {
    return <Navigate to="/login" replace state={{ from: pathname + search }} />;
  }
  if (!session.data) {
    return <Result status="warning" title={t("暂时打不开，请稍后重试")} extra={<Button onClick={() => session.refetch()}>{t("重试")}</Button>} />;
  }
  const me = session.data;
  const items = MENU.filter((m) => (!m.need || me.permissions?.includes(m.need)) && (!m.china || me.siteCountry === "CN"));
  const active = items.filter((m) => m.path !== "/" && pathname.startsWith(m.path)).at(-1)?.path ?? "/";
  return (
    <Layout style={{ minHeight: "100vh" }}>
      <Layout.Sider theme="light" breakpoint="lg" collapsedWidth={0} width={200} zeroWidthTriggerStyle={{ top: 12 }}>
        <div style={{ padding: "20px 24px 12px", fontWeight: 600, fontSize: 16 }}>{t("商家后台")}</div>
        <Menu mode="inline" selectedKeys={[active]} items={items.map((m) => ({ key: m.path, label: <Link to={m.path}>{m.label}</Link> }))} />
      </Layout.Sider>
      <Layout>
        <Layout.Header style={{ background: "#fff", padding: "0 24px" }}>
          <Flex justify="end" align="center" gap={12} style={{ height: "100%" }}>
            <span style={{ marginInlineEnd: "auto", paddingInlineStart: 32, overflow: "hidden", textOverflow: "ellipsis", whiteSpace: "nowrap" }}>{me.sellerName}</span>
            <LocaleSwitch />
            <span className="muted staff-name">{me.name}</span>
            <Button
              onClick={async () => {
                await sellerApi.logout();
                client.clear();
                window.location.assign("/login");
              }}
            >
              {t("退出")}
            </Button>
          </Flex>
        </Layout.Header>
        <Layout.Content style={{ padding: 24 }}>
          {me.sellerStatus === "SUSPENDED" && (
            <Alert type="warning" showIcon style={{ marginBottom: 16 }} title={t("店铺已被平台暂停，商品已全部下架")} description={t("已有的订单和售后请照常处理。恢复经营请联系平台。")} />
          )}
          <Outlet />
        </Layout.Content>
      </Layout>
    </Layout>
  );
}
