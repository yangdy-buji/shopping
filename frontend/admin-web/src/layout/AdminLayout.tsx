import { useQueryClient } from "@tanstack/react-query";
import { Button, Layout, Menu, Result, Space, Spin } from "antd";
import type { MenuProps } from "antd";
import { ApiError } from "@yuanyuan/api-client";
import { useMemo, useState } from "react";
import { Navigate, Outlet, useLocation, useNavigate } from "react-router";
import { MENU, filterMenu, hasPermission, requiredPermission, type MenuNode } from "../menu";
import { adminApi } from "../api";
import { PresenceControl } from "../pages/cs/PresenceControl";
import { ForbiddenPage } from "../pages/ResultPages";
import { useStaffSession } from "../session";
import { t } from "../i18n";
import { BrandMark } from "./BrandMark";

function toItems(nodes: MenuNode[]): MenuProps["items"] {
  return nodes.map((n) => ({
    key: n.path ?? n.key,
    icon: n.icon,
    label: n.label,
    children: n.children ? toItems(n.children) : undefined,
  }));
}

export function AdminLayout() {
  const session = useStaffSession();
  const navigate = useNavigate();
  const location = useLocation();
  const queryClient = useQueryClient();
  const [collapsed, setCollapsed] = useState(false);
  const items = useMemo(
    () => toItems(filterMenu(MENU, new Set(session.data?.permissions ?? []))),
    [session.data?.permissions],
  );

  const permissions = session.data?.permissions ?? [];
  const canHandleCases = permissions.includes("cs:case") || permissions.includes("*");
  // 直接输入地址或从书签进入无权页面时显示 403，不渲染页面（否则接口 403 只表现为空表，变更 iteration-5 #770）
  const allowed = hasPermission(requiredPermission(location.pathname), new Set(permissions));

  if (session.isPending) {
    return <Spin size="large" fullscreen tip={t("加载中")} />;
  }
  if (session.error instanceof ApiError && session.error.isUnauthenticated) {
    // 带上查询串：邮件里的深链（如 /payment/ops?status=FAILED&keyword=RF…，UAT E24）登录后仍回到筛好的列表
    return <Navigate to="/login" replace state={{ from: location.pathname + location.search }} />;
  }
  if (session.isError) {
    const err = session.error as ApiError;
    return <Result status="error" title={t("加载失败")} subTitle={`${err.message}${err.traceId ? t("（追踪号 {{traceId}}）", { traceId: err.traceId }) : ""}`} />;
  }

  if (session.data?.mustChangePassword && location.pathname !== "/account/password") {
    return <Navigate to="/account/password" replace />;
  }

  const logout = async () => {
    await adminApi.logout().catch(() => undefined);
    queryClient.removeQueries({ queryKey: ["admin-session"] });
    navigate("/login", { replace: true });
  };

  return (
    <Layout style={{ minHeight: "100vh" }}>
      <Layout.Sider breakpoint="lg" collapsible collapsed={collapsed} onCollapse={setCollapsed} theme="dark" width={232}>
        <BrandMark collapsed={collapsed} />
        <Menu mode="inline" theme="dark" items={items} selectedKeys={[location.pathname]} onClick={({ key }) => navigate(key)} />
      </Layout.Sider>
      <Layout>
        <Layout.Header style={{ background: "#fff", paddingInline: 24 }}>
          <Space style={{ float: "right" }}>
            {canHandleCases && <PresenceControl />}
            <span>{session.data?.displayName}</span>
            <Button size="small" onClick={() => navigate("/account/password")}>
              {t("修改密码")}</Button>
            <Button size="small" onClick={logout}>
              {t("退出")}</Button>
          </Space>
        </Layout.Header>
        <Layout.Content style={{ margin: 24 }}>
          {allowed ? <Outlet /> : <ForbiddenPage />}
        </Layout.Content>
      </Layout>
    </Layout>
  );
}
