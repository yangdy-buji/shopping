import type { ThemeConfig } from "antd";

/**
 * 管理后台主题（VS Mall 改版，设计规范见效果图“设计规范”画面）：品牌青绿为主色，藏青侧栏，圆角 8。
 * 颜色对比度：白字在 #0B7A73 上 5.2:1、在 #14213D 上 15:1；侧栏未选中文字 #C9D1E0 在 #14213D 上 10:1。
 */
export const BRAND = {
  teal: "#0B7A73",
  tealDark: "#08625C",
  coral: "#FF6B57",
  navy: "#14213D",
  navyDark: "#0F1A31",
  siderText: "#C9D1E0",
  siderMuted: "#9AA6BD",
} as const;

export const adminTheme: ThemeConfig = {
  token: {
    colorPrimary: BRAND.teal,
    colorLink: BRAND.teal,
    colorLinkHover: BRAND.tealDark,
    colorInfo: BRAND.teal,
    // 由主色推出的提示底色偏深（灰绿色块，正文对比度低）：显式给浅底与边框
    colorInfoBg: "#E8F5F3",
    colorInfoBorder: "#A9D8D2",
    colorBgLayout: "#F5F6F8",
    borderRadius: 8,
  },
  components: {
    Layout: {
      siderBg: BRAND.navy,
      triggerBg: BRAND.navyDark,
      headerBg: "#FFFFFF",
    },
    Menu: {
      darkItemBg: BRAND.navy,
      darkSubMenuItemBg: BRAND.navyDark,
      darkItemColor: BRAND.siderText,
      darkItemHoverColor: "#FFFFFF",
      darkItemSelectedBg: BRAND.teal,
      darkItemSelectedColor: "#FFFFFF",
      itemBorderRadius: 10,
    },
  },
};
