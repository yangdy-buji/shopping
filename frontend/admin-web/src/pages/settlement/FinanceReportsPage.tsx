import { useQuery } from "@tanstack/react-query";
import { Alert, Button, Card, Input, Radio, Space, Table, Tabs, Tag, Typography } from "antd";
import { useState } from "react";
import { adminApi, type ReportCrossCheck } from "../../api";

type Money = { amount?: string; currency?: string } | undefined;
const fmt = (m: Money) => (m?.amount ? m.amount : "");

/** 业务日（America/Los_Angeles）的今天，yyyy-MM-dd。 */
export function laToday(now: Date = new Date()): string {
  return new Intl.DateTimeFormat("en-CA", { timeZone: "America/Los_Angeles" }).format(now);
}

/** yyyy-MM-dd 加减天数。 */
export function shiftDay(day: string, delta: number): string {
  const d = new Date(`${day}T00:00:00Z`);
  d.setUTCDate(d.getUTCDate() + delta);
  return d.toISOString().slice(0, 10);
}

/** 订单侧与账本侧的交叉核对结果。 */
export function CrossChecks({ checks }: { checks?: ReportCrossCheck[] }) {
  if (!checks?.length) return null;
  return (
    <Table<ReportCrossCheck>
      size="small"
      rowKey="item"
      pagination={false}
      dataSource={checks}
      title={() => "交叉核对（账本 − 订单侧）"}
      columns={[
        { title: "核对项", dataIndex: "item" },
        { title: "订单侧", render: (_, c) => fmt(c.orderSide) },
        { title: "账本", render: (_, c) => fmt(c.ledgerSide) },
        { title: "差额", render: (_, c) => fmt(c.difference) },
        { title: "结果", render: (_, c) => (c.matched ? <Tag color="green">一致</Tag> : <Tag color="red">不一致</Tag>) },
      ]}
    />
  );
}

function SalesTaxTab({ from, to }: { from: string; to: string }) {
  const [granularity, setGranularity] = useState<"MONTH" | "DAY">("MONTH");
  const q = useQuery({ queryKey: ["report-sales-tax", from, to, granularity], queryFn: () => adminApi.salesTaxReport(from, to, granularity) });
  return (
    <Space direction="vertical" style={{ width: "100%" }}>
      <Space>
        <Radio.Group
          aria-label="汇总粒度"
          value={granularity}
          onChange={(e) => setGranularity(e.target.value)}
          options={[
            { label: "按月", value: "MONTH" },
            { label: "按日", value: "DAY" },
          ]}
        />
        <Button href={adminApi.financeCsvUrl("sales-tax", from, to, granularity)}>下载 CSV</Button>
      </Space>
      <Typography.Paragraph type="secondary">
        按收货州归属；应税销售额为有税的商品与运费净额；退款冲回按退款入账日；代收税额不计收入。补算状态见“税务补算”。
      </Typography.Paragraph>
      <Table
        rowKey={(r) => `${r.period}-${r.state}`}
        size="small"
        loading={q.isPending}
        dataSource={q.data?.rows}
        pagination={false}
        scroll={{ x: true }}
        columns={[
          { title: "期间", dataIndex: "period" },
          { title: "州", dataIndex: "state", render: (v: string) => v || "未知" },
          { title: "子单数", dataIndex: "orders" },
          { title: "应税销售额", render: (_, r) => fmt(r.taxableSales) },
          { title: "免税销售额", render: (_, r) => fmt(r.exemptSales) },
          { title: "代收税额", render: (_, r) => fmt(r.taxCollected) },
          { title: "州规定费用", render: (_, r) => fmt(r.regulatoryFee) },
          { title: "退款冲回", render: (_, r) => fmt(r.taxRefunded) },
          { title: "费用冲回", render: (_, r) => fmt(r.regulatoryFeeRefunded) },
          { title: "净额", render: (_, r) => fmt(r.netTax) },
          { title: "备用税率单", dataIndex: "estimatedOrders" },
          { title: "待补算", dataIndex: "recalcPending" },
          { title: "补算差异", render: (_, r) => fmt(r.recalcDifference) },
        ]}
      />
      <CrossChecks checks={q.data?.checks} />
    </Space>
  );
}

