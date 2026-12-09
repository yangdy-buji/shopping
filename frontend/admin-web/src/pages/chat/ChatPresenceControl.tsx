import { useQuery, useQueryClient } from "@tanstack/react-query";
import { errorMessage } from "@yuanyuan/api-client";
import { App, Badge, Select, Tooltip } from "antd";
import { useEffect } from "react";
import { Link } from "react-router";
import { t } from "../../i18n";
import { chatApi, DESK_KEY, DESK_POLL_MS, pollEvery, PRESENCE, PRESENCE_KEY, unreadCount, type ChatOverview } from "./chatApi";

const HEARTBEAT_MS = 30_000;

/** 我的在线状态（30 秒心跳，后台标签页也跳；心跳不改状态）。 */
export function useChatPresence(enabled: boolean) {
  return useQuery({
    meta: { silentError: true },
    queryKey: PRESENCE_KEY,
    queryFn: chatApi.heartbeat,
    enabled,
    refetchInterval: HEARTBEAT_MS,
    refetchIntervalInBackground: true,
  });
}

/** 坐席台各队列（5 秒一次；标签页在后台 15 秒一次，回到前台立即取）。 */
export function useChatDesk(enabled: boolean) {
  return useQuery<ChatOverview>({
    meta: { silentError: true },
    queryKey: DESK_KEY,
    queryFn: chatApi.desk,
    enabled,
    staleTime: 0,
    refetchInterval: () => pollEvery(DESK_POLL_MS),
    refetchIntervalInBackground: true,
  });
}

const plainTitle = () => document.title.replace(/^\(\d+\) /, "");

/** 标签页标题前的未读数；没有未读或离开时恢复原标题。 */
function useUnreadTitle(count: number) {
  useEffect(() => {
    if (!count) return;
    document.title = `(${count}) ${plainTitle()}`;
    return () => {
      // 只去掉自己加的前缀：期间别处改过标题也不会被改回旧的
      document.title = plainTitle();
    };
  }, [count]);
}

/**
 * 聊天接待状态（设计 22-B2B 贸易站 §6.2）：放在后台顶部，打开后台任意页面都跳心跳，坐席去看商机时不会变成离线；
 * 在线或暂离时顺带取队列，把待处理数放进标题与角标。聊天开关关着时不显示。
 */
export function ChatPresenceControl() {
  const { message } = App.useApp();
  const qc = useQueryClient();
  const presence = useChatPresence(true);
  const status = presence.data?.status;
  const serving = !!presence.data?.enabled && (status === "ONLINE" || status === "AWAY");
  const desk = useChatDesk(serving);
  const unread = serving ? unreadCount(desk.data) : 0;
  useUnreadTitle(unread);
  useEffect(() => {
    if (!serving) return;
    // 关页面不等 90 秒：约 35 秒后按离线；刷新、还开着别的标签页时下一次心跳就恢复
    const onHide = () => void chatApi.leave().catch(() => undefined);
    window.addEventListener("pagehide", onHide);
    return () => window.removeEventListener("pagehide", onHide);
  }, [serving]);
  if (!presence.data?.enabled) return null;
  return (
    <span style={{ display: "inline-flex", alignItems: "center", gap: 8 }}>
      <Tooltip title={t("正在接待 {{serving}} / {{capacity}}", { serving: presence.data.serving, capacity: presence.data.capacity })}>
        <Badge count={unread} size="small">
          <Link to="/chat/desk">{t("在线接待")}</Link>
        </Badge>
      </Tooltip>
      <Select
        size="small"
        aria-label={t("接待状态")}
        style={{ width: 90 }}
        value={status}
        options={Object.entries(PRESENCE).map(([value, text]) => ({ value, label: text }))}
        onChange={async (next: string) => {
          try {
            qc.setQueryData(PRESENCE_KEY, await chatApi.setPresence(next));
          } catch (e) {
            message.error(errorMessage(e, t("操作失败")));
          }
        }}
      />
    </span>
  );
}
