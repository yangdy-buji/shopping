import { useQuery, useQueryClient } from "@tanstack/react-query";
import { errorMessage } from "@yuanyuan/api-client";
import { App, Card, DatePicker, Drawer, Form as AntForm, Input, InputNumber, Popconfirm, Select, Space, Switch, Table, Tabs, Tag, Typography } from "antd";
import dayjs, { type Dayjs } from "dayjs";
import { useState } from "react";
import { t } from "../../i18n";
import { hasPermission } from "../../menu";
import { useStaffSession } from "../../session";
import { useChinaSite } from "../../site";
import { formatSiteTime } from "../../siteTime";
import { Button, Form, Modal } from "../../ui/async";
import { pageOf, pageParam, useUrlState } from "../../ui/useUrlState";
import {
  sellerSettlementApi as api,
  type CommissionRule,
  type SellerAdjustment,
  type SellerBalance,
  type SellerBill,
  type SellerEntry,
  type SellerHold,
} from "./sellerSettlementApi";
import { payoutError, SellerPayoutDrawer } from "./SellerPayoutDrawer";
import { TaxReportTab } from "./TaxReportTab";

const KEY = "seller-settlement";
const PAGE = 20;
type Money = { amount?: string; currency?: string } | undefined;
const fmt = (m: Money) => (m?.amount ? `${m.amount} ${m.currency ?? ""}`.trim() : "—");
const time = (v?: string) => (v ? formatSiteTime(v) : "—");
const percent = (v?: number) => `${Number(((v ?? 0) * 100).toFixed(2))}%`;
const seller = (r: { sellerId?: string; sellerName?: string }) => (r.sellerName ? `${r.sellerName}（${r.sellerId}）` : r.sellerId);

const BILL_STATUS: Record<string, { label: string; color?: string }> = {
  CREATED: { label: t("待付款"), color: "processing" },
  PAYING: { label: t("转账中"), color: "processing" },
  PAID: { label: t("已付款"), color: "success" },
  VOID: { label: t("已作废") },
};
const ENTRY_STATUS: Record<string, { label: string; color?: string }> = {
  PENDING: { label: t("未到期") },
  HELD: { label: t("暂停"), color: "warning" },
  DUE: { label: t("可结算"), color: "processing" },
  BILLED: { label: t("待付款"), color: "blue" },
  SETTLED: { label: t("已付款"), color: "success" },
};
const ENTRY_TYPE: Record<string, string> = {
  SALE: t("销售"),
  REFUND: t("退款"),
  DEDUCTION: t("退款扣款"),
  FEE: t("面单费"),
  COMPENSATION: t("赔付"),
  DISPUTE: t("拒付冲回"),
  ADJUSTMENT: t("调账"),
};
const ADJUSTMENT_STATUS: Record<string, { label: string; color?: string }> = {
  PENDING_APPROVAL: { label: t("待复核"), color: "processing" },
  APPROVED: { label: t("已通过"), color: "success" },
  REJECTED: { label: t("已驳回") },
};
const SCOPE: Record<string, string> = {
  PLATFORM: t("平台默认"),
  CATEGORY: t("类目"),
  SELLER: t("商家"),
  OFFER: t("商品"),
};
const RULE_STATE: Record<string, { label: string; color?: string }> = {
  CURRENT: { label: t("生效中"), color: "success" },
  SCHEDULED: { label: t("待生效"), color: "processing" },
  ENDED: { label: t("已失效") },
};
const tag = (map: Record<string, { label: string; color?: string }>, v?: string) => (
  <Tag color={map[v ?? ""]?.color}>{map[v ?? ""]?.label ?? v}</Tag>
);

function useSubmit() {
  const { message } = App.useApp();
  const qc = useQueryClient();
  /** 成功返回 true；失败提示后返回 false，弹窗不关。 */
  return async (run: () => Promise<unknown>, done: string) => {
    try {
      await run();
      message.success(done);
      return true;
    } catch (e) {
      message.error(errorMessage(e, t("操作失败")));
      return false;
    } finally {
      await qc.invalidateQueries({ queryKey: [KEY] });
    }
  };
}

