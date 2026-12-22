import Link from "next/link";
import { createElement, type ReactNode } from "react";
import { ContactEmail, MailingAddress } from "@/components/legal/legal-page";
import { DEFAULT_LOCALE } from "@/i18n/config";
import { SITE_BUSINESS_ZONE, type LegalIdentity } from "@/lib/site";
import { sitePath } from "./site-path";

/**
 * 政策页正文模板（变更 iteration-5 #520、#521）：受限 HTML + 占位符，解析成 React 元素，不用 dangerouslySetInnerHTML（运营账号被盗也不能注入脚本）。
 * - 只放行白名单标签与属性，其余（script、style、on*、未知占位符）一律报错，页面回退静态内容；发布时后端按同一份白名单校验
 *   （modules/search/src/main/resources/cms/policy-template-allowlist.json，一致性由测试守住）。
 * - 事实值与站点配置在渲染时插值，不写进库：{{F.returnWindowDays}}、{{legal.entityName}}；
 *   <contact-email subject="…"> 与 <mailing-address subject="…"> 复用与静态页相同的组件（有无地址两种文案都在组件里）。
 */
export const POLICY_TAGS = [
  "a", "caption", "contact-email", "div", "h2", "h3", "li", "mailing-address", "ol", "p", "section", "strong",
  "table", "tbody", "td", "th", "thead", "tr", "ul",
] as const;
export const POLICY_ATTRS = ["aria-label", "aria-labelledby", "class", "href", "id", "role", "scope", "subject", "tabindex"] as const;
export const POLICY_LEGAL_VARS = ["address", "contactEmail", "entityName"] as const;

const TAGS = new Set<string>(POLICY_TAGS);
const ATTRS = new Set<string>(POLICY_ATTRS);
const PLACEHOLDER = /\{\{(F|legal)\.([A-Za-z]+)\}\}/g;
const ENTITIES: Record<string, string> = { amp: "&", lt: "<", gt: ">", quot: '"', "#x27": "'", "#39": "'" };
const MAX_DEPTH = 32;

export class PolicyTemplateError extends Error {}

export interface PolicyTemplateContext {
  legal: LegalIdentity;
  facts: Readonly<Record<string, string | number>>;
}

function decode(raw: string): string {
  return raw.replace(/&[^;\s]{0,8};?/g, (m) => {
    const v = m.endsWith(";") ? ENTITIES[m.slice(1, -1)] : undefined;
    if (v === undefined) throw new PolicyTemplateError(`entity ${m}`);
    return v;
  });
}

