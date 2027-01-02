import { useQuery } from "@tanstack/react-query";
import { Alert, Card, Descriptions, Flex, Input, InputNumber, Result, Select, Skeleton, Table } from "antd";
import { useState } from "react";
import { Link, useParams } from "react-router";
import { sellerApi, type S } from "../api";
import { t } from "../i18n";
import { DELIVERY_STATUS, label, ORDER_STATUS, TRACK_STATUS } from "../labels";
import { PERM, useCan, useChinaSite } from "../session";
import { Button, Form, Modal } from "../ui/async";
import { money, PageTitle, required, requiredValue, Status, Thumb, time, useSubmit } from "../ui/common";

type Order = S["SellerOrderDetailJson"];
type Line = S["SellerOrderLineJson"];
type Delivery = S["SellerDeliveryJson"];
type Parcel = S["SellerPackageJson"];

const left = (i: { quantity?: string; shippedQuantity?: string }) => Number(i.quantity ?? 0) - Number(i.shippedQuantity ?? 0);

export function OrderPage() {
  const { orderNo = "" } = useParams();
  const q = useQuery({ queryKey: ["order", orderNo], queryFn: () => sellerApi.order(orderNo), meta: { silentError: true } });
  const canShip = useCan(PERM.ORDER_SHIP);
  const canRefund = useCan(PERM.AFTERSALE);
  const china = useChinaSite();
  const [shipping, setShipping] = useState<Delivery>();
  const [tracking, setTracking] = useState<Parcel>();
  const [refunding, setRefunding] = useState(false);
  if (q.isPending) return <Skeleton active />;
  if (!q.data) return <Result status="404" title={t("找不到这个订单")} extra={<Link to="/orders">{t("返回订单列表")}</Link>} />;
  const o = q.data;
  const titles = new Map((o.lines ?? []).map((l) => [l.itemId, l.title]));
  const a = o.amounts ?? {};
  const r = o.receiver;
  const shippable = (d: Delivery) => ["PENDING_SELLER_SHIP", "PARTIALLY_SHIPPED"].includes(d.status ?? "");
  const unshipped = (o.deliveries ?? []).filter(shippable);
  return (
    <>
      <PageTitle extra={canRefund && unshipped.length > 0 && <Button onClick={() => setRefunding(true)}>{t("缺货退款")}</Button>}>
        {t("订单 {{no}}", { no: o.orderNo })} <Status text={label(ORDER_STATUS, o.status)} tone={o.status === "WAIT_SHIP" ? "todo" : undefined} />
      </PageTitle>
      {o.cancelRequested && <Alert type="warning" showIcon style={{ marginBottom: 16 }} title={t("买家申请取消订单，先不要发货")} />}
      {(o.deliveries ?? []).map((d) => (
        <Card
          key={d.deliveryNo}
          title={t("发货单 {{no}}", { no: d.deliveryNo })}
          style={{ marginBottom: 16 }}
          extra={canShip && shippable(d) && <Button type="primary" disabled={d.onHold} onClick={() => setShipping(d)}>{t("填运单号发货")}</Button>}
        >
          {d.onHold && <Alert type="warning" showIcon style={{ marginBottom: 12 }} title={t("这张发货单有售后或核查在处理，先不要发货")} />}
          <Flex gap={16} wrap>
            <Status text={label(DELIVERY_STATUS, d.status)} />
            {shippable(d) && <span>{t("最晚发货：{{time}}", { time: time(d.shipBy) })}</span>}
          </Flex>
          <ul>
            {(d.items ?? []).map((i) => (
              <li key={i.itemId}>{t("{{title}}：{{n}} 件，已发 {{shipped}} 件", { title: titles.get(i.itemId), n: i.quantity, shipped: i.shippedQuantity ?? 0 })}</li>
            ))}
          </ul>
          {(o.packages ?? [])
            .filter((p) => p.deliveryNo === d.deliveryNo)
            .map((p) => (
              <Flex key={p.packageNo} gap={12} align="center" wrap>
                <span>{`${p.carrierCode} ${p.trackingNo}`}</span>
                <Status text={label(TRACK_STATUS, p.trackStatus ?? "PRE_TRANSIT")} tone={p.trackStatus === "DELIVERED" ? "ok" : p.trackStatus === "EXCEPTION" ? "bad" : undefined} />
                <span className="muted">{p.latestEvent ?? time(p.shippedAt)}</span>
                {canShip && (p.trackStatus ?? "PRE_TRANSIT") === "PRE_TRANSIT" && <Button size="small" onClick={() => setTracking(p)}>{t("改运单号")}</Button>}
              </Flex>
            ))}
        </Card>
      ))}
      <Card title={t("收货信息")} style={{ marginBottom: 16 }}>
        {r ? (
          <>
            <div>{[r.name, r.phone].filter(Boolean).join(" · ")}</div>
            <div>{china ? [r.state, r.city === r.state ? undefined : r.city, r.district, r.line1, r.line2].filter(Boolean).join(" ") : [r.line1, r.line2, r.district, r.city, r.state, r.zip].filter(Boolean).join(", ")}</div>
            {r.masked && <div className="muted">{t("发货时才显示完整信息")}</div>}
          </>
        ) : (
          "—"
        )}
      </Card>
      <Card title={t("商品与金额")}>
        <Table<Line>
          rowKey="itemId"
          dataSource={o.lines ?? []}
          pagination={false}
          scroll={{ x: "max-content" }}
          columns={[
            { title: t("商品"), render: (_, l) => <Flex gap={12} align="center"><Thumb src={l.image} /><div>{l.title}<div className="muted">{l.options?.join(" / ")}</div></div></Flex> },
            { title: t("单价"), align: "right", render: (_, l) => money(l.unitPrice) },
            { title: t("数量"), align: "right", dataIndex: "quantity" },
            { title: t("已退"), align: "right", render: (_, l) => (Number(l.refundedQuantity ?? 0) ? l.refundedQuantity : "—") },
            { title: t("实付"), align: "right", render: (_, l) => money(l.payAmount) },
          ]}
        />
        <Descriptions
          style={{ marginTop: 16, maxWidth: 420 }}
          column={1}
          size="small"
          items={[
            { key: "items", label: t("商品金额"), children: money(a.items) },
            { key: "discount", label: t("活动优惠"), children: money(a.discount) },
            { key: "coupon", label: t("优惠券"), children: money(a.coupon) },
            { key: "freight", label: t("运费"), children: money(a.freight) },
            { key: "tax", label: t("税"), children: money(a.tax) },
            { key: "paid", label: t("买家实付"), children: <strong>{money(a.paid)}</strong> },
            { key: "refunded", label: t("已退款"), children: money(o.refundedAmount) },
            { key: "paidAt", label: t("付款时间"), children: time(o.paidAt) },
          ]}
        />
      </Card>
      {shipping && <ShipModal delivery={shipping} titles={titles} onClose={() => setShipping(undefined)} />}
      {tracking && <TrackingModal parcel={tracking} onClose={() => setTracking(undefined)} />}
      {refunding && <RefundModal order={o} deliveries={unshipped} titles={titles} onClose={() => setRefunding(false)} />}
    </>
  );
}

