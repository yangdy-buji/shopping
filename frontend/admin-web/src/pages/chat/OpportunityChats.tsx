import { useQuery, useQueryClient } from "@tanstack/react-query";
import { ApiError } from "@yuanyuan/api-client";
import { Button, Drawer, Empty, Segmented, Select, Space, Spin, Tag, Typography } from "antd";
import { useEffect, useRef, useState } from "react";
import { Link } from "react-router";
import { label } from "../../dict";
import { t } from "../../i18n";
import { LoadError } from "../b2b/LoadError";
import { chatApi, isFinal, STATUS, STATUS_COLOR, time, translateFailure, useChatPerms, type ChatMessage, type OpportunityChat } from "./chatApi";
import { MessageBubble, scrollToSeq, untranslated, type MessageView } from "./MessageBubble";

const PAGE = 200;

/** 商机的原始对话列表（不含正文），新的在前。 */
export function useOpportunityChats(no: string) {
  return useQuery({ meta: { silentError: true }, queryKey: ["b2b-opportunity-chats", no], queryFn: () => chatApi.opportunityChats(no) });
}

async function wholeTranscript(no: string, id: string): Promise<ChatMessage[]> {
  const all: ChatMessage[] = [];
  for (;;) {
    const page = (await chatApi.opportunityTranscript(no, id, all[all.length - 1]?.seq ?? 0)).items ?? [];
    all.push(...page);
    if (page.length < PAGE) return all;
  }
}

const deskPath = (id?: string) => `/chat/desk?session=${id ?? ""}`;

/** 商机详情里的两个入口；没有关联对话时不显示。onOpen 不带会话号 = 最近的那个。 */
export function OpportunityChatEntry({ no, onOpen }: { no: string; onOpen: (sessionId: string) => void }) {
  const perms = useChatPerms();
  const chats = useOpportunityChats(no);
  // 404 由详情页自己处理（商机被领走、转走）
  if (chats.error && !(chats.error instanceof ApiError && chats.error.status === 404)) {
    return <LoadError error={chats.error} onRetry={() => void chats.refetch()} />;
  }
  const items = chats.data ?? [];
  if (!items.length) return null;
  const latest = items[0].session?.id ?? "";
  const total = items.reduce((n, c) => n + (c.messageCount ?? 0), 0);
  return (
    <Space wrap>
      <Button onClick={() => onOpen(latest)}>{t("查看原始对话 {{n}} 条", { n: total })}</Button>
      {perms.canServe || perms.canManage ? (
        <Link to={deskPath(latest)} target="_blank">
          <Button>{t("接入聊天")}</Button>
        </Link>
      ) : null}
    </Space>
  );
}

/** 原始对话抽屉（只读）。看自己没接待过的对话会记审计。原文不进查询缓存：关掉抽屉即丢。 */
export function OpportunityChatDrawer({ no, sessionId, seq, onClose }: { no: string; sessionId: string; seq?: number; onClose: () => void }) {
  const perms = useChatPerms();
  const qc = useQueryClient();
  const [id, setId] = useState(sessionId);
  const [view, setView] = useState<MessageView>("original");
  const chats = useOpportunityChats(no);
  const items: OpportunityChat[] = chats.data ?? [];
  const session = items.find((c) => c.session?.id === id)?.session;
  const key = ["b2b-opportunity-transcript", no, id];
  const log = useRef<HTMLDivElement>(null);
  const [translating, setTranslating] = useState(false);
  const [note, setNote] = useState("");
  const transcript = useQuery({ meta: { silentError: true },
    queryKey: key,
    queryFn: () => wholeTranscript(no, id),
    gcTime: 0,
    staleTime: Infinity,
    retry: (count, e) => !isFinal(e) && count < 1,
  });
  const focus = id === sessionId ? seq : undefined;
  const loaded = !!transcript.data?.length;
  useEffect(() => {
    if (loaded && focus) scrollToSeq(log.current, focus);
  }, [loaded, focus]);

  /** 切到译文时补译一次：调模型，只在需要时。 */
  const show = async (v: MessageView) => {
    setView(v);
    setNote("");
    if (v !== "translation" || translating || !transcript.data?.some((m) => untranslated(m) && !m.translationFailed)) return;
    setTranslating(true);
    try {
      const items = (await chatApi.opportunityTranslate(no, id)).items ?? [];
      const bySeq = new Map(items.map((m) => [m.seq, m]));
      qc.setQueryData<ChatMessage[]>(key, (old) => old?.map((m) => bySeq.get(m.seq) ?? m));
      if (items.some((m) => untranslated(m) && !m.translationFailed)) setNote(t("翻译没有打开，显示原文"));
    } catch (e) {
      setNote(translateFailure(e));
    } finally {
      setTranslating(false);
    }
  };
  return (
    <Drawer open width={560} title={t("原始对话")} onClose={onClose}>
      <Space wrap style={{ marginBottom: 12 }}>
        {items.length > 1 ? (
          <Select
            aria-label={t("选择对话")}
            value={id}
            style={{ minWidth: 260 }}
            options={items.map((c) => ({
              value: c.session?.id ?? "",
              label: t("{{no}} · {{time}} · {{n}} 条", { no: c.session?.sessionNo ?? "", time: time(c.session?.createdAt), n: c.messageCount ?? 0 }),
            }))}
            onChange={setId}
          />
        ) : (
          <Typography.Text strong>{session?.sessionNo}</Typography.Text>
        )}
        {session ? <Tag color={STATUS_COLOR[session.status ?? ""]}>{label(STATUS, session.status)}</Tag> : null}
        <Segmented<MessageView>
          value={view}
          onChange={(v) => void show(v)}
          options={[
            { value: "original", label: t("原文") },
            { value: "translation", label: t("译文") },
          ]}
        />
        {translating ? <Spin size="small" aria-label={t("正在翻译")} /> : null}
        {note ? <Typography.Text type="secondary">{note}</Typography.Text> : null}
        {perms.canServe || perms.canManage ? (
          <Link to={deskPath(id)} target="_blank">
            {t("在坐席台打开")}
          </Link>
        ) : null}
      </Space>
      {transcript.error ? <LoadError error={transcript.error} onRetry={() => void transcript.refetch()} /> : null}
      {transcript.isPending ? <Spin /> : null}
      {transcript.data && !transcript.data.length ? <Empty description={t("还没有消息")} /> : null}
      <div role="log" aria-label={t("会话消息")} ref={log}>
        {(transcript.data ?? []).map((m) => (
          <MessageBubble key={m.seq} m={m} view={view} staffId={perms.staffId} highlighted={m.seq === focus} />
        ))}
      </div>
    </Drawer>
  );
}
