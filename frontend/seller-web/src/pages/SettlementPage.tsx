import { useQuery } from "@tanstack/react-query";
import { Card, Col, Drawer, Row, Select, Statistic, Table, Tabs } from "antd";
import { useState } from "react";
import { Link } from "react-router";
import { sellerApi, type S } from "../api";
import { t } from "../i18n";
import { BILL_STATUS, ENTRY_STATUS, ENTRY_TYPE, HOLD_TYPE, label } from "../labels";
import { Button } from "../ui/async";
import { money, PageTable, PageTitle, Status, time } from "../ui/common";
import { pageOf, pageParam, useUrlState } from "../ui/useUrlState";
import { PayoutAccount } from "./PayoutAccount";

type Entry = S["SellerEntryJson"];
type Bill = S["SellerBillJson"];

/** 0.05 → 5%；避免浮点尾巴。 */
export const percent = (rate?: string | null) => (rate ? `${Number((Number(rate) * 100).toFixed(4))}%` : "—");

export function SettlementPage() {
  const [s, set] = useUrlState<"tab" | "status" | "page">({ tab: "entries", status: undefined, page: undefined });
  const b = useQuery({ queryKey: ["balance"], queryFn: sellerApi.balance }).data;
  const cards: [string, S["SellerMoneyJson"] | undefined, string][] = [
    [t("待结算"), b?.pending, t("还没到结算日")],
    [t("暂停结算"), b?.held, t("有售后或拒付在处理")],
    [t("待出账"), b?.due, t("计入下一张月度账单")],
    [t("已出账"), b?.billed, t("等平台付款")],
    [t("已付款"), b?.settled, t("累计已付")],
  ];
  return (
    <>
      <PageTitle>{t("货款与账单")}</PageTitle>
      <PayoutAccount />
      <Row gutter={[16, 16]} style={{ marginBottom: 16 }}>
        {cards.map(([title, m, help]) => (
          <Col key={title} xs={12} md={8} xl={4}>
            <Card>
              <Statistic title={title} value={money(m)} styles={{ content: { fontSize: 18 } }} />
              <span className="muted">{help}</span>
            </Card>
          </Col>
        ))}
      </Row>
      <Tabs
        activeKey={s.tab}
        onChange={(tab) => set({ tab, status: undefined, page: undefined })}
        destroyOnHidden
        items={[
          { key: "entries", label: t("每笔明细"), children: <Entries status={s.status} page={pageOf(s.page)} onChange={set} /> },
          { key: "bills", label: t("月度账单"), children: <Bills page={pageOf(s.page)} onPage={(p) => set({ page: pageParam(p) })} /> },
          { key: "holds", label: t("暂停结算的订单"), children: <Holds /> },
        ]}
      />
    </>
  );
}

const entryColumns = [
  { title: t("时间"), dataIndex: "createdAt", render: (v: string) => time(v) },
  { title: t("类型"), dataIndex: "type", render: (v: string) => label(ENTRY_TYPE, v) },
  { title: t("订单号"), dataIndex: "orderNo", render: (v?: string) => (v ? <Link to={`/orders/${v}`}>{v}</Link> : "—") },
  { title: t("货款"), align: "right" as const, render: (_: unknown, e: Entry) => money(e.income) },
  { title: t("平台扣点"), align: "right" as const, render: (_: unknown, e: Entry) => <>{money(e.commission)}<div className="muted">{percent(e.commissionRate)}</div></> },
  { title: t("其他费用"), align: "right" as const, render: (_: unknown, e: Entry) => money(e.otherFee) },
  { title: t("应得"), align: "right" as const, render: (_: unknown, e: Entry) => <strong>{money(e.amount)}</strong> },
  { title: t("状态"), dataIndex: "status", render: (v: string) => <Status text={label(ENTRY_STATUS, v)} tone={v === "SETTLED" ? "ok" : v === "HELD" ? "todo" : undefined} /> },
  { title: t("结算日"), dataIndex: "settleAt", render: (v?: string) => time(v, "date") },
];

