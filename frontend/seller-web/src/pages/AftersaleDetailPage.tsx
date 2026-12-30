import { useQuery } from "@tanstack/react-query";
import { Alert, Card, Checkbox, Descriptions, Flex, Image, Input, Radio, Result, Skeleton, Table, Timeline } from "antd";
import { useState } from "react";
import { Link, useParams } from "react-router";
import { sellerApi, type S } from "../api";
import { t } from "../i18n";
import { AFTERSALE_ACTION, AFTERSALE_ACTOR, AFTERSALE_REASON, AFTERSALE_STATUS, AFTERSALE_TYPE, INSPECT_RESULT, label, RETURN_METHOD } from "../labels";
import { toMoney, useCurrency } from "../session";
import { Button, Form, Modal } from "../ui/async";
import { amountRule, money, PageTitle, required, requiredValue, Status, Thumb, time, useSubmit } from "../ui/common";

type Detail = S["SellerAftersaleDetailJson"];
type Item = S["SellerAftersaleItemJson"];
type Action = "APPROVE" | "REJECT" | "NEGOTIATE" | "INSPECT";

export function AftersaleDetailPage() {
  const { no = "" } = useParams();
  const q = useQuery({ queryKey: ["aftersale", no], queryFn: () => sellerApi.aftersale(no), meta: { silentError: true } });
  const [open, setOpen] = useState<Action>();
  if (q.isPending) return <Skeleton active />;
  if (!q.data) return <Result status="404" title={t("找不到这张售后单")} extra={<Link to="/aftersales">{t("返回售后列表")}</Link>} />;
  const d = q.data;
  const s = d.summary ?? {};
  const can = (a: Action) => d.actions?.includes(a);
  const ret = d.returnShipment;
  const close = () => setOpen(undefined);
  return (
    <>
      <PageTitle
        extra={
          <Flex gap={8} wrap>
            {can("NEGOTIATE") && <Button onClick={() => setOpen("NEGOTIATE")}>{t("给买家留言")}</Button>}
            {can("REJECT") && <Button onClick={() => setOpen("REJECT")}>{t("拒绝")}</Button>}
            {can("APPROVE") && <Button type="primary" onClick={() => setOpen("APPROVE")}>{t("同意")}</Button>}
            {can("INSPECT") && <Button type="primary" onClick={() => setOpen("INSPECT")}>{t("验收退货")}</Button>}
          </Flex>
        }
      >
        {t("售后 {{no}}", { no: s.aftersaleNo })} <Status text={label(AFTERSALE_STATUS, s.status)} />
      </PageTitle>
      {s.status === "WAIT_SELLER_AUDIT" && s.deadline && <Alert type="info" showIcon style={{ marginBottom: 16 }} title={t("请在 {{time}} 前处理，超时系统会自动处理", { time: time(s.deadline) })} />}
      {s.status === "INTERVENING" && <Alert type="info" showIcon style={{ marginBottom: 16 }} title={t("平台正在判定。可以继续留言补充说明。")} />}
      <Card style={{ marginBottom: 16 }}>
        <Descriptions
          column={{ xs: 1, md: 2 }}
          items={[
            { key: "type", label: t("类型"), children: label(AFTERSALE_TYPE, s.type) },
            { key: "order", label: t("订单号"), children: <Link to={`/orders/${s.orderNo}`}>{s.orderNo}</Link> },
            { key: "reason", label: t("原因"), children: `${label(AFTERSALE_REASON, s.reasonCode)} · ${d.responsibility === "BUYER" ? t("买家责任") : t("商家责任")}` },
            { key: "apply", label: t("申请金额"), children: money(s.applyAmount) },
            { key: "freight", label: t("退运费"), children: money(d.refundFreight) },
            { key: "total", label: t("实际退款"), children: money(s.refundTotal) },
            ...(d.description ? [{ key: "desc", label: t("买家说明"), children: d.description }] : []),
            ...(ret
              ? [
                  { key: "method", label: t("退货方式"), children: label(RETURN_METHOD, ret.method) },
                  { key: "tracking", label: t("退货运单"), children: ret.trackingNo ? `${ret.carrierCode ?? ""} ${ret.trackingNo}` : t("买家还没寄出") },
                  ...(ret.signedAt ? [{ key: "signed", label: t("签收时间"), children: time(ret.signedAt) }] : []),
                  ...(ret.inspectResult ? [{ key: "inspect", label: t("验收结果"), children: [label(INSPECT_RESULT, ret.inspectResult), ret.inspectRemark].filter(Boolean).join(" · ") }] : []),
                ]
              : []),
          ]}
        />
        <Table<Item>
          style={{ marginTop: 16 }}
          rowKey="itemId"
          dataSource={d.items ?? []}
          pagination={false}
          scroll={{ x: "max-content" }}
          columns={[
            { title: t("商品"), render: (_, i) => <Flex gap={12} align="center"><Thumb src={i.image} />{i.title}</Flex> },
            { title: t("数量"), align: "right", dataIndex: "quantity" },
            { title: t("最多可退"), align: "right", render: (_, i) => money(i.maxRefundable) },
            { title: t("申请金额"), align: "right", render: (_, i) => money(i.applyAmount) },
            { title: t("同意金额"), align: "right", render: (_, i) => money(i.approvedAmount) },
          ]}
        />
      </Card>
      <Card title={t("处理记录")}>
        <Timeline
          items={(d.timeline ?? []).map((l, i) => ({
            key: i,
            content: (
              <>
                <div>
                  <strong>{label(AFTERSALE_ACTOR, l.actor)}</strong> {label(AFTERSALE_ACTION, l.action)} <span className="muted">{time(l.at)}</span>
                </div>
                {l.content && <div>{l.action === "INSPECT" ? label(INSPECT_RESULT, l.content) : l.content}</div>}
                {l.proposedAmount && <div>{t("提出金额：{{amount}}", { amount: money(l.proposedAmount) })}</div>}
                {!!l.evidenceUrls?.length && (
                  <Image.PreviewGroup>
                    <Flex gap={8} wrap>{l.evidenceUrls.map((u) => <Image key={u} src={u} width={72} height={72} style={{ objectFit: "cover" }} alt={t("凭证")} />)}</Flex>
                  </Image.PreviewGroup>
                )}
              </>
            ),
          }))}
        />
      </Card>
      {open === "APPROVE" && <ApproveModal d={d} onClose={close} />}
      {open === "INSPECT" && <InspectModal d={d} onClose={close} />}
      {(open === "REJECT" || open === "NEGOTIATE") && <MessageModal no={no} reject={open === "REJECT"} onClose={close} />}
    </>
  );
}

