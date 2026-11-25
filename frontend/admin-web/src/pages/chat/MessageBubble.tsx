import { Typography } from "antd";
import { label } from "../../dict";
import { t } from "../../i18n";
import { SENDER, time, type ChatMessage } from "./chatApi";

export type MessageView = "original" | "translation";

/** 译文（步 4 填）：取中文，没有就显示原文。 */
const shown = (m: ChatMessage, view: MessageView) => (view === "translation" ? (m.translations?.zh ?? m.text) : m.text);

/** 一条消息；文字一律按纯文本显示。 */
export function MessageBubble({ m, view, staffId }: { m: ChatMessage; view: MessageView; staffId?: string }) {
  if (m.sender === "SYSTEM") {
    return (
      <div style={{ textAlign: "center", margin: "8px 0" }}>
        <Typography.Text type="secondary">{m.text}</Typography.Text>
      </div>
    );
  }
  const buyer = m.sender === "BUYER";
  const who = m.sender === "AGENT" ? (m.agentId === staffId ? t("我") : (m.agentName ?? t("坐席"))) : label(SENDER, m.sender);
  const missing = view === "translation" && !m.translations?.zh && m.language !== "zh";
  return (
    <div style={{ display: "flex", justifyContent: buyer ? "flex-start" : "flex-end", margin: "8px 0" }}>
      <div style={{ maxWidth: "75%" }}>
        <Typography.Text type="secondary" style={{ fontSize: 12 }}>
          {who} · {time(m.createdAt)}
          {missing ? ` · ${t("暂无译文")}` : ""}
        </Typography.Text>
        <div
          style={{
            background: buyer ? "#f5f5f5" : "#e6f4ff",
            borderRadius: 8,
            padding: "8px 12px",
            whiteSpace: "pre-wrap",
            overflowWrap: "anywhere",
          }}
        >
          {shown(m, view) || <Typography.Text type="secondary">{t("（内容已清除）")}</Typography.Text>}
        </div>
      </div>
    </div>
  );
}