function Entries({ status, page, onChange }: { status?: string; page: number; onChange: (p: { status?: string; page?: string }) => void }) {
  const q = useQuery({ queryKey: ["entries", status, page], queryFn: () => sellerApi.entries({ status, page }) });
  return (
    <>
      <Select
        aria-label={t("状态")}
        allowClear
        placeholder={t("全部状态")}
        style={{ width: 160, marginBottom: 16 }}
        value={status}
        onChange={(v?: string) => onChange({ status: v, page: undefined })}
        options={Object.entries(ENTRY_STATUS).map(([value, l]) => ({ value, label: l }))}
      />
      <PageTable<Entry> rowKey="entryNo" query={q} page={page} onPage={(p) => onChange({ page: pageParam(p) })} columns={entryColumns} />
    </>
  );
}

function Bills({ page, onPage }: { page: number; onPage: (p: number) => void }) {
  const q = useQuery({ queryKey: ["bills", page], queryFn: () => sellerApi.bills(page) });
  const [open, setOpen] = useState<Bill>();
  return (
    <>
      <PageTable<Bill>
        rowKey="billNo"
        query={q}
        page={page}
        onPage={onPage}
        columns={[
          { title: t("账期"), render: (_, b) => `${b.periodStart} – ${b.periodEnd}` },
          { title: t("销售"), align: "right", render: (_, b) => money(b.saleAmount) },
          { title: t("退款"), align: "right", render: (_, b) => money(b.refundAmount) },
          { title: t("平台扣点"), align: "right", render: (_, b) => money(b.commission) },
          { title: t("其他费用"), align: "right", render: (_, b) => money(b.otherFee) },
          { title: t("调账"), align: "right", render: (_, b) => money(b.adjustment) },
          { title: t("应付给你"), align: "right", render: (_, b) => <strong>{money(b.netAmount)}</strong> },
          { title: t("状态"), render: (_, b) => <><Status text={label(BILL_STATUS, b.status)} tone={b.status === "PAID" ? "ok" : undefined} />{b.paidOn && <div className="muted">{`${b.paidOn} · ${b.payReference ?? ""}`}</div>}</> },
          { title: t("操作"), render: (_, b) => <Button type="link" onClick={() => setOpen(b)}>{t("查看明细")}</Button> },
        ]}
      />
      {open && <BillDrawer bill={open} onClose={() => setOpen(undefined)} />}
    </>
  );
}

function BillDrawer({ bill, onClose }: { bill: Bill; onClose: () => void }) {
  const [page, setPage] = useState(1);
  const q = useQuery({ queryKey: ["entries", "bill", bill.billNo, page], queryFn: () => sellerApi.entries({ billNo: bill.billNo, page }) });
  return (
    <Drawer open size="large" title={t("账单 {{no}}", { no: bill.billNo })} onClose={onClose}>
      <PageTable<Entry> rowKey="entryNo" query={q} page={page} onPage={setPage} columns={entryColumns} />
    </Drawer>
  );
}

function Holds() {
  const q = useQuery({ queryKey: ["holds"], queryFn: sellerApi.holds });
  return (
    <Table<S["SellerHoldJson"]>
      rowKey={(h) => `${h.type}${h.refNo}`}
      loading={q.isFetching}
      dataSource={q.data ?? []}
      pagination={false}
      scroll={{ x: "max-content" }}
      columns={[
        { title: t("订单号"), dataIndex: "orderNo", render: (v) => <Link to={`/orders/${v}`}>{v}</Link> },
        { title: t("原因"), render: (_, h) => (h.type === "AFTERSALE" ? <Link to={`/aftersales/${h.refNo}`}>{label(HOLD_TYPE, h.type)}</Link> : label(HOLD_TYPE, h.type)) },
        { title: t("涉及金额"), align: "right", dataIndex: "amount", render: (v) => money(v) },
        { title: t("开始时间"), dataIndex: "heldAt", render: (v) => time(v) },
      ]}
    />
  );
}
