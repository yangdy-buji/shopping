import { useQuery, useQueryClient } from "@tanstack/react-query";
import { errorMessage } from "@yuanyuan/api-client";
import { Alert, App, Card, Checkbox, Descriptions, Input, InputNumber, Modal, QRCode, Select, Space, Table, Tabs, Tag, Typography } from "antd";
import { useRef, useState } from "react";
import { useSearchParams } from "react-router";
import { t } from "../../i18n";
import { formatSiteTime } from "../../siteTime";
import { Button } from "../../ui/async";
import {
  PICKUP_BLOCK_LABELS,
  PICKUP_METHOD_LABELS,
  pickupApi,
  printLabels,
  type PickupLabel,
  type PickupOrder,
} from "./pickupApi";
import { STATUS_LABELS } from "./shippingApi";

type Dialog = { kind: "ready" | "unavailable" | "record" | "extend" | "refund" | "close"; order: PickupOrder };

const TABS = [
  { key: "PREPARING", label: t("待备货") },
  { key: "READY", label: t("待取货") },
  { key: "TO_CONFIRM", label: t("待处理") },
  { key: "DONE", label: t("已交货") },
  { key: "ALL", label: t("全部") },
];

const time = (v?: string) => (v ? formatSiteTime(v) : "—");
/** 过了预计备好时间还没备好：标出来（列表已按预计备好时间从早到晚排）。 */
const late = (v?: string) => (
  <>
    {time(v)} {v && Date.parse(v) < Date.now() && <Tag color="red">{t("已超时")}</Tag>}
  </>
);
/** 自提单的完成状态按交货方式写：逾期结案的不算交货。 */
const statusText = (o: PickupOrder) =>
  o.handedMethod === "UNCOLLECTED" ? t("逾期未取结案") : o.status === "DELIVERED" ? t("已交货") : (STATUS_LABELS[o.status ?? ""] ?? o.status);
const itemsText = (o: PickupOrder) => (o.items ?? []).map((i) => `${i.title} × ${i.quantity}`).join("；");

/**
 * 门店自提（变更 cn-#144，设计 24 页 §5.4、§5.5）：上面凭取货码交货，下面按状态处理自提单——备好并打标签、无法备货、延长、补记交货、到期确认。
 */