function useCarriers() {
  return useQuery({ queryKey: ["carriers"], queryFn: sellerApi.carriers, staleTime: 600_000 });
}

type ShipForm = { carrierCode: string; carrierName?: string; trackingUrl?: string; trackingNo: string; items: Record<string, number | null> };

/** 一次填一个包裹；数量没发完时发货单还在，接着再发下一个包裹。 */
function ShipModal({ delivery, titles, onClose }: { delivery: Delivery; titles: Map<string | undefined, string | undefined>; onClose: () => void }) {
  const [form] = Form.useForm<ShipForm>();
  const submit = useSubmit();
  const carriers = useCarriers();
  const code = Form.useWatch("carrierCode", form);
  const other = carriers.data?.find((c) => c.carrierCode === code)?.nameAndUrlRequired;
  const items = (delivery.items ?? []).filter((i) => left(i) > 0);
  const save = async () => {
    const v = await form.validateFields().catch(() => undefined);
    if (!v) return;
    const chosen = items.map((i) => ({ itemId: i.itemId, quantity: String(v.items[i.itemId!] ?? 0) })).filter((i) => Number(i.quantity) > 0);
    const r = await submit(
      () =>
        sellerApi.ship(delivery.deliveryNo!, {
          addressVersion: delivery.addressVersion,
          packages: [{ carrierCode: v.carrierCode, trackingNo: v.trackingNo.trim(), carrierName: v.carrierName, trackingUrl: v.trackingUrl, items: chosen }],
        }),
      t("已发货，买家会收到通知"),
    );
    if (r) onClose();
  };
  return (
    <Modal open title={t("填运单号发货")} okText={t("确认发货")} onOk={save} onCancel={onClose}>
      <Form form={form} layout="vertical" initialValues={{ items: Object.fromEntries(items.map((i) => [i.itemId, left(i)])) }}>
        <Form.Item name="carrierCode" label={t("快递公司")} rules={[requiredValue]}>
          <Select showSearch={{ optionFilterProp: "label" }} options={(carriers.data ?? []).map((c) => ({ value: c.carrierCode!, label: c.name }))} />
        </Form.Item>
        {other && (
          <>
            <Form.Item name="carrierName" label={t("快递公司名称")} rules={[required]}>
              <Input maxLength={64} />
            </Form.Item>
            <Form.Item name="trackingUrl" label={t("查件网址")} rules={[required, { type: "url", message: t("请填写完整网址") }]}>
              <Input />
            </Form.Item>
          </>
        )}
        <Form.Item name="trackingNo" label={t("运单号")} rules={[required]}>
          <Input maxLength={64} />
        </Form.Item>
        <p className="muted">{t("分几个包裹寄时，先填这个包裹里的件数，发完再填下一个。")}</p>
        {items.map((i) => (
          <Form.Item key={i.itemId} name={["items", i.itemId!]} label={titles.get(i.itemId)}>
            <InputNumber min={0} max={left(i)} precision={0} />
          </Form.Item>
        ))}
      </Form>
    </Modal>
  );
}

