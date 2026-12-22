import Link from "next/link";
import type { ReactNode } from "react";
import { sitePath } from "@/lib/site-path";

/**
 * 帮助文章正文（变更 iteration-5 #243）：只支持 ## / ### 标题、- 与 1. 列表、段落、**粗体**、[文字](链接)。一律生成 React 文本节点，
 * 不解释 HTML（运营账号被盗也不能注入脚本）；链接只放行站内路径（/ 开头且不是 //）与 https，其余按普通文字显示。
 */
const INLINE = /\*\*([^*]+)\*\*|\[([^\]]+)\]\(([^)\s]+)\)/g;

export function safeHref(href: string): string | null {
  if (href.startsWith("/")) return sitePath(href) ?? null;
  return /^https:\/\//i.test(href) ? href : null;
}

function inline(text: string): ReactNode[] {
  const out: ReactNode[] = [];
  let last = 0;
  for (const m of text.matchAll(INLINE)) {
    const at = m.index;
    if (at > last) out.push(text.slice(last, at));
    if (m[1] !== undefined) {
      out.push(<strong key={at}>{m[1]}</strong>);
    } else {
      const href = safeHref(m[3]);
      if (!href) {
        out.push(m[2]);
      } else if (href.startsWith("/")) {
        out.push(
          <Link key={at} className="text-brand-600 underline" href={href}>
            {m[2]}
          </Link>,
        );
      } else {
        out.push(
          <a key={at} className="text-brand-600 underline" href={href} rel="noopener noreferrer">
            {m[2]}
          </a>,
        );
      }
    }
    last = at + m[0].length;
  }
  if (last < text.length) out.push(text.slice(last));
  return out;
}

export function SimpleMarkdown({ source }: { source: string }) {
  const blocks: ReactNode[] = [];
  let list: { ordered: boolean; items: string[] } | null = null;
  let para: string[] = [];
  const flushPara = () => {
    if (para.length) {
      blocks.push(<p key={blocks.length}>{inline(para.join(" "))}</p>);
      para = [];
    }
  };
  const flushList = () => {
    if (list) {
      const items = list.items.map((t, i) => <li key={i}>{inline(t)}</li>);
      blocks.push(
        list.ordered ? (
          <ol key={blocks.length} className="list-decimal space-y-1 pl-6">
            {items}
          </ol>
        ) : (
          <ul key={blocks.length} className="list-disc space-y-1 pl-6">
            {items}
          </ul>
        ),
      );
      list = null;
    }
  };
  for (const raw of source.split(/\r?\n/)) {
    const line = raw.trim();
    const bullet = /^-\s+(.*)$/.exec(line);
    const numbered = /^\d+\.\s+(.*)$/.exec(line);
    if (bullet || numbered) {
      flushPara();
      const ordered = !bullet;
      if (list && list.ordered !== ordered) flushList();
      list = list ?? { ordered, items: [] };
      list.items.push((bullet ?? numbered)![1]);
      continue;
    }
    flushList();
    if (!line) {
      flushPara();
    } else if (line.startsWith("### ")) {
      flushPara();
      blocks.push(
        <h3 key={blocks.length} className="text-lg font-semibold">
          {inline(line.slice(4))}
        </h3>,
      );
    } else if (line.startsWith("## ")) {
      flushPara();
      blocks.push(
        <h2 key={blocks.length} className="text-xl font-semibold">
          {inline(line.slice(3))}
        </h2>,
      );
    } else {
      para.push(line);
    }
  }
  flushPara();
  flushList();
  return <div className="space-y-4 leading-relaxed">{blocks}</div>;
}
