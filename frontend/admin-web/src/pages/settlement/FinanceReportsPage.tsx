import { useQuery } from "@tanstack/react-query";
import { Alert, Button, Card, Input, Radio, Space, Table, Tabs, Tag, Tooltip, Typography } from "antd";
import { useState } from "react";
import { adminApi, type ReportCrossCheck, type ReportPaymentMethodRow } from "../../api";
import { t } from "../../i18n";
import { DEFAULT_BUSINESS_ZONE, businessDayOf, useBusinessZone } from "../../site";

type Money = { amount?: string; currency?: string } | undefined;
const fmt = (m: Money) => (m?.amount ? m.amount : "");

/** 站点业务日时区（zone，缺省美国站）的今天，yyyy-MM-dd。 */
export function siteToday(now: Date = new Date(), zone: string = DEFAULT_BUSINESS_ZONE): string {
  return businessDayOf(now, zone);
}

/** yyyy-MM-dd 加减天数。 */
export function shiftDay(day: string, delta: number): string {
  const d = new Date(`${day}T00:00:00Z`);
  d.setUTCDate(d.getUTCDate() + delta);
  return d.toISOString().slice(0, 10);
}

/**
 * 交叉核对项里的账本编码（report FinanceReports.check 的说明文字）换成中文：凭证类型与科目名（科目名同 report LedgerAccounts）。
 * 未登记的编码原样保留；原文放 Tooltip。
 */
const CROSS_CODE: Record<string, string> = {
  PAY: t("付款凭证"),
  REFUND: t("退款凭证"),
  ADJUSTMENT: t("改地址差额凭证"),
  SALES_TAX_PAYABLE: t("“应交销售税”"),
  BUYER_RECEIPT_SUSPENSE: t("“待匹配收款”"),
  DEFERRED_REVENUE: t("“合同负债”"),
  REFUND_SUSPENSE: t("“待匹配退款”"),
};
export const crossItemText = (item?: string) => (item ?? "").replace(/\b[A-Z][A-Z_]*[A-Z]\b/g, (c) => CROSS_CODE[c] ?? c);