const amountsOf = (items: Item[], v: Record<string, string> | undefined, currency: string) =>
  items.flatMap((i) => (v?.[i.itemId!] ? [{ itemId: i.itemId, amount: toMoney(v[i.itemId!], currency) }] : []));

function AmountFields({ items }: { items: Item[] }) {
  const currency = useCurrency();
  return (
    <>
      {items.map((i) => (
        <Form.Item key={i.itemId} name={["amounts", i.itemId!]} label={i.title} rules={[required, amountRule]} extra={t("最多可退 {{amount}}", { amount: money(i.maxRefundable) })}>
          <Input suffix={currency} inputMode="decimal" style={{ width: 180 }} />
        </Form.Item>
      ))}
    </>
  );
}

/** 同意：退款金额可以按商品调整；提交前先试算，超过上限不让提交。 */
function ApproveModal({ d, onClose }: { d: Detail; onClose: () => void }) {
  const [form] = Form.useForm<{ amounts?: Record<string, string>; freight?: string; returnMethod?: string }>();
  const [error, setError] = useState<string>();
  const submit = useSubmit();
  const currency = useCurrency();
  const items = d.items ?? [];
  const no = d.summary!.aftersaleNo!;
  const returning = d.summary?.type === "RETURN_REFUND";
  const reship = d.summary?.type === "RESHIP";
  const save = async () => {
    const v = await form.validateFields().catch(() => undefined);
    if (!v) return;
    const body = { items: reship ? undefined : amountsOf(items, v.amounts, currency), refundFreight: toMoney(v.freight, currency) };
    if (!reship) {
      const preview = await submit(() => sellerApi.previewRefund(no, body));
      if (!preview) return;
      if (!preview.value.valid) {
        setError(t("金额超过了可退的上限。运费最多还能退 {{amount}}。", { amount: money(preview.value.freightBalance) }));
        return;
      }
    }
    if (await submit(() => sellerApi.approve(no, { ...body, returnMethod: v.returnMethod }), t("已同意"))) onClose();
  };
  return (
    <Modal open title={reship ? t("同意补发") : t("同意售后")} okText={t("确认同意")} onOk={save} onCancel={onClose}>
      <Form form={form} layout="vertical" onValuesChange={() => setError(undefined)} initialValues={{ amounts: Object.fromEntries(items.map((i) => [i.itemId, i.applyAmount?.amount])), returnMethod: returning ? "BUYER_SELF" : undefined }}>
        {!reship && <AmountFields items={items} />}
        {!reship && (
          <Form.Item name="freight" label={t("另外退运费（选填）")} rules={[amountRule]}>
            <Input suffix={currency} inputMode="decimal" style={{ width: 180 }} />
          </Form.Item>
        )}
        {returning && (
          <Form.Item name="returnMethod" label={t("退货方式")} rules={[requiredValue]} extra={t("选“不用寄回”会直接退款。寄回时，买家寄到店铺资料里的退货地址。")}>
            <Radio.Group options={["BUYER_SELF", "RETURNLESS"].map((v) => ({ value: v, label: RETURN_METHOD[v] }))} />
          </Form.Item>
        )}
        {!returning && !reship && <Alert type="info" title={t("同意后款项会原路退给买家，不能撤回")} />}
        {error && <Alert type="error" showIcon title={error} />}
      </Form>
    </Modal>
  );
}

