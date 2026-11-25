import { keepPreviousData, useQuery, useQueryClient } from "@tanstack/react-query";
import { errorMessage, newIdempotencyKey } from "@yuanyuan/api-client";
import { Alert, App, Button, Descriptions, Empty, Input, List, Modal, Popconfirm, Segmented, Select, Space, Spin, Tag, Timeline, Tooltip, Typography } from "antd";
import { useEffect, useRef, useState, type KeyboardEvent } from "react";
import { Link } from "react-router";
import { label } from "../../dict";
import { t } from "../../i18n";
import { useAttempt } from "../b2b/b2bApi";
import { LoadError } from "../b2b/LoadError";
import { useChatPresence } from "./ChatPresenceControl";
import {
  chatApi,
  DESK_KEY,
  EVENT_REASON,
  EVENT_TYPE,
  FOLLOWUP,
  isConflict,
  isUnauthenticated,
  LANGUAGE,
  PRESENCE_KEY,
  SENDER,
  STATUS,
  STATUS_COLOR,
  time,
  useChatPerms,
  type ChatAction,
  type ChatMessage,
  type ChatSession,
} from "./chatApi";
import { newer, useChatFeed } from "./useChatFeed";

export const TEXT_MAX = 4000;

/** 还没发出去的内容：换会话再回来还在。 */
export type Drafts = Map<string, string>;

type View = "original" | "translation";

/** 译文（步 4 填）：取中文，没有就显示原文。 */
const shown = (m: ChatMessage, view: View) => (view === "translation" ? (m.translations?.zh ?? m.text) : m.text);