/** 填写理由后提交的弹窗：作废、解除暂停、停用扣点共用。 */
function ReasonModal({ title, note, onSubmit, onClose }: { title: string; note: string; onSubmit: (reason: string) => Promise<boolean>; onClose: () => void }) {
  const [reason, setReason] = useState("");
  return (
    <Modal
      open
      title={title}
      onCancel={onClose}
      okButtonProps={{ disabled: !reason.trim() }}
      onOk={async () => {
        if (await onSubmit(reason.trim())) onClose();
      }}
    >
      <Space direction="vertical" style={{ width: "100%" }}>
        <Typography.Text type="secondary">{note}</Typography.Text>
        <Input.TextArea aria-label={t("理由")} placeholder={t("理由")} maxLength={255} rows={3} value={reason} onChange={(e) => setReason(e.target.value)} />
      </Space>
    </Modal>
  );
}

function PayModal({ bill, onClose }: { bill: SellerBill; onClose: () => void }) {
  const submit = useSubmit();
  const [form] = AntForm.useForm<{ paidOn: Dayjs; reference: string }>();
  return (
    <Modal
      open
      title={t("登记付款")}
      onCancel={onClose}
      onOk={async () => {
        const v = await form.validateFields();
        const ok = await submit(
          () => api.payBill(bill.billNo ?? "", { paidOn: v.paidOn.format("YYYY-MM-DD"), reference: v.reference.trim() }),
          t("已登记付款"),
        );
        if (ok) onClose();
      }}
    >
      <Typography.Paragraph>
        {t("请先通过银行转账把 {{amount}} 付给 {{seller}}，再在这里登记。登记后立即记账，不能撤销。", { amount: fmt(bill.netAmount), seller: seller(bill) })}
      </Typography.Paragraph>
      <Form form={form} layout="vertical" initialValues={{ paidOn: dayjs() }}>
        <Form.Item name="paidOn" label={t("付款日期")} rules={[{ required: true }]}>
          <DatePicker disabledDate={(d) => d.isAfter(dayjs(), "day")} />
        </Form.Item>
        <Form.Item name="reference" label={t("付款凭证号")} rules={[{ required: true, whitespace: true }]}>
          <Input maxLength={64} />
        </Form.Item>
      </Form>
    </Modal>
  );
}

function EntriesDrawer({ target, onClose }: { target: { sellerId: string; title: string; billNo?: string }; onClose: () => void }) {
  const [page, setPage] = useState(1);
  const [status, setStatus] = useState<string>();
  const q = useQuery({
    queryKey: [KEY, "entries", target.sellerId, target.billNo, status, page],
    queryFn: () => api.entries(target.sellerId, { billNo: target.billNo, status, page, size: PAGE }),
  });
  return (
    <Drawer open width={960} title={target.title} onClose={onClose}>
      {!target.billNo && (
        <Select
          allowClear
          aria-label={t("状态")}
          placeholder={t("全部状态")}
          style={{ width: 160, marginBottom: 12 }}
          value={status}
          onChange={(v) => {
            setStatus(v);
            setPage(1);
          }}
          options={Object.entries(ENTRY_STATUS).map(([value, s]) => ({ value, label: s.label }))}
        />
      )}
      <Table<SellerEntry>
        rowKey="entryNo"
        size="small"
        loading={q.isPending}
        dataSource={q.data?.items}
        scroll={{ x: "max-content" }}
        pagination={{ current: page, pageSize: PAGE, total: q.data?.total, showSizeChanger: false, onChange: setPage }}
        columns={[
          { title: t("类型"), dataIndex: "entryType", render: (v: string) => ENTRY_TYPE[v] ?? v },
          { title: t("子单号"), dataIndex: "orderNo", render: (v?: string) => v || "—" },
          { title: t("商家收入"), dataIndex: "sellerIncome", render: fmt },
          { title: t("扣点"), render: (_, r) => (r.commissionRate ? `${fmt(r.commission)}（${percent(r.commissionRate)}）` : fmt(r.commission)) },
          { title: t("费用"), dataIndex: "otherFee", render: fmt },
          { title: t("应付商家"), dataIndex: "sellerAmount", render: fmt },
          { title: t("状态"), dataIndex: "status", render: (v: string) => tag(ENTRY_STATUS, v) },
          { title: t("可放款时间"), dataIndex: "settleAt", render: (v?: string) => (v ? formatSiteTime(v) : t("等待签收")) },
        ]}
      />
    </Drawer>
  );
}

