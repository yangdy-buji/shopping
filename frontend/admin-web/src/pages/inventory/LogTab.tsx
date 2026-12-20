import { useQuery } from "@tanstack/react-query";
import { Card, Input, Space, Table, Tag } from "antd";
import { label } from "../../dict";
import { useState } from "react";
import { adminApi, type StockLogItem } from "../../api";
import { t } from "../../i18n";
import { formatSiteTime } from "../../siteTime";

/** 流水类型（与后端 StockBizType 一致）的中文名；未登记的原样显示。 */
const BIZ_TYPE: Record<string, string> = {
  INIT: t("期初"),
  ADJUST: t("调整"),
  STOCKTAKE: t("盘点"),
  LOCK: t("下单预占"),
  UNLOCK: t("释放预占"),
  DEDUCT: t("支付扣减"),
  SHIP: t("发货出库"),
  RESTORE: t("退回可售"),
  RESTORE_DEFECTIVE: t("退回残次"),
  SCRAP: t("残次销毁"),
  RTV: t("残次退供应商"),
  LIQUIDATE: t("残次清货"),
  HAZMAT_DISPOSAL: t("危险品处置"),
  RESHIP_DEDUCT: t("补发扣减"),
  REALLOCATE_OUT: t("改派转出"),
  REALLOCATE_IN: t("改派转入"),
  SUPPLIER_SYNC: t("供应商库存同步"),
};
const signed = (v?: string) => (v && !v.startsWith("-") && v !== "0" ? `+${v}` : v);

/** 库存流水：每次变动的变动量与结果量，可按 offerId、业务单号（订单号、发货单号、售后单号、调整单号）查询。 */
export function LogTab() {
  const [page, setPage] = useState(1);
  const [offerId, setOfferId] = useState<string>();
  const [bizNo, setBizNo] = useState<string>();
  const logs = useQuery({
    queryKey: ["inv-logs", page, offerId, bizNo],
    queryFn: () => adminApi.stockLogs({ page, size: 50, offerId, bizNo }),
  });
  return (
    <>
      <Card size="small" style={{ marginBottom: 16 }}>
        <Space wrap>
          <Input.Search aria-label={t("按 offerId 查询")} placeholder={t("商品 ID")} style={{ width: 240 }} allowClear onSearch={(v) => { setPage(1); setOfferId(v || undefined); }} />
          <Input.Search aria-label={t("按业务单号查询")} placeholder={t("订单号、发货单号、售后单号或调整单号")} style={{ width: 320 }} allowClear onSearch={(v) => { setPage(1); setBizNo(v || undefined); }} />
        </Space>
      </Card>
      <Table<StockLogItem>
        rowKey="id"
        size="middle"
        sticky={{ offsetHeader: 56 }}
        scroll={{ x: 1300, y: "calc(100vh - 450px)" }}
        loading={logs.isPending}
        dataSource={logs.data?.items}
        pagination={{ current: page, pageSize: 50, total: logs.data?.total, onChange: setPage, showTotal: (n) => t("共 {{n}} 条", { n }) }}
        columns={[
          { title: t("时间"), dataIndex: "createdAt", width: 170, render: (v: string) => (v ? formatSiteTime(v) : "") },
          { title: t("商品 ID"), dataIndex: "offerId", width: 190 },
          { title: t("类型"), dataIndex: "bizType", width: 130, render: (v?: string) => <Tag>{label(BIZ_TYPE, v)}</Tag> },
          { title: t("业务单号"), dataIndex: "bizNo", width: 180 },
          { title: t("可售"), width: 100, align: "right", render: (_, r) => `${signed(r.deltaAvailable)} → ${r.afterAvailable}` },
          { title: t("预占"), width: 100, align: "right", render: (_, r) => `${signed(r.deltaLocked)} → ${r.afterLocked}` },
          { title: t("待出库"), width: 100, align: "right", onHeaderCell: () => ({ title: t("已扣减未出库") }), render: (_, r) => `${signed(r.deltaCommitted)} → ${r.afterCommitted}` },
          { title: t("残次"), width: 100, align: "right", render: (_, r) => `${signed(r.deltaDefective)} → ${r.afterDefective}` },
          { title: t("操作人"), dataIndex: "operator", width: 120 },
          { title: t("原因"), dataIndex: "reason", ellipsis: true },
        ]}
      />
    </>
  );
}
