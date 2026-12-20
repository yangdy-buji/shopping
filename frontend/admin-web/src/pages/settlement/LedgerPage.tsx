import { useQuery } from "@tanstack/react-query";
import { Card, Empty, Input, Space, Table, Tabs, Tag, Typography } from "antd";
import { useState } from "react";
import { adminApi, type LedgerBalance, type LedgerJournal } from "../../api";
import { RecognitionCard } from "./RecognitionCard";
import { t } from "../../i18n";
import { formatSiteTime } from "../../siteTime";

type Money = { amount?: string; currency?: string } | undefined;
/** 凭证类型（后台文案）。 */
export const BIZ_TYPE: Record<string, { label: string; color?: string }> = {
  PAY: { label: t("收款 / 合同负债"), color: "blue" },
  REVENUE: { label: t("转收入"), color: "green" },
  REFUND: { label: t("退款"), color: "orange" },
  ADJUSTMENT: { label: t("改地址差额"), color: "gold" },
  FEE: { label: t("手续费") },
  LOGISTICS: { label: t("面单费"), color: "cyan" },
  COMPENSATION: { label: t("赔付"), color: "purple" },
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
    <Card title={t("账本查询")}>
      <Tabs
        items={[
          {
            key: "journals",
            label: t("凭证与分录"),
            children: (
              <Space direction="vertical" size={16} style={{ width: "100%" }}>
                <Input.Search
                  placeholder={t("业务单号：子单号 / 父单号 / 退款单号")}
                  allowClear
                  enterButton={t("查询")}
                  aria-label={t("业务单号")}
                  style={{ width: 420 }}
                  onSearch={(v) => setBizNo(v.trim() || undefined)}
                />
                {!bizNo ? (
                  <Empty description={t("输入业务单号查询凭证")} />
                ) : (
                  <Table<LedgerJournal>
                    rowKey="journalNo"
                    loading={journals.isFetching}
                    dataSource={journals.data}
                    pagination={false}
                    size="middle"
                    sticky={{ offsetHeader: 56 }}
                    scroll={{ y: "calc(100vh - 314px)" }}
                    columns={[
                      { title: t("凭证号"), dataIndex: "journalNo" },
                      { title: t("类型"), dataIndex: "bizType", render: (v: string) => <Tag color={BIZ_TYPE[v]?.color}>{BIZ_TYPE[v]?.label ?? v}</Tag> },
                      { title: t("业务单号"), dataIndex: "bizNo" },
                      { title: t("发生时间"), dataIndex: "occurredAt", render: (v: string) => (v ? formatSiteTime(v) : "") },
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
                            { title: t("科目"), dataIndex: "accountCode" },
                            { title: t("借方"), render: (_, p) => (p.direction === "D" ? fmt(p.amount) : "") },
                            { title: t("贷方"), render: (_, p) => (p.direction === "C" ? fmt(p.amount) : "") },
                          ]}
                        />
                      ),
                    }}
                  />
                )}
                {bizNo && <RecognitionCard orderNo={bizNo} />}
              </Space>
            ),
          },
          {
            key: "balances",
            label: t("科目余额"),
            forceRender: true,
            children: (
              <Space direction="vertical" size={16} style={{ width: "100%" }}>
                <Input.Search
                  placeholder={t("科目前缀，如 DEFERRED_REVENUE")}
                  allowClear
                  enterButton={t("查询")}
                  aria-label={t("科目前缀")}
                  style={{ width: 420 }}
                  onSearch={(v) => setPrefix(v.trim() || undefined)}
                />
                <Typography.Paragraph type="secondary" style={{ marginBottom: 0 }}>{t("余额 = 借方累计 − 贷方累计；BUYER_RECEIPT_SUSPENSE 日终应为 0。")}</Typography.Paragraph>
                <Table<LedgerBalance>
                  rowKey="accountCode"
                  loading={balances.isPending}
                  dataSource={balances.data}
                  pagination={false}
                  size="middle"
                  sticky={{ offsetHeader: 56 }}
                  scroll={{ y: "calc(100vh - 354px)" }}
                  columns={[
                    { title: t("科目"), dataIndex: "accountCode" },
                    { title: t("借方累计"), align: "right", render: (_, b) => fmt(b.debit) },
                    { title: t("贷方累计"), align: "right", render: (_, b) => fmt(b.credit) },
                    { title: t("余额"), align: "right", render: (_, b) => fmt(b.balance) },
                  ]}
                />
              </Space>
            ),
          },
        ]}
      />
    </Card>
  );
}
