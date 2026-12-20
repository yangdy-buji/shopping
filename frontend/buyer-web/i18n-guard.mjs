/**
 * 文案守护（i18n-plan §6.1，设计变更 iteration-5 #566）：组件与页面里不允许出现裸的用户可见字面量，新增文案一律写进
 * messages/en-US.json 再用 t("key") 取。规则是 eslint-plugin-i18next 的 no-literal-string（mode all：JSX 文本、
 * JSX 属性、事件处理里的提示、lib 里返回的展示文案都检查）；技术性的属性 / 对象键 / 调用 / 单词不检查（下面的排除表）。
 *
 * 例外清单 EXCEPTIONS：确有理由保留字面量的文件，每项写明原因；新增例外需评审。
 */
export const EXCEPTIONS = [
  // 内容安全策略与安全响应头（技术值，不是文案）
  { files: ["src/proxy.ts"], reason: "CSP / 安全头字符串" },
  // 根布局错误兜底页（review 2026-12-19）：替换整个根布局，拿不到 next-intl Provider，中英两组文案写在文件里、按构建期站点语言选
  { files: ["src/app/global-error.tsx"], reason: "根布局出错时没有文案 Provider" },
  // 测试数据与固定装置
  { files: ["src/**/*.fixture.ts", "src/test/**"], reason: "测试数据" },
  // 政策正文由 CMS 按版本管理（iteration-5 #520），多语言时每种语言发布各自的版本；这里是 CMS 取不到时的英文回退原文与迁移种子
  { files: ["src/components/legal/static/**", "src/components/legal/policy-seed.ts"], reason: "政策正文属 CMS 内容（按语言出版本），静态回退为英文原文" },
];
/*
 * 规则看不到、经评审保留英文的字面量（不是界面文案，或是专有名词）：
 * - 品牌 / 专有名词：VS Mall、vsmall.cc（站名与字标，JSON-LD、标志）、PayPal、Visa 等卡组织名（lib/payment-methods BRANDS）、Google / Apple（社交登录）、
 *   USPS / UPS / FedEx（承运商）、美国州名（lib/account US_STATES，邮寄地址用英文州名）；
 * - 发给后端或分析平台的固定值：售后升级原因 “Customer asked for help”（给客服看）、GA4 列表名（search_results / category）；
 * - 只进日志或被兜底文案替换的技术错误：PayPal SDK 加载失败、PayPal order not created（展示时用 common.genericError）。
 * 行内例外用 eslint-disable-next-line i18next/no-literal-string 并写明原因。
 */

/** 不检查的 JSX 属性（技术值，不是给用户看的文字）。 */
const TECH_ATTRS = [
  "className", "styleName", "style", "type", "key", "id", "width", "height", "href", "src", "srcSet", "sizes", "rel",
  "target", "role", "name", "htmlFor", "method", "encType", "autoComplete", "inputMode", "pattern",
  "variant", "size", "as", "dateTime", "lang", "dir", "mode", "align", "side", "next", "fallbackHref",
  "accept", "capture", "loading", "decoding", "fetchPriority", "referrerPolicy", "crossOrigin", "nonce",
  "strategy", "tone", "kind", "status", "level", "position", "placement", "returnTo", "path", "slug", "code",
  "value", "defaultValue", "min", "max", "step", "maxLength", "minLength", "rows", "cols", "form", "scope",
  "aria-hidden", "aria-live", "aria-current", "aria-expanded", "aria-controls", "aria-describedby", "aria-labelledby",
  "aria-haspopup", "aria-invalid", "aria-pressed", "aria-selected", "aria-checked", "aria-modal", "aria-busy",
  "aria-atomic", "aria-orientation", "aria-sort", "aria-relevant", "aria-autocomplete", "aria-owns",
  "aria-activedescendant", "aria-errormessage", "aria-posinset", "aria-setsize", "tabIndex",
  "data-.*", "viewBox", "fill", "stroke", "d", "xmlns", "points", "transform", "strokeWidth",
  "strokeLinecap", "strokeLinejoin", "testId", "queryKey", "param", "field", "event", "provider",
  "currency", "locale", "timeZone", "format", "sitekey", "theme", "appearance", "colorScheme",
];

