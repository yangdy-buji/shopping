import { useQuery, useQueryClient } from "@tanstack/react-query";
import { errorMessage } from "@yuanyuan/api-client";
import { Alert, App, Card, Checkbox, Input, InputNumber, Modal, Select, Space, Table, Tabs, Tag, Tooltip, Typography } from "antd";
import { useState } from "react";
import { useSearchParams } from "react-router";
import { t } from "../../i18n";
import { formatSiteTime } from "../../siteTime";
import { Button } from "../../ui/async";
import { ATTENTION_LABELS, instantApi, RIDER_LABELS, RIDER_REASON_LABELS, type InstantOrder } from "./instantApi";
import { STATUS_LABELS } from "./shippingApi";

type Dialog = { kind: "ready" | "undeliverable" | "delivered" | "noRider"; order: InstantOrder };

const TABS = [
  { key: "PREPARING", label: t("待备货") },
  { key: "WAITING", label: t("等骑手") },
  { key: "DELIVERING", label: t("配送中") },
  { key: "ATTENTION", label: t("待处理") },
  { key: "DONE", label: t("已送达") },
  { key: "ALL", label: t("全部") },
];
/** 叫骑手的状态由后台任务与推送更新，列表定时刷新。 */
const REFRESH_MS = 15_000;
const ENDED = ["DELIVERED", "RETURNED", "CANCELLED", "FAILED"];

const time = (v?: string) => (v ? formatSiteTime(v) : "—");
const itemsText = (o: InstantOrder) => (o.items ?? []).map((i) => `${i.title} × ${i.quantity}`).join("；");