function BalancesTab({ canWrite }: { canWrite: boolean }) {
  const submit = useSubmit();
  const [open, setOpen] = useState<SellerBalance>();
  const [payout, setPayout] = useState<SellerBalance>();
  const q = useQuery({ queryKey: [KEY, "balances"], queryFn: api.balances });
  return (
    <>
      <Table<SellerBalance>
        rowKey="sellerId"
        loading={q.isPending}
        dataSource={q.data}
        scroll={{ x: "max-content" }}
        pagination={false}
        locale={{ emptyText: t("还没有第三方商家的订单") }}
        columns={[
          { title: t("商家"), render: (_, r) => seller(r) },
          { title: t("未到期"), dataIndex: "pending", render: fmt },
          { title: t("暂停"), dataIndex: "held", render: fmt },
          { title: t("可结算"), dataIndex: "due", render: fmt },
          { title: t("待付款"), dataIndex: "billed", render: fmt },
          { title: t("累计已付款"), dataIndex: "settled", render: fmt },
          {
            title: t("操作"),
            render: (_, r) => (
              <Space>
                <Button size="small" onClick={() => setOpen(r)}>
                  {t("明细")}
                </Button>
                <Button size="small" onClick={() => setPayout(r)}>
                  {t("收款账户")}
                </Button>
                {canWrite && (
                  <Popconfirm
                    title={t("现在为该商家出账？")}
                    description={t("把目前可结算的明细归入一张结算单，付款前可以作废。")}
                    onConfirm={() => submit(() => api.createBill(r.sellerId ?? ""), t("已生成结算单"))}
                    disabled={!(Number(r.due?.amount) > 0)}
                  >
                    <Button size="small" disabled={!(Number(r.due?.amount) > 0)}>
                      {t("立即出账")}
                    </Button>
                  </Popconfirm>
                )}
              </Space>
            ),
          },
        ]}
      />
      {payout && <SellerPayoutDrawer sellerId={payout.sellerId ?? ""} name={seller(payout) ?? ""} canWrite={canWrite} onClose={() => setPayout(undefined)} />}
      {open && <EntriesDrawer target={{ sellerId: open.sellerId ?? "", title: t("清分明细 · {{seller}}", { seller: seller(open) }) }} onClose={() => setOpen(undefined)} />}
    </>
  );
}

