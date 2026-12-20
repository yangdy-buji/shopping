import { siteCurrency, useChinaSite } from "../../site";
import { useQuery, useQueryClient } from "@tanstack/react-query";
import { errorMessage } from "@yuanyuan/api-client";
import { App, Card, Checkbox, Descriptions, Form, Input, InputNumber, Modal, Select, Space, Table, Tabs, Tag, Typography } from "antd";
import { Button } from "../../ui/async";
import { useState } from "react";
import { manualSupplyApi, money, type ManualPo, type ManualShipTo, type ManualTab, supplyApi } from "./supplyApi";
import { FeatureOffNotice, useFlagsOff } from "../../featureFlags";
import { t } from "../../i18n";
import { formatSiteTime } from "../../siteTime";

const REJECT_REASONS = ["OUT_OF_STOCK", "PRODUCT_DELISTED", "PRICE_CHANGED", "ADDRESS_UNREACHABLE", "OTHER"];

const time = (s?: string | null) => (s ? formatSiteTime(s) : "-");

type Dialog = { kind: "accept" | "ship" | "reject"; po: ManualPo } | null;

/**
 * 人工货源库存录入（S8，S4 只有接口）：人工供应商没有库存接口，运营录入供应商告知的现货件数，按绑定同步虚拟仓可售数
 * （可售 = 件数 − 安全水位，默认水位 max(5, 件数 × 10%)，所以 5 件以下可售为 0）。
 */
function StockDialog({ open, onClose }: { open: boolean; onClose: () => void }) {
  const { message } = App.useApp();
  const [form] = Form.useForm();
  const [busy, setBusy] = useState(false);
  const supplierId = Form.useWatch("supplierId", form) as string | undefined;
  const suppliers = useQuery({ queryKey: ["supply-suppliers"], queryFn: supplyApi.suppliers, enabled: open });
  const sources = useQuery({
    queryKey: ["supply-sources-of", supplierId],
    queryFn: () => supplyApi.sourceProducts({ supplierId }),
    enabled: open && !!supplierId,
  });
  const submit = async () => {
    const v = await form.validateFields();
    setBusy(true);
    try {
      const r = await manualSupplyApi.stock({ supplierId: v.supplierId, extVariantId: v.extVariantId, available: v.available });
      message.success(t("已录入，同步了 {{n}} 个绑定", { n: r.syncedBindings }));
      onClose();
    } catch (e) {
      message.error(errorMessage(e, t("操作失败")));
    } finally {
      setBusy(false);
    }
  };
  return (
    <Modal open={open} title={t("库存录入")} okText={t("确定")} cancelText={t("取消")} confirmLoading={busy} onOk={submit} onCancel={onClose} destroyOnHidden>
      <Typography.Paragraph type="secondary">
        {t("录入供应商告知的现货件数（货源件数）。可售 = 件数 − 安全水位（默认 max(5, 件数 × 10%)）。")}</Typography.Paragraph>
      <Form form={form} layout="vertical" preserve={false}>
        <Form.Item label={t("供应商")} name="supplierId" rules={[{ required: true, message: t("请选择供应商") }]}>
          <Select
            loading={suppliers.isPending}
            options={(suppliers.data ?? []).filter((x) => x.providerCode === "manual").map((x) => ({ value: x.supplierId!, label: x.name }))}
          />
        </Form.Item>
        <Form.Item label={t("货源变体")} name="extVariantId" rules={[{ required: true, message: t("请选择货源变体") }]}>
          <Select
            loading={sources.isFetching}
            showSearch
            optionFilterProp="label"
            options={(sources.data ?? []).flatMap((p) => (p.variants ?? []).map((x) => ({ value: x.extVariantId!, label: `${p.title} · ${x.extVariantId}` })))}
          />
        </Form.Item>
        <Form.Item label={t("现货件数")} name="available" rules={[{ required: true, message: t("请填写件数") }]}>
          <InputNumber min={0} max={1000000} />
        </Form.Item>
      </Form>
    </Modal>
  );
}