export function PickupDeskPage() {
  const { message, modal } = App.useApp();
  const qc = useQueryClient();
  const [params, setParams] = useSearchParams();
  const tab = params.get("tab") ?? "PREPARING";
  const [storeId, setStoreId] = useState<string>();
  const [keyword, setKeyword] = useState("");
  const [page, setPage] = useState(1);
  const [dialog, setDialog] = useState<Dialog | null>(null);
  const [label, setLabel] = useState<{ label: PickupLabel; storeName: string } | null>(null);
  const stores = useQuery({ queryKey: ["pickups", "stores"], queryFn: pickupApi.stores });
  const store = storeId ?? stores.data?.[0]?.id;
  const orders = useQuery({
    queryKey: ["pickups", "list", store, tab, keyword, page],
    queryFn: () => pickupApi.list({ storeId: store, tab, keyword, page }),
    enabled: !!store,
  });
  const refresh = () => qc.invalidateQueries({ queryKey: ["pickups", "list"] });

  /** 执行一个操作：成功提示并刷新，失败给出原因；返回是否成功。 */
  const run = async (action: () => Promise<unknown>, done: string) => {
    try {
      await action();
      message.success(done);
      return true;
    } catch (e) {
      message.error(errorMessage(e, t("操作失败")));
      return false;
    } finally {
      await refresh();
    }
  };

  const relabel = (o: PickupOrder) =>
    run(
      async () => setLabel({ label: await pickupApi.relabel(o.deliveryNo), storeName: o.storeName ?? "" }),
      t("已换新标签，旧标签失效"),
    );

  const confirmExpired = (o: PickupOrder) =>
    modal.confirm({
      title: t("确认 {{no}} 的包裹还在货架上？", { no: o.pickupNo }),
      content: t("买家已申请取消。确认后退款，货品回到可售库存。如果包裹已被取走，请改用“补记交货”，这次取消就不退款。"),
      okText: t("包裹还在，退款"),
      onOk: () => run(() => pickupApi.confirmExpired(o.deliveryNo), t("已发起退款")),
    });

  /** 点开才取完整号码（后端记审计），不留在列表里。 */
  const showPhone = async (o: PickupOrder) => {
    try {
      const c = await pickupApi.contact(o.deliveryNo);
      modal.info({
        title: t("{{name}} 的电话", { name: c.name ?? "" }),
        content: c.phone ? (
          <Typography.Text copyable strong style={{ fontSize: 20 }}>
            {c.phone}
          </Typography.Text>
        ) : (
          t("没有留电话")
        ),
      });
    } catch (e) {
      message.error(errorMessage(e, t("操作失败")));
    }
  };

  const actions = (o: PickupOrder) => {
    if (o.refundReason && !o.handedOverAt) return <Tag color="orange">{t("退款中或已退款")}</Tag>;
    if (o.status === "PENDING_PICKUP_PREP") {
      return (
        <Space wrap>
          <Button size="small" type="primary" onClick={() => setDialog({ kind: "ready", order: o })}>
            {t("已备好")}
          </Button>
          <Button size="small" danger onClick={() => setDialog({ kind: "unavailable", order: o })}>
            {t("无法备货")}
          </Button>
        </Space>
      );
    }
    if (o.handedMethod === "UNCOLLECTED") return null;
    if (o.handedOverAt) {
      return (
        <Button size="small" onClick={() => setDialog({ kind: "refund", order: o })}>
          {t("退差价")}
        </Button>
      );
    }
    if (o.status !== "READY_FOR_PICKUP") return null;
    return (
      <Space wrap>
        {o.cancelRequestedAt && <Tag color="orange">{t("买家申请取消")}</Tag>}
        {o.dueAmount && <Tag color="gold">{t("须补差价 {{amount}} 元", { amount: o.dueAmount })}</Tag>}
        {o.overdue && !o.cancelRequestedAt && <Tag color="red">{t("逾期未取，请电话催领")}</Tag>}
        {o.cancelRequestedAt && (
          <Button size="small" type="primary" onClick={() => confirmExpired(o)}>
            {t("包裹还在，退款")}
          </Button>
        )}
        {!o.cancelRequestedAt && (
          <Button size="small" onClick={() => setDialog({ kind: "extend", order: o })}>
            {t("延长")}
          </Button>
        )}
        <Button size="small" onClick={() => setDialog({ kind: "record", order: o })}>
          {t("补记交货")}
        </Button>
        {o.overdue && !o.cancelRequestedAt && (
          <Button size="small" danger onClick={() => setDialog({ kind: "close", order: o })}>
            {t("逾期未取结案")}
          </Button>
        )}
        <Button size="small" onClick={() => relabel(o)}>
          {t("补打标签")}
        </Button>
        {!o.cancelRequestedAt && (
          <Button size="small" danger onClick={() => setDialog({ kind: "unavailable", order: o })}>
            {t("无法备货")}
          </Button>
        )}
      </Space>
    );
  };

  return (
    <Space direction="vertical" size="large" style={{ width: "100%" }}>
      <Card
        title={t("门店自提")}
        extra={
          <Select
            aria-label={t("门店")}
            style={{ minWidth: 220 }}
            options={(stores.data ?? []).map((s) => ({ value: s.id ?? "", label: s.name }))}
            value={store}
            onChange={(v) => {
              setStoreId(v);
              setPage(1);
            }}
            placeholder={t("选择门店")}
          />
        }
      >
        {stores.data?.length === 0 ? (
          <Alert type="info" showIcon message={t("还没有门店开通自提，请先到“门店管理”设置营业时间和发货点。")} />
        ) : (
          store && <HandOver key={store} storeId={store} onDone={refresh} />
        )}
      </Card>
      <Card>
        <Tabs
          activeKey={tab}
          onChange={(k) => {
            setParams({ tab: k }, { replace: true });
            setPage(1);
          }}
          items={TABS}
          tabBarExtraContent={
            <Input.Search
              aria-label={t("订单号或取货号")}
              placeholder={t("订单号或取货号")}
              allowClear
              onSearch={(v) => {
                setKeyword(v.trim());
                setPage(1);
              }}
            />
          }
        />
        <Table<PickupOrder>
          rowKey="deliveryNo"
          size="small"
          loading={orders.isLoading}
          dataSource={orders.data?.items ?? []}
          scroll={{ x: "max-content" }}
          pagination={{ current: page, pageSize: 20, total: orders.data?.total ?? 0, onChange: setPage, showSizeChanger: false }}
          columns={[
            { title: t("取货号"), dataIndex: "pickupNo", render: (v?: string) => (v ? <b>{v}</b> : "—") },
            { title: t("订单"), dataIndex: "orderNo" },
            { title: t("商品"), render: (_, o) => itemsText(o) },
            {
              title: t("取货人"),
              render: (_, o) => (
                <Space size={4}>
                  {`${o.contactName ?? ""} ${o.phoneMasked ?? ""}`}
                  {(o.status === "PENDING_PICKUP_PREP" || o.status === "READY_FOR_PICKUP") && (
                    <Button size="small" type="link" onClick={() => showPhone(o)}>
                      {t("查看电话")}
                    </Button>
                  )}
                </Space>
              ),
            },
            { title: t("状态"), dataIndex: "status", render: (_, o) => statusText(o) },
            tab === "PREPARING"
              ? { title: t("预计备好"), dataIndex: "expectedReadyAt", render: late }
              : { title: t("最晚取货"), dataIndex: "holdUntil", render: time },
            ...(tab === "DONE"
              ? [
                  { title: t("交货时间"), dataIndex: "handedOverAt", render: time },
                  {
                    title: t("交货方式"),
                    // 自助取件的备注是设备标识，对店员没用，不显示（库里仍有记录）
                    render: (_: unknown, o: PickupOrder) =>
                      [PICKUP_METHOD_LABELS[o.handedMethod ?? ""] ?? o.handedMethod, o.handedMethod === "SELF_SCAN" ? null : o.handedNote]
                        .filter(Boolean)
                        .join("："),
                  },
                ]
              : []),
            { title: t("操作"), key: "actions", fixed: "right", width: tab === "DONE" ? 100 : 300, render: (_, o) => actions(o) },
          ]}
        />
      </Card>
      {dialog && (
        <ActionDialog
          key={`${dialog.kind}-${dialog.order.deliveryNo}`}
          dialog={dialog}
          run={run}
          onLabel={(l) => setLabel({ label: l, storeName: dialog.order.storeName ?? "" })}
          onClose={() => setDialog(null)}
        />
      )}
      {label && <LabelDialog label={label.label} storeName={label.storeName} onClose={() => setLabel(null)} />}
    </Space>
  );
}

