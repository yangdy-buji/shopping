import {
  AppstoreOutlined,
  DashboardOutlined,
  LayoutOutlined,
  SettingOutlined,
  ShoppingCartOutlined,
  HomeOutlined,
  CustomerServiceOutlined,
  AccountBookOutlined,
  ApiOutlined,
  DeploymentUnitOutlined,
  BulbOutlined,
  InboxOutlined,
  GlobalOutlined,
} from "@ant-design/icons";
import type { ReactNode } from "react";
import { t } from "./i18n";
import { passportMembersPath, passportRolesPath } from "./session";

/**
 * 管理后台菜单（按员工权限点过滤；页面清单见 02-角色与交互/02-管理后台（一期））。
 * permission 为空表示登录即可见；权限点 code 与后端 user.api.Permissions 一致（"*" 为全部），多个用 | 分隔表示持有其一即可。
 * 前端只用于隐藏菜单，接口仍由后端鉴权（默认拒绝）。
 */
export interface MenuNode {
  key: string;
  label: string;
  icon?: ReactNode;
  path?: string;
  /** 外链（新标签页打开）：PASSPORT 模式下的员工账号与角色指向 Passport 控制台。 */
  href?: string;
  /** 外链项对应的站内页面（直接打开该地址时按本项的 permission 判断能否进页，见 requiredPermission）。 */
  route?: string;
  permission?: string;
  children?: MenuNode[];
}

