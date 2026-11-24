import js from "@eslint/js";
import i18next from "eslint-plugin-i18next";
import reactHooks from "eslint-plugin-react-hooks";
import tseslint from "typescript-eslint";

/**
 * 文案守护（i18n-plan §6.2）：src 下含中文的字面量（JSX 文本、属性、字符串、模板）必须经 t("中文原文") 取，
 * 原文同时登记在 src/locales/zh-CN.json（i18n.test 与 locales.test 校验）。新增页面同样适用；测试文件除外。
 * 不含中文的字符串（接口路径、权限码、样式等）不检查。
 */
const i18nGuard = [
  "error",
  {
    mode: "all",
    "should-validate-template": true,
    callees: { exclude: ["t", "tr", "i18n.t", "console.*", "require"] },
    words: { exclude: ["^[^\\u3400-\\u9fff]*$"] },
    message: "中文文案请用 t(\"原文\") 取并登记到 src/locales/zh-CN.json（i18n-plan §6.2）",
  },
];

export default tseslint.config(
  { ignores: ["dist/**", "coverage/**"] },
  js.configs.recommended,
  ...tseslint.configs.recommended,
  reactHooks.configs.flat.recommended,
  {
    files: ["src/**/*.{ts,tsx}"],
    ignores: ["src/**/*.test.{ts,tsx}", "src/test-setup.ts", "src/test-utils.tsx"],
    plugins: { i18next },
    rules: { "i18next/no-literal-string": i18nGuard },
  },
  {
    // 后台可能用 http 打开（staging 内网地址）：不是安全上下文，浏览器没有 crypto.randomUUID
    files: ["src/**/*.{ts,tsx}"],
    rules: {
      "no-restricted-properties": ["error", { object: "crypto", property: "randomUUID", message: "用 @yuanyuan/api-client 的 randomUuid()：非安全上下文（http）没有 crypto.randomUUID" }],
    },
  },
);
