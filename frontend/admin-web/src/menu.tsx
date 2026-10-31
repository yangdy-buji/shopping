import {
  AppstoreOutlined,
  DashboardOutlined,
  SettingOutlined,
  ShoppingCartOutlined,
  CustomerServiceOutlined,
} from "@ant-design/icons";
import type { ReactNode } from "react";

/**
 * 管理后台菜单（按员工权限点过滤；页面清单见 02-角色与交互/02-管理后台（一期））。
 * permission 为空表示登录即可见。权限点由后端 RBAC 定义，前端只用于隐藏菜单，接口仍由后端鉴权（默认拒绝）。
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
      { key: "inventory", label: "库存调整", path: "/inventory", permission: "inventory:adjust" },
    ],
  },
  {
    key: "trade",
    label: "交易",
    icon: <ShoppingCartOutlined />,
    children: [{ key: "orders", label: "订单查询", path: "/orders", permission: "trade:order:read" }],
  },
  {
    key: "cs",
    label: "客服",
    icon: <CustomerServiceOutlined />,
    children: [{ key: "cases", label: "客服队列", path: "/cs/cases", permission: "cs:case" }],
  },
  {
    key: "system",
    label: "系统设置",
    icon: <SettingOutlined />,
    children: [
      { key: "config", label: "运行参数", path: "/system/config", permission: "config:sys" },
      { key: "flags", label: "功能开关", path: "/system/flags", permission: "config:flag" },
    ],
  },
];

/** 按权限点过滤菜单；子菜单全部不可见时隐藏父菜单。 */
export function filterMenu(nodes: MenuNode[], permissions: ReadonlySet<string>): MenuNode[] {
  return nodes.flatMap((node) => {
    if (node.permission && !permissions.has(node.permission)) return [];
    if (!node.children) return [node];
    const children = filterMenu(node.children, permissions);
    return children.length ? [{ ...node, children }] : [];
  });
}