/** 订单侧与账本侧的交叉核对结果。 */
export function CrossChecks({ checks }: { checks?: ReportCrossCheck[] }) {
  if (!checks?.length) return null;
  return (
    <Table<ReportCrossCheck>
      size="small"
      rowKey="item"
      pagination={false}
      dataSource={checks}
      title={() => t("交叉核对（账本 − 订单侧）")}
      columns={[
        {
          title: t("核对项"),
          dataIndex: "item",
          render: (v?: string) => (
            <Tooltip title={v}>
              <span>{crossItemText(v)}</span>
            </Tooltip>
          ),
        },
        { title: t("订单侧"), render: (_, c) => fmt(c.orderSide) },
        { title: t("账本"), render: (_, c) => fmt(c.ledgerSide) },
        { title: t("差额"), render: (_, c) => fmt(c.difference) },
        { title: t("结果"), render: (_, c) => (c.matched ? <Tag color="green">{t("一致")}</Tag> : <Tag color="red">{t("不一致")}</Tag>) },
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
          aria-label={t("汇总粒度")}
          value={granularity}
          onChange={(e) => setGranularity(e.target.value)}
          options={[
            { label: t("按月"), value: "MONTH" },
            { label: t("按日"), value: "DAY" },
          ]}
        />
        <Button href={adminApi.financeCsvUrl("sales-tax", from, to, granularity)}>{t("下载 CSV")}</Button>
      </Space>
      <Typography.Paragraph type="secondary">
        {t("按收货州归属；应税销售额为有税的商品与运费净额；退款冲回按退款入账日；代收税额不计收入。补算状态见“税务补算”。")}</Typography.Paragraph>
      <Table
        rowKey={(r) => `${r.period}-${r.state}`}
        size="small"
        loading={q.isPending}
        dataSource={q.data?.rows}
        pagination={false}
        scroll={{ x: true }}
        columns={[
          { title: t("期间"), dataIndex: "period" },
          { title: t("州"), dataIndex: "state", render: (v: string) => v || t("未知") },
          { title: t("子单数"), dataIndex: "orders" },
          { title: t("应税销售额"), render: (_, r) => fmt(r.taxableSales) },
          { title: t("免税销售额"), render: (_, r) => fmt(r.exemptSales) },
          { title: t("代收税额"), render: (_, r) => fmt(r.taxCollected) },
          { title: t("州规定费用"), render: (_, r) => fmt(r.regulatoryFee) },
          { title: t("退款冲回"), render: (_, r) => fmt(r.taxRefunded) },
          { title: t("费用冲回"), render: (_, r) => fmt(r.regulatoryFeeRefunded) },
          { title: t("净额"), render: (_, r) => fmt(r.netTax) },
          { title: t("备用税率单"), dataIndex: "estimatedOrders" },
          { title: t("待补算"), dataIndex: "recalcPending" },
          { title: t("补算差异"), render: (_, r) => fmt(r.recalcDifference) },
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
      <Button href={adminApi.financeCsvUrl("daily-revenue", from, to)}>{t("下载 CSV")}</Button>
      <Typography.Paragraph type="secondary">
        {t("账本为准：付款记合同负债，发货（或签收）转收入；退款按退款成功日冲减合同负债或收入。合同负债余额贷方为正。")}</Typography.Paragraph>
      <Table
        rowKey="businessDay"
        size="small"
        loading={q.isPending}
        dataSource={q.data?.rows}
        pagination={false}
        scroll={{ x: true }}
        columns={[
          { title: t("业务日"), dataIndex: "businessDay" },
          { title: t("付款子单"), dataIndex: "paidOrders" },
          { title: t("商品销售额"), render: (_, r) => fmt(r.itemSales) },
          { title: t("优惠冲减"), render: (_, r) => fmt(r.discounts) },
          { title: t("运费"), render: (_, r) => fmt(r.freight) },
          { title: t("代收税额"), render: (_, r) => fmt(r.taxCollected) },
          { title: t("订单实付"), render: (_, r) => fmt(r.orderPayAmount) },
          { title: t("入合同负债"), render: (_, r) => fmt(r.deferredBooked) },
          { title: t("确认收入"), render: (_, r) => fmt(r.revenueRecognized) },
          { title: t("退款冲合同负债"), render: (_, r) => fmt(r.refundDeferred) },
          { title: t("退款冲收入"), render: (_, r) => fmt(r.refundRevenue) },
          { title: t("退税"), render: (_, r) => fmt(r.refundTax) },
          { title: t("退款支付"), render: (_, r) => fmt(r.refundPaid) },
          { title: t("净收入"), render: (_, r) => fmt(r.netRevenue) },
          { title: t("合同负债期初"), render: (_, r) => fmt(r.deferredOpening) },
          { title: t("合同负债期末"), render: (_, r) => fmt(r.deferredClosing) },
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
        <Alert type="error" showIcon message={t("借贷不平：导出已禁用，请联系技术排查（已告警）")} />
      ) : (
        <Button href={adminApi.financeCsvUrl("ledger-balances", from, to)}>{t("下载 CSV")}</Button>
      )}
      <Table
        rowKey="accountCode"
        size="small"
        loading={q.isPending}
        dataSource={q.data?.rows}
        pagination={false}
        columns={[
          { title: t("科目编码"), dataIndex: "accountCode" },
          { title: t("科目名"), dataIndex: "accountName" },
          { title: t("期初"), render: (_, r) => fmt(r.opening) },
          { title: t("本期借方"), render: (_, r) => fmt(r.debit) },
          { title: t("本期贷方"), render: (_, r) => fmt(r.credit) },
          { title: t("期末"), render: (_, r) => fmt(r.closing) },
        ]}
        summary={() =>
          q.data ? (
            <Table.Summary.Row>
              <Table.Summary.Cell index={0} colSpan={3}>
                {t("合计")}{q.data.balanced ? <Tag color="green" style={{ marginLeft: 8 }}>{t("借贷平衡")}</Tag> : <Tag color="red" style={{ marginLeft: 8 }}>{t("借贷不平")}</Tag>}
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

const PROVIDER_LABEL: Record<string, string> = { stripe: "Stripe", paypal: "PayPal", offline: t("线下退款"), internal: t("内部（无渠道）") };
const METHOD_LABEL: Record<string, string> = {
  CARD: t("银行卡"),
  // 零元单内部“无需支付”没有资金流水，正常不会出现在本报表；兜底显示（变更 iteration-5 #781）
  NONE: t("无需支付（券抵扣）"),
  APPLE_PAY: "Apple Pay",
  GOOGLE_PAY: "Google Pay",
  PAYPAL: "PayPal",
  UNKNOWN: t("未知"),
};

/** 按支付方式拆分（迭代 5 切片 5E）：每个业务日 × 渠道 × 支付方式，另给期间合计。 */
function PaymentMethodTab({ from, to }: { from: string; to: string }) {
  const q = useQuery({ queryKey: ["report-payment-methods", from, to], queryFn: () => adminApi.paymentMethodReport(from, to) });
  const columns = [
    { title: t("业务日"), render: (_: unknown, r: ReportPaymentMethodRow) => r.businessDay ?? t("期间合计") },
    { title: t("渠道"), render: (_: unknown, r: ReportPaymentMethodRow) => PROVIDER_LABEL[r.provider ?? ""] ?? r.provider },
    { title: t("支付方式"), render: (_: unknown, r: ReportPaymentMethodRow) => METHOD_LABEL[r.method ?? ""] ?? r.method },
    { title: t("收款笔数"), dataIndex: "payments" },
    { title: t("收款"), render: (_: unknown, r: ReportPaymentMethodRow) => fmt(r.collected) },
    { title: t("退款"), render: (_: unknown, r: ReportPaymentMethodRow) => fmt(r.refunded) },
    { title: t("手续费"), render: (_: unknown, r: ReportPaymentMethodRow) => fmt(r.fees) },
    { title: t("拒付净扣回"), render: (_: unknown, r: ReportPaymentMethodRow) => fmt(r.disputes) },
    { title: t("净额"), render: (_: unknown, r: ReportPaymentMethodRow) => fmt(r.net) },
  ];
  return (
    <Space direction="vertical" style={{ width: "100%" }}>
      <Space>
        <Button href={adminApi.financeCsvUrl("payment-methods", from, to)}>{t("下载 CSV")}</Button>
      </Space>
      <Typography.Paragraph type="secondary">
        {t("取支付资金流水（收款、退款、手续费、拒付扣回与返还），支付方式按订单认定为货款的那笔支付；提现到银行不计入。净额 = 收款 − 退款 − 手续费 − 拒付净扣回。")}</Typography.Paragraph>
      <Table<ReportPaymentMethodRow>
        rowKey={(r) => `${r.businessDay}-${r.provider}-${r.method}`}
        size="small"
        loading={q.isPending}
        dataSource={q.data?.rows}
        pagination={false}
        scroll={{ x: true }}
        columns={columns}
      />
      <Table<ReportPaymentMethodRow>
        rowKey={(r) => `total-${r.provider}-${r.method}`}
        size="small"
        dataSource={q.data?.totals}
        pagination={false}
        title={() => t("期间合计")}
        columns={columns.slice(1)}
      />
    </Space>
  );
}

/**
 * 资金与结算 · 财务报表（settlement:read；通知与统计 §7.1）：按州销售税、按日收入与退款、账本科目余额，期间为站点业务日，
 * 口径以账本为准并与订单金额交叉核对；CSV 下载由后端记审计。
 */
export function FinanceReportsPage() {
  const today = siteToday(new Date(), useBusinessZone());
  const [from, setFrom] = useState(shiftDay(today, -6));
  const [to, setTo] = useState(today);
  return (
    <Card title={t("财务报表")}>
      <Space style={{ marginBottom: 16 }} wrap>
        <span>{t("期间（业务日）")}</span>
        <Input type="date" aria-label={t("开始日期")} value={from} onChange={(e) => e.target.value && setFrom(e.target.value)} style={{ width: 170 }} />
        <span>{t("至")}</span>
        <Input type="date" aria-label={t("结束日期")} value={to} onChange={(e) => e.target.value && setTo(e.target.value)} style={{ width: 170 }} />
      </Space>
      <Tabs
        items={[
          { key: "tax", label: t("按州销售税"), children: <SalesTaxTab from={from} to={to} /> },
          { key: "revenue", label: t("按日收入与退款"), children: <DailyRevenueTab from={from} to={to} /> },
          { key: "ledger", label: t("账本科目余额"), children: <LedgerTab from={from} to={to} /> },
          { key: "methods", label: t("按支付方式"), children: <PaymentMethodTab from={from} to={to} /> },
        ]}
      />
    </Card>
  );
}