function interpolate(raw: string, ctx: PolicyTemplateContext): string {
  // 先替换占位符再解码：解码出来的文字（如 &#123;）不会被当成占位符
  if (/\{\{/.test(raw.replace(PLACEHOLDER, ""))) throw new PolicyTemplateError("placeholder");
  const parts: string[] = [];
  let last = 0;
  for (const m of raw.matchAll(PLACEHOLDER)) {
    parts.push(decode(raw.slice(last, m.index)));
    const name = m[2];
    if (m[1] === "F") {
      if (!Object.hasOwn(ctx.facts, name)) throw new PolicyTemplateError(`fact ${name}`);
      parts.push(String(ctx.facts[name]));
    } else {
      if (!(POLICY_LEGAL_VARS as readonly string[]).includes(name)) throw new PolicyTemplateError(`legal ${name}`);
      parts.push(ctx.legal[name as (typeof POLICY_LEGAL_VARS)[number]] ?? "");
    }
    last = m.index + m[0].length;
  }
  parts.push(decode(raw.slice(last)));
  return parts.join("");
}

/** 站内路径、页内锚点、https、mailto 放行；比帮助页 safeHref 多了 mailto 与锚点（政策页联系方式需要）。 */
function safeHref(href: string): string {
  if (href.startsWith("#")) return href;
  if (href.startsWith("/")) {
    const path = sitePath(href);
    if (path) return path;
    throw new PolicyTemplateError("href");
  }
  if (/^https:\/\//i.test(href) || /^mailto:/i.test(href)) return href;
  throw new PolicyTemplateError("href");
}

type Attr = [string, string];

const TOKEN = /<\/([a-z][a-z0-9-]*)\s*>|<([a-z][a-z0-9-]*)((?:\s+[a-z][a-z0-9-]*="[^"<>]*")*)\s*>/y;
const ATTR = /\s+([a-z][a-z0-9-]*)="([^"]*)"/g;

function toElement(tag: string, attrs: Attr[], children: ReactNode[], key: number, ctx: PolicyTemplateContext): ReactNode {
  const values = new Map(attrs.map(([k, v]) => [k, interpolate(v, ctx)]));
  if (tag === "contact-email" || tag === "mailing-address") {
    if (children.length) throw new PolicyTemplateError(tag);
    const Component = tag === "contact-email" ? ContactEmail : MailingAddress;
    return createElement(Component, { key, legal: ctx.legal, subject: values.get("subject") });
  }
  const props: Record<string, string | number> = {};
  for (const [name, value] of values) {
    if (name === "subject") throw new PolicyTemplateError("subject");
    if (name === "class") props.className = value;
    else if (name === "tabindex") {
      if (value !== "0") throw new PolicyTemplateError("tabindex");
      props.tabIndex = 0;
    } else if (name === "href") {
      if (tag !== "a") throw new PolicyTemplateError("href");
      props.href = safeHref(value);
    } else props[name] = value;
  }
  if (tag === "a") {
    const href = typeof props.href === "string" ? props.href : "";
    if (!href) throw new PolicyTemplateError("a");
    if (href.startsWith("/")) return createElement(Link, { key, ...props, href }, ...children);
  }
  return createElement(tag, { key, ...props }, ...children);
}

/** @throws PolicyTemplateError 不符合白名单或结构错误（调用方回退静态内容） */
export function renderPolicyTemplate(body: string, ctx: PolicyTemplateContext): ReactNode[] {
  const root: ReactNode[] = [];
  const stack: { tag: string; attrs: Attr[]; children: ReactNode[] }[] = [];
  const top = () => (stack.length ? stack[stack.length - 1].children : root);
  let at = 0;
  while (at < body.length) {
    if (body[at] !== "<") {
      const next = body.indexOf("<", at);
      const end = next < 0 ? body.length : next;
      top().push(interpolate(body.slice(at, end), ctx));
      at = end;
      continue;
    }
    TOKEN.lastIndex = at;
    const m = TOKEN.exec(body);
    // 技术错误（只进日志，页面回退静态内容）
    // eslint-disable-next-line i18next/no-literal-string
    if (!m) throw new PolicyTemplateError(`tag at ${at}`);
    at = TOKEN.lastIndex;
    if (m[1]) {
      const open = stack.pop();
      if (!open || open.tag !== m[1]) throw new PolicyTemplateError(`close ${m[1]}`);
      top().push(toElement(open.tag, open.attrs, open.children, top().length, ctx));
      continue;
    }
    const tag = m[2];
    if (!TAGS.has(tag)) throw new PolicyTemplateError(`tag ${tag}`);
    if (stack.length >= MAX_DEPTH) throw new PolicyTemplateError("depth");
    const attrs: Attr[] = [];
    for (const a of (m[3] ?? "").matchAll(ATTR)) {
      if (!ATTRS.has(a[1])) throw new PolicyTemplateError(`attr ${a[1]}`);
      attrs.push([a[1], a[2]]);
    }
    stack.push({ tag, attrs, children: [] });
  }
  if (stack.length) throw new PolicyTemplateError(`unclosed ${stack[stack.length - 1].tag}`);
  return root;
}

/** Last updated = 当前版本生效日（按站点业务日时区）。 */
export function formatPolicyDate(effectiveAt: string, zone: string = SITE_BUSINESS_ZONE, locale: string = DEFAULT_LOCALE): string {
  // 按站点语言（中国站 “2026年12月13日”，cn-#71）
  return new Intl.DateTimeFormat(locale, { timeZone: zone, month: "long", day: "numeric", year: "numeric" }).format(new Date(effectiveAt));
}
