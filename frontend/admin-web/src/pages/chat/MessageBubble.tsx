import { Tag, Typography } from "antd";
import type { ReactNode } from "react";
import { label } from "../../dict";
import { t } from "../../i18n";
import { SENDER, time, type ChatMessage } from "./chatApi";

export type MessageView = "original" | "translation";

/** 需要中文译文而还没有的（坐席看不看得懂，按消息语言）。 */
export const untranslated = (m: ChatMessage) => (m.sender === "BUYER" || m.sender === "AI") && m.language !== "zh" && !!m.text && !m.translations?.zh;

function Small({ children }: { children: ReactNode }) {
  return <div style={{ marginTop: 4, paddingTop: 4, borderTop: "1px dashed #d9d9d9", fontSize: 12, color: "var(--ant-color-text-secondary, #666)" }}>{children}</div>;
}

/** 正文：译文视图先译文、下面小字原文；AI 以其他语言回答时另给英文原文；坐席的话下面是买家看到的译文。 */
function Body({ m, view }: { m: ChatMessage; view: MessageView }) {
  if (!m.text) return <Typography.Text type="secondary">{t("（内容已清除）")}</Typography.Text>;
  const zh = view === "translation" && m.sender !== "AGENT" && m.language !== "zh" ? m.translations?.zh : undefined;
  const toBuyer = m.sender === "AGENT" ? Object.entries(m.translations ?? {}).find(([lang]) => lang !== m.language)?.[1] : undefined;
  return (
    <>
      <div>{zh ?? m.text}</div>
      {zh ? (
        <Small>
          <span>{m.text}</span>
        </Small>
      ) : null}
      {m.originalText && m.originalText !== m.text ? <Small>{t("英文原文：{{text}}", { text: m.originalText })}</Small> : null}
      {toBuyer ? <Small>{t("买家看到：{{text}}", { text: toBuyer })}</Small> : null}
    </>
  );
}

function note(m: ChatMessage, view: MessageView): string {
  if (m.translationFailed && m.sender === "AGENT") return t("没译成，买家看到的是原文");
  if (view !== "translation" || !untranslated(m)) return "";
  return m.translationFailed ? t("翻译失败，显示原文") : t("暂无译文");
}

/** 一条消息；文字一律按纯文本显示。 */
export function MessageBubble({ m, view, staffId, highlighted }: { m: ChatMessage; view: MessageView; staffId?: string; highlighted?: boolean }) {
  if (m.sender === "SYSTEM") {
    return (
      <div data-seq={m.seq} style={{ textAlign: "center", margin: "8px 0" }}>
        <Typography.Text type="secondary">{m.text}</Typography.Text>
      </div>
    );
  }
  const buyer = m.sender === "BUYER";
  const who = m.sender === "AGENT" ? (m.agentId === staffId ? t("我") : (m.agentName ?? t("坐席"))) : label(SENDER, m.sender);
  const extra = note(m, view);
  return (
    <div data-seq={m.seq} data-highlighted={highlighted || undefined} style={{ display: "flex", justifyContent: buyer ? "flex-start" : "flex-end", margin: "8px 0" }}>
      <div style={{ maxWidth: "75%" }}>
        {m.sender === "AI" ? <Tag color="purple">AI</Tag> : null}
        <Typography.Text type="secondary" style={{ fontSize: 12 }}>
          {who} · {time(m.createdAt)}
          {extra ? ` · ${extra}` : ""}
        </Typography.Text>
        <div
          style={{
            background: buyer ? "#f5f5f5" : "#e6f4ff",
            outline: highlighted ? "2px solid #faad14" : undefined,
            borderRadius: 8,
            padding: "8px 12px",
            whiteSpace: "pre-wrap",
            overflowWrap: "anywhere",
          }}
        >
          <Body m={m} view={view} />
        </div>
        {m.citations?.length ? (
          <div style={{ marginTop: 4 }}>
            <Typography.Text type="secondary" style={{ fontSize: 12 }}>
              {t("引用商品：")}
            </Typography.Text>
            {m.citations.map((c) => (
              <Tag key={c.refNo}>{[c.refNo, c.title?.zh || c.title?.en || c.slug].filter(Boolean).join(" ")}</Tag>
            ))}
          </div>
        ) : null}
      </div>
    </div>
  );
}

/** 滚到某条消息；不在里面返回 false。 */
export function scrollToSeq(root: HTMLElement | null, seq: number): boolean {
  const el = root?.querySelector(`[data-seq="${seq}"]`);
  if (!el) return false;
  el.scrollIntoView?.({ block: "center" });
  return true;
}
