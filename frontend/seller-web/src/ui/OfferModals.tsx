import { newIdempotencyKey } from "@yuanyuan/api-client";
import { Alert, App, Input } from "antd";
import { useState } from "react";
import { sellerApi, type Money, type S } from "../api";
import { t } from "../i18n";
import { label, PRICE_HIT } from "../labels";
import { useCurrency } from "../session";
import { Form, Modal } from "./async";
import { amountRule, countRule, required, useSubmit } from "./common";

/** 改售价：涨跌幅过大时后端要求再确认一次，确认时用同一个幂等键。 */
export function PriceModal({ offerId, current, onClose }: { offerId: string; current?: Money; onClose: () => void }) {
  const [form] = Form.useForm<{ amount: string }>();
  const [pending, setPending] = useState<{ key: string; amount: string; hits: string[] }>();
  const currency = useCurrency();
  const submit = useSubmit();
  const { message } = App.useApp();
  const save = async () => {
    const v = await form.validateFields().catch(() => undefined);
    if (!v) return;
    const confirming = pending?.amount === v.amount;
    const key = confirming ? pending.key : newIdempotencyKey();
    const r = await submit(() => sellerApi.setPrice(offerId, { amount: v.amount, currency }, confirming, key));
    if (!r) return;
    const hits = (r.value.hits ?? []).map((h) => label(PRICE_HIT, h));
    if (r.value.status === "NEED_CONFIRM") {
      setPending({ key, amount: v.amount, hits });
      return;
    }
    if (r.value.status === "APPLIED") message.success(t("新售价已生效"));
    else if (r.value.status === "PENDING_APPROVAL") message.info(t("改价需要平台审批，通过后生效"));
    else {
      message.error(hits.length ? t("改价没有成功：{{reason}}", { reason: hits.join("; ") }) : t("改价没有成功"));
      return;
    }
    onClose();
  };
  return (
    <Modal open title={t("修改售价")} okText={pending ? t("确认修改") : t("保存")} onOk={save} onCancel={onClose}>
      <Form form={form} layout="vertical" initialValues={{ amount: current?.amount }}>
        <Form.Item name="amount" label={t("售价")} rules={[required, amountRule]}>
          <Input suffix={currency} inputMode="decimal" />
        </Form.Item>
      </Form>
      {pending && <Alert type="warning" showIcon title={t("请再确认一次")} description={pending.hits.join("; ")} />}
    </Modal>
  );
}

export function StockModal({ offerId, stock, onClose }: { offerId: string; stock?: S["SellerStockJson"]; onClose: () => void }) {
  const [form] = Form.useForm<{ onHand: string }>();
  const submit = useSubmit();
  const reserved = Number(stock?.reserved ?? 0);
  const onHand = Number(stock?.available ?? 0) + reserved;
  const save = async () => {
    const v = await form.validateFields().catch(() => undefined);
    if (v && (await submit(() => sellerApi.setStock(offerId, v.onHand), t("库存已更新")))) onClose();
  };
  return (
    <Modal open title={t("修改库存")} okText={t("保存")} onOk={save} onCancel={onClose}>
      <Form form={form} layout="vertical" initialValues={{ onHand: String(onHand) }}>
        <Form.Item name="onHand" label={t("仓里实际有多少件")} rules={[required, countRule]} extra={reserved ? t("其中 {{n}} 件已下单、还没发走，也要算在内", { n: reserved }) : undefined}>
          <Input inputMode="numeric" />
        </Form.Item>
      </Form>
    </Modal>
  );
}
