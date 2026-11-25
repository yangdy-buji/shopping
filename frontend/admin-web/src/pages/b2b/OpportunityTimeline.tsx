import { Button, Empty, Tag, Timeline, Typography } from "antd";
import type { ReactNode } from "react";
import { label } from "../../dict";
import { t } from "../../i18n";
import { chatApi } from "../chat/chatApi";
import { ChatSummaryCard } from "../chat/ChatSummaryCard";
import { time } from "./b2bApi";
import { DIFF_FIELD, OPP_QUEUE, OPP_SOURCE, OPP_STATUS, type TimelineItem } from "./opportunityApi";

const EVENT: Record<string, string> = {
  INQUIRY: t("询盘"),
  ASSIGNED: t("分派"),
  QUEUE: t("队列"),
  STATUS: t("状态"),
  NOTE: t("备注"),
  FOLLOW_UP: t("跟进时间"),
  QUOTE: t("报价"),
  MERGED: t("合并"),
  CHAT: t("聊天"),
  CHAT_SUMMARY: t("会话总结"),
  CONTACT: t("联系人资料"),
  EMAIL: t("邮件"),
  ATTACHMENT: t("附件"),
};
const COLOR: Record<string, string> = { INQUIRY: "blue", STATUS: "green", QUOTE: "cyan", NOTE: "gray", MERGED: "orange" };
const ACTOR: Record<string, string> = { BUYER: t("买家"), SYSTEM: t("系统"), AI: "AI", STAFF: t("员工") };
const ASSIGNED_BY: Record<string, string> = {
  RULE: t("按类目规则"),
  ROTATION: t("轮转"),
  LEAD: t("轮转到主管"),
  MANUAL: t("手工建时指定"),
  CLAIM: t("领取"),
  TRANSFER: t("转交"),
  MERGE: t("合并时继承"),
};
const CHAT_ACTION: Record<string, string> = { HANDOFF: t("需要人工接待"), CLOSED: t("会话已关闭") };
const QUOTE_ACTION: Record<string, string> = { CREATED: t("建草稿"), SENT: t("已发送给买家"), DELETED: t("删除草稿") };

const CONTACT_ACTION: Record<string, string> = { PROFILE: t("更正"), EMAIL: t("更正邮箱，等新邮箱验证"), EMAIL_REVERT: t("撤销邮箱更正"), ADOPT: t("采纳询盘里填写的内容") };
const CONTACT_FIELD: Record<string, string> = { ...DIFF_FIELD, name: t("姓名"), language: t("语言") };

function summary(e: TimelineItem): ReactNode {
  const m = e.meta ?? {};
  switch (e.type) {
    case "INQUIRY":
      return t("{{no}}（来自{{source}}）", { no: m.inquiryNo ?? "", source: label(OPP_SOURCE, m.source) });
    case "ASSIGNED":
      return t("负责人：{{name}}（{{by}}）", { name: e.target?.name ?? "—", by: label(ASSIGNED_BY, m.by) });
    case "STATUS":
      return `${label(OPP_STATUS, e.fromStatus)} → ${label(OPP_STATUS, e.toStatus)}${m.by === "QUOTE" ? t("（发送报价后自动更新）") : ""}`;
    case "QUEUE":
      return `${label(OPP_QUEUE, m.from)} → ${label(OPP_QUEUE, m.to)}${m.by === "MERGE" ? t("（合并时更新）") : ""}`;
    case "FOLLOW_UP":
      return m.nextFollowAt ? t("下次跟进 {{time}}", { time: time(m.nextFollowAt) }) : t("已清除下次跟进时间");
    case "QUOTE":
      return t("{{no}} 第 {{n}} 版：{{action}}", { no: m.quoteNo ?? "", n: m.version ?? "", action: label(QUOTE_ACTION, m.action) });
    case "MERGED":
      return m.into ? t("已合并到 {{no}}", { no: m.into }) : t("并入 {{no}}", { no: m.from ?? "" });
    case "CONTACT":
      return m.action === "EMAIL" || m.action === "EMAIL_REVERT" ? label(CONTACT_ACTION, m.action) : `${label(CONTACT_ACTION, m.action)}：${(m.fields ?? "").split(",").map((f) => label(CONTACT_FIELD, f)).join("、")}`;
    case "CHAT":
      return label(CHAT_ACTION, m.action);
    case "CHAT_SUMMARY":
      return t("第 {{n}} 版，到第 {{seq}} 条", { n: m.versionNo ?? "", seq: m.uptoSeq ?? "" });
    default:
      return null;
  }
}

/** 商机时间线，新的在前；不认识的类型按原样显示。文字一律按纯文本显示。 */
export function OpportunityTimeline({ no, items, onOpenChat }: { no: string; items: TimelineItem[]; onOpenChat?: (sessionId: string, seq?: number) => void }) {
  // 每个对话只展开最新一版总结（时间线新的在前；总结按版本保留，全部版本都在那张卡里）
  const summaries = items.filter((e) => e.type === "CHAT_SUMMARY" && e.refId);
  const latest = new Set(summaries.filter((e, i) => summaries.findIndex((x) => x.refId === e.refId) === i).map((e) => e.id));
  if (items.length === 0) return <Empty description={t("还没有记录")} />;
  return (
    <Timeline
      items={items.map((e) => ({
        key: e.id,
        color: COLOR[e.type ?? ""] ?? "blue",
        children: (
          <div data-testid="b2b-timeline-item">
            <div>
              <b>{label(EVENT, e.type)}</b> · {e.actor?.name ?? label(ACTOR, e.actorType)} · <Typography.Text type="secondary">{time(e.createdAt)}</Typography.Text>
              {e.originOpportunityNo && <Tag style={{ marginInlineStart: 8 }}>{t("来自 {{no}}", { no: e.originOpportunityNo })}</Tag>}
            </div>
            <div>
              {summary(e)}
              {(e.type === "CHAT" || e.type === "CHAT_SUMMARY") && e.refId && onOpenChat ? (
                <Button type="link" size="small" onClick={() => onOpenChat(e.refId!)}>
                  {t("查看对话")}
                </Button>
              ) : null}
            </div>
            {latest.has(e.id) ? (
              <ChatSummaryCard
                // 来了新版就重取
                queryKey={["b2b-opportunity-summaries", no, e.refId, e.id]}
                load={() => chatApi.opportunitySummaries(no, e.refId!)}
                onJump={onOpenChat ? (seq) => onOpenChat(e.refId!, seq) : undefined}
              />
            ) : null}
            {e.note && <div style={{ whiteSpace: "pre-wrap", overflowWrap: "anywhere" }}>{e.note}</div>}
          </div>
        ),
      }))}
    />
  );
}
