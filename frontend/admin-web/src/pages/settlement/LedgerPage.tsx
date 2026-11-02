import { useQuery } from "@tanstack/react-query";
import { Card, Empty, Input, Space, Table, Tag, Typography } from "antd";
import { useState } from "react";
import { adminApi, type LedgerBalance, type LedgerJournal } from "../../api";
import { RecognitionCard } from "./RecognitionCard";

type Money = { amount?: string; currency?: string } | undefined;
/** 凭证类型（后台文案）。 */
export const BIZ_TYPE: Record<string, { label: string; color?: string }> = {
  PAY: { label: "收款 / 合同负债", color: "blue" },
  REVENUE: { label: "转收入", color: "green" },
  REFUND: { label: "退款", color: "orange" },
  ADJUSTMENT: { label: "改地址差额", color: "gold" },
  FEE: { label: "手续费" },
  LOGISTICS: { label: "面单费", color: "cyan" },
  COMPENSATION: { label: "赔付", color: "purple" },
};
const fmt = (m: Money) => (m?.amount ? `${m.amount} ${m.currency ?? ""}`.trim() : "");

/**
 * 资金与结算 · 账本查询（settlement:read，只读）：按业务单号（子单号、父单号、退款单号、包裹号、赔付单号）查凭证与分录，查看科目余额。
 * 用于退出演示核对“订单金额、税额与账本合同负债逐笔一致”；迭代 3：按子单号查询时显示收入确认核对（发货 / 签收转收入、确认前后退款冲减），
 * 凭证类型含 REVENUE（转收入）、REFUND（退款冲减）、ADJUSTMENT（改地址差额）、LOGISTICS（面单费）、COMPENSATION（赔付）。
 */
export function LedgerPage() {
  const [bizNo, setBizNo] = useState<string>();
  const [prefix, setPrefix] = useState<string>();
  const journals = useQuery({
    queryKey: ["ledger-journals", bizNo],
    queryFn: () => adminApi.ledgerJournals(bizNo!),
    enabled: !!bizNo,
  });
  const balances = useQuery({ queryKey: ["ledger-balances", prefix], queryFn: () => adminApi.ledgerBalances(prefix) });

  return (
    <Space direction="vertical" size="large" style={{ width: "100%" }}>
      <Card
        title="凭证与分录"
        extra={
          <Input.Search
            placeholder="业务单号：子单号 / 父单号 / 退款单号"
            allowClear
            aria-label="业务单号"
            style={{ width: 320 }}
            onSearch={(v) => setBizNo(v.trim() || undefined)}
          />
        }
      >
        {!bizNo ? (
          <Empty description="输入业务单号查询凭证" />
        ) : (
          <Table<LedgerJournal>
            rowKey="journalNo"
            loading={journals.isFetching}
            dataSource={journals.data}
            pagination={false}
            columns={[
              { title: "凭证号", dataIndex: "journalNo" },
              { title: "类型", dataIndex: "bizType", render: (v: string) => <Tag color={BIZ_TYPE[v]?.color}>{BIZ_TYPE[v]?.label ?? v}</Tag> },
              { title: "业务单号", dataIndex: "bizNo" },
              { title: "发生时间", dataIndex: "occurredAt", render: (v: string) => (v ? new Date(v).toLocaleString("zh-CN") : "") },
            ]}
            expandable={{
              // 分录始终展开（一单通常只有几张凭证）
              expandedRowKeys: (journals.data ?? []).map((j) => j.journalNo ?? ""),
              showExpandColumn: false,
              expandedRowRender: (j) => (
                <Table
                  rowKey={(p) => `${p.accountCode}-${p.direction}`}
                  size="small"
                  pagination={false}
                  dataSource={j.postings}
                  columns={[
                    { title: "科目", dataIndex: "accountCode" },
                    { title: "借方", render: (_, p) => (p.direction === "D" ? fmt(p.amount) : "") },
                    { title: "贷方", render: (_, p) => (p.direction === "C" ? fmt(p.amount) : "") },
                  ]}
                />
              ),
            }}
          />
        )}
        {bizNo && <RecognitionCard orderNo={bizNo} />}
      </Card>
      <Card
        title="科目余额"
        extra={
          <Input.Search
            placeholder="科目前缀，如 DEFERRED_REVENUE"
            allowClear
            aria-label="科目前缀"
            style={{ width: 280 }}
            onSearch={(v) => setPrefix(v.trim() || undefined)}
          />
        }
      >
        <Typography.Paragraph type="secondary">余额 = 借方累计 − 贷方累计；BUYER_RECEIPT_SUSPENSE 日终应为 0。</Typography.Paragraph>
        <Table<LedgerBalance>
          rowKey="accountCode"
          loading={balances.isPending}
          dataSource={balances.data}
          pagination={false}
          columns={[
            { title: "科目", dataIndex: "accountCode" },
            { title: "借方累计", render: (_, b) => fmt(b.debit) },
            { title: "贷方累计", render: (_, b) => fmt(b.credit) },
            { title: "余额", render: (_, b) => fmt(b.balance) },
          ]}
        />
      </Card>
    </Space>
  );
}
