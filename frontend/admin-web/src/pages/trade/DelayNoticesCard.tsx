import { useQuery } from "@tanstack/react-query";
import { Table, Tag } from "antd";
import { shippingApi, type ShipDelayNotice } from "../fulfillment/shippingApi";
import { t } from "../../i18n";
import { formatSiteTime } from "../../siteTime";

export const DELAY_OUTCOME: Record<string, { label: string; color: string }> = {
  PENDING: { label: t("待买家回复"), color: "orange" },
  CONSENTED: { label: t("买家明确同意"), color: "green" },
  DEEMED: { label: t("未回复，视为同意"), color: "blue" },
  DECLINED: { label: t("买家选择取消"), color: "red" },
  AUTO_CANCELED: { label: t("未同意，系统取消"), color: "red" },
  CLOSED: { label: t("已失效（已发货或有新通知）"), color: "default" },
};

const SOURCE: Record<string, string> = { BUYER_LOGIN: t("登录后回复"), EMAIL_LINK: t("邮件链接"), SYSTEM: t("系统") };

const at = (v?: string) => (v ? formatSiteTime(v) : "—");

/** 订单详情：FTC 延迟通知记录与买家回复（管理后台 #10；只读，查询失败或没有记录时不展示）。 */
export function DelayNoticesCard({ orderNo }: { orderNo: string }) {
  const q = useQuery({ queryKey: ["admin-order-delay-notices", orderNo], queryFn: () => shippingApi.delayNotices(orderNo), retry: false });
  const rows = q.data ?? [];
  if (!rows.length) return null;
  return (
    <Table<ShipDelayNotice>
      title={() => t("FTC 延迟通知")}
      rowKey={(r) => `${r.deliveryNo}-${r.seq}`}
      size="small"
      pagination={false}
      dataSource={rows}
      columns={[
        { title: t("发货单"), dataIndex: "deliveryNo" },
        { title: t("次数"), dataIndex: "seq" },
        { title: t("原期限"), dataIndex: "originalShipBy" },
        { title: t("新预计发货日"), dataIndex: "newShipBy", render: (v?: string) => v ?? t("无法给出") },
        { title: t("须明确同意"), dataIndex: "consentRequired", render: (v: boolean) => (v ? t("是") : t("否")) },
        { title: t("回复截止"), dataIndex: "consentDeadlineAt", render: at },
        {
          title: t("状态"),
          dataIndex: "outcome",
          render: (v: string) => <Tag color={DELAY_OUTCOME[v]?.color}>{DELAY_OUTCOME[v]?.label ?? v}</Tag>,
        },
        { title: t("回复时间"), dataIndex: "respondedAt", render: at },
        { title: t("来源"), dataIndex: "responseSource", render: (v?: string) => (v ? (SOURCE[v] ?? v) : "—") },
      ]}
    />
  );
}