function BillsTab({ canWrite }: { canWrite: boolean }) {
  const china = useChinaSite();
  const qc = useQueryClient();
  const submit = useSubmit();
  const [url, setUrl] = useUrlState({ billStatus: undefined, billPage: undefined });
  const page = pageOf(url.billPage);
  const [entries, setEntries] = useState<SellerBill>();
  const [paying, setPaying] = useState<SellerBill>();
  const [voiding, setVoiding] = useState<SellerBill>();
  const { message } = App.useApp();
  const transfer = async (r: SellerBill) => {
    try {
      const b = await api.transferBill(r.billNo ?? "");
      if (b.payoutError && b.status !== "PAYING") message.error(t("上次转账被拒：{{reason}}", { reason: payoutError(b.payoutError) }));
      else message.success(t("已提交转账"));
    } catch (e) {
      message.error(errorMessage(e, t("操作失败")));
    } finally {
      await qc.invalidateQueries({ queryKey: [KEY] });
    }
  };
  const q = useQuery({
    queryKey: [KEY, "bills", url.billStatus, page],
    queryFn: () => api.bills({ status: url.billStatus, page, size: PAGE }),
  });
  return (
    <>
      <Select
        allowClear
        aria-label={t("结算单状态")}
        placeholder={t("全部状态")}
        style={{ width: 160, marginBottom: 12 }}
        value={url.billStatus}
        onChange={(v) => setUrl({ billStatus: v, billPage: undefined })}
        options={Object.entries(BILL_STATUS).map(([value, s]) => ({ value, label: s.label }))}
      />
      <Table<SellerBill>
        rowKey="billNo"
        loading={q.isPending}
        dataSource={q.data?.items}
        scroll={{ x: "max-content" }}
        pagination={{ current: page, pageSize: PAGE, total: q.data?.total, showSizeChanger: false, onChange: (p) => setUrl({ billPage: pageParam(p) }) }}
        columns={[
          {
            title: t("结算单"),
            render: (_, r) => (
              <Button type="link" size="small" onClick={() => setEntries(r)}>
                {r.billNo}
              </Button>
            ),
          },
          { title: t("商家"), render: (_, r) => seller(r) },
          { title: t("账期"), render: (_, r) => `${r.periodStart} ~ ${r.periodEnd}` },
          { title: t("销售"), dataIndex: "saleAmount", render: fmt },
          { title: t("退款"), dataIndex: "refundAmount", render: fmt },
          { title: t("扣点"), dataIndex: "commission", render: fmt },
          { title: t("费用"), dataIndex: "otherFee", render: fmt },
          { title: t("调账"), dataIndex: "adjustment", render: fmt },
          { title: t("应付净额"), dataIndex: "netAmount", render: (v: Money) => <strong>{fmt(v)}</strong> },
          {
            title: t("状态"),
            render: (_, r) => (
              <Space direction="vertical" size={0}>
                {tag(BILL_STATUS, r.status)}
                {(r.heldOrders ?? 0) > 0 && <Typography.Text type="danger">{t("{{n}} 个订单有售后或拒付，请作废后重新出账", { n: r.heldOrders })}</Typography.Text>}
                {r.status === "CREATED" && r.payoutError && <Typography.Text type="danger">{t("上次转账被拒：{{reason}}", { reason: payoutError(r.payoutError) })}</Typography.Text>}
                {r.status === "PAID" && <Typography.Text type="secondary">{`${r.paidOn} · ${r.payReference}`}</Typography.Text>}
                {r.status === "VOID" && <Typography.Text type="secondary">{r.closeReason}</Typography.Text>}
              </Space>
            ),
          },
          {
            title: t("操作"),
            render: (_, r) =>
              canWrite && r.status === "CREATED" ? (
                <Space>
                  {r.payMethods?.includes("TRANSFER") && <Popconfirm
                    title={china ? t("把 {{amount}} 结算给商家？", { amount: fmt(r.netAmount) }) : t("把 {{amount}} 转到商家的 Stripe 账户？", { amount: fmt(r.netAmount) })}
                    description={china ? t("平台分走服务费，其余货款解冻到商家的微信支付账户，立即执行，不能撤回。") : t("从平台的 Stripe 余额转出，立即执行。")}
                    onConfirm={() => transfer(r)}
                    disabled={(r.heldOrders ?? 0) > 0}
                  >
                    <Button size="small" type="primary" disabled={(r.heldOrders ?? 0) > 0}>
                      {t("转账")}
                    </Button>
                  </Popconfirm>}
                  {r.payMethods?.includes("RECORD") && <Button size="small" disabled={(r.heldOrders ?? 0) > 0} onClick={() => setPaying(r)}>
                    {t("登记付款")}
                  </Button>}
                  <Button size="small" danger onClick={() => setVoiding(r)}>
                    {t("作废")}
                  </Button>
                </Space>
              ) : null,
          },
        ]}
      />
      {entries && (
        <EntriesDrawer
          target={{ sellerId: entries.sellerId ?? "", billNo: entries.billNo, title: t("结算单 {{no}}", { no: entries.billNo }) }}
          onClose={() => setEntries(undefined)}
        />
      )}
      {paying && <PayModal bill={paying} onClose={() => setPaying(undefined)} />}
      {voiding && (
        <ReasonModal
          title={t("作废结算单")}
          note={t("作废后明细退回可结算，可以重新出账。")}
          onSubmit={(reason) => submit(() => api.voidBill(voiding.billNo ?? "", reason), t("已作废"))}
          onClose={() => setVoiding(undefined)}
        />
      )}
    </>
  );
}

