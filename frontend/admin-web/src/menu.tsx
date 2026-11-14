import {
  AppstoreOutlined,
  DashboardOutlined,
  LayoutOutlined,
  SettingOutlined,
  ShoppingCartOutlined,
  HomeOutlined,
  CustomerServiceOutlined,
  AccountBookOutlined,
} from "@ant-design/icons";
import type { ReactNode } from "react";
import { t } from "./i18n";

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
  permission?: string;
  children?: MenuNode[];
}

export const MENU: MenuNode[] = [
  { key: "dashboard", label: t("工作台"), icon: <DashboardOutlined />, path: "/" },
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
 * 不在菜单里的路径（工作台、修改密码、403）返回 undefined，不拦（变更 iteration-5 #770）。
 */
export function requiredPermission(pathname: string): string | undefined {
  let best: MenuNode | undefined;
  const walk = (nodes: MenuNode[]) => {
    for (const n of nodes) {
      if (n.children) walk(n.children);
      if (!n.path || n.path === "/") continue;
      if ((pathname === n.path || pathname.startsWith(n.path + "/")) && (!best || n.path.length > best.path!.length)) best = n;
    }
  };
  walk(MENU);
  return best?.permission;
}

