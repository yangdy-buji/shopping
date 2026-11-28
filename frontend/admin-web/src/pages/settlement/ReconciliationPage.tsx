import { useQuery } from "@tanstack/react-query";
import { Badge, Card, Col, Input, Row, Space, Statistic, Table, Tabs, Tag, Typography } from "antd";
import { useState } from "react";
import { adminApi, type ReportDaySummary } from "../../api";
import { codeText, label } from "../../dict";
import { laToday, shiftDay } from "./FinanceReportsPage";
import { t as tr } from "../../i18n";

type Money = { amount?: string; currency?: string } | undefined;
const fmt = (m: Money) => (m?.amount ? m.amount : "");

/** 钱货互锁禁止组合（专题“交易状态机与钱货一致性”§3）的简称。 */
export const CHECK_NAMES: Record<number, string> = {
  1: tr("已打单但未支付"),
  2: tr("已出库仍未发货退款"),
  3: tr("已拦截却有揽收"),
  4: tr("关单与退款账本不符"),
  5: tr("自动完成条件不满足"),
  6: tr("完成时仍有暂停"),
  7: tr("可结算但有售后 / 拒付"),
  8: tr("商家配送无签收可结算"),
  9: tr("超额退款"),
  10: tr("售后已退款但退款单未成功"),
  11: tr("超期未发货"),
  12: tr("按旧地址发货"),
};

/** 差异状态、金额核对项（report AmountRules）与税务补算状态（order_tax_recalc）走字典显示（变更 iteration-5 #758）。 */
export const DIFF_STATUS: Record<string, string> = { OPEN: tr("待处理"), RESOLVED: tr("已处理"), IGNORED: tr("已忽略") };
export const AMOUNT_CHECK: Record<string, string> = {
  PAY_ORDER_AMOUNT: tr("支付单应付 = 父单应付"),
  PAID_AMOUNT: tr("支付实收 = 父单应付"),
  COLLECT_FLOW: tr("渠道收款流水 = 父单应付"),
  LEDGER_RECEIPT: tr("子单付款凭证 = 父单应付"),
  LEDGER_COLLECT: tr("现金侧收款凭证 = 收款流水"),
  REFUND_LEDGER: tr("交易退款账本 = 退款单金额"),
  REFUND_FLOW: tr("渠道退款流水 = 退款单金额"),
  LEDGER_REFUND: tr("现金侧退款凭证 = 退款单金额"),
  DUPLICATE_REFUND: tr("重复支付退款额 = 被退交易金额"),
  DUPLICATE_REFUND_PAID_TXN: tr("重复支付不得退货款交易"),
  LEDGER_SUSPENSE: tr("待匹配科目日终余额 = 0"),
};
export const TAX_RECALC_STATUS: Record<string, string> = { PENDING: tr("待引擎恢复"), QUOTED: tr("已重算待提交"), COMMITTED: tr("已提交") };
const DIFF_COLOR: Record<string, string> = { OPEN: "orange", RESOLVED: "green", IGNORED: "default" };
const TAX_COLOR: Record<string, string> = { PENDING: "orange", QUOTED: "blue", COMMITTED: "green" };
/** 明细表在页签内滚动，表头固定（一屏可用，变更 5-#798）。 */
const TABLE_SCROLL = { y: "calc(100vh - 454px)" };
const tabLabel = (text: string, n?: number) => (
  <Space size={6}>
    {text}
    <Badge count={n ?? 0} showZero color={n ? "red" : "green"} overflowCount={999} />
  </Space>
);

/**
 * 资金与结算 · 每日对账（settlement:read，只读）：前一业务日的钱货互锁巡检差异、金额一致性差异、税务补算差异与事件发布登记未完成数，
 * 以及连续零差异天数（每日 04:00 洛杉矶汇总；当天未汇总时按当前数据现算）。差异处置（双人复核）不在本页。
 */