function HoldsTab({ canWrite }: { canWrite: boolean }) {
  const submit = useSubmit();
  const [releasing, setReleasing] = useState<SellerHold>();
  const [charging, setCharging] = useState<SellerHold>();
  const q = useQuery({ queryKey: [KEY, "holds"], queryFn: api.holds });
  return (
    <>
      <Typography.Paragraph type="secondary">
        {t("售后处理完会自动解除。拒付胜诉自动解除；败诉后请决定：由商家承担就从货款里扣，由平台承担就解除暂停。")}
      </Typography.Paragraph>
      <Table<SellerHold>
        rowKey={(r) => `${r.holdType}-${r.refNo}-${r.orderNo}`}
        loading={q.isPending}
        dataSource={q.data}
        scroll={{ x: "max-content" }}
        columns={[
          { title: t("商家"), render: (_, r) => seller(r) },
          { title: t("原因"), dataIndex: "holdType", render: (v: string, r) => (v === "DISPUTE" ? (r.lost ? t("拒付（已败诉）") : t("拒付")) : t("售后")) },
          { title: t("单号"), dataIndex: "refNo" },
          { title: t("子单号"), dataIndex: "orderNo" },
          { title: t("暂停金额"), dataIndex: "amount", render: fmt },
          { title: t("开始时间"), dataIndex: "heldAt", render: time },
          {
            title: t("操作"),
            render: (_, r) =>
              canWrite ? (
                <Space>
                  {r.lost && (
                    <Button size="small" danger onClick={() => setCharging(r)}>
                      {t("由商家承担")}
                    </Button>
                  )}
                  <Button size="small" onClick={() => setReleasing(r)}>
                    {t("解除暂停")}
                  </Button>
                </Space>
              ) : null,
          },
        ]}
      />
      {releasing && (
        <ReasonModal
          title={t("解除暂停")}
          note={t("解除后这笔货款会进入下一张结算单，付给商家。")}
          onSubmit={(reason) => submit(() => api.releaseHold(releasing, reason), t("已解除"))}
          onClose={() => setReleasing(undefined)}
        />
      )}
      {charging && (
        <ReasonModal
          title={t("由商家承担")}
          note={t("被银行扣走的货款会记到这个商家账上，在下一张结算单里扣。这次拒付涉及的该商家订单会一起处理，不能撤销。")}
          onSubmit={(reason) => submit(() => api.chargeDispute(charging, reason), t("已记到商家账上"))}
          onClose={() => setCharging(undefined)}
        />
      )}
    </>
  );
}

function AdjustmentModal({ onClose }: { onClose: () => void }) {
  const submit = useSubmit();
  const [form] = AntForm.useForm<{ sellerId: string; direction: "PAY" | "CHARGE"; amount: string; reason: string }>();
  return (
    <Modal
      open
      title={t("发起调账")}
      onCancel={onClose}
      onOk={async () => {
        const v = await form.validateFields();
        const amount = v.direction === "CHARGE" ? `-${v.amount}` : v.amount;
        if (await submit(() => api.createAdjustment(v.sellerId.trim(), { amount, reason: v.reason.trim() }), t("已提交，等另一人复核"))) onClose();
      }}
    >
      <Form form={form} layout="vertical" initialValues={{ direction: "PAY" }}>
        <Form.Item name="sellerId" label={t("商家编号")} rules={[{ required: true, pattern: /^\d+$/ }]}>
          <Input />
        </Form.Item>
        <Form.Item name="direction" label={t("方向")}>
          <Select
            options={[
              { value: "PAY", label: t("补给商家") },
              { value: "CHARGE", label: t("向商家收取") },
            ]}
          />
        </Form.Item>
        <Form.Item name="amount" label={t("金额")} rules={[{ required: true }]}>
          <InputNumber stringMode min="0.01" precision={2} style={{ width: "100%" }} />
        </Form.Item>
        <Form.Item name="reason" label={t("理由")} rules={[{ required: true, whitespace: true }]}>
          <Input.TextArea maxLength={500} rows={3} />
        </Form.Item>
      </Form>
    </Modal>
  );
}