/** 凭取货码交货：扫买家手机上的二维码，或输入 8 位取货码加手机后 4 位；核对货品后确认。 */
function HandOver({ storeId, onDone }: { storeId: string; onDone: () => Promise<unknown> }) {
  const { message } = App.useApp();
  const [input, setInput] = useState("");
  const [last4, setLast4] = useState("");
  const [found, setFound] = useState<PickupOrder | null>(null);
  const [busy, setBusy] = useState(false);
  const [collected, setCollected] = useState(false);
  const digits = input.replace(/\s/g, "");
  const manual = /^\d{0,8}$/.test(digits);

  const lookup = async () => {
    setBusy(true);
    setFound(null);
    setCollected(false);
    try {
      setFound(
        await pickupApi.lookup(manual ? { storeId, code: digits, phoneLast4: last4.trim() } : { storeId, token: input.trim() }),
      );
    } catch (e) {
      message.error(errorMessage(e, t("查询失败")));
    } finally {
      setBusy(false);
    }
  };

  const handOver = async () => {
    if (!found) return;
    setBusy(true);
    try {
      await pickupApi.handOver(found.deliveryNo, storeId, collected);
      message.success(t("已交货：{{no}}", { no: found.pickupNo }));
      setFound(null);
      setInput("");
      setLast4("");
      await onDone();
    } catch (e) {
      message.error(errorMessage(e, t("交货失败")));
    } finally {
      setBusy(false);
    }
  };

  return (
    <Space direction="vertical" size="middle" style={{ width: "100%" }}>
      <Space wrap>
        <Input
          aria-label={t("取货码")}
          style={{ width: 320 }}
          autoFocus
          placeholder={t("扫买家的取货二维码，或输入 8 位取货码")}
          value={input}
          onChange={(e) => setInput(e.target.value)}
          onPressEnter={() => !manual && lookup()}
        />
        {manual && (
          <Input
            aria-label={t("手机后 4 位")}
            style={{ width: 140 }}
            placeholder={t("手机后 4 位")}
            maxLength={4}
            value={last4}
            onChange={(e) => setLast4(e.target.value)}
          />
        )}
        <Button
          type="primary"
          loading={busy}
          onClick={lookup}
          disabled={manual ? digits.length !== 8 || last4.trim().length !== 4 : !input.trim()}
        >
          {t("查单")}
        </Button>
      </Space>
      {found && (
        <Card type="inner" title={t("取货号 {{no}}", { no: found.pickupNo ?? "—" })}>
          <Descriptions column={2} size="small">
            <Descriptions.Item label={t("订单")}>{found.orderNo}</Descriptions.Item>
            <Descriptions.Item label={t("件数")}>{found.packageCount}</Descriptions.Item>
            <Descriptions.Item label={t("取货人")}>
              {found.contactName} {found.phoneMasked}
            </Descriptions.Item>
            <Descriptions.Item label={t("实付")}>
              {found.payAmount} {found.currency}
            </Descriptions.Item>
            <Descriptions.Item label={t("商品")} span={2}>
              {itemsText(found)}
            </Descriptions.Item>
          </Descriptions>
          {found.block ? (
            <Alert type="warning" showIcon message={PICKUP_BLOCK_LABELS[found.block] ?? found.block} />
          ) : (
            <Space direction="vertical">
              {found.overdue && <Alert type="warning" showIcon message={t("已过最晚取货时间，交货前请检查品质")} />}
              {found.dueAmount && (
                <Checkbox checked={collected} onChange={(e) => setCollected(e.target.checked)}>
                  {t("已用店内收款码收差价 {{amount}} 元", { amount: found.dueAmount })}
                </Checkbox>
              )}
              <Button type="primary" loading={busy} disabled={!!found.dueAmount && !collected} onClick={handOver}>
                {t("确认交货")}
              </Button>
            </Space>
          )}
        </Card>
      )}
    </Space>
  );
}