/** 同城即时配送（变更 cn-#170，设计 24 页 §6.3）：备好后系统自动叫骑手；没叫到、没人接单、没送到的在“待处理”里处理。 */
export function InstantDeskPage() {
  const { message, modal } = App.useApp();
  const qc = useQueryClient();
  const [params, setParams] = useSearchParams();
  const tab = params.get("tab") ?? "PREPARING";
  const [storeId, setStoreId] = useState<string>();
  const [keyword, setKeyword] = useState("");
  const [page, setPage] = useState(1);
  const [dialog, setDialog] = useState<Dialog | null>(null);
  const stores = useQuery({ queryKey: ["instant", "stores"], queryFn: instantApi.stores });
  const orders = useQuery({
    queryKey: ["instant", "list", storeId, tab, keyword, page],
    queryFn: () => instantApi.list({ storeId, tab, keyword, page }),
    refetchInterval: REFRESH_MS,
  });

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
      await qc.invalidateQueries({ queryKey: ["instant", "list"] });
    }
  };

  const redial = (o: InstantOrder) => {
    const active = !!o.riderStatus && !ENDED.includes(o.riderStatus) && o.riderStatus !== "CALLING";
    modal.confirm({
      title: t("重叫骑手 {{no}}", { no: o.orderNo }),
      content: active
        ? t("会先撤回现在的骑手，撤回成功后自动再叫。骑手已接单时撤回可能要付违约金。")
        : t("系统会重新询价并叫骑手，配送费由门店承担。"),
      okText: t("重叫"),
      onOk: () => run(() => instantApi.redial(o.deliveryNo), t("已开始重叫")),
    });
  };

  const stopRider = (o: InstantOrder) =>
    modal.confirm({
      title: t("不叫骑手了 {{no}}", { no: o.orderNo }),
      content: t("门店自己送时用。已叫到的骑手会撤回，骑手已接单时可能要付违约金。送到后请点“记已送到”。"),
      okText: t("不叫了"),
      onOk: () => run(() => instantApi.stopRider(o.deliveryNo), t("已停止叫骑手")),
    });

  /** 点开才取完整信息（后端记审计），不留在列表里。 */
  const showContact = async (o: InstantOrder) => {
    try {
      const c = await instantApi.contact(o.deliveryNo);
      modal.info({
        title: c.name,
        content: (
          <Space direction="vertical">
            <Typography.Text copyable strong style={{ fontSize: 20 }}>
              {c.phone}
            </Typography.Text>
            <Typography.Text copyable>{c.address}</Typography.Text>
          </Space>
        ),
      });
    } catch (e) {
      message.error(errorMessage(e, t("操作失败")));
    }
  };
  const showRider = async (o: InstantOrder) => {
    try {
      const r = await instantApi.rider(o.deliveryNo);
      modal.info({
        title: t("骑手 {{name}}", { name: r.name ?? "" }),
        content: r.phone ? (
          <Typography.Text copyable strong style={{ fontSize: 20 }}>
            {r.phone}
          </Typography.Text>
        ) : (
          t("配送公司还没有给出骑手电话")
        ),
      });
    } catch (e) {
      message.error(errorMessage(e, t("操作失败")));
    }
  };

  const actions = (o: InstantOrder) => {
    if (o.cancelling) return <Tag color="orange">{t("买家已取消，正在撤回骑手")}</Tag>;
    if (o.refunding) return <Tag color="orange">{t("退款中或已退款")}</Tag>;
    const open = (kind: Dialog["kind"]) => setDialog({ kind, order: o });
    const refund = (
      <Button size="small" danger onClick={() => open("undeliverable")}>
        {t("整单退款")}
      </Button>
    );
    if (o.status === "PENDING_INSTANT_PREP") {
      return (
        <Space wrap>
          <Button size="small" type="primary" onClick={() => open("ready")}>
            {t("已备好")}
          </Button>
          {refund}
        </Space>
      );
    }
    const noRider = (o.riderStatus === "UNKNOWN" || o.attention === "RECALL_REFUSED") && (
      <Button size="small" onClick={() => open("noRider")}>
        {t("核实没有骑手")}
      </Button>
    );
    if (o.status === "READY_FOR_RIDER") {
      const busy = o.riderStatus === "UNKNOWN" || o.riderStatus === "SENDING";
      return (
        <Space wrap>
          {!busy && (
            <Button size="small" type={o.attention ? "primary" : "default"} onClick={() => redial(o)}>
              {t("重叫骑手")}
            </Button>
          )}
          {noRider}
          {!busy && !!o.riderStatus && !ENDED.includes(o.riderStatus) && (
            <Button size="small" onClick={() => stopRider(o)}>
              {t("不叫骑手了")}
            </Button>
          )}
          {(!o.riderStatus || ENDED.includes(o.riderStatus)) && (
            <Button size="small" onClick={() => open("delivered")}>
              {t("记已送到")}
            </Button>
          )}
          {refund}
        </Space>
      );
    }
    if (o.status === "SHIPPED") {
      return (
        <Button size="small" onClick={() => open("delivered")}>
          {t("记已送到")}
        </Button>
      );
    }
    return null;
  };

  const progress = (o: InstantOrder) => {
    const a = o.attention ? ATTENTION_LABELS[o.attention] : undefined;
    const reason = o.attentionReason && (RIDER_REASON_LABELS[o.attentionReason] ?? o.attentionReason);
    return (
      <Space direction="vertical" size={2}>
        <span>{o.status === "READY_FOR_RIDER" || o.status === "SHIPPED" ? (RIDER_LABELS[o.riderStatus ?? ""] ?? STATUS_LABELS[o.status]) : (STATUS_LABELS[o.status ?? ""] ?? o.status)}</span>
        {o.attention && (
          <Tooltip title={a?.hint}>
            <Tag color="red">{[a?.title ?? o.attention, reason].filter(Boolean).join("：")}</Tag>
          </Tooltip>
        )}
        {a && tab === "ATTENTION" && (
          <Typography.Text type="secondary" style={{ display: "block", maxWidth: 280, whiteSpace: "normal" }}>
            {a.hint}
          </Typography.Text>
        )}
      </Space>
    );
  };

  return (
    <Card
      title={t("即时配送")}
      extra={
        <Select
          aria-label={t("门店")}
          style={{ minWidth: 220 }}
          allowClear
          options={(stores.data ?? []).map((s) => ({ value: s.id ?? "", label: s.name }))}
          value={storeId}
          onChange={(v?: string) => {
            setStoreId(v);
            setPage(1);
          }}
          placeholder={t("全部门店")}
        />
      }
    >
      {stores.data?.length === 0 && (
        <Alert type="info" showIcon message={t("还没有门店设置即时配送，请先到“门店管理”设置配送范围和运费。")} />
      )}
      <Tabs
        activeKey={tab}
        onChange={(k) => {
          setParams({ tab: k }, { replace: true });
          setPage(1);
        }}
        items={TABS}
        tabBarExtraContent={
          <Input.Search
            aria-label={t("订单号")}
            placeholder={t("订单号")}
            allowClear
            onSearch={(v) => {
              setKeyword(v.trim());
              setPage(1);
            }}
          />
        }
      />
      <Table<InstantOrder>
        rowKey="deliveryNo"
        size="small"
        loading={orders.isLoading}
        dataSource={orders.data?.items ?? []}
        scroll={{ x: "max-content" }}
        pagination={{ current: page, pageSize: 20, total: orders.data?.total ?? 0, onChange: setPage, showSizeChanger: false }}
        columns={[
          { title: t("订单"), dataIndex: "orderNo" },
          { title: t("门店"), dataIndex: "storeName" },
          { title: t("商品"), render: (_, o) => itemsText(o) },
          {
            title: t("收货人"),
            render: (_, o) => (
              <Space size={4}>
                {`${o.contactName ?? ""} ${o.phoneMasked ?? ""}`}
                {["PENDING_INSTANT_PREP", "READY_FOR_RIDER", "SHIPPED"].includes(o.status ?? "") && (
                  <Button size="small" type="link" onClick={() => showContact(o)}>
                    {t("电话和地址")}
                  </Button>
                )}
              </Space>
            ),
          },
          { title: t("距离"), render: (_, o) => (o.distanceMeters == null ? "—" : t("{{km}} 公里", { km: (o.distanceMeters / 1000).toFixed(1) })) },
          { title: t("进度"), render: (_, o) => progress(o) },
          tab === "PREPARING"
            ? {
                title: t("预计备好"),
                dataIndex: "expectedReadyAt",
                render: (v?: string) => (
                  <>
                    {time(v)} {v && Date.parse(v) < Date.now() && <Tag color="red">{t("已超时")}</Tag>}
                  </>
                ),
              }
            : {
                title: t("骑手"),
                render: (_, o) =>
                  o.riderCalledAt ? (
                    <Space size={4}>
                      {t("{{time}} 叫", { time: time(o.riderCalledAt) })}
                      {["ACCEPTED", "ARRIVED", "DELIVERING"].includes(o.riderStatus ?? "") && (
                        <Button size="small" type="link" onClick={() => showRider(o)}>
                          {t("骑手电话")}
                        </Button>
                      )}
                    </Space>
                  ) : (
                    "—"
                  ),
              },
          { title: t("实际运费"), render: (_, o) => (Number(o.cost) > 0 ? `${o.cost} ${o.currency}` : "—") },
          { title: t("操作"), key: "actions", fixed: "right", width: tab === "DONE" ? 80 : 280, render: (_, o) => actions(o) },
        ]}
      />
      {dialog && <ActionDialog key={`${dialog.kind}-${dialog.order.deliveryNo}`} dialog={dialog} run={run} onClose={() => setDialog(null)} />}
    </Card>
  );
}