function AdjustmentsTab({ canWrite, staffId }: { canWrite: boolean; staffId?: string }) {
  const submit = useSubmit();
  const { modal } = App.useApp();
  const [page, setPage] = useState(1);
  const [creating, setCreating] = useState(false);
  const q = useQuery({ queryKey: [KEY, "adjustments", page], queryFn: () => api.adjustments({ page, size: PAGE }) });
  const review = (r: SellerAdjustment, approved: boolean) =>
    modal.confirm({
      title: approved ? t("通过调账") : t("驳回调账"),
      content: approved ? t("通过后立即记账，{{amount}} 计入该商家的下一张结算单，不能撤销。", { amount: fmt(r.amount) }) : t("驳回后该调账不生效。"),
      onOk: () => submit(() => api.reviewAdjustment(r.adjustmentNo ?? "", approved), t("已复核")),
    });
  return (
    <>
      {canWrite && (
        <Button type="primary" style={{ marginBottom: 12 }} onClick={() => setCreating(true)}>
          {t("发起调账")}
        </Button>
      )}
      <Table<SellerAdjustment>
        rowKey="adjustmentNo"
        loading={q.isPending}
        dataSource={q.data?.items}
        scroll={{ x: "max-content" }}
        pagination={{ current: page, pageSize: PAGE, total: q.data?.total, showSizeChanger: false, onChange: setPage }}
        columns={[
          { title: t("调账单"), dataIndex: "adjustmentNo" },
          { title: t("商家"), render: (_, r) => seller(r) },
          { title: t("金额"), dataIndex: "amount", render: fmt },
          { title: t("理由"), dataIndex: "reason" },
          { title: t("状态"), dataIndex: "status", render: (v: string) => tag(ADJUSTMENT_STATUS, v) },
          { title: t("发起时间"), dataIndex: "createdAt", render: time },
          {
            title: t("操作"),
            render: (_, r) => {
              if (!canWrite || r.status !== "PENDING_APPROVAL") return null;
              if (r.createdBy === staffId) return <Typography.Text type="secondary">{t("须由另一人复核")}</Typography.Text>;
              return (
                <Space>
                  <Button size="small" type="primary" onClick={() => void review(r, true)}>
                    {t("通过")}
                  </Button>
                  <Button size="small" onClick={() => void review(r, false)}>
                    {t("驳回")}
                  </Button>
                </Space>
              );
            },
          },
        ]}
      />
      {creating && <AdjustmentModal onClose={() => setCreating(false)} />}
    </>
  );
}

function RuleModal({ onClose }: { onClose: () => void }) {
  const submit = useSubmit();
  const [form] = AntForm.useForm<{ scopeType: string; scopeId?: string; percent: number; minFee?: string; includeFreight: boolean; effectiveFrom?: Dayjs }>();
  const scope = AntForm.useWatch("scopeType", form);
  return (
    <Modal
      open
      title={t("设置扣点")}
      onCancel={onClose}
      onOk={async () => {
        const v = await form.validateFields();
        const ok = await submit(
          () =>
            api.saveRule({
              scopeType: v.scopeType,
              scopeId: v.scopeType === "PLATFORM" ? "0" : v.scopeId?.trim(),
              rate: Number((v.percent / 100).toFixed(4)),
              minFee: v.minFee ?? undefined,
              includeFreight: v.includeFreight,
              effectiveFrom: v.effectiveFrom?.toISOString(),
            }),
          t("已保存"),
        );
        if (ok) onClose();
      }}
    >
      <Typography.Paragraph type="secondary">{t("同一对象的旧扣点到生效时间为止，已付款的订单不受影响。")}</Typography.Paragraph>
      <Form form={form} layout="vertical" initialValues={{ scopeType: "PLATFORM", includeFreight: true }}>
        <Form.Item name="scopeType" label={t("适用范围")}>
          <Select options={Object.entries(SCOPE).map(([value, label]) => ({ value, label }))} />
        </Form.Item>
        {scope && scope !== "PLATFORM" && (
          <Form.Item name="scopeId" label={t("{{scope}}编号", { scope: SCOPE[scope] })} rules={[{ required: true, pattern: /^\d+$/ }]}>
            <Input />
          </Form.Item>
        )}
        <Form.Item name="percent" label={t("扣点（%）")} rules={[{ required: true }]}>
          <InputNumber min={0} max={99.99} precision={2} style={{ width: "100%" }} />
        </Form.Item>
        <Form.Item name="minFee" label={t("每件最低扣点金额（可不填）")}>
          <InputNumber stringMode min="0" precision={2} style={{ width: "100%" }} />
        </Form.Item>
        <Form.Item name="includeFreight" label={t("运费也计扣点")} valuePropName="checked">
          <Switch />
        </Form.Item>
        <Form.Item name="effectiveFrom" label={t("生效时间（不填为立即）")}>
          <DatePicker showTime disabledDate={(d) => d.isBefore(dayjs(), "day")} />
        </Form.Item>
      </Form>
    </Modal>
  );
}