/** 不检查的对象键（接口参数、样式、路由等）。 */
const TECH_PROPS = [
  "[A-Z_-]+", "href", "src", "type", "id", "key", "code", "value", "method", "variant", "size", "className",
  "name", "path", "url", "status", "tab", "mode", "currency", "amount", "action", "kind", "q", "sort", "category",
  "idempotencyKey", "headers", "credentials", "cache", "body", "Accept", "Content-Type", "content-type",
  "event", "reason", "ui", "timeZone", "month", "day", "year", "weekday", "hour", "minute", "dateStyle", "timeStyle",
  "style", "behavior", "block", "inline", "next", "returnTo", "field", "slot", "channel", "scope",
  "redirect", "item", "target", "rel", "itemType", "reasonCode", "invalidReason", "intent", "source", "orderNo",
  "@type", "@context", "@id",
];

/** 不检查的调用（非展示用途的字符串参数）。 */
const TECH_CALLEES = [
  "i18n(ext)?", "t[a-z]{0,4}", "t[a-z]{0,4}.(rich|has|raw|markup)", "codeText", "require", "addEventListener",
  "removeEventListener", "postMessage", "getElementById", "dispatch", "commit", "includes", "indexOf", "endsWith",
  "startsWith", "encodeURIComponent", "decodeURIComponent", "URL", "URLSearchParams", "router.push", "router.replace",
  "push", "replace", "get", "set", "has", "delete", "append", "fetch", "clientFetch", "serverFetchPublic", "request",
  "querySelector", "querySelectorAll", "closest", "matches", "setAttribute", "getAttribute", "removeAttribute",
  "createElement", "split", "join", "padStart", "padEnd", "localStorage.getItem", "localStorage.setItem",
  "sessionStorage.getItem", "sessionStorage.setItem", "track", "gtag", "clsx", "cn", "notFound", "redirect",
  "permanentRedirect", "Error", "console.*", "readCookie", "find", "filter", "some", "every", "map", "test",
  "match", "matchMedia", "Intl.*", "toLocaleString", "toLocaleDateString", "useSearchParams", "searchParams.get",
  "params.get", "sp.get", "a.code.startsWith", "actionOf", "action", "findAction", "has[A-Z].*", "is[A-Z].*",
  "formatDate", "formatDateTime", "formatBusinessDate", "formatNumber", "Symbol", "JSON.parse", "Number", "String",
  "routeFor", "productHref", "categoryHref", "scrollIntoView", "focus", "useId", "createContext",
  "useTranslations", "getTranslations", "window.open", "useFormatter",
];

const WORDS = [
  "[0-9!-/:-@[-`{-~]+", // 只有数字与标点
  "[A-Z_-]+", // 常量 / 错误码
  "[a-z0-9_.:/?#=&%+-]+", // 小写单词 / 路径 / 标识符（无空格、无大写）
  "/.*", // 站内路径
  "https?://.*",
  "#.*",
  /^\p{Emoji}+$/u,
  "use (client|server)", // 指令
  "[\\s·–—•|×/()−+]+", // 分隔符与正负号
  "[a-z]+([A-Z][a-z0-9]*)+", // 小驼峰标识符（字段名、参数名）
  "[;&?=].*", // Cookie 属性串、查询串片段
  "[A-Za-z]+=.*", // 查询串
  "(required name=|\\{)[a-z_]+.*", // JSON-LD 搜索模板
  "(?=.*[-:])[a-z0-9:/\\[\\]._%-]+( [a-z0-9:/\\[\\]._%-]+)*", // Tailwind 类名串（小写、带 - 或 :）
];

export const i18nGuardRule = [
  "error",
  {
    mode: "all",
    "jsx-components": { include: [], exclude: ["Trans", "script", "style", "code", "pre"] },
    "jsx-attributes": { include: [], exclude: TECH_ATTRS },
    "object-properties": { include: [], exclude: TECH_PROPS },
    callees: { exclude: TECH_CALLEES },
    words: { exclude: WORDS },
    "should-validate-template": true,
    message: "用户可见文案请写进 messages/en-US.json 并用 t(\"key\") 取（i18n-plan §6.1）",
  },
];
