import { Badge, Empty, Spin, Tag, theme, Typography } from "antd";
import { label } from "../../dict";
import { t } from "../../i18n";
import { FOLLOWUP, LANGUAGE, STATUS, STATUS_COLOR, time, type ChatSession } from "./chatApi";

/** 会话列表（不含正文）。 */
export function SessionList({
  items,
  loading,
  selected,
  onSelect,
}: {
  items: ChatSession[];
  loading?: boolean;
  selected?: string;
  onSelect: (s: ChatSession) => void;
}) {
  const { token } = theme.useToken();
  if (loading) return <Spin />;
  if (!items.length) return <Empty image={Empty.PRESENTED_IMAGE_SIMPLE} description={t("没有会话")} />;
  return (
    <div role="list" aria-label={t("会话列表")}>
      {items.map((s) => (
        <div role="listitem" key={s.id}>
          <button
            type="button"
            aria-current={s.id === selected}
            onClick={() => onSelect(s)}
            style={{
              display: "block",
              width: "100%",
              textAlign: "left",
              cursor: "pointer",
              border: "1px solid",
              borderColor: s.id === selected ? token.colorPrimary : token.colorBorderSecondary,
              background: s.id === selected ? token.colorPrimaryBg : token.colorBgContainer,
              borderRadius: 8,
              padding: "6px 8px",
              marginBottom: 6,
              font: "inherit",
            }}
          >
            <div>
              <Badge status={s.buyerOnline ? "success" : "default"} text={s.sessionNo} />{" "}
              <Tag color={STATUS_COLOR[s.status ?? ""]}>{label(STATUS, s.status)}</Tag>
              {s.unansweredSince ? <Tag color="red">{t("待回复")}</Tag> : null}
            </div>
            <div style={{ overflowWrap: "anywhere" }}>
              {label(LANGUAGE, s.language)} · {s.listingSlug ?? s.page ?? "—"}
            </div>
            <Typography.Text type="secondary" style={{ fontSize: 12 }}>
              {time(s.lastActivityAt)}
              {s.agentName ? ` · ${s.agentName}` : ""}
              {s.needsFollowup ? ` · ${label(FOLLOWUP, s.followupReason)}` : ""}
            </Typography.Text>
          </button>
        </div>
      ))}
    </div>
  );
}