function InspectModal({ d, onClose }: { d: Detail; onClose: () => void }) {
  const [form] = Form.useForm<{ result: string; remark?: string; restock?: string[]; amounts?: Record<string, string> }>();
  const submit = useSubmit();
  const currency = useCurrency();
  const items = d.items ?? [];
  const result = Form.useWatch("result", form);
  const save = async () => {
    const v = await form.validateFields().catch(() => undefined);
    if (!v) return;
    const mismatch = v.result === "MISMATCH";
    // 只传调低过的行：后端把传来的金额当作“调低后的金额”
    const lowered = mismatch ? [] : amountsOf(items, v.amounts, currency).filter((a) => a.amount?.amount !== items.find((i) => i.itemId === a.itemId)?.approvedAmount?.amount);
    const body = { result: v.result, remark: v.remark, restockItemIds: v.result === "RESELLABLE" ? (v.restock ?? []) : [], amounts: lowered };
    if (await submit(() => sellerApi.inspect(d.summary!.aftersaleNo!, body), mismatch ? t("已提交，不会退款") : t("验收完成，开始退款"))) onClose();
  };
  return (
    <Modal open title={t("验收退货")} okText={t("提交验收结果")} onOk={save} onCancel={onClose}>
      <Form form={form} layout="vertical" initialValues={{ restock: items.map((i) => i.itemId), amounts: Object.fromEntries(items.map((i) => [i.itemId, i.approvedAmount?.amount])) }}>
        <Form.Item name="result" label={t("商品情况")} rules={[requiredValue]}>
          <Radio.Group options={Object.entries(INSPECT_RESULT).map(([value, l]) => ({ value, label: l }))} />
        </Form.Item>
        {result === "RESELLABLE" && (
          <Form.Item name="restock" label={t("放回可售库存")}>
            <Checkbox.Group options={items.map((i) => ({ value: i.itemId!, label: i.title }))} />
          </Form.Item>
        )}
        {result && result !== "MISMATCH" && <AmountFields items={items} />}
        {result === "MISMATCH" && <Alert type="warning" showIcon style={{ marginBottom: 16 }} title={t("这次不会退款，买家可以申请平台介入")} />}
        <Form.Item name="remark" label={t("说明")} rules={result && result !== "RESELLABLE" ? [required] : []} extra={t("买家能看到")}>
          <Input.TextArea rows={3} maxLength={500} />
        </Form.Item>
      </Form>
    </Modal>
  );
}

function MessageModal({ no, reject, onClose }: { no: string; reject: boolean; onClose: () => void }) {
  const [form] = Form.useForm<{ text: string; amount?: string }>();
  const submit = useSubmit();
  const currency = useCurrency();
  const save = async () => {
    const v = await form.validateFields().catch(() => undefined);
    if (!v) return;
    const r = reject
      ? await submit(() => sellerApi.reject(no, v.text), t("已拒绝，理由已发给买家"))
      : await submit(() => sellerApi.negotiate(no, { message: v.text, proposedAmount: toMoney(v.amount, currency) }), t("已发给买家"));
    if (r) onClose();
  };
  return (
    <Modal open title={reject ? t("拒绝售后") : t("给买家留言")} okText={reject ? t("确认拒绝") : t("发送")} onOk={save} onCancel={onClose}>
      <Form form={form} layout="vertical">
        <Form.Item name="text" label={reject ? t("拒绝理由") : t("留言")} rules={[required]} extra={reject ? t("买家能看到。买家不同意时可以申请平台介入。") : t("买家能看到")}>
          <Input.TextArea rows={4} maxLength={500} />
        </Form.Item>
        {!reject && (
          <Form.Item name="amount" label={t("提出新的退款金额（选填）")} rules={[amountRule]}>
            <Input suffix={currency} inputMode="decimal" style={{ width: 180 }} />
          </Form.Item>
        )}
      </Form>
    </Modal>
  );
}
