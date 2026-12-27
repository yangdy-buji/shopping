import { useQueryClient } from "@tanstack/react-query";
import { Alert, Layout, Menu, Result, Segmented, Space, Spin } from "antd";
import { Button } from "../ui/async";
import type { MenuProps } from "antd";
import { ApiError, browserNavigation, canRedirectToPassportSignIn, redirectToPassportSignIn, setStaffAuthMode } from "@yuanyuan/api-client";
import { useEffect, useMemo, useState } from "react";
import { Navigate, Outlet, useLocation, useNavigate } from "react-router";
import { MENU, filterMenu, hasPermission, menuLocation, requiredPermission, withPassportPermissions, type MenuNode } from "../menu";
import { canCompact, compactMenu, readMenuMode, saveMenuMode, type MenuMode } from "../menuCompact";
import { adminApi } from "../api";
import { chatApi, PRESENCE_KEY, type ChatPresence } from "../pages/chat/chatApi";
import { ChatPresenceControl } from "../pages/chat/ChatPresenceControl";
import { PresenceControl } from "../pages/cs/PresenceControl";
import { ForbiddenPage } from "../pages/ResultPages";
import { isPassportMode, useAuthConfig, useStaffSession } from "../session";
import { t } from "../i18n";
import { BrandMark } from "./BrandMark";
import { RehearsalBanner } from "./RehearsalBanner";

type MenuItems = NonNullable<MenuProps["items"]>;

/**
 * 菜单数据转 AntD items：分组（group）展开时是带标题的 type: "group"；侧栏收起时只剩图标，分组标题换成分隔线（第一组前不加），
 * 组内各项平铺（变更 iteration-5 #802）。
 */
export function toItems(nodes: MenuNode[], collapsed = false): MenuItems {
  return nodes.flatMap((n, i): MenuItems => {
    if (n.group) {
      const children = toItems(n.children ?? [], collapsed);
      if (!collapsed) return [{ type: "group", key: n.key, label: n.label, children }];
      return i > 0 ? [{ type: "divider", key: `${n.key}-divider` }, ...children] : children;
    }
    return [{ key: n.path ?? n.key, icon: n.icon, label: n.label, children: n.children ? toItems(n.children, collapsed) : undefined }];
  });
}

/** 侧栏收起状态按浏览器记住（只记用户点按钮的选择，窄屏自动收起不记）；存储不可用时按展开处理。 */
export const SIDER_COLLAPSED_KEY = "admin.sider.collapsed";

function readCollapsed(): boolean {
  try {
    return localStorage.getItem(SIDER_COLLAPSED_KEY) === "1";
  } catch {
    return false;
  }
}

function saveCollapsed(collapsed: boolean) {
  try {
    localStorage.setItem(SIDER_COLLAPSED_KEY, collapsed ? "1" : "0");
  } catch {
    // 隐私模式等存储不可用：只在本次会话内生效
  }
}