function ActionDialog({
  dialog,
  run,
  onLabel,
  onClose,
}: {
  dialog: Dialog;
  run: (action: () => Promise<unknown>, done: string) => Promise<boolean>;
  onLabel: (l: PickupLabel) => void;
  onClose: () => void;
}) {
  const { kind, order } = dialog;
  const [count, setCount] = useState(1);
  const [due, setDue] = useState<string | null>(null);
  const [item, setItem] = useState(order.items?.[0]?.itemId ?? "");
  // 同一次弹窗只用一个幂等键：网络超时后再点不会退两次
  const [refundKey] = useState(pickupApi.newKey);
  const [reason, setReason] = useState("");
  const [bad, setBad] = useState<string[]>([]);
  const [busy, setBusy] = useState(false);
  const titles = {
    ready: t("备好 {{no}}", { no: order.orderNo }),
    unavailable: t("无法备货 {{no}}", { no: order.orderNo }),
    record: t("补记交货 {{no}}", { no: order.orderNo }),
    extend: t("延长保留 {{no}}", { no: order.orderNo }),
    refund: t("退差价 {{no}}", { no: order.orderNo }),
    close: t("逾期未取结案 {{no}}", { no: order.orderNo }),
  };
  const submit = async () => {
    setBusy(true);
    const no = order.deliveryNo;
    const ok = await (kind === "ready"
      ? run(async () => onLabel(await pickupApi.ready(no, count, due || undefined)), t("已备好，已通知买家"))
      : kind === "unavailable"
        ? run(() => pickupApi.unavailable(no, bad, reason.trim()), t("已发起退款"))
        : kind === "record"
          ? run(() => pickupApi.record(no, reason.trim()), t("已补记交货"))
          : kind === "close"
            ? run(() => pickupApi.closeUncollected(no, reason.trim()), t("已结案，不退款"))
            : kind === "refund"
            ? run(() => pickupApi.refundDifference(order.orderNo, item, due ?? "", refundKey), t("已发起退款"))
            : run(() => pickupApi.extend(no, count), t("已延长")));
    setBusy(false);
    if (ok) onClose();
  };
  const needReason = kind === "unavailable" || kind === "record" || kind === "close";
  return (
    <Modal
      open
      title={titles[kind]}
      onCancel={onClose}
      onOk={submit}
      confirmLoading={busy}
      okButtonProps={{ disabled: (needReason && !reason.trim()) || (kind === "refund" && !(Number(due) > 0)), danger: kind === "unavailable" || kind === "close" }}
      okText={kind === "unavailable" ? t("整单退款") : t("确定")}
    >
      <Space direction="vertical" style={{ width: "100%" }}>
        <span>{itemsText(order)}</span>
        {(kind === "ready" || kind === "extend") && (
          <Space>
            <span>{kind === "ready" ? t("包裹件数") : t("延长几个营业日")}</span>
            <InputNumber
              aria-label={kind === "ready" ? t("包裹件数") : t("延长几个营业日")}
              min={1}
              max={20}
              precision={0}
              value={count}
              onChange={(v) => setCount(Number(v ?? 1))}
            />
          </Space>
        )}
        {kind === "refund" && (
          <>
            <Alert type="info" showIcon message={t("实际偏轻时，按少的重量算出金额退给买家，原路退回。不退货，不影响库存。")} />
            {(order.items?.length ?? 0) > 1 && (
              <Select
                aria-label={t("哪件商品")}
                style={{ width: "100%" }}
                value={item}
                onChange={setItem}
                options={(order.items ?? []).map((i) => ({ value: i.itemId ?? "", label: i.title }))}
              />
            )}
            <Space>
              <span>{t("退款金额（元）")}</span>
              <InputNumber<string>
                aria-label={t("退款金额（元）")}
                stringMode
                min="0.01"
                precision={2}
                value={due}
                onChange={setDue}
              />
            </Space>
          </>
        )}
        {kind === "ready" && (
          <Space wrap>
            <span>{t("须补差价（元）")}</span>
            <InputNumber<string>
              aria-label={t("须补差价（元）")}
              stringMode
              min="0.01"
              precision={2}
              value={due}
              onChange={setDue}
            />
            <span>{t("实际偏重时填；买家到店扫店内收款码补，不能自助取走")}</span>
          </Space>
        )}
        {kind === "unavailable" && (
          <>
            <Alert type="warning" showIcon message={t("确认后整单退款。勾选缺少或损坏的商品，它们不会回到可售库存。")} />
            <Checkbox.Group
              value={bad}
              onChange={(v) => setBad(v as string[])}
              options={(order.items ?? []).map((i) => ({ value: i.itemId ?? "", label: i.title }))}
            />
          </>
        )}
        {kind === "close" && (
          <Alert
            type="warning"
            showIcon
            message={t("结案后不退款，也不能再交货，货品不回可售库存。请先电话联系买家；包裹其实已被取走的，请改用“补记交货”。")}
          />
        )}
        {needReason && (
          <Input.TextArea
            aria-label={t("原因")}
            placeholder={t("原因")}
            maxLength={255}
            rows={2}
            value={reason}
            onChange={(e) => setReason(e.target.value)}
          />
        )}
      </Space>
    </Modal>
  );
}

function LabelDialog({ label, storeName, onClose }: { label: PickupLabel; storeName: string; onClose: () => void }) {
  const box = useRef<HTMLDivElement>(null);
  return (
    <Modal
      open
      title={t("包裹标签")}
      onCancel={onClose}
      okText={t("打印")}
      cancelText={t("关闭")}
      onOk={() => printLabels(label, storeName, box.current?.querySelector("svg")?.outerHTML ?? "")}
    >
      <div ref={box} style={{ textAlign: "center" }}>
        <div>{storeName}</div>
        <div style={{ fontSize: 40, fontWeight: 700 }}>{label.pickupNo}</div>
        <div style={{ display: "flex", justifyContent: "center" }}>
          <QRCode type="svg" value={label.scanUrl ?? ""} aria-label={t("自助取件二维码")} />
        </div>
        {label.selfService && <div style={{ fontWeight: 600 }}>{t("请用微信扫一扫，自助取件")}</div>}
        <div>{t("共 {{n}} 件，每件贴一张", { n: label.packageCount })}</div>
        <div>{t("最晚取货：{{time}}", { time: time(label.holdUntil) })}</div>
      </div>
    </Modal>
  );
}