export const MENU: MenuNode[] = [
  { key: "dashboard", label: t("工作台"), icon: <DashboardOutlined />, path: "/" },
  // 平台 SPI 计划 N2（变更 platform-spi #520–#539）：AI 准备好的动作等人批准，已自动生效的可撤销
  { key: "agent-inbox", label: t("待我处理"), icon: <InboxOutlined />, path: "/agent/inbox", permission: "agent:inbox" },
  {
    key: "product",
    label: t("商品"),
    icon: <AppstoreOutlined />,
    children: [
      { key: "category", label: t("类目与属性"), path: "/categories", permission: "product:category" },
      { key: "offers", label: t("商品管理"), path: "/offers", permission: "product:offer" },
      { key: "prices", label: t("价格管理"), path: "/prices", permission: "product:price" },
      { key: "product-reviews", label: t("商品审核"), path: "/product-reviews", permission: "product:review" },
      { key: "recalls", label: t("召回单"), path: "/recalls", permission: "product:review" },
      { key: "customer-reviews", label: t("评价管理"), path: "/customer-reviews", permission: "review:moderate|review:reply" },
      { key: "listing-submissions", label: t("发品提交记录"), path: "/listing/submissions", permission: "listing:submission|product:review" },
      { key: "inventory", label: t("库存调整"), path: "/inventory", permission: "inventory:adjust" },
      { key: "listing-inspection", label: t("商品巡检"), path: "/listing/inspection", permission: "listing:submission|product:review|listing:inspection" },
      { key: "listing-rules", label: t("合规规则库"), path: "/listing/rules", permission: "listing:rules" },
      { key: "tags", label: t("标签与扩展属性"), path: "/tags", permission: "ext:definition|ext:tag" },
    ],
  },
  {
    key: "warehouse",
    label: t("库存与仓储"),
    icon: <HomeOutlined />,
    children: [
      { key: "warehouses", label: t("仓库管理"), path: "/warehouses", permission: "inventory:warehouse" },
      { key: "sourcing-rules", label: t("选仓规则"), path: "/sourcing-rules", permission: "inventory:warehouse" },
    ],
  },
  {
    key: "merch",
    label: t("营销与导购"),
    icon: <LayoutOutlined />,
    children: [
      { key: "cms-home", label: t("首页配置"), path: "/cms/home", permission: "cms:home" },
      { key: "search-ops", label: t("搜索运营"), path: "/search-ops", permission: "search:ops" },
      { key: "promotions", label: t("营销活动与券"), path: "/promotion", permission: "promotion:manage" },
      { key: "help-pages", label: t("帮助中心与政策页"), path: "/cms/help", permission: "cms:page" },
      { key: "notify-templates", label: t("通知模板"), path: "/notification/templates", permission: "notification:template" },
      { key: "notify-send-log", label: t("发送日志"), path: "/notification/send-log", permission: "notification:log" },
      { key: "consent-config", label: t("同意层"), path: "/privacy/consent-config", permission: "privacy:handle" },
      // 平台 SPI 计划 K3（变更 platform-spi #420–#439）：流量分析报表与短链
      { key: "traffic", label: t("流量分析"), path: "/analytics/traffic", permission: "analytics:read" },
      { key: "short-links", label: t("短链"), path: "/analytics/short-links", permission: "analytics:link" },
      // 平台 SPI 计划 G1（变更 platform-spi #700–#719）：公共素材库（来源与授权范围）与内容红线检查
      { key: "agent-assets", label: t("素材库"), path: "/agent/assets", permission: "agent:asset" },
      // 平台 SPI 计划 G2（变更 platform-spi #710–#729）：社媒帖子（AI 生成、编辑、审核、排期）、社媒账号、引流活动
      { key: "growth-posts", label: t("社媒帖子"), path: "/growth/posts", permission: "growth:read" },
      // G4（platform-spi #763，用户 2026-11-21 同意进菜单；主页链接按账号进入 /growth/accounts/:id/bio，不进菜单）
      { key: "growth-performance", label: t("帖子效果"), path: "/growth/posts/performance", permission: "growth:read" },
      { key: "growth-accounts", label: t("社媒账号"), path: "/growth/accounts", permission: "growth:read" },
      { key: "growth-campaigns", label: t("引流活动"), path: "/growth/campaigns", permission: "growth:read" },
    ],
  },
  {
    // B2B 贸易站步 2（商机）：业务员看自己负责的与未分派的，主管看全部；分派规则只给主管。
    // 步 1（目录与发布，B2B T7）：展示内容与类目 b2b:listing，知识库 b2b:listing 只读 / b2b:kb 可写，站点发布与回滚 b2b:publish
    key: "b2b",
    label: t("B2B 贸易"),
    icon: <GlobalOutlined />,
    children: [
      { key: "b2b-opportunities", label: t("商机"), path: "/b2b/opportunities", permission: "b2b:opportunity|b2b:opportunity-lead" },
      // 采购商（波 E）：与商机同口径，业务员只看自己可见商机涉及的公司
      { key: "b2b-company", label: t("采购商"), path: "/b2b/companies", permission: "b2b:opportunity|b2b:opportunity-lead" },
      { key: "b2b-listings", label: t("展示商品"), path: "/b2b/listings", permission: "b2b:listing" },
      { key: "b2b-category", label: t("展示类目"), path: "/b2b/categories", permission: "b2b:listing" },
      { key: "b2b-kb", label: t("知识库"), path: "/b2b/kb", permission: "b2b:listing|b2b:kb" },
      { key: "b2b-publish", label: t("站点发布"), path: "/b2b/publish", permission: "b2b:publish" },
      { key: "b2b-redirects", label: t("站点跳转"), path: "/b2b/publish/redirects", permission: "b2b:publish" },
      { key: "b2b-assign-rules", label: t("分派规则"), path: "/b2b/assign-rules", permission: "b2b:opportunity-lead" },
      { key: "b2b-reports", label: t("B2B 报表"), path: "/b2b/reports", permission: "b2b:opportunity-lead" },
      // 步 3 在线聊天（B2B T12）
      { key: "chat-desk", label: t("在线接待"), path: "/chat/desk", permission: "chat:agent|chat:manage" },
      { key: "chat-settings", label: t("聊天设置"), path: "/chat/settings", permission: "chat:manage" },
    ],
  },
  {
    key: "trade",
    label: t("交易"),
    icon: <ShoppingCartOutlined />,
    children: [
      { key: "orders", label: t("订单查询"), path: "/orders", permission: "trade:order:read" },
      { key: "shipping-center", label: t("发货中心"), path: "/fulfillment/shipping", permission: "fulfillment:ship" },
      { key: "freight-templates", label: t("运费模板"), path: "/fulfillment/freight-templates", permission: "fulfillment:setting" },
      { key: "shipping-settings", label: t("物流与发货设置"), path: "/fulfillment/settings", permission: "fulfillment:setting" },
      { key: "voucher-desk", label: t("核销台"), path: "/fulfillment/vouchers", permission: "fulfillment:voucher:redeem" },
      { key: "credential-pool", label: t("凭证池"), path: "/fulfillment/credentials", permission: "fulfillment:credential" },
      { key: "stores", label: t("门店管理"), path: "/merchant/stores", permission: "merchant:store" },
      { key: "service-providers", label: t("服务商管理"), path: "/fulfillment/service-providers", permission: "fulfillment:service:provider" },
      { key: "service-catalog", label: t("服务商品配置"), path: "/fulfillment/service-catalog", permission: "product:offer" },
      { key: "work-orders", label: t("服务工单"), path: "/fulfillment/work-orders", permission: "fulfillment:service:dispatch" },
      { key: "technician", label: t("技师工单"), path: "/fulfillment/technician", permission: "fulfillment:service:technician" },
    ],
  },
  {
    // 平台 SPI 计划 S4 人工采购单（变更 platform-spi #350–#369）；S8 追加看板、工单、选品、绑定、供应商、映射与健康（#390–#399）：
    // 只读页 supply:read（维护按钮另按 supply:manage、处理按钮按 supply:operate 显示），人工采购单 supply:operate
    key: "supply",
    label: t("供应链"),
    icon: <DeploymentUnitOutlined />,
    children: [
      { key: "supply-purchase-orders", label: t("采购单看板"), path: "/supply/purchase-orders", permission: "supply:read" },
      { key: "supply-exceptions", label: t("异常工单"), path: "/supply/exceptions", permission: "supply:read" },
      { key: "supply-manual-orders", label: t("人工采购单"), path: "/supply/manual-orders", permission: "supply:operate" },
      { key: "supply-catalog", label: t("货源选品"), path: "/supply/catalog", permission: "supply:read" },
      { key: "supply-bindings", label: t("商品绑定"), path: "/supply/bindings", permission: "supply:read" },
      { key: "supply-suppliers", label: t("供应商与连接"), path: "/supply/suppliers", permission: "supply:read" },
      { key: "supply-carrier-mappings", label: t("承运商映射"), path: "/supply/carrier-mappings", permission: "supply:read" },
      { key: "supply-health", label: t("连接健康"), path: "/supply/health", permission: "supply:read" },
      { key: "supply-claims", label: t("供应商索赔"), path: "/supply/claims", permission: "supply:operate" },
      { key: "supply-wallet-recon", label: t("资金对账"), path: "/supply/wallet-recon", permission: "supply:finance" },
    ],
  },
  {
    // 平台 SPI 计划 X1（变更 platform-spi #614）；X3 在本组追加推荐列表
    key: "selection",
    label: t("智能选品"),
    icon: <BulbOutlined />,
    children: [
      // 候选详情 /selection/candidates/:id 由今日推荐进入（不进菜单）
      { key: "selection-today", label: t("今日推荐"), path: "/selection/today", permission: "selection:read" },
      { key: "trend-sources", label: t("热度来源"), path: "/selection/sources", permission: "selection:read" },
      // X4（platform-spi #672，用户 2026-11-20 同意进菜单）
      { key: "selection-reviews", label: t("上架复盘"), path: "/selection/reviews", permission: "selection:read" },
      { key: "selection-ai-stats", label: t("AI 采纳率与命中率"), path: "/selection/ai-stats", permission: "selection:read" },
    ],
  },
  {
    key: "cs",
    label: t("客服"),
    icon: <CustomerServiceOutlined />,
    children: [
      { key: "aftersales", label: t("售后处理"), path: "/aftersales", permission: "aftersale:handle|aftersale:inspect" },
      { key: "cases", label: t("客服队列"), path: "/cs/cases", permission: "cs:case" },
      { key: "compensations", label: t("赔付单"), path: "/cs/compensations", permission: "cs:compensation" },
      { key: "complaints", label: t("投诉与举报"), path: "/cs/complaints", permission: "cs:complaint|cs:ip_notice" },
      { key: "cs-settings", label: t("队列与时限"), path: "/cs/settings", permission: "cs:settings" },
    ],
  },
  {
    key: "finance-risk",
    label: t("资金与风控"),
    icon: <AccountBookOutlined />,
    children: [
      { key: "ledger", label: t("账本查询"), path: "/settlement/ledger", permission: "settlement:read" },
      { key: "finance-reports", label: t("财务报表"), path: "/settlement/reports", permission: "settlement:read" },
      { key: "reconciliation", label: t("每日对账"), path: "/settlement/reconciliation", permission: "settlement:read" },
      { key: "payment-ops", label: t("支付与退款"), path: "/payment/ops", permission: "payment:read" },
      { key: "payment-reconcile", label: t("渠道对账"), path: "/payment/reconcile", permission: "payment:read" },
      { key: "disputes", label: t("拒付"), path: "/payment/disputes", permission: "payment:dispute" },
      { key: "refund-exceptions", label: t("退款异常"), path: "/payment/refund-exceptions", permission: "payment:refund:exception" },
      { key: "buyers", label: t("买家账号"), path: "/buyers", permission: "user:read" },
      { key: "risk-control", label: t("用户与风控"), path: "/risk", permission: "risk:manage" },
      { key: "tax-config", label: t("税务配置"), path: "/settlement/tax", permission: "tax:config" },
    ],
  },
  {
    key: "platform",
    label: t("平台配置"),
    icon: <ApiOutlined />,
    children: [
      // 平台 SPI 计划 R6（变更 platform-spi #270–#279）：包状态与启停、业务身份树与合并后的配置
      { key: "extensions", label: t("扩展与接入"), path: "/platform/extensions", permission: "spi:read" },
      // 平台 SPI 计划 N2：动作 × 业务身份的级别、限额、影子模式与总开关
      { key: "automation", label: t("自动化级别"), path: "/platform/automation", permission: "agent:policy" },
      // 变更 5-#795：AI 花费只读（AI 配置的管理员，或看经营指标的运营、财务）
      { key: "ai-usage", label: t("AI 花费"), path: "/platform/ai-usage", permission: "agent:policy|report:dashboard" },
    ],
  },
  {
    key: "system",
    label: t("系统设置"),
    icon: <SettingOutlined />,
    children: [
      { key: "accounts", label: t("员工账号"), path: "/system/accounts", permission: "system:account" },
      { key: "roles", label: t("角色与权限"), path: "/system/roles", permission: "system:role" },
      { key: "audit", label: t("审计日志"), path: "/system/audit", permission: "system:audit" },
      { key: "config", label: t("参数与功能开关"), path: "/system/config", permission: "system:config" },
      { key: "open-api-keys", label: t("发品协议 API Key"), path: "/system/open-api-keys", permission: "open:manage" },
      { key: "skill-releases", label: t("发品技能包"), path: "/system/skill-releases", permission: "listing:skill:release" },
      { key: "privacy", label: t("隐私与同意"), path: "/privacy", permission: "privacy:handle" },
      { key: "jobs", label: t("定时任务"), path: "/system/jobs", permission: "system:job" },
      { key: "flows", label: t("交易流程查看"), path: "/system/flows", permission: "system:config" },
    ],
  },
];