function RulesTab({ canWrite }: { canWrite: boolean }) {
  const submit = useSubmit();
  const [creating, setCreating] = useState(false);
  const [retiring, setRetiring] = useState<CommissionRule>();
  const [history, setHistory] = useState(false);
  const q = useQuery({ queryKey: [KEY, "rules"], queryFn: api.rules });
  return (
    <>
      <Space style={{ marginBottom: 12 }}>
        {canWrite && (
          <Button type="primary" onClick={() => setCreating(true)}>
            {t("设置扣点")}
          </Button>
        )}
        <Switch checked={history} onChange={setHistory} aria-label={t("显示已失效")} />
        {t("显示已失效")}
        <Typography.Text type="secondary">{t("优先级：商品 > 商家 > 类目 > 平台默认")}</Typography.Text>
      </Space>
      <Table<CommissionRule>
        rowKey="id"
        loading={q.isPending}
        dataSource={q.data?.filter((r) => history || r.state !== "ENDED")}
        scroll={{ x: "max-content" }}
        locale={{ emptyText: t("还没有扣点规则。第三方商家的订单须先设置平台默认扣点才能入账") }}
        columns={[
          { title: t("适用范围"), render: (_, r) => (r.scopeType === "PLATFORM" ? SCOPE.PLATFORM : `${SCOPE[r.scopeType ?? ""]} ${r.scopeId}`) },
          { title: t("扣点"), dataIndex: "rate", render: percent },
          { title: t("每件最低"), dataIndex: "minFee", render: fmt },
          { title: t("运费计扣点"), dataIndex: "includeFreight", render: (v: boolean) => (v ? t("是") : t("否")) },
          { title: t("状态"), dataIndex: "state", render: (v: string) => tag(RULE_STATE, v) },
          { title: t("生效时间"), dataIndex: "effectiveFrom", render: time },
          { title: t("失效时间"), dataIndex: "effectiveTo", render: time },
          {
            title: t("操作"),
            render: (_, r) =>
              canWrite && r.state !== "ENDED" && r.scopeType !== "PLATFORM" ? (
                <Button size="small" danger onClick={() => setRetiring(r)}>
                  {t("停用")}
                </Button>
              ) : null,
          },
        ]}
      />
      {creating && <RuleModal onClose={() => setCreating(false)} />}
      {retiring && (
        <ReasonModal
          title={t("停用扣点")}
          note={t("停用后按下一级扣点计算，已付款的订单不受影响。")}
          onSubmit={(reason) => submit(() => api.retireRule(retiring.id ?? "", reason), t("已停用"))}
          onClose={() => setRetiring(undefined)}
        />
      )}
    </>
  );
}

/** 资金与结算 · 商家结算（iteration-5 #1064）：余额、结算单与付款登记、暂停、调账、扣点规则。 */
export function SellerSettlementPage() {
  const session = useStaffSession().data;
  const canWrite = hasPermission("settlement:seller", new Set(session?.permissions ?? []));
  const canReport = useChinaSite() && canWrite && hasPermission("merchant:review", new Set(session?.permissions ?? []));
  const [url, setUrl] = useUrlState({ tab: "balances" });
  return (
    <Card title={t("商家结算")}>
      <Tabs
        activeKey={url.tab}
        onChange={(tab) => setUrl({ tab })}
        destroyOnHidden
        items={[
          { key: "balances", label: t("商家余额"), children: <BalancesTab canWrite={canWrite} /> },
          { key: "bills", label: t("结算单"), children: <BillsTab canWrite={canWrite} /> },
          { key: "holds", label: t("暂停放款"), children: <HoldsTab canWrite={canWrite} /> },
          { key: "adjustments", label: t("调账"), children: <AdjustmentsTab canWrite={canWrite} staffId={session?.staffId} /> },
          { key: "rules", label: t("扣点规则"), children: <RulesTab canWrite={canWrite} /> },
          ...(canReport ? [{ key: "tax-report", label: t("报送数据"), children: <TaxReportTab /> }] : []),
        ]}
      />
    </Card>
  );
}
