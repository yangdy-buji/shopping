import { Layout, Menu, Result, Spin, Typography } from "antd";
import type { MenuProps } from "antd";
import { ApiError } from "@yuanyuan/api-client";
import { useMemo } from "react";
import { Navigate, Outlet, useLocation, useNavigate } from "react-router";
import { MENU, filterMenu, type MenuNode } from "../menu";
import { useStaffSession } from "../session";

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
  const items = useMemo(
    () => toItems(filterMenu(MENU, new Set(session.data?.permissions ?? []))),
    [session.data?.permissions],
  );

  if (session.isPending) {
    return <Spin size="large" fullscreen tip="加载中" />;
  }
  if (session.error instanceof ApiError && session.error.isUnauthenticated) {
    return <Navigate to="/login" replace state={{ from: location.pathname }} />;
  }
  if (session.isError && !(session.error instanceof ApiError && session.error.status === 404)) {
    const err = session.error as ApiError;
    return <Result status="error" title="加载失败" subTitle={`${err.message}${err.traceId ? `（追踪号 ${err.traceId}）` : ""}`} />;
  }

  return (
    <Layout style={{ minHeight: "100vh" }}>
      <Layout.Sider breakpoint="lg" collapsible theme="light">
        <Typography.Title level={5} style={{ padding: 16, margin: 0 }}>
          管理后台
        </Typography.Title>
        <Menu mode="inline" items={items} selectedKeys={[location.pathname]} onClick={({ key }) => navigate(key)} />
      </Layout.Sider>
      <Layout>
        <Layout.Header style={{ background: "#fff", paddingInline: 24 }}>
          {session.data?.displayName ?? "未登录（后端会话接口迭代 1 提供）"}
        </Layout.Header>
        <Layout.Content style={{ margin: 24 }}>
          <Outlet />
        </Layout.Content>
      </Layout>
    </Layout>
  );
}
