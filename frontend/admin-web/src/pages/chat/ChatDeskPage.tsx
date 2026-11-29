import { Alert, Card, Empty, Radio, Typography } from "antd";
import { useState } from "react";
import { useSearchParams } from "react-router";
import { t } from "../../i18n";
import { LoadError } from "../b2b/LoadError";
import { useChatPerms, type ChatOverview, type ChatSession, type QueueKey } from "./chatApi";
import { useChatDesk, useChatPresence } from "./ChatPresenceControl";
import { Conversation, type Drafts } from "./Conversation";
import { HistoryList } from "./HistoryList";
import { SessionList } from "./SessionList";

type Tab = QueueKey | "history";

const TABS: { key: QueueKey; text: string }[] = [
  { key: "waiting", text: t("排队") },
  { key: "mine", text: t("我的") },
  { key: "followup", text: t("待跟进") },
  { key: "ai", text: t("AI 接待") },
  { key: "message", text: t("留言") },
];

const queueItems = (desk: ChatOverview | undefined, key: QueueKey) => desk?.[key]?.items ?? [];

/** 选中的会话在队列里的样子（同一会话可能同时在留言与待跟进）。 */
function findListed(desk: ChatOverview | undefined, id: string | undefined): ChatSession | undefined {
  if (!id) return undefined;
  return TABS.flatMap(({ key }) => queueItems(desk, key)).find((s) => s.id === id);
}

/**
 * 在线接待（设计 22-B2B 贸易站 §6）：队列 5 秒轮询，会话走 SSE、不行改 5 秒轮询。?session= 直接打开一个会话（员工邮件、商机页链进来）。
 * 在线状态与心跳在后台顶部（ChatPresenceControl）。
 */
export function ChatDeskPage() {
  const perms = useChatPerms();
  const [params, setParams] = useSearchParams();
  const selected = params.get("session") ?? undefined;
  const [tab, setTab] = useState<Tab>("waiting");
  const [drafts] = useState<Drafts>(() => new Map());
  const desk = useChatDesk(true);
  const presence = useChatPresence(perms.canServe);
  const open = (s: ChatSession) => setParams({ session: s.id ?? "" });
  const off = desk.data?.enabled === false;
  return (
    <div>
      <Typography.Title level={4} style={{ marginTop: 0 }}>
        {t("在线接待")}
      </Typography.Title>
      {off ? <Alert type="warning" showIcon style={{ marginBottom: 12 }} message={t("在线聊天开关没有打开：只能查看，不能接待。")} /> : null}
      {!off && perms.canServe && presence.data?.status === "OFFLINE" ? (
        <Alert type="info" showIcon style={{ marginBottom: 12 }} message={t("你现在是离线：在右上角切换到在线后，新会话才会排给你。")} />
      ) : null}
      {desk.error ? <LoadError error={desk.error} onRetry={() => void desk.refetch()} /> : null}
      <div style={{ display: "flex", gap: 16, alignItems: "stretch", height: "calc(100vh - 184px)", minHeight: 480 }}>
        <Card
          size="small"
          style={{ flex: "0 0 300px", display: "flex", flexDirection: "column", height: "100%" }}
          styles={{ body: { display: "flex", flexDirection: "column", flex: 1, minHeight: 0 } }}
        >
          <Radio.Group
            aria-label={t("会话队列")}
            optionType="button"
            buttonStyle="solid"
            size="small"
            value={tab}
            onChange={(e) => setTab(e.target.value as Tab)}
            style={{ display: "grid", gridTemplateColumns: "repeat(2, 1fr)", gap: 4, marginBottom: 12, textAlign: "center", whiteSpace: "nowrap" }}
            options={[
              ...TABS.map(({ key, text }) => ({ value: key as Tab, label: `${text}（${desk.data?.[key]?.total ?? 0}）` })),
              { value: "history" as Tab, label: t("历史会话") },
            ]}
          />
          <div style={{ flex: 1, minHeight: 0, overflowY: "auto" }}>
            {tab === "history" ? (
              <HistoryList canManage={perms.canManage} selected={selected} onSelect={open} />
            ) : (
              <>
                <SessionList items={queueItems(desk.data, tab)} loading={desk.isPending} selected={selected} onSelect={open} />
                {(desk.data?.[tab]?.total ?? 0) > queueItems(desk.data, tab).length ? (
                  <Typography.Text type="secondary">{t("只显示最靠前的 {{n}} 个，其余到历史会话里找", { n: queueItems(desk.data, tab).length })}</Typography.Text>
                ) : null}
              </>
            )}
          </div>
        </Card>
        <Card size="small" style={{ flex: "1 1 480px", minWidth: 0, height: "100%", overflowY: "auto" }}>
          {selected ? (
            <Conversation key={selected} id={selected} listed={findListed(desk.data, selected)} drafts={drafts} deskEnabled={!off} />
          ) : (
            <Empty description={t("从左侧选择一个会话")} />
          )}
        </Card>
      </div>
    </div>
  );
}