export function AdminLayout() {
  const session = useStaffSession();
  const config = useAuthConfig();
  const navigate = useNavigate();
  const location = useLocation();
  const queryClient = useQueryClient();
  const [collapsed, setCollapsed] = useState(readCollapsed);
  const passport = isPassportMode(config.data);
  const consoleUrl = config.data?.consoleUrl;
  // 应急账号会话（Passport 不可用时才用）：会话到期等 401 回本地登录页，不跳 Passport。会话失效后 react-query 仍保留上次的数据
  const breakGlass = !!session.data?.breakGlass;
  // 应急会话的权限来自本地角色（system:account 等），两项按本地权限码；其他 PASSPORT 会话按 Passport 权限码（页面都是只读视图）
  const menu = useMemo(() => (passport && consoleUrl && !breakGlass ? withPassportPermissions(MENU) : MENU), [passport, consoleUrl, breakGlass]);
  // 精简版只换侧栏显示哪些项（变更 iteration-5 #1059）；下面的进页鉴权仍用完整的 menu
  const [menuMode, setMenuMode] = useState<MenuMode>(readMenuMode);
  const standardMenu = useMemo(() => filterMenu(menu, new Set(session.data?.permissions ?? [])), [menu, session.data?.permissions]);
  const switchable = useMemo(() => canCompact(standardMenu), [standardMenu]);
  const visibleMenu = useMemo(
    () => (switchable && menuMode === "compact" ? compactMenu(standardMenu) : standardMenu),
    [switchable, menuMode, standardMenu],
  );
  const items = useMemo(() => toItems(visibleMenu, collapsed), [visibleMenu, collapsed]);
  const here = useMemo(() => menuLocation(location.pathname, visibleMenu), [location.pathname, visibleMenu]);
  // 子菜单展开受控：进入页面（含详情页、书签直达）时展开其所在子菜单，用户手动展开 / 收起的保留
  const [openKeys, setOpenKeys] = useState<string[]>(here.openKeys);
  const [openedFor, setOpenedFor] = useState(here);
  if (openedFor !== here) {
    // 渲染中按新位置补展开（React 推荐的“随 props 调整 state”写法，不用 effect）
    setOpenedFor(here);
    if (!here.openKeys.every((k) => openKeys.includes(k))) setOpenKeys([...new Set([...openKeys, ...here.openKeys])]);
  }
  // 收起时子菜单是悬停弹出，单独记弹出状态，不动展开时的 openKeys
  const [popupKeys, setPopupKeys] = useState<string[]>([]);
  const unauthenticated = session.error instanceof ApiError && session.error.isUnauthenticated;
  const returnTo = location.pathname + location.search;
  useEffect(() => {
    if (breakGlass) setStaffAuthMode("LOCAL");
  }, [breakGlass, config.data]);
  // PASSPORT 模式未登录：直接跳 Passport 登录并带上深链；刚跳过一次仍未登录（防循环）时退回登录页
  const toPassport = unauthenticated && passport && !breakGlass && canRedirectToPassportSignIn();
  useEffect(() => {
    if (toPassport) redirectToPassportSignIn(returnTo);
  }, [toPassport, returnTo]);

  const permissions = session.data?.permissions ?? [];
  const canHandleCases = permissions.includes("cs:case") || permissions.includes("*");
  const canChat = permissions.includes("chat:agent") || permissions.includes("*");
  // 直接输入地址或从书签进入无权页面时显示 403，不渲染页面（否则接口 403 只表现为空表，变更 iteration-5 #770）
  const allowed = hasPermission(requiredPermission(location.pathname, menu), new Set(permissions));

  // 登录方式未取到前不判断（PASSPORT 模式的菜单与进页权限不同，避免先闪 403）
  if (session.isPending || (session.isSuccess && config.isPending)) {
    return <Spin size="large" fullscreen tip={t("加载中")} />;
  }
  if (unauthenticated) {
    if (config.isPending || toPassport) return <Spin size="large" fullscreen tip={t("加载中")} />;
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
    // 正在接待的先置离线：不让买家对着已登出的坐席等心跳超时（尽力而为，失败照常登出）
    const presence = queryClient.getQueryData<ChatPresence>(PRESENCE_KEY);
    if (presence?.status === "ONLINE" || presence?.status === "AWAY") {
      await chatApi.setPresence("OFFLINE").catch(() => undefined);
    }
    queryClient.removeQueries({ queryKey: PRESENCE_KEY });
    // 经 Passport 登录的会话：删本地会话后跳 Passport 结束会话（退出 Passport 登录态），再回到登录页
    if (session.data?.authMode === "PASSPORT") {
      const r = await adminApi.passportLogout().catch(() => undefined);
      queryClient.removeQueries({ queryKey: ["admin-session"] });
      if (r?.endSessionUrl) {
        browserNavigation.assign(r.endSessionUrl);
        return;
      }
      navigate("/login", { replace: true });
      return;
    }
    await adminApi.logout().catch(() => undefined);
    queryClient.removeQueries({ queryKey: ["admin-session"] });
    navigate("/login", { replace: true });
  };

  return (
    <Layout hasSider style={{ minHeight: "100vh" }}>
      <Layout.Sider
        breakpoint="lg"
        collapsible
        collapsed={collapsed}
        onCollapse={(next, type) => {
          // 宽屏时 Sider 挂载会按断点自动展开一次：用户上次选了收起的，不被覆盖
          if (type === "responsive" && !next && readCollapsed()) return;
          setCollapsed(next);
          if (type === "clickTrigger") saveCollapsed(next);
        }}
        theme="dark"
        width={232}
        style={{ position: "sticky", top: 0, height: "100vh", overflow: "auto" }}
      >
        <BrandMark collapsed={collapsed} />
        <Menu
          mode="inline"
          theme="dark"
          // 底部给固定的收起按钮（高 48）留位，否则滚到底最后一项被它盖住、点不到
          style={{ paddingBottom: 48 }}
          items={items}
          selectedKeys={here.selectedKey ? [here.selectedKey] : []}
          openKeys={collapsed ? popupKeys : openKeys}
          onOpenChange={(keys) => (collapsed ? setPopupKeys(keys) : setOpenKeys(keys))}
          onClick={({ key }) => key.startsWith("/") && navigate(key)}
        />
      </Layout.Sider>
      <Layout style={{ minWidth: 0 }}>
        <Layout.Header
          style={{
            position: "sticky",
            top: 0,
            zIndex: 10,
            background: "#fff",
            height: 56,
            lineHeight: "56px",
            paddingInline: 24,
            display: "flex",
            alignItems: "center",
            justifyContent: "space-between",
            borderBottom: "1px solid #EEF0F3",
          }}
        >
          <span>
            {switchable && (
              <Segmented<MenuMode>
                size="small"
                aria-label={t("菜单版本")}
                value={menuMode}
                options={[
                  { value: "compact", label: t("精简版") },
                  { value: "standard", label: t("标准版") },
                ]}
                onChange={(next) => {
                  setMenuMode(next);
                  saveMenuMode(next);
                }}
              />
            )}
          </span>
          <Space size={12} align="center">
            {canChat && <ChatPresenceControl />}
            {canHandleCases && <PresenceControl />}
            <span className={switchable ? "admin-staff-name admin-staff-name-narrow-hidden" : "admin-staff-name"}>{session.data?.displayName}</span>
            <Button size="small" onClick={() => navigate("/account/password")}>
              {t("修改密码")}</Button>
            <Button size="small" onClick={logout}>
              {t("退出")}</Button>
          </Space>
        </Layout.Header>
        <RehearsalBanner />
        {session.data?.breakGlass && (
          <Alert
            type="error"
            banner
            showIcon
            message={t("当前为应急账号登录：每次操作都会记审计，管理员已收到通知。处理完毕请立即退出。")}
          />
        )}
        <Layout.Content style={{ margin: 16, minWidth: 0 }}>
          {allowed ? <Outlet /> : <ForbiddenPage />}
        </Layout.Content>
      </Layout>
    </Layout>
  );
}
