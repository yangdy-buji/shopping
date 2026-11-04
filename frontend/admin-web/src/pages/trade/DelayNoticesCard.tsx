import { useQuery } from "@tanstack/react-query";
import { Table, Tag } from "antd";
import { shippingApi, type ShipDelayNotice } from "../fulfillment/shippingApi";

export const DELAY_OUTCOME: Record<string, { label: string; color: string }> = {
  PENDING: { label: "待买家回复", color: "orange" },
  CONSENTED: { label: "买家明确同意", color: "green" },
  DEEMED: { label: "未回复，视为同意", color: "blue" },
  DECLINED: { label: "买家选择取消", color: "red" },
  AUTO_CANCELED: { label: "未同意，系统取消", color: "red" },
  CLOSED: { label: "已失效（已发货或有新通知）", color: "default" },
};

const SOURCE: Record<string, string> = { BUYER_LOGIN: "登录后回复", EMAIL_LINK: "邮件链接", SYSTEM: "系统" };

const at = (v?: string) => (v ? new Date(v).toLocaleString("zh-CN") : "—");

/** 订单详情：FTC 延迟通知记录与买家回复（管理后台 #10；只读，查询失败或没有记录时不展示）。 */
export function DelayNoticesCard({ orderNo }: { orderNo: string }) {
  const q = useQuery({ queryKey: ["admin-order-delay-notices", orderNo], queryFn: () => shippingApi.delayNotices(orderNo), retry: false });
  const rows = q.data ?? [];
  if (!rows.length) return null;
  return (
    <Table<ShipDelayNotice>
      title={() => "FTC 延迟通知"}
      rowKey={(r) => `${r.deliveryNo}-${r.seq}`}
      size="small"
      pagination={false}
      dataSource={rows}
      columns={[
        { title: "发货单", dataIndex: "deliveryNo" },
        { title: "次数", dataIndex: "seq" },
        { title: "原期限", dataIndex: "originalShipBy" },
        { title: "新预计发货日", dataIndex: "newShipBy", render: (v?: string) => v ?? "无法给出" },
        { title: "须明确同意", dataIndex: "consentRequired", render: (v: boolean) => (v ? "是" : "否") },
        { title: "回复截止", dataIndex: "consentDeadlineAt", render: at },
        {
          title: "状态",
          dataIndex: "outcome",
          render: (v: string) => <Tag color={DELAY_OUTCOME[v]?.color}>{DELAY_OUTCOME[v]?.label ?? v}</Tag>,
        },
        { title: "回复时间", dataIndex: "respondedAt", render: at },
        { title: "来源", dataIndex: "responseSource", render: (v?: string) => (v ? (SOURCE[v] ?? v) : "—") },
      ]}
    />
  );
}
