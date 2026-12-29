import i18n from "./i18n";
import { cleanup, configure } from "@testing-library/react";
import { afterEach, vi } from "vitest";
import { setCurrentBusinessZone } from "./siteTime";

// 测试统一用中文界面（jsdom 的浏览器语言是英文）
void i18n.changeLanguage("zh-CN");
document.documentElement.lang = "zh-CN";

// 站点业务日时区是模块级的当前值（会话取到后写入）：每条用例后恢复缺省，避免中国站用例影响后面的用例
afterEach(() => {
  cleanup();
  setCurrentBusinessZone();
});

// findBy / waitFor 缺省只等 1s：CI 机器负载高时 antd 弹窗、表格渲染可能更久，放宽到 3s（只影响失败前的等待时长）
configure({ asyncUtilTimeout: 3000 });

// antd 的 Tabs / Tree / Table 等依赖 ResizeObserver，jsdom 未实现
class ResizeObserverStub {
  observe() {}
  unobserve() {}
  disconnect() {}
}
if (!("ResizeObserver" in globalThis)) {
  Object.defineProperty(globalThis, "ResizeObserver", { writable: true, configurable: true, value: ResizeObserverStub });
}

// antd 的响应式组件依赖 matchMedia，jsdom 未实现
Object.defineProperty(window, "matchMedia", {
  writable: true,
  value: (query: string) => ({
    matches: false,
    media: query,
    onchange: null,
    addListener: vi.fn(),
    removeListener: vi.fn(),
    addEventListener: vi.fn(),
    removeEventListener: vi.fn(),
    dispatchEvent: vi.fn(),
  }),
});