function ActionDialog({
  dialog: { kind, order },
  run,
  onClose,
}: {
  dialog: Dialog;
  run: (action: () => Promise<unknown>, done: string) => Promise<boolean>;
  onClose: () => void;
}) {
  const [count, setCount] = useState(1);
  const [reason, setReason] = useState("");
  const [bad, setBad] = useState<string[]>([]);
  const [busy, setBusy] = useState(false);
  const no = order.deliveryNo;
  const spec = {
    ready: {
      title: t("备好 {{no}}", { no: order.orderNo }),
      hint: t("确定后系统自动叫骑手，配送费由门店承担。"),
      ok: t("确定"),
      send: () => run(() => instantApi.ready(no, count), t("已备好，正在叫骑手")),
    },
    undeliverable: {
      title: t("整单退款 {{no}}", { no: order.orderNo }),
      hint: t("确认后整单退款；已叫的骑手先撤回，撤回成功才退款。勾选缺少或损坏的商品，它们不会回到可售库存。"),
      ok: t("整单退款"),
      send: () => run(() => instantApi.undeliverable(no, bad, reason.trim()), t("已发起退款")),
    },
    delivered: {
      title: t("记已送到 {{no}}", { no: order.orderNo }),
      hint: t("只在货确实送到买家手里后使用，比如门店自己送到。记录后订单变为已签收。"),
      ok: t("确定"),
      send: () => run(() => instantApi.recordDelivered(no, reason.trim()), t("已记为送到")),
    },
    noRider: {
      title: t("核实没有骑手 {{no}}", { no: order.orderNo }),
      hint: t("请先向配送公司确认这一单没有骑手。确认后可以重叫或退款；如果其实有骑手，会叫来两个、付两份钱。"),
      ok: t("确定"),
      send: () => run(() => instantApi.confirmNoRider(no, reason.trim()), t("已记录，可以重叫骑手了")),
    },
  }[kind];
  const submit = async () => {
    setBusy(true);
    const ok = await spec.send();
    setBusy(false);
    if (ok) onClose();
  };
  return (
    <Modal
      open
      title={spec.title}
      onCancel={onClose}
      onOk={submit}
      confirmLoading={busy}
      okText={spec.ok}
      okButtonProps={{ disabled: kind !== "ready" && !reason.trim(), danger: kind === "undeliverable" }}
    >
      <Space direction="vertical" style={{ width: "100%" }}>
        <span>{itemsText(order)}</span>
        <Alert type={kind === "ready" ? "info" : "warning"} showIcon message={spec.hint} />
        {kind === "ready" && (
          <Space>
            <span>{t("包裹件数")}</span>
            <InputNumber aria-label={t("包裹件数")} min={1} max={20} precision={0} value={count} onChange={(v) => setCount(Number(v ?? 1))} />
          </Space>
        )}
        {kind === "undeliverable" && (
          <Checkbox.Group
            value={bad}
            onChange={(v) => setBad(v as string[])}
            options={(order.items ?? []).map((i) => ({ value: i.itemId ?? "", label: i.title }))}
          />
        )}
        {kind !== "ready" && (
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
