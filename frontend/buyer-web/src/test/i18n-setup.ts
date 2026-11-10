import { createFormatter } from "next-intl";
import { vi } from "vitest";
import messages from "../../messages/en-US.json";
import { DEFAULT_LOCALE } from "@/i18n/config";
import { testT } from "./i18n";

/**
 * 组件测试不经 NextIntlClientProvider：next-intl 的取文案函数换成同一份 en-US.json 上的 createTranslator，
 * 测试断言的仍是资源文件里的真实英文（文案改动会让依赖文本的用例失败，起逐字对比的作用）。
 */
vi.mock("next-intl", async (importOriginal) => {
  const actual = await importOriginal<typeof import("next-intl")>();
  return {
    ...actual,
    useTranslations: (namespace?: string) => testT(namespace),
    useLocale: () => DEFAULT_LOCALE,
    useFormatter: () => createFormatter({ locale: DEFAULT_LOCALE }),
  };
});

vi.mock("next-intl/server", () => ({
  getTranslations: async (arg?: string | { namespace?: string }) => testT(typeof arg === "string" ? arg : arg?.namespace),
  getLocale: async () => DEFAULT_LOCALE,
  getMessages: async () => messages,
  getRequestConfig: <T,>(fn: T) => fn,
}));

// 路由级文案 Provider 是异步服务端组件，组件测试里直接渲染子树（真实行为见 i18n.test.ts）
vi.mock("@/i18n/scoped-messages", () => ({
  ScopedMessages: ({ children }: { children: unknown }) => children,
}));