/**
 * 供应链 / 人工采购单（平台 SPI 计划 S4，权限 supply:operate）：没有 API 的货源，运营照采购单向供应商下单后在这里接单（供应商订单号、实付），
 * 供应商发货后录入运单号，买家随即看到已发货。收件信息默认掩码，「查看收件信息」显示明文并记审计。
 */
export function ManualOrdersPage() {
  const { message } = App.useApp();
  const china = useChinaSite();
  const qc = useQueryClient();
  const [tab, setTab] = useState<ManualTab>("AWAITING_ACCEPT");
  const [dialog, setDialog] = useState<Dialog>(null);
  const [shipTo, setShipTo] = useState<{ poNo: string; data: ManualShipTo } | null>(null);
  const [busy, setBusy] = useState(false);
  const [byLine, setByLine] = useState(false);
  const off = useFlagsOff("supply.enabled", "supply.manual");
  const stockOff = useFlagsOff("supply.enabled", "supply.manual", "inventory.supplier-warehouse");
  const [stocking, setStocking] = useState(false);
  const [form] = Form.useForm();
  const q = useQuery({ queryKey: ["supply-manual", tab], queryFn: () => manualSupplyApi.list(tab) });
  const carriers = useQuery({ queryKey: ["supply-manual-carriers"], queryFn: manualSupplyApi.carriers, enabled: dialog?.kind === "ship" });

  const refresh = () => qc.invalidateQueries({ queryKey: ["supply-manual"] });

  const run = async (action: () => Promise<unknown>, ok: string) => {
    setBusy(true);
    try {
      await action();
      message.success(ok);
      setDialog(null);
      setByLine(false);
      form.resetFields();
    } catch (e) {
      message.error(errorMessage(e, t("操作失败")));
    } finally {
      setBusy(false);
      refresh();
    }
  };

  const showShipTo = async (poNo: string) => {
    try {
      setShipTo({ poNo, data: await manualSupplyApi.shipTo(poNo) });
    } catch (e) {
      message.error(errorMessage(e, t("操作失败")));
    }
  };

  const submit = async () => {
    if (!dialog) return;
    const v = await form.validateFields();
    const poNo = dialog.po.poNo!;
    if (dialog.kind === "accept") {
      await run(
        () =>
          manualSupplyApi.accept(poNo, {
            extOrderId: v.extOrderId || undefined,
            // 实付成本沿用采购单预期成本的币种；采购单没带时用站点币种
            actualTotal: v.actualTotal
              ? { amount: String(v.actualTotal), currency: dialog.po.expectedTotal?.currency ?? siteCurrency(china) }
              : undefined,
          }),
        t("已接单"),
      );
    } else if (dialog.kind === "ship") {
      // 按行部分发货（声明了 PARTIAL_SHIPMENT 的人工供应商）：只带填了件数的行；不勾选时整单（不带 lines）
      const lines = byLine
        ? (dialog.po.lines ?? [])
            .map((l) => ({ itemId: l.itemId!, quantity: Number(v.lineQty?.[l.itemId!] ?? 0) }))
            .filter((l) => l.quantity > 0)
        : undefined;
      await run(
        () =>
          manualSupplyApi.ship(poNo, {
            carrierCode: v.carrierCode,
            carrierName: v.carrierName || undefined,
            trackingNo: v.trackingNo,
            ...(lines ? { lines } : {}),
          }),
        t("已录入运单号"),
      );
    } else {
      await run(() => manualSupplyApi.reject(poNo, v.reasonCode), t("已拒单"));
    }
  };

  const actions = (po: ManualPo) => (
    <Space wrap>
      <Button size="small" onClick={() => showShipTo(po.poNo!)}>
        {t("查看收件信息")}</Button>
      {tab === "AWAITING_ACCEPT" && (
        <>
          <Button size="small" type="primary" disabled={off} onClick={() => setDialog({ kind: "accept", po })}>
            {t("接单")}</Button>
          <Button size="small" danger disabled={off} onClick={() => setDialog({ kind: "reject", po })}>
            {t("拒单")}</Button>
        </>
      )}
      {(tab === "AWAITING_SHIPMENT" || po.status === "SHIPPED") && (
        <Button size="small" type={tab === "AWAITING_SHIPMENT" ? "primary" : "default"} disabled={off} onClick={() => setDialog({ kind: "ship", po })}>
          {tab === "AWAITING_SHIPMENT" ? t("录入运单号") : t("追加包裹")}</Button>
      )}
      {po.status === "SHIPPED" && (
        <Button size="small" disabled={off} onClick={() => run(() => manualSupplyApi.delivered(po.poNo!), t("已登记签收"))}>
          {t("登记签收")}</Button>
      )}
    </Space>
  );

  const table = (
    <Table<ManualPo>
      size="middle"
      sticky={{ offsetHeader: 56 }}
      scroll={{ x: "max-content", y: "calc(100vh - 344px)" }}
      rowKey="poNo"
      loading={q.isPending}
      dataSource={q.data ?? []}
      pagination={{ pageSize: 20, showSizeChanger: true, showTotal: (n) => t("共 {{n}} 条", { n }) }}
      columns={[
        { title: t("采购单号"), dataIndex: "poNo", render: (v: string) => <code>{v}</code> },
        { title: t("订单号"), dataIndex: "orderNo" },
        { title: t("供应商"), dataIndex: "supplierName" },
        {
          title: t("商品"),
          dataIndex: "lines",
          render: (lines: ManualPo["lines"] = []) =>
            lines.map((l) => (
              <div key={l.itemId}>
                <code>{l.extVariantId}</code> × {l.sourceQty}
              </div>
            )),
        },
        { title: t("收件人"), dataIndex: "shipToMasked" },
        { title: t("预期成本"), dataIndex: "expectedTotal", render: money },
        { title: t("实付"), dataIndex: "actualTotal", render: money },
        { title: t("状态"), dataIndex: "status", render: (s: string) => <Tag>{s}</Tag> },
        {
          title: t("运单"),
          dataIndex: "shipments",
          render: (list: ManualPo["shipments"] = []) =>
            list.map((s) => (
              <div key={s.trackingNo}>
                {s.carrierCode} <code>{s.trackingNo}</code>
              </div>
            )),
        },
        { title: t("最晚发货"), dataIndex: "promisedShipBy", render: time },
        { title: t("创建时间"), dataIndex: "createdAt", render: time },
        { title: t("操作"), key: "actions", render: (_: unknown, po) => actions(po) },
      ]}
    />
  );

  return (
    <Card
      title={t("人工采购单")}
      extra={
        <Button disabled={stockOff} onClick={() => setStocking(true)}>
          {t("库存录入")}</Button>
      }
    >
      <FeatureOffNotice
        items={[
          { flags: ["supply.enabled", "supply.manual"], message: t("人工货源未开启（开关 supply.enabled、supply.manual），接单、拒单、录入运单号、登记签收与库存录入不可用，本页只读") },
          { flags: ["inventory.supplier-warehouse"], message: t("供应商虚拟仓未开启（开关 inventory.supplier-warehouse），库存录入无法同步可售数，暂不可用") },
        ]}
      />
      <StockDialog open={stocking} onClose={() => setStocking(false)} />
      <Typography.Paragraph type="secondary">
        {t("按采购单向供应商下单后接单并录入实付；供应商发货后录入运单号，买家订单随即显示已发货。")}</Typography.Paragraph>
      <Tabs
        activeKey={tab}
        onChange={(k) => setTab(k as ManualTab)}
        items={[
          { key: "AWAITING_ACCEPT", label: t("待接单"), children: table },
          { key: "AWAITING_SHIPMENT", label: t("待发货"), children: table },
          { key: "SHIPPED", label: t("已发货"), children: table },
        ]}
      />
      <Modal
        open={dialog !== null}
        title={
          dialog?.kind === "accept" ? t("接单") : dialog?.kind === "ship" ? t("录入运单号") : t("拒单")
        }
        okText={t("确定")}
        cancelText={t("取消")}
        confirmLoading={busy}
        onOk={submit}
        onCancel={() => {
          setDialog(null);
          setByLine(false);
          form.resetFields();
        }}
        destroyOnHidden
      >
        <Typography.Paragraph>
          {t("采购单")}{" "}<code>{dialog?.po.poNo}</code>{" "}{t("预期成本")}{" "}{money(dialog?.po.expectedTotal)}</Typography.Paragraph>
        <Form form={form} layout="vertical" preserve={false}>
          {dialog?.kind === "accept" && (
            <>
              <Form.Item label={t("供应商订单号（可空）")} name="extOrderId" rules={[{ pattern: /^[A-Za-z0-9._-]{1,64}$/, message: t("只能包含字母、数字与 . _ -") }]}>
                <Input />
              </Form.Item>
              <Form.Item label={t("实付金额 USD（可空，空时按预期成本）")} name="actualTotal" rules={[{ pattern: /^\d{1,16}(\.\d{1,2})?$/, message: t("金额最多两位小数") }]}>
                <Input />
              </Form.Item>
            </>
          )}
          {dialog?.kind === "ship" && (
            <>
              <Form.Item label={t("承运商")} name="carrierCode" rules={[{ required: true, message: t("请选择承运商") }]}>
                <Select
                  loading={carriers.isPending}
                  options={(carriers.data ?? []).map((c) => ({ value: c.carrierCode, label: c.name }))}
                />
              </Form.Item>
              <Form.Item label={t("供应商写的承运商名称（可空）")} name="carrierName">
                <Input />
              </Form.Item>
              <Form.Item label={t("运单号")} name="trackingNo" rules={[{ required: true, pattern: /^[A-Za-z0-9-]{4,64}$/, message: t("运单号格式不对") }]}>
                <Input />
              </Form.Item>
              <Checkbox checked={byLine} onChange={(e) => setByLine(e.target.checked)}>
                {t("按行部分发货")}</Checkbox>
              {byLine &&
                (dialog.po.lines ?? []).map((l) => (
                  <Form.Item key={l.itemId} label={`${l.extVariantId} × ${l.orderQty}`} name={["lineQty", l.itemId!]}>
                    <InputNumber min={0} max={l.orderQty} />
                  </Form.Item>
                ))}
            </>
          )}
          {dialog?.kind === "reject" && (
            <Form.Item label={t("拒单原因")} name="reasonCode" rules={[{ required: true, message: t("请选择拒单原因") }]}>
              <Select options={REJECT_REASONS.map((r) => ({ value: r, label: r }))} />
            </Form.Item>
          )}
        </Form>
      </Modal>
      <Modal open={shipTo !== null} title={t("收件信息")} footer={null} onCancel={() => setShipTo(null)}>
        <Typography.Paragraph type="secondary">{t("仅用于向供应商下单，查看已记审计。")}</Typography.Paragraph>
        {shipTo && (
          <Descriptions column={1} size="small">
            <Descriptions.Item label={t("收件人")}>{shipTo.data.name}</Descriptions.Item>
            <Descriptions.Item label={t("电话")}>{shipTo.data.phone}</Descriptions.Item>
            <Descriptions.Item label={t("地址")}>
              {[shipTo.data.line1, shipTo.data.line2, shipTo.data.city, shipTo.data.state, shipTo.data.postalCode, shipTo.data.country]
                .filter(Boolean)
                .join(", ")}
            </Descriptions.Item>
          </Descriptions>
        )}
      </Modal>
    </Card>
  );
}
