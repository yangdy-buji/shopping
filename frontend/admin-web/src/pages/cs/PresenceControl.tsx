import { useQuery, useQueryClient } from "@tanstack/react-query";
import { errorMessage, request } from "@yuanyuan/api-client";
import { App, Select } from "antd";
import { t } from "../../i18n";

const path = "/api/admin/v1/cs/presence";
export const PRESENCE: Record<string, string> = { ONLINE: t("在线"), AWAY: t("离开"), OFFLINE: t("离线") };
const HEARTBEAT_MS = 60_000;

/**
 * 坐席在线状态（客服 §6，变更 iteration-5 #491）：后台开着就每分钟心跳，心跳停了约 5 分钟后按离线算；手动选离开、离线后不再分到新工单，心跳不会改回。
 * 只影响自动分派。App.useApp 在没有 antd App 的布局测试里同样可用（回落到静态方法）。
 */
export function PresenceControl() {
  const { message } = App.useApp();
  const qc = useQueryClient();
  const presence = useQuery({
    meta: { silentError: true }, // 后台心跳，失败不打扰
    queryKey: ["cs-presence"],
    queryFn: () => request<{ status?: string }>(`${path}/heartbeat`, { method: "POST" }),
    refetchInterval: HEARTBEAT_MS,
    refetchIntervalInBackground: true,
  });
  if (!presence.data) {
    return null;
  }
  return (
    <Select
      size="small"
      aria-label={t("在线状态")}
      style={{ width: 90 }}
      value={presence.data.status}
      options={Object.entries(PRESENCE).map(([value, label]) => ({ value, label }))}
      onChange={async (status: string) => {
        try {
          await request(path, { method: "PUT", body: { status } });
          qc.setQueryData(["cs-presence"], { status });
        } catch (e) {
          message.error(errorMessage(e, t("操作失败")));
        }
      }}
    />
  );
}