function Bubble({ m, view, staffId }: { m: ChatMessage; view: View; staffId?: string }) {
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

function TransferModal({ staffId, onPick, onClose }: { staffId?: string; onPick: (agentId: string) => Promise<boolean>; onClose: () => void }) {
  const agents = useQuery({ queryKey: ["chat-agents"], queryFn: chatApi.agents, staleTime: 0 });
  const [to, setTo] = useState<string>();
  const [busy, setBusy] = useState(false);
  const options = (agents.data ?? [])
    .filter((a) => a.agentId !== staffId && a.status === "ONLINE")
    .map((a) => ({
      value: a.agentId ?? "",
      label: t("{{name}}（接待 {{serving}} / {{capacity}}）", { name: a.name ?? a.agentId, serving: a.serving, capacity: a.capacity }),
      disabled: !a.available,
    }));
  return (
    <Modal
      open
      title={t("转交会话")}
      okText={t("转交")}
      okButtonProps={{ disabled: !to, loading: busy }}
      onCancel={onClose}
      onOk={async () => {
        if (!to) return;
        setBusy(true);
        if (await onPick(to)) onClose();
        else setBusy(false);
      }}
    >
      {agents.error ? <LoadError error={agents.error} onRetry={() => void agents.refetch()} /> : null}
      {agents.isSuccess && !options.length ? (
        <Alert type="info" showIcon message={t("没有其他在线的坐席")} />
      ) : (
        <Select aria-label={t("转交给")} style={{ width: "100%" }} placeholder={t("选择在线的坐席")} loading={agents.isPending} value={to} options={options} onChange={setTo} />
      )}
    </Modal>
  );
}

function Context({ id, session }: { id: string; session: ChatSession }) {
  const perms = useChatPerms();
  const detail = useQuery({
    // 会话有实质变化才重取（每条消息都会加版本，不按版本取）
    queryKey: ["chat-session", id, session.status, session.agentId, session.listingSlug, session.opportunityNo, session.contactSubmitted, session.needsFollowup],
    queryFn: () => chatApi.detail(id),
    placeholderData: keepPreviousData,
  });
  const d = detail.data;
  const listing = d?.listings?.find((l) => l.slug === session.listingSlug);
  const name = (l: { slug?: string; refNo?: string | null; titleZh?: string | null; titleEn?: string | null }) =>
    [l.refNo, l.titleZh || l.titleEn || l.slug].filter(Boolean).join(" ");
  const listed = session.listSlugs ?? [];
  return (
    <div>
      {detail.error ? <LoadError error={detail.error} onRetry={() => void detail.refetch()} /> : null}
      <Descriptions
        column={1}
        size="small"
        title={t("买家上下文")}
        items={[
          { key: "lang", label: t("语言"), children: label(LANGUAGE, session.language) },
          { key: "page", label: t("所在页面"), children: <span style={{ overflowWrap: "anywhere" }}>{session.page ?? "—"}</span> },
          { key: "listing", label: t("当前商品"), children: session.listingSlug ? name(listing ?? { slug: session.listingSlug }) : "—" },
          {
            key: "contact",
            label: t("联系人"),
            children: d?.contact ? (
              <span>
                {d.contact.name} {d.contact.email}
              </span>
            ) : session.signedIn ? (
              t("已登录的采购商")
            ) : session.contactSubmitted ? (
              t("已提交联系方式")
            ) : (
              t("访客")
            ),
          },
          {
            key: "opp",
            label: t("商机"),
            children: session.opportunityNo ? (
              perms.canOpportunity ? (
                <Link to={`/b2b/opportunities/${session.opportunityNo}`} target="_blank">
                  {session.opportunityNo}
                </Link>
              ) : (
                session.opportunityNo
              )
            ) : (
              "—"
            ),
          },
          { key: "created", label: t("开始时间"), children: time(session.createdAt) },
        ]}
      />
      <Typography.Title level={5}>{t("选品清单（{{n}}）", { n: listed.length })}</Typography.Title>
      {listed.length ? (
        <List
          size="small"
          dataSource={listed.map((slug) => d?.listings?.find((l) => l.slug === slug) ?? { slug })}
          renderItem={(l) => <List.Item style={{ padding: "4px 0" }}>{name(l)}</List.Item>}
        />
      ) : (
        <Typography.Text type="secondary">{t("清单为空")}</Typography.Text>
      )}
      <Typography.Title level={5}>{t("处理记录")}</Typography.Title>
      <Timeline
        items={(d?.events ?? []).map((e, i) => ({
          key: i,
          children: (
            <div>
              <div>
                {label(EVENT_TYPE, e.type)}
                {e.to ? ` → ${label(STATUS, e.to)}` : ""}
                {e.reason ? ` · ${label(EVENT_REASON, e.reason)}` : ""}
              </div>
              <Typography.Text type="secondary" style={{ fontSize: 12 }}>
                {e.actorName ?? label(SENDER, e.actor)} · {time(e.at)}
              </Typography.Text>
            </div>
          ),
        }))}
      />
    </div>
  );
}

/** 一个会话：消息、动作、输入框与买家上下文。listed 是队列里看到的这个会话（可能比连接先知道变化）。 */
export function Conversation({ id, listed, drafts, deskEnabled }: { id: string; listed?: ChatSession; drafts: Drafts; deskEnabled: boolean }) {
  const { message } = App.useApp();
  const qc = useQueryClient();
  const perms = useChatPerms();
  const feed = useChatFeed(id);
  const session = newer(feed.session, listed && (listed.version ?? 0) > (feed.session?.version ?? -1) ? listed : undefined);
  const presence = useChatPresence(perms.canServe);
  const attempt = useAttempt();
  const [busy, setBusy] = useState<ChatAction>();
  const [transferring, setTransferring] = useState(false);
  const [view, setView] = useState<View>("original");
  const [text, setText] = useState(() => drafts.get(id) ?? "");
  const [sending, setSending] = useState(false);
  const pending = useRef<{ clientMessageId: string; text: string }>(undefined);
  const box = useRef<HTMLDivElement>(null);
  const stick = useRef(true);

  const last = feed.messages.length ? feed.messages[feed.messages.length - 1].seq : 0;
  useEffect(() => {
    // 在底部时跟着新消息滚；往上翻看历史时不打断
    if (box.current && stick.current) box.current.scrollTop = box.current.scrollHeight;
  }, [last, view]);

  const unauthenticated = isUnauthenticated(feed.error);
  useEffect(() => {
    // 登录已失效：让布局去判断并跳登录页
    if (unauthenticated) void qc.invalidateQueries({ queryKey: ["admin-session"] });
  }, [unauthenticated, qc]);

  const write = (v: string) => {
    setText(v);
    if (v) drafts.set(id, v);
    else drafts.delete(id);
  };

  const refresh = () => {
    void qc.invalidateQueries({ queryKey: DESK_KEY });
    void qc.invalidateQueries({ queryKey: PRESENCE_KEY });
  };

  const act = async (action: ChatAction, payload: unknown, call: (key: string) => Promise<ChatSession>): Promise<boolean> => {
    setBusy(action);
    try {
      feed.update(await attempt(`${id}:${action}`, payload, call));
      return true;
    } catch (e) {
      message.error(errorMessage(e, t("操作失败")));
      return false;
    } finally {
      setBusy(undefined);
      refresh();
    }
  };

  const can = (a: ChatAction) => !!session?.actions?.includes(a);
  const offline = presence.data?.status !== "ONLINE";
  const away = presence.data?.status !== "ONLINE" && presence.data?.status !== "AWAY";

  const send = async () => {
    const body = text.trim();
    if (!body || sending || !can("SEND")) return;
    // 同一段内容重试沿用同一个号：上次其实发出去了也不会发两条
    if (pending.current?.text !== body) pending.current = { clientMessageId: newIdempotencyKey(), text: body };
    setSending(true);
    try {
      feed.add([await chatApi.send(id, pending.current.clientMessageId, body)]);
      pending.current = undefined;
      stick.current = true;
      write("");
      void qc.invalidateQueries({ queryKey: DESK_KEY });
    } catch (e) {
      message.error(isConflict(e) ? t("会话已不由你接待，消息没有发出") : errorMessage(e, t("消息没有发出，请重试")));
      refresh();
    } finally {
      setSending(false);
    }
  };

  const onKeyDown = (e: KeyboardEvent) => {
    // 输入法组字时的回车是选词，不发送
    if (e.key === "Enter" && !e.shiftKey && !e.nativeEvent.isComposing) {
      e.preventDefault();
      void send();
    }
  };

  if (feed.mode === "stopped") return <LoadError error={feed.error} onRetry={feed.restart} />;
  if (!session) return feed.error ? <LoadError error={feed.error} onRetry={feed.restart} /> : <Spin />;

  return (
    <div style={{ display: "flex", gap: 16, flexWrap: "wrap" }}>
      <div style={{ flex: "1 1 420px", minWidth: 0 }}>
        <Space wrap style={{ marginBottom: 8 }}>
          <Typography.Text strong>{session.sessionNo}</Typography.Text>
          <Tag color={STATUS_COLOR[session.status ?? ""]}>{label(STATUS, session.status)}</Tag>
          {session.agentName ? <Tag>{session.agentName}</Tag> : null}
          <Tag color={session.buyerOnline ? "green" : "default"}>{session.buyerOnline ? t("买家在线") : t("买家不在线")}</Tag>
          {session.needsFollowup ? <Tag color="orange">{t("待跟进：{{reason}}", { reason: label(FOLLOWUP, session.followupReason) })}</Tag> : null}
          {feed.mode === "polling" ? (
            <Tooltip title={t("实时连接不可用，每 5 秒刷新一次")}>
              <Tag color="orange">{t("轮询中")}</Tag>
            </Tooltip>
          ) : null}
          {feed.mode === "reconnecting" ? <Tag color="orange">{t("正在重连")}</Tag> : null}
        </Space>
        <div style={{ marginBottom: 8 }}>
          <Space wrap>
            {can("ACCEPT") ? (
              <Tooltip title={offline ? t("切换到在线才能接起") : undefined}>
                <Button
                  type="primary"
                  disabled={offline || !deskEnabled}
                  loading={busy === "ACCEPT"}
                  onClick={() => void act("ACCEPT", null, (key) => chatApi.accept(id, key))}
                >
                  {t("接起")}
                </Button>
              </Tooltip>
            ) : null}
            {can("TAKE_OVER") ? (
              <Tooltip title={away ? t("切换到在线或暂离才能接管") : undefined}>
                <Button
                  disabled={away || !deskEnabled}
                  loading={busy === "TAKE_OVER"}
                  onClick={() => void act("TAKE_OVER", null, (key) => chatApi.takeOver(id, key))}
                >
                  {t("接管")}
                </Button>
              </Tooltip>
            ) : null}
            {can("TRANSFER") ? (
              <Button disabled={!deskEnabled} onClick={() => setTransferring(true)}>
                {t("转交")}
              </Button>
            ) : null}
            {can("END") ? (
              <Popconfirm title={t("结束这个会话？买家 7 天内可以继续。")} onConfirm={() => act("END", null, (key) => chatApi.end(id, key))}>
                <Button loading={busy === "END"}>{t("结束会话")}</Button>
              </Popconfirm>
            ) : null}
            {can("CLEAR_FOLLOWUP") ? (
              <Button loading={busy === "CLEAR_FOLLOWUP"} onClick={() => void act("CLEAR_FOLLOWUP", session.followupAt, (key) => chatApi.clearFollowup(id, key))}>
                {t("清除待跟进")}
              </Button>
            ) : null}
            <Segmented<View>
              value={view}
              onChange={setView}
              options={[
                { value: "original", label: t("原文") },
                { value: "translation", label: t("译文") },
              ]}
            />
          </Space>
        </div>
        <div
          ref={box}
          role="log"
          aria-label={t("会话消息")}
          onScroll={(e) => {
            const el = e.currentTarget;
            stick.current = el.scrollHeight - el.scrollTop - el.clientHeight < 40;
          }}
          style={{ height: "52vh", overflowY: "auto", border: "1px solid #f0f0f0", borderRadius: 8, padding: 12, background: "#fff" }}
        >
          {feed.messages.length ? (
            feed.messages.map((m) => <Bubble key={m.seq} m={m} view={view} staffId={perms.staffId} />)
          ) : feed.mode === "loading" ? (
            <Spin />
          ) : (
            <Empty description={t("还没有消息")} />
          )}
        </div>
        {can("SEND") ? (
          <div style={{ marginTop: 8 }}>
            <Input.TextArea
              aria-label={t("回复")}
              value={text}
              maxLength={TEXT_MAX}
              autoSize={{ minRows: 2, maxRows: 6 }}
              placeholder={t("回车发送，Shift + 回车换行")}
              onChange={(e) => write(e.target.value)}
              onKeyDown={onKeyDown}
            />
            <Button type="primary" style={{ marginTop: 8 }} disabled={!text.trim() || !deskEnabled} loading={sending} onClick={() => void send()}>
              {t("发送")}
            </Button>
          </div>
        ) : (
          <Typography.Paragraph type="secondary" style={{ marginTop: 8 }}>
            {session.status === "CLOSED" ? t("会话已结束") : t("只读：接起或接管后才能回复")}
          </Typography.Paragraph>
        )}
      </div>
      <div style={{ flex: "0 1 300px", minWidth: 240 }}>
        <Context id={id} session={session} />
      </div>
      {transferring ? (
        <TransferModal
          staffId={perms.staffId}
          onPick={(agentId) => act("TRANSFER", agentId, (key) => chatApi.transfer(id, agentId, key))}
          onClose={() => setTransferring(false)}
        />
      ) : null}
    </div>
  );
}