/**
 * PASSPORT 模式（变更 5-#785）：员工账号与角色在 Passport 管理，两项改为外链到 Passport 控制台的应用成员与角色页，
 * 权限码随之改为 Passport 侧的 passport:members:manage / passport:roles:manage（来自 Passport 授权，不在本地权限点目录）。
 */
export function withPassportConsole(nodes: MenuNode[], consoleUrl: string, appKey?: string | null): MenuNode[] {
  const base = consoleUrl.replace(/\/+$/, "");
  const external: Record<string, Pick<MenuNode, "href" | "permission">> = {
    accounts: { href: base + passportMembersPath(appKey), permission: "passport:members:manage" },
    roles: { href: base + passportRolesPath(appKey), permission: "passport:roles:manage" },
  };
  return nodes.map((n) => {
    if (n.children) return { ...n, children: withPassportConsole(n.children, consoleUrl, appKey) };
    const link = external[n.key];
    // 站内的 /system/accounts、/system/roles 仍可直接打开（书签），显示“已迁到 Passport 管理”，按 Passport 权限码放行
    return link ? { key: n.key, label: n.label, icon: n.icon, route: n.path, ...link } : n;
  });
}

/** 按权限点过滤菜单；子菜单全部不可见时隐藏父菜单。 */
export function filterMenu(nodes: MenuNode[], permissions: ReadonlySet<string>): MenuNode[] {
  return nodes.flatMap((node) => {
    if (!hasPermission(node.permission, permissions)) return [];
    if (!node.children) return [node];
    const children = filterMenu(node.children, permissions);
    return children.length ? [{ ...node, children }] : [];
  });
}

/** 持有 permission（"a|b" 持有其一即可；"*" 为全部）。 */
export function hasPermission(permission: string | undefined, permissions: ReadonlySet<string>): boolean {
  return !permission || permissions.has("*") || permission.split("|").some((p) => permissions.has(p));
}

/**
 * 当前路径需要的权限点：取菜单里与路径相同或为其前缀（按 / 分段）的最长一项，详情页（/recalls/R1、/cs/cases/CS1）随列表页；
 * 不在菜单里的路径（工作台、修改密码、403）返回 undefined，不拦（变更 iteration-5 #770）。menu 缺省为 MENU；PASSPORT 模式传
 * withPassportConsole 之后的菜单（外链项按其 route 匹配）。
 */
export function requiredPermission(pathname: string, menu: MenuNode[] = MENU): string | undefined {
  let best: { path: string; permission?: string } | undefined;
  const walk = (nodes: MenuNode[]) => {
    for (const n of nodes) {
      if (n.children) walk(n.children);
      const path = n.path ?? n.route;
      if (!path || path === "/") continue;
      if ((pathname === path || pathname.startsWith(path + "/")) && (!best || path.length > best.path.length)) best = { path, permission: n.permission };
    }
  };
  walk(menu);
  return best?.permission;
}
