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
  { key: "dashboard", label: "工作台", icon: <DashboardOutlined />, path: "/" },
  {
    key: "product",
    label: "商品",
    icon: <AppstoreOutlined />,
    children: [
      { key: "category", label: "类目与属性", path: "/categories", permission: "product:category" },
      { key: "offers", label: "商品管理", path: "/offers", permission: "product:offer" },
      { key: "prices", label: "价格管理", path: "/prices", permission: "product:price" },
      { key: "product-reviews", label: "商品审核", path: "/product-reviews", permission: "product:review" },
      { key: "recalls", label: "召回单", path: "/recalls", permission: "product:review" },
      { key: "customer-reviews", label: "评价管理", path: "/customer-reviews", permission: "review:moderate|review:reply" },
      { key: "listing-submissions", label: "发品提交记录", path: "/listing/submissions", permission: "listing:submission" },
      { key: "inventory", label: "库存调整", path: "/inventory", permission: "inventory:adjust" },
      { key: "listing-inspection", label: "商品巡检", path: "/listing/inspection", permission: "listing:submission|product:review|listing:inspection" },
      { key: "listing-rules", label: "合规规则库", path: "/listing/rules", permission: "listing:rules" },
      { key: "tags", label: "标签与扩展属性", path: "/tags", permission: "ext:definition|ext:tag" },
    ],
  },
  {
    key: "warehouse",
    label: "库存与仓储",
    icon: <HomeOutlined />,
    children: [
      { key: "warehouses", label: "仓库管理", path: "/warehouses", permission: "inventory:warehouse" },
      { key: "sourcing-rules", label: "选仓规则", path: "/sourcing-rules", permission: "inventory:warehouse" },
    ],
  },
  {
    key: "merch",
    label: "营销与导购",
    icon: <LayoutOutlined />,
    children: [
      { key: "cms-home", label: "首页配置", path: "/cms/home", permission: "cms:home" },
      { key: "search-ops", label: "搜索运营", path: "/search-ops", permission: "search:ops" },
      { key: "promotions", label: "营销活动与券", path: "/promotion", permission: "promotion:manage" },
      { key: "help-pages", label: "帮助中心与政策页", path: "/cms/help", permission: "cms:page" },
      { key: "notify-templates", label: "通知模板", path: "/notification/templates", permission: "notification:template" },
      { key: "notify-send-log", label: "发送日志", path: "/notification/send-log", permission: "notification:log" },
      { key: "consent-config", label: "同意层", path: "/privacy/consent-config", permission: "privacy:handle" },
    ],
  },
  {
    key: "trade",
    label: "交易",
    icon: <ShoppingCartOutlined />,
    children: [
      { key: "orders", label: "订单查询", path: "/orders", permission: "trade:order:read" },
      { key: "shipping-center", label: "发货中心", path: "/fulfillment/shipping", permission: "fulfillment:ship" },
      { key: "freight-templates", label: "运费模板", path: "/fulfillment/freight-templates", permission: "fulfillment:setting" },
      { key: "shipping-settings", label: "物流与发货设置", path: "/fulfillment/settings", permission: "fulfillment:setting" },
      { key: "voucher-desk", label: "核销台", path: "/fulfillment/vouchers", permission: "fulfillment:voucher:redeem" },
      { key: "credential-pool", label: "凭证池", path: "/fulfillment/credentials", permission: "fulfillment:credential" },
      { key: "stores", label: "门店管理", path: "/merchant/stores", permission: "merchant:store" },
      { key: "service-providers", label: "服务商管理", path: "/fulfillment/service-providers", permission: "fulfillment:service:provider" },
      { key: "service-catalog", label: "服务商品配置", path: "/fulfillment/service-catalog", permission: "product:offer" },
      { key: "work-orders", label: "服务工单", path: "/fulfillment/work-orders", permission: "fulfillment:service:dispatch" },
      { key: "technician", label: "技师工单", path: "/fulfillment/technician", permission: "fulfillment:service:technician" },
    ],
  },
  {
    key: "cs",
    label: "客服",
    icon: <CustomerServiceOutlined />,
    children: [
      { key: "aftersales", label: "售后处理", path: "/aftersales", permission: "aftersale:handle|aftersale:inspect" },
      { key: "cases", label: "客服队列", path: "/cs/cases", permission: "cs:case" },
      { key: "compensations", label: "赔付单", path: "/cs/compensations", permission: "cs:compensation" },
      { key: "complaints", label: "投诉与举报", path: "/cs/complaints", permission: "cs:complaint|cs:ip_notice" },
      { key: "cs-settings", label: "队列与时限", path: "/cs/settings", permission: "cs:settings" },
    ],
  },
  {
    key: "finance-risk",
    label: "资金与风控",
    icon: <AccountBookOutlined />,
    children: [
      { key: "ledger", label: "账本查询", path: "/settlement/ledger", permission: "settlement:read" },
      { key: "finance-reports", label: "财务报表", path: "/settlement/reports", permission: "settlement:read" },
      { key: "reconciliation", label: "每日对账", path: "/settlement/reconciliation", permission: "settlement:read" },
      { key: "payment-ops", label: "支付与退款", path: "/payment/ops", permission: "payment:read" },
      { key: "payment-reconcile", label: "渠道对账", path: "/payment/reconcile", permission: "payment:read" },
      { key: "disputes", label: "拒付", path: "/payment/disputes", permission: "payment:dispute" },
      { key: "refund-exceptions", label: "退款异常", path: "/payment/refund-exceptions", permission: "payment:refund:exception" },
      { key: "risk-control", label: "用户与风控", path: "/risk", permission: "risk:manage" },
      { key: "tax-config", label: "税务配置", path: "/settlement/tax", permission: "tax:config" },
    ],
  },
  {
    key: "system",
    label: "系统设置",
    icon: <SettingOutlined />,
    children: [
      { key: "accounts", label: "员工账号", path: "/system/accounts", permission: "system:account" },
      { key: "roles", label: "角色与权限", path: "/system/roles", permission: "system:role" },
      { key: "audit", label: "审计日志", path: "/system/audit", permission: "system:audit" },
      { key: "config", label: "参数与功能开关", path: "/system/config", permission: "system:config" },
      { key: "open-api-keys", label: "发品协议 API Key", path: "/system/open-api-keys", permission: "open:manage" },
      { key: "skill-releases", label: "发品技能包", path: "/system/skill-releases", permission: "listing:skill:release" },
      { key: "privacy", label: "隐私与同意", path: "/privacy", permission: "privacy:handle" },
      { key: "jobs", label: "定时任务", path: "/system/jobs", permission: "system:job" },
      { key: "flows", label: "交易流程查看", path: "/system/flows", permission: "system:config" },
    ],
  },
];

/** 按权限点过滤菜单；子菜单全部不可见时隐藏父菜单。 */
export function filterMenu(nodes: MenuNode[], permissions: ReadonlySet<string>): MenuNode[] {
  return nodes.flatMap((node) => {
    if (node.permission && !permissions.has("*") && !node.permission.split("|").some((p) => permissions.has(p))) return [];
    if (!node.children) return [node];
    const children = filterMenu(node.children, permissions);
    return children.length ? [{ ...node, children }] : [];
  });
}