function TrackingModal({ parcel, onClose }: { parcel: Parcel; onClose: () => void }) {
  const [form] = Form.useForm<{ carrierCode: string; trackingNo: string }>();
  const submit = useSubmit();
  const carriers = useCarriers();
  const save = async () => {
    const v = await form.validateFields().catch(() => undefined);
    if (v && (await submit(() => sellerApi.updateTracking(parcel.packageNo!, v), t("运单号已更新")))) onClose();
  };
  return (
    <Modal open title={t("改运单号")} okText={t("保存")} onOk={save} onCancel={onClose}>
      <p className="muted">{t("快递揽收前、发货后 24 小时内可以改一次。")}</p>
      <Form form={form} layout="vertical" initialValues={parcel}>
        <Form.Item name="carrierCode" label={t("快递公司")} rules={[requiredValue]}>
          <Select showSearch={{ optionFilterProp: "label" }} options={(carriers.data ?? []).filter((c) => !c.nameAndUrlRequired).map((c) => ({ value: c.carrierCode!, label: c.name }))} />
        </Form.Item>
        <Form.Item name="trackingNo" label={t("运单号")} rules={[required]}>
          <Input maxLength={64} />
        </Form.Item>
      </Form>
    </Modal>
  );
}

/** 缺货等发不了时主动退款：只能退还没发出的件数。 */
function RefundModal({ order, deliveries, titles, onClose }: { order: Order; deliveries: Delivery[]; titles: Map<string | undefined, string | undefined>; onClose: () => void }) {
  const [form] = Form.useForm<{ items: Record<string, number | null>; description?: string }>();
  const submit = useSubmit();
  const items = deliveries.flatMap((d) => d.items ?? []).filter((i) => left(i) > 0);
  const save = async () => {
    const v = form.getFieldsValue();
    const chosen = items.map((i) => ({ itemId: i.itemId, quantity: String(v.items?.[i.itemId!] ?? 0) })).filter((i) => Number(i.quantity) > 0);
    if (!chosen.length) {
      form.setFields([{ name: ["items", items[0].itemId!], errors: [t("请填写要退的件数")] }]);
      return;
    }
    if (await submit(() => sellerApi.refund({ orderNo: order.orderNo, items: chosen, reasonCode: "OUT_OF_STOCK", description: v.description }), t("已发起退款，款项会原路退给买家"))) onClose();
  };
  return (
    <Modal open title={t("缺货退款")} okText={t("确认退款")} okButtonProps={{ danger: true }} onOk={save} onCancel={onClose}>
      <p className="muted">{t("只能退还没发出的商品。提交后款项原路退给买家，不能撤回。")}</p>
      <Form form={form} layout="vertical">
        {items.map((i) => (
          <Form.Item key={i.itemId} name={["items", i.itemId!]} label={titles.get(i.itemId)} extra={t("最多 {{n}} 件", { n: left(i) })}>
            <InputNumber min={0} max={left(i)} precision={0} />
          </Form.Item>
        ))}
        <Form.Item name="description" label={t("给买家的说明（选填）")}>
          <Input.TextArea rows={3} maxLength={500} />
        </Form.Item>
      </Form>
    </Modal>
  );
}