export function ReconciliationPage() {
  const [day, setDay] = useState(shiftDay(laToday(), -1));
  const q = useQuery({ queryKey: ["reconciliation", day], queryFn: () => adminApi.reconciliation(day) });
  const v = q.data;
  const s = v?.summary;
  return (
    <Space direction="vertical" size={16} style={{ width: "100%" }}>
      <Card
        title={tr("每日对账")}
        extra={<Input type="date" aria-label={tr("业务日")} value={day} onChange={(e) => e.target.value && setDay(e.target.value)} style={{ width: 170 }} />}
        loading={q.isPending}
      >
        {v && s && (
          <>
            <Row gutter={16}>
              <Col xs={12} md={4}>
                <Statistic title={tr("连续零差异天数")} value={v.zeroDiffStreak} suffix={tr("天")} />
              </Col>
              <Col xs={12} md={4}>
                <Statistic title={tr("钱货巡检差异")} value={s.consistencyDiffs} />
              </Col>
              <Col xs={12} md={4}>
                <Statistic title={tr("金额差异")} value={s.amountDiffs} />
              </Col>
              <Col xs={12} md={4}>
                <Statistic title={tr("税务补算差异")} value={s.taxRecalcDiffs} />
              </Col>
              <Col xs={12} md={4}>
                <Statistic title={tr("事件未完成")} value={s.eventsIncomplete} />
              </Col>
              <Col xs={12} md={4}>
                <Statistic title={tr("结果")} valueRender={() => (s.zeroDiff ? <Tag color="green">{tr("零差异")}</Tag> : <Tag color="red">{tr("有差异")}</Tag>)} />
              </Col>
            </Row>
            <Typography.Paragraph type="secondary" style={{ marginTop: 12, marginBottom: 0 }}>
              {v.snapshot ? tr("来自每日汇总") : tr("当天尚未汇总，按当前数据现算")}
              {v.streakSince ? tr("；连续零差异自 {{streakSince}} 起", { streakSince: v.streakSince }) : ""}
            </Typography.Paragraph>
          </>
        )}
      </Card>
      <Card size="small">
        <Tabs
          items={[
          {
            key: "consistency",
            label: tabLabel(tr("钱货互锁巡检差异"), s?.consistencyDiffs),
            forceRender: true,
            children: (
                <Table
                  rowKey={(r) => `${r.checkNo}-${r.orderNo}`}
                  size="small"
                  sticky={{ offsetHeader: 56 }}
                  scroll={TABLE_SCROLL}
                  dataSource={v?.consistencyDiffs}
                  pagination={false}
                  columns={[
                    { title: tr("组合"), dataIndex: "checkNo", width: 220, render: (n: number) => `#${n} ${CHECK_NAMES[n] ?? ""}` },
                    { title: tr("子单号"), dataIndex: "orderNo", width: 220 },
                    { title: tr("状态"), dataIndex: "status", width: 90, render: (v?: string) => <Tag color={DIFF_COLOR[v ?? ""]}>{label(DIFF_STATUS, v)}</Tag> },
                    {
                      title: tr("快照"),
                      dataIndex: "snapshot",
                      render: (t: string) => (
                        <Typography.Paragraph code copyable ellipsis={{ rows: 2, expandable: true, symbol: tr("展开") }} style={{ fontSize: 12, marginBottom: 0 }}>
                          {t}
                        </Typography.Paragraph>
                      ),
                    },
                  ]}
                />
            ),
          },
          {
            key: "amount",
            label: tabLabel(tr("金额一致性差异"), s?.amountDiffs),
            forceRender: true,
            children: (
                <Table
                  rowKey={(r) => `${r.checkCode}-${r.parentOrderNo}-${r.refNo}`}
                  size="small"
                  sticky={{ offsetHeader: 56 }}
                  scroll={TABLE_SCROLL}
                  dataSource={v?.amountDiffs}
                  pagination={false}
                  columns={[
                    { title: tr("核对项"), dataIndex: "checkCode", render: (v?: string) => codeText(AMOUNT_CHECK, v) },
                    { title: tr("父单号"), dataIndex: "parentOrderNo" },
                    { title: tr("单据"), dataIndex: "refNo" },
                    { title: tr("基准"), render: (_, r) => fmt(r.expected) },
                    { title: tr("实际"), render: (_, r) => fmt(r.actual) },
                    { title: tr("差额"), render: (_, r) => fmt(r.difference) },
                    { title: tr("状态"), dataIndex: "status", render: (v?: string) => <Tag color={DIFF_COLOR[v ?? ""]}>{label(DIFF_STATUS, v)}</Tag> },
                  ]}
                />
            ),
          },
          {
            key: "tax",
            label: tabLabel(tr("税务补算差异"), s?.taxRecalcDiffs),
            forceRender: true,
            children: (
                <Table
                  rowKey="orderNo"
                  size="small"
                  sticky={{ offsetHeader: 56 }}
                  scroll={TABLE_SCROLL}
                  dataSource={v?.taxRecalcDiffs}
                  pagination={false}
                  columns={[
                    { title: tr("子单号"), dataIndex: "orderNo" },
                    { title: tr("州"), dataIndex: "shipToState" },
                    { title: tr("状态"), dataIndex: "status", render: (v?: string) => <Tag color={TAX_COLOR[v ?? ""]}>{label(TAX_RECALC_STATUS, v)}</Tag> },
                    { title: tr("估算"), render: (_, r) => fmt(r.estimated) },
                    { title: tr("重算"), render: (_, r) => fmt(r.recalculated) },
                    { title: tr("差异"), render: (_, r) => fmt(r.difference) },
                  ]}
                />
            ),
          },
          {
            key: "recent",
            label: tr("最近汇总"),
            forceRender: true,
            children: (
                <Table<ReportDaySummary>
                  rowKey="businessDay"
                  size="small"
                  sticky={{ offsetHeader: 56 }}
                  scroll={TABLE_SCROLL}
                  dataSource={v?.recent}
                  pagination={false}
                  columns={[
                    { title: tr("业务日"), dataIndex: "businessDay" },
                    { title: tr("巡检"), dataIndex: "consistencyDiffs" },
                    { title: tr("金额"), dataIndex: "amountDiffs" },
                    { title: tr("税务补算"), dataIndex: "taxRecalcDiffs" },
                    { title: tr("事件未完成"), dataIndex: "eventsIncomplete" },
                    { title: tr("结果"), render: (_, r) => (r.zeroDiff ? <Tag color="green">{tr("零差异")}</Tag> : <Tag color="red">{r.totalDiffs} {" "}{tr("项差异")}</Tag>) },
                  ]}
                />
            ),
          },
          ]}
        />
      </Card>
    </Space>
  );
}
