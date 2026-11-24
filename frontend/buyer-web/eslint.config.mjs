import next from "eslint-config-next";
import i18next from "eslint-plugin-i18next";
import { EXCEPTIONS, i18nGuardRule } from "./i18n-guard.mjs";

const config = [
  ...next,
  { ignores: [".next/**", "playwright-report/**", "test-results/**", "coverage/**"] },
  // 文案守护（i18n-plan §6.1）：src 下的用户可见文案必须走 messages/en-US.json；测试与例外清单除外
  {
    files: ["src/**/*.{ts,tsx}"],
    ignores: ["src/**/*.test.{ts,tsx}", ...EXCEPTIONS.flatMap((e) => e.files)],
    plugins: { i18next },
    rules: { "i18next/no-literal-string": i18nGuardRule },
  },
  // 非安全上下文（http）的浏览器没有 crypto.randomUUID；proxy.ts 只在服务端跑
  {
    files: ["src/**/*.{ts,tsx}"],
    ignores: ["src/proxy.ts"],
    rules: {
      "no-restricted-properties": ["error", { object: "crypto", property: "randomUUID", message: "Use randomUuid() from @yuanyuan/api-client: crypto.randomUUID is missing in insecure contexts." }],
    },
  },
];

export default config;