function DailyRevenueTab({ from, to }: { from: string; to: string }) {
  const q = useQuery({ queryKey: ["report-daily-revenue", from, to], queryFn: () => adminApi.dailyRevenueReport(from, to) });
  return (
    <Space direction="vertical" style={{ width: "100%" }}>
      <Button href={adminApi.financeCsvUrl("daily-revenue", from, to)}>下载 CSV</Button>
      <Typography.Paragraph type="secondary">
        账本为准：付款记合同负债，发货（或签收）转收入；退款按退款成功日冲减合同负债或收入。合同负债余额贷方为正。
      </Typography.Paragraph>
      <Table
        rowKey="businessDay"
        size="small"
        loading={q.isPending}
        dataSource={q.data?.rows}
        pagination={false}
        scroll={{ x: true }}
        columns={[
          { title: "业务日", dataIndex: "businessDay" },
          { title: "付款子单", dataIndex: "paidOrders" },
          { title: "商品销售额", render: (_, r) => fmt(r.itemSales) },
          { title: "优惠冲减", render: (_, r) => fmt(r.discounts) },
          { title: "运费", render: (_, r) => fmt(r.freight) },
          { title: "代收税额", render: (_, r) => fmt(r.taxCollected) },
          { title: "订单实付", render: (_, r) => fmt(r.orderPayAmount) },
          { title: "入合同负债", render: (_, r) => fmt(r.deferredBooked) },
          { title: "确认收入", render: (_, r) => fmt(r.revenueRecognized) },
          { title: "退款冲合同负债", render: (_, r) => fmt(r.refundDeferred) },
          { title: "退款冲收入", render: (_, r) => fmt(r.refundRevenue) },
          { title: "退税", render: (_, r) => fmt(r.refundTax) },
          { title: "退款支付", render: (_, r) => fmt(r.refundPaid) },
          { title: "净收入", render: (_, r) => fmt(r.netRevenue) },
          { title: "合同负债期初", render: (_, r) => fmt(r.deferredOpening) },
          { title: "合同负债期末", render: (_, r) => fmt(r.deferredClosing) },
        ]}
      />
      <CrossChecks checks={q.data?.checks} />
    </Space>
  );
}

function LedgerTab({ from, to }: { from: string; to: string }) {
  const q = useQuery({ queryKey: ["report-ledger", from, to], queryFn: () => adminApi.ledgerBalanceReport(from, to) });
  const unbalanced = q.data && !q.data.balanced;
  return (
    <Space direction="vertical" style={{ width: "100%" }}>
      {unbalanced ? (
        <Alert type="error" showIcon message="借贷不平：导出已禁用，请联系技术排查（已告警）" />
      ) : (
        <Button href={adminApi.financeCsvUrl("ledger-balances", from, to)}>下载 CSV</Button>
      )}
      <Table
        rowKey="accountCode"
        size="small"
        loading={q.isPending}
        dataSource={q.data?.rows}
        pagination={false}
        columns={[
          { title: "科目编码", dataIndex: "accountCode" },
          { title: "科目名", dataIndex: "accountName" },
          { title: "期初", render: (_, r) => fmt(r.opening) },
          { title: "本期借方", render: (_, r) => fmt(r.debit) },
          { title: "本期贷方", render: (_, r) => fmt(r.credit) },
          { title: "期末", render: (_, r) => fmt(r.closing) },
        ]}
        summary={() =>
          q.data ? (
            <Table.Summary.Row>
              <Table.Summary.Cell index={0} colSpan={3}>
                合计{q.data.balanced ? <Tag color="green" style={{ marginLeft: 8 }}>借贷平衡</Tag> : <Tag color="red" style={{ marginLeft: 8 }}>借贷不平</Tag>}
              </Table.Summary.Cell>
              <Table.Summary.Cell index={3}>{fmt(q.data.totalDebit)}</Table.Summary.Cell>
              <Table.Summary.Cell index={4}>{fmt(q.data.totalCredit)}</Table.Summary.Cell>
              <Table.Summary.Cell index={5}>{fmt(q.data.closingTotal)}</Table.Summary.Cell>
            </Table.Summary.Row>
          ) : null
        }
      />
    </Space>
  );
}

/**
 * 资金与结算 · 财务报表（settlement:read；通知与统计 §7.1）：按州销售税、按日收入与退款、账本科目余额，期间为业务日（America/Los_Angeles），
 * 口径以账本为准并与订单金额交叉核对；CSV 下载由后端记审计。
 */
export function FinanceReportsPage() {
  const today = laToday();
  const [from, setFrom] = useState(shiftDay(today, -6));
  const [to, setTo] = useState(today);
  return (
    <Card title="财务报表">
      <Space style={{ marginBottom: 16 }} wrap>
        <span>期间（业务日）</span>
        <Input type="date" aria-label="开始日期" value={from} onChange={(e) => e.target.value && setFrom(e.target.value)} style={{ width: 170 }} />
        <span>至</span>
        <Input type="date" aria-label="结束日期" value={to} onChange={(e) => e.target.value && setTo(e.target.value)} style={{ width: 170 }} />
      </Space>
      <Tabs
        items={[
          { key: "tax", label: "按州销售税", children: <SalesTaxTab from={from} to={to} /> },
          { key: "revenue", label: "按日收入与退款", children: <DailyRevenueTab from={from} to={to} /> },
          { key: "ledger", label: "账本科目余额", children: <LedgerTab from={from} to={to} /> },
        ]}
      />
    </Card>
  );
}
