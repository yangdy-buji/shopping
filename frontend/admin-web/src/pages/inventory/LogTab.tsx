import { useQuery } from "@tanstack/react-query";
import { Input, Space, Table } from "antd";
import { useState } from "react";
import { adminApi, type StockLogItem } from "../../api";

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
      <Space style={{ marginBottom: 16 }}>
        <Input.Search aria-label="按 offerId 查询" placeholder="offerId" allowClear onSearch={(v) => { setPage(1); setOfferId(v || undefined); }} />
        <Input.Search aria-label="按业务单号查询" placeholder="业务单号" allowClear onSearch={(v) => { setPage(1); setBizNo(v || undefined); }} />
      </Space>
      <Table<StockLogItem>
        rowKey="id"
        loading={logs.isPending}
        dataSource={logs.data?.items}
        pagination={{ current: page, pageSize: 50, total: logs.data?.total, onChange: setPage }}
        columns={[
          { title: "时间", dataIndex: "createdAt", render: (v: string) => (v ? new Date(v).toLocaleString("zh-CN") : "") },
          { title: "offerId", dataIndex: "offerId" },
          { title: "类型", dataIndex: "bizType" },
          { title: "业务单号", dataIndex: "bizNo" },
          { title: "可售", render: (_, r) => `${signed(r.deltaAvailable)} → ${r.afterAvailable}` },
          { title: "预占", render: (_, r) => `${signed(r.deltaLocked)} → ${r.afterLocked}` },
          { title: "已扣减未出库", render: (_, r) => `${signed(r.deltaCommitted)} → ${r.afterCommitted}` },
          { title: "残次", render: (_, r) => `${signed(r.deltaDefective)} → ${r.afterDefective}` },
          { title: "操作人", dataIndex: "operator" },
          { title: "原因", dataIndex: "reason" },
        ]}
      />
    </>
  );
}
