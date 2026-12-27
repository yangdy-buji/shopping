import {
  AuditOutlined,
  BarChartOutlined,
  CarOutlined,
  CustomerServiceOutlined,
  DashboardOutlined,
  DatabaseOutlined,
  DollarOutlined,
  FileTextOutlined,
  GiftOutlined,
  HomeOutlined,
  InboxOutlined,
  PayCircleOutlined,
  RollbackOutlined,
  ShoppingOutlined,
  StarOutlined,
  UploadOutlined,
  UserOutlined,
} from "@ant-design/icons";
import type { ReactNode } from "react";
import { t } from "./i18n";
import { MENU, type MenuNode } from "./menu";

/**
 * 精简版菜单（变更 iteration-5 #1059）：只列日常经营最常用的页面，平铺在分组下、一次点击到达。
 * 这里只写菜单 key 与图标（侧栏收起时只剩图标），名称、路径、权限点都取自 MENU，不另写一份；增减菜单改这张表即可。
 * 只影响侧栏显示：进页鉴权仍按完整菜单判断。
 */
interface CompactGroup {
  key: string;
  label: string;
  items: [key: string, icon: ReactNode][];
}

export const COMPACT_GROUPS: CompactGroup[] = [
  {
    key: "compact-home",
    label: t("首页"),
    items: [
      ["dashboard", <DashboardOutlined />],
      ["agent-inbox", <InboxOutlined />],
    ],
  },
  {
    key: "compact-order",
    label: t("订单与售后"),
    items: [
      ["orders", <FileTextOutlined />],
      ["shipping-center", <CarOutlined />],
      ["aftersales", <RollbackOutlined />],
      ["payment-ops", <PayCircleOutlined />],
    ],
  },
  {
    // 上架要过内容审核、设价、有库存，几页都在这里，发品到上架不用切回标准版
    key: "compact-product",
    label: t("商品与库存"),
    items: [
      ["offers", <ShoppingOutlined />],
      ["listing-submissions", <UploadOutlined />],
      ["product-reviews", <AuditOutlined />],
      ["prices", <DollarOutlined />],
      ["inventory", <DatabaseOutlined />],
    ],
  },
  {
    key: "compact-customer",
    label: t("客户与服务"),
    items: [
      ["cases", <CustomerServiceOutlined />],
      ["customer-reviews", <StarOutlined />],
      ["buyers", <UserOutlined />],
    ],
  },
  {
    key: "compact-marketing",
    label: t("营销与数据"),
    items: [
      ["promotions", <GiftOutlined />],
      ["cms-home", <HomeOutlined />],
      ["traffic", <BarChartOutlined />],
    ],
  },
];

const leaves = (nodes: MenuNode[]): MenuNode[] => nodes.flatMap((n) => (n.children ? leaves(n.children) : [n]));

/** 从标准版菜单（可先按权限过滤）取出精简版；菜单里没有的项跳过，整组没有时不显示该组。 */
export function compactMenu(menu: MenuNode[] = MENU): MenuNode[] {
  const byKey = new Map(leaves(menu).map((n) => [n.key, n]));
  return COMPACT_GROUPS.flatMap(({ key, label, items }) => {
    const children = items.flatMap(([k, icon]) => {
      const node = byKey.get(k);
      return node ? [{ ...node, icon }] : [];
    });
    return children.length ? [{ key, label, group: true, children }] : [];
  });
}

/** 是否值得提供精简版：除工作台外还有内容，且确实比标准版少（财务、B2B 等岗位没有可精简的就不显示切换）。 */
export function canCompact(menu: MenuNode[]): boolean {
  const compact = leaves(compactMenu(menu));
  return compact.some((n) => n.path !== "/") && compact.length < leaves(menu).length;
}

export type MenuMode = "standard" | "compact";

/** 选择按浏览器记住；没选过或存储不可用时用标准版。 */
export const MENU_MODE_KEY = "admin.menu.mode";

export function readMenuMode(): MenuMode {
  try {
    return localStorage.getItem(MENU_MODE_KEY) === "compact" ? "compact" : "standard";
  } catch {
    return "standard";
  }
}

export function saveMenuMode(mode: MenuMode) {
  try {
    localStorage.setItem(MENU_MODE_KEY, mode);
  } catch {
    // 隐私模式等存储不可用：只在本次会话内生效
  }
}
