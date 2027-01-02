import { useQuery, useQueryClient } from "@tanstack/react-query";
import { ApiError, errorMessage } from "@yuanyuan/api-client";
import { Alert, App, Card, Col, Drawer, Empty, Form, Input, Row, Select, Space, Switch, Table, Tabs, Tag, Typography } from "antd";
import { Button, Modal } from "../../ui/async";
import { useRef, useState } from "react";
import { useStaffSession } from "../../session";
import { useChinaSite } from "../../site";
import { adminApi } from "../../api";
import {
  FAIL_REASON_LABELS,
  STATUS_LABELS,
  TAB_LABELS,
  serviceText,
  csvRowCount,
  shippingApi,
  type ShipDeliveryRow,
  type ShipReturnReceiveResult,
  type ShipScanResult,
} from "./shippingApi";
import { settingsApi } from "./ShippingSettingsPage";
import { t } from "../../i18n";
import { formatSiteTime } from "../../siteTime";

function errorText(e: unknown): string {
  return errorMessage(e, t("操作失败"));
}

/**
 * 发货中心（管理后台 #32）：平台配送只处理异常（打单队列含失败原因、批量打单、打印面单、打印拣货单、作废重打、扫码出库、交接单）；
 * 商家配送录入运单号发货与 CSV 导入；平台配送里还没打面单的也可录运单号（3PL 人工交接，变更 iteration-5 #1053）；改地址风控复核。扫码输入框兼容键盘楔式扫码枪（扫码枪输入后自动回车提交，提交后清空并保持焦点）。
 */
export function ShippingCenterPage() {
  const { message, modal } = App.useApp();
  const qc = useQueryClient();
  const session = useStaffSession();
  const perms = new Set(session.data?.permissions ?? []);
  const canRiskReview = perms.has("*") || perms.has("fulfillment:risk_review");
  const canShip = perms.has("*") || perms.has("fulfillment:ship");
  const [shipBy, setShipBy] = useState<ShipDeliveryRow>();
  const [tab, setTab] = useState("PENDING_LABEL");
  const [keyword, setKeyword] = useState<string>();
  const [page, setPage] = useState(1);
  const [selected, setSelected] = useState<string[]>([]);
  const [outcomes, setOutcomes] = useState<{ deliveryNo: string; text: string; ok: boolean }[]>([]);
  const [scanLog, setScanLog] = useState<{ tracking: string; result?: ShipScanResult; error?: string }[]>([]);
  const [shipping, setShipping] = useState<ShipDeliveryRow>();
  const [importOpen, setImportOpen] = useState(false);
  const [handoverOpen, setHandoverOpen] = useState(false);
  const [csv, setCsv] = useState("");
  // 交接承运商：美国站 USPS / UPS；中国站取本站承运商字典（不含须填名称的“其他”），缺省第一项（cn-trial 走查 #24）
  const chinaSite = useChinaSite();
  const carrierDict = useQuery({ queryKey: ["ship-carriers"], queryFn: shippingApi.carriers, enabled: chinaSite });
  const carrierOptions = chinaSite
    ? (carrierDict.data ?? []).filter((c) => !c.requireNameAndUrl).map((c) => ({ value: c.carrierCode ?? "", label: c.name ?? c.carrierCode ?? "" }))
    : [
        { value: "USPS", label: "USPS" },
        { value: "UPS", label: "UPS" },
      ];
  // 交接仓：启用的自有 / 三方仓（供应商虚拟仓不交接），缺省“全部仓”逐仓生成（原来写死仓 id 1，即种子默认仓；
  // 验证站包裹都在另一个仓，交接单永远“没有可交接的包裹”，后台验收 2026-12-18）
  const warehouses = useQuery({ queryKey: ["ship-warehouses"], queryFn: adminApi.warehouses });
  const warehouseOptions = (warehouses.data ?? [])
    .filter((w) => w.status === "ACTIVE" && w.type !== "SUPPLIER")
    .map((w) => ({ value: w.warehouseId ?? "", label: w.code ?? w.name ?? "" }));
  const [warehousePicked, setWarehouse] = useState<string>(ALL_WAREHOUSES);
  const [carrierPicked, setCarrier] = useState<string>();
  const carrier = carrierPicked ?? carrierOptions[0]?.value ?? "";
  const [scanValue, setScanValue] = useState("");
  const scanRef = useRef<HTMLInputElement>(null);
  const [returnLog, setReturnLog] = useState<{ tracking: string; result?: ShipReturnReceiveResult; error?: string }[]>([]);
  const [returnValue, setReturnValue] = useState("");

  const list = useQuery({
    queryKey: ["ship-deliveries", tab, keyword, page],
    queryFn: () => shippingApi.deliveries(tab, keyword, page),
    refetchInterval: REFRESH_MS,
  });
  // 已打单待出库的数量显示在页签上：自动打单后不用切过去看就知道有没有要打印的（cn-#164）
  const labeled = useQuery({
    queryKey: ["ship-deliveries", "LABELED", undefined, 1],
    queryFn: () => shippingApi.deliveries("LABELED", undefined, 1),
    refetchInterval: REFRESH_MS,
    meta: { silentError: true },
  });
  const handovers = useQuery({ queryKey: ["ship-handovers"], queryFn: shippingApi.handovers });
  const refresh = () => qc.invalidateQueries({ queryKey: ["ship-deliveries"] });
  const rows = list.data?.items ?? [];
  const selectedRows = rows.filter((r) => selected.includes(r.deliveryNo!));

  /** 批量打单并列出逐单结果。 */
  async function createLabels(deliveryNos: string[]) {
    const res = await shippingApi.batchLabels(deliveryNos);
    setOutcomes(
      res.map((o) => ({
        deliveryNo: o.deliveryNo!,
        ok: !!o.success,
        text: o.success ? t("已打单 {{value}}", { value: o.trackingNo ?? "" }) : FAIL_REASON_LABELS[o.failReason ?? ""] ?? t("未打单（状态已变化）"),
      })),
    );
  }

  async function batchLabel() {
    try {
      await createLabels(selected);
      setSelected([]);
      refresh();
    } catch (e) {
      message.error(errorText(e));
    }
  }

  /** 所选发货单当前可打印的包裹（已打面单、未出库）。 */
  async function printablePackages() {
    const orders = [...new Set(selectedRows.map((r) => r.orderNo!))];
    return (await Promise.all(orders.map((o) => shippingApi.packages(o))))
      .flat()
      .filter((p) => p.status === "LABELED" && p.direction === "OUTBOUND" && selected.includes(p.bizNo!));
  }

  async function print(content: "LABEL" | "PICK_LIST") {
    try {
      const pkgs = await printablePackages();
      const labeled = new Set(pkgs.map((p) => p.bizNo));
      const missing = selectedRows.filter((r) => r.status === "PENDING_LABEL" && !labeled.has(r.deliveryNo)).map((r) => r.deliveryNo!);
      if (content === "LABEL" && missing.length) {
        modal.confirm({
          title: t("{{n}} 张发货单还没有面单，现在生成并打印？", { n: missing.length }),
          content: t("确认后会向快递公司下单，产生真实的快递运单。不寄的话，要在发货前点“作废面单”。"),
          okText: t("生成并打印"),
          cancelText: t("取消"),
          onOk: () => labelAndPrint(missing),
        });
        return;
      }
      if (!pkgs.length) {
        message.warning(t("所选发货单还没有面单，请先“批量打单”生成面单再打印"));
        return;
      }
      const r = await shippingApi.merge(pkgs.map((p) => p.packageNo!), content);
      window.open(r.downloadUrl, "_blank", "noopener");
    } catch (e) {
      message.error(errorText(e));
    }
  }

  /** 先打单再打印面单（cn-#163）。打单要几秒，等完再开新窗口会被浏览器拦截，所以点确认时先开好窗口，没有可打印的就关掉。 */
  async function labelAndPrint(missing: string[]) {
    const win = window.open("", "_blank");
    if (win) win.opener = null;
    let shown = false;
    try {
      await createLabels(missing);
      const pkgs = await printablePackages();
      if (pkgs.length) {
        const r = await shippingApi.merge(pkgs.map((p) => p.packageNo!), "LABEL");
        if (win) win.location.href = new URL(r.downloadUrl!, window.location.href).href;
        else message.warning(t("面单已生成，但浏览器拦截了新窗口，请再点一次“打印面单”"));
        shown = !!win;
      }
    } catch (e) {
      message.error(errorText(e));
    } finally {
      if (!shown) win?.close();
      refresh();
    }
  }

  async function voidSelected() {
    try {
      const orders = [...new Set(selectedRows.map((r) => r.orderNo!))];
      const pkgs = (await Promise.all(orders.map((o) => shippingApi.packages(o))))
        .flat()
        .filter((p) => p.status === "LABELED" && selected.includes(p.bizNo!));
      for (const p of pkgs) await shippingApi.voidLabel(p.packageNo!);
      message.success(t("已作废 {{length}} 张面单", { length: pkgs.length }));
      refresh();
    } catch (e) {
      message.error(errorText(e));
    }
  }

  async function scan(value: string) {
    const tracking = value.trim();
    if (!tracking) return;
    try {
      const result = await shippingApi.scan(tracking);
      setScanLog((l) => [{ tracking, result }, ...l].slice(0, 20));
      refresh();
    } catch (e) {
      setScanLog((l) => [{ tracking, error: errorText(e) }, ...l].slice(0, 20));
    } finally {
      setScanValue("");
      scanRef.current?.focus();
    }
  }

  /** 退回签收：只收承运商退回发件人的包裹，结果明确提示已退回入库并已交给售后处理（变更 iteration-5 #747）。 */
  async function receiveReturn(value: string) {
    const tracking = value.trim();
    if (!tracking) return;
    try {
      const result = await shippingApi.receiveReturn(tracking);
      setReturnLog((l) => [{ tracking, result }, ...l].slice(0, 20));
      refresh();
    } catch (e) {
      setReturnLog((l) => [{ tracking, error: errorText(e) }, ...l].slice(0, 20));
    } finally {
      setReturnValue("");
    }
  }

  async function handover() {
    const ids = warehousePicked === ALL_WAREHOUSES ? warehouseOptions.map((w) => w.value) : [warehousePicked];
    const made: string[] = [];
    try {
      for (const id of ids) {
        try {
          const h = await shippingApi.createHandover(id, carrier);
          made.push(t("交接单 {{batchNo}}：{{packageCount}} 件", { batchNo: h.batchNo, packageCount: h.packageCount }));
        } catch (e) {
          // 逐仓生成时，没有待交接包裹的仓跳过
          if (!(ids.length > 1 && e instanceof ApiError && e.code === "FUL_HANDOVER_EMPTY")) throw e;
        }
      }
      if (made.length) message.success(made.join("；"));
      else message.info(t("没有待交接的包裹"));
    } catch (e) {
      message.error(errorText(e));
    } finally {
      qc.invalidateQueries({ queryKey: ["ship-handovers"] });
      refresh();
    }
  }

  async function releaseRisk(deliveryNo: string) {
    try {
      await shippingApi.releaseRisk(deliveryNo);
      message.success(t("已解除暂停"));
      refresh();
    } catch (e) {
      message.error(errorText(e));
    }
  }

  async function submitImport() {
    try {
      const r = await shippingApi.importTracking(csv);
      message.info(t("导入成功 {{succeeded}} 行，失败 {{failed}} 行", { succeeded: r.succeeded, failed: r.failed }));
      setOutcomes((r.errors ?? []).map((e) => ({ deliveryNo: e.deliveryNo || t("第 {{rowNo}} 行", { rowNo: e.rowNo }), ok: false, text: e.code! })));
      setImportOpen(false);
      setCsv("");
      refresh();
    } catch (e) {
      message.error(errorText(e));
    }
  }

  const platformTab = ["PENDING_LABEL", "LABEL_FAILED", "LABELED", "RESHIP"].includes(tab);
  const sellerTab = ["TO_SHIP", "OVERDUE"].includes(tab);
  // 平台配送：待打单或部分发货的可手工录运单号；暂停中的页签不给（后端同样拒绝）
  const manualTab = ["PENDING_LABEL", "LABEL_FAILED", "RESHIP", "OVERDUE", "SHIPPED"].includes(tab);

  return (
    <Card title={t("发货中心")} extra={(perms.has("*") || perms.has("fulfillment:setting")) && <AutoLabelSwitch />} styles={{ body: { paddingTop: 16, paddingBottom: 16 } }}>
      <Space direction="vertical" size={16} style={{ width: "100%" }}>
        <Row gutter={[16, 16]}>
          <Col xs={24} lg={canShip ? 12 : 24}>
            <Card type="inner" title={t("扫码出库")} size="small" style={{ height: "100%" }}>
              <Input.Search
                aria-label={t("扫描运单号")}
                placeholder={t("扫描或输入运单号后回车")}
                enterButton={t("出库")}
                autoFocus
                value={scanValue}
                onChange={(e) => setScanValue(e.target.value)}
                ref={(el) => {
                  scanRef.current = el?.input ?? null;
                }}
                onSearch={scan}
              />
              {scanLog.map((s, i) => (
                <div key={i} style={{ marginTop: 4 }}>
                  {s.error ? (
                    <Tag color="red">
                      {s.tracking}：{s.error}
                    </Tag>
                  ) : (
                    <Tag color="green">
                      {s.tracking} → {s.result?.deliveryNo} {STATUS_LABELS[s.result?.deliveryStatus ?? ""]}
                      {s.result?.allShipped ? t("（子单已全部发出）") : ""}
                    </Tag>
                  )}
                </div>
              ))}
            </Card>
          </Col>
          {canShip && (
            <Col xs={24} lg={12}>
              <Card type="inner" title={t("退回签收")} size="small" style={{ height: "100%" }}>
                <Input.Search
                  aria-label={t("扫描退回包裹运单号")}
                  placeholder={t("扫描承运商退回的包裹运单号后回车")}
                  enterButton={t("签收入库")}
                  value={returnValue}
                  onChange={(e) => setReturnValue(e.target.value)}
                  onSearch={receiveReturn}
                />
                {returnLog.map((s, i) => (
                  <div key={i} style={{ marginTop: 4 }} data-testid="return-receive-result">
                    {s.error ? (
                      <Tag color="red">
                        {s.tracking}：{s.error}
                      </Tag>
                    ) : s.result?.alreadyReceived ? (
                      <Tag color="orange">{t("{{tracking}} 已登记过退回入库，未重复处理", { tracking: s.tracking })}</Tag>
                    ) : (
                      <Tag color="green">
                        {t("{{tracking}} 已退回入库（子单 {{orderNo}}），已交售后按退回处理退款或重发", { tracking: s.tracking, orderNo: s.result?.orderNo })}
                      </Tag>
                    )}
                  </div>
                ))}
              </Card>
            </Col>
          )}
        </Row>

        <Card
          type="inner"
          title={t("发货单")}
          size="small"
          extra={
            <Space>
              {warehouseOptions.length > 1 && (
                <Select
                  aria-label={t("交接仓")}
                  value={warehousePicked}
                  onChange={setWarehouse}
                  options={[{ value: ALL_WAREHOUSES, label: t("全部仓") }, ...warehouseOptions]}
                />
              )}
              <Select
                aria-label={t("交接承运商")}
                value={carrier || undefined}
                onChange={setCarrier}
                options={carrierOptions}
              />
              <Button onClick={handover} disabled={!warehouseOptions.length}>
                {t("生成交接单")}</Button>
              <Button onClick={() => setHandoverOpen(true)}>
                {t("今日交接单")}{handovers.data?.length ? `（${handovers.data.length}）` : ""}</Button>
              <Button onClick={() => setImportOpen(true)}>{t("导入运单号")}</Button>
            </Space>
          }
        >
          <Tabs
            activeKey={tab}
            onChange={(k) => {
              setTab(k);
              setPage(1);
              setSelected([]);
            }}
            items={Object.entries(TAB_LABELS).map(([key, label]) => ({ key, label: key === "LABELED" && labeled.data?.total ? `${label}（${labeled.data.total}）` : label }))}
          />
          <Space style={{ marginBottom: 12 }}>
            <Input.Search aria-label={t("订单号")} placeholder={t("订单号 / 发货单号")} allowClear onSearch={(v) => setKeyword(v || undefined)} />
            {platformTab && (
              <>
                <Button type="primary" disabled={!selected.length} onClick={batchLabel}>
                  {t("批量打单")}</Button>
                <Button disabled={!selected.length} onClick={() => print("LABEL")}>
                  {t("打印面单")}</Button>
                <Button disabled={!selected.length} onClick={() => print("PICK_LIST")}>
                  {t("打印拣货单")}</Button>
                <Button danger disabled={!selected.length} onClick={voidSelected}>
                  {t("作废面单")}</Button>
              </>
            )}
          </Space>
          {outcomes.length > 0 && (
            <Alert
              type={outcomes.every((o) => o.ok) ? "success" : "warning"}
              closable
              onClose={() => setOutcomes([])}
              message={outcomes.map((o) => `${o.deliveryNo}：${o.text}`).join("；")}
              style={{ marginBottom: 12 }}
            />
          )}
          <Table<ShipDeliveryRow>
            rowKey="deliveryNo"
            size="small"
            loading={list.isLoading}
            dataSource={rows}
            rowSelection={platformTab ? { selectedRowKeys: selected, onChange: (k) => setSelected(k as string[]) } : undefined}
            sticky={{ offsetHeader: 56 }}
            scroll={{ y: "calc(100vh - 560px)" }}
            pagination={{ current: page, pageSize: 20, total: list.data?.total ?? 0, onChange: setPage, showSizeChanger: false, showTotal: (n) => t("共 {{n}} 条", { n }) }}
            columns={[
              { title: t("发货单"), dataIndex: "deliveryNo" },
              { title: t("订单"), dataIndex: "orderNo" },
              // 待复核含所有商家的发货单（变更 iteration-5 #1082），其余页签只有自营
              ...(tab === "RISK_HOLD" ? [{ title: t("商家"), render: (_: unknown, r: ShipDeliveryRow) => r.sellerName ?? t("自营") }] : []),
              { title: t("商品"), dataIndex: "itemsSummary" },
              { title: t("收货地"), dataIndex: "shipToCityState" },
              {
                title: t("状态"),
                render: (_, r) => (
                  <Space size={4} wrap>
                    <Tag>{STATUS_LABELS[r.status ?? ""] ?? r.status}</Tag>
                    {r.labelFailReason && <Tag color="red">{FAIL_REASON_LABELS[r.labelFailReason] ?? r.labelFailReason}</Tag>}
                    {/* 快递公司或快递鸟给出的原话，便于直接判断要改地址、充值还是找快递公司（cn-#93） */}
                    {r.labelFailDetail && <Typography.Text type="secondary" style={{ fontSize: 12 }}>{r.labelFailDetail}</Typography.Text>}
                    {r.signatureRequired && <Tag color="purple">{t("签名件")}</Tag>}
                    {r.insured && <Tag color="gold">{t("保价")}</Tag>}
                    {r.addressChanged && <Tag color="orange">{t("地址已变更")}</Tag>}
                    {r.deliveryType === "RESHIP" && <Tag color="blue">{t("补发")}</Tag>}
                  </Space>
                ),
              },
              // 中国站服务代码是快递鸟内部编码（如 SF_1），不给员工看（cn-trial 走查 #24）
              // 单号在前、服务名换行小字（后台验收 2026-12-18：代码与单号拼在一起换行难读）
              {
                title: t("运单号"),
                render: (_, r) =>
                  r.trackingNo ? (
                    <div>
                      <div style={{ whiteSpace: "nowrap" }}>{r.trackingNo}</div>
                      {!chinaSite && r.serviceLevel && <div style={{ fontSize: 12, color: "rgba(0,0,0,0.45)" }}>{serviceText(r.serviceLevel)}</div>}
                    </div>
                  ) : (
                    "—"
                  ),
              },
              // 已发出、已签收、已取消的包裹不再有发货期限
              {
                title: t("发货期限"),
                render: (_, r) =>
                  r.currentShipBy && SHIP_BY_STATUSES.has(r.status ?? "") ? formatSiteTime(r.currentShipBy) : "—",
              },
              {
                title: t("操作"),
                render: (_, r) => (
                  <Space>
                    {canShip && manualTab && r.deliveryBy === "PLATFORM" && MANUAL_STATUSES.has(r.status ?? "") && (
                      <Button size="small" onClick={() => setShipping(r)}>
                        {t("录运单号")}</Button>
                    )}
                    {sellerTab && r.deliveryBy !== "PLATFORM" && (
                      <Button size="small" onClick={() => setShipping(r)}>
                        {t("发货")}</Button>
                    )}
                    {tab === "RISK_HOLD" && canRiskReview && (
                      <Button size="small" onClick={() => releaseRisk(r.deliveryNo!)}>
                        {t("复核通过")}</Button>
                    )}
                    {canShip && !r.sellerName && SHIP_BY_STATUSES.has(r.status ?? "") && (
                      <Button size="small" onClick={() => setShipBy(r)}>
                        {t("登记预计发货日")}</Button>
                    )}
                  </Space>
                ),
              },
            ]}
          />
        </Card>


        <Drawer title={t("今日交接单")} open={handoverOpen} width={720} onClose={() => setHandoverOpen(false)}>
          <Table
            rowKey="batchNo"
            size="small"
            pagination={false}
            locale={{ emptyText: <Empty image={Empty.PRESENTED_IMAGE_SIMPLE} description={t("今天还没有交接单")} /> }}
            dataSource={handovers.data ?? []}
            columns={[
              { title: t("批次"), dataIndex: "batchNo" },
              { title: t("承运商"), dataIndex: "carrierCode" },
              { title: t("业务日"), dataIndex: "date" },
              { title: t("包裹数"), dataIndex: "packageCount" },
              { title: t("交接单"), render: (_, h) => (h.documentUrl ? <a href={h.documentUrl}>{t("下载")}</a> : t("本地批次")) },
            ]}
          />
        </Drawer>

        {shipBy && (
          <ShipByModal
            row={shipBy}
            onClose={() => setShipBy(undefined)}
            onDone={() => {
              setShipBy(undefined);
              void qc.invalidateQueries({ queryKey: ["ship-deliveries"] });
            }}
          />
        )}
        {shipping && <SellerShipModal row={shipping} onClose={() => setShipping(undefined)} onDone={refresh} />}

        <Modal title={t("导入运单号（CSV）")} open={importOpen} onCancel={() => setImportOpen(false)} onOk={submitImport} okText={t("导入")}>
          <p>{t("列：deliveryNo,carrierCode,trackingNo,itemId,quantity（共")}{" "}{csvRowCount(csv)} {" "}{t("行）")}</p>
          <Input.TextArea aria-label={t("CSV 内容")} rows={8} value={csv} onChange={(e) => setCsv(e.target.value)} />
        </Modal>
      </Space>
    </Card>
  );
}

type ShipForm = { carrierCode: string; trackingNo: string; carrierNameOther?: string; trackingUrl?: string };

/** 平台配送可手工录运单号的状态（已打单的要先作废面单）。 */
const MANUAL_STATUSES = new Set(["PENDING_LABEL", "PARTIALLY_SHIPPED"]);

/** 列表自动刷新间隔；浏览器标签页在后台时不刷新。 */
const REFRESH_MS = 30_000;

/** 自动打单开关（cn-#164）：和“物流与发货设置”里的是同一项，由后台任务每分钟执行，不依赖页面开着。 */
function AutoLabelSwitch() {
  const { message, modal } = App.useApp();
  const qc = useQueryClient();
  const q = useQuery({ meta: { silentError: true }, queryKey: ["ship-setting"], queryFn: settingsApi.setting });
  const [saving, setSaving] = useState(false);
  if (!q.data) return null;
  const setting = q.data;
  const save = async (autoLabelEnabled: boolean) => {
    setSaving(true);
    try {
      await settingsApi.saveSetting({ ...setting, autoLabelEnabled });
      message.success(autoLabelEnabled ? t("已开启自动打单") : t("已关闭自动打单"));
    } catch (e) {
      message.error(errorText(e));
    } finally {
      await qc.invalidateQueries({ queryKey: ["ship-setting"] });
      setSaving(false);
    }
  };
  const change = (on: boolean) => {
    if (!on) return void save(false);
    modal.confirm({
      title: t("开启自动打单？"),
      content:
        setting.labelMode === "BATCH_AT_CUTOFF"
          ? t("之后付款的订单，过了 {{n}} 分钟冷静期后，到仓库揽收截单时间由系统自动向快递公司下单，产生真实的快递运单。关掉页面也会执行。现在已有的待打单订单可能要手工打单。", { n: setting.coolingMinutes })
          : t("之后付款的订单，过了 {{n}} 分钟冷静期后由系统自动向快递公司下单，产生真实的快递运单。关掉页面也会执行。现在已有的待打单订单可能要手工打单。", { n: setting.coolingMinutes }),
      okText: t("开启"),
      cancelText: t("取消"),
      onOk: () => save(true),
    });
  };
  return (
    <Space>
      {t("自动打单")}
      <Switch aria-label={t("自动打单")} checked={!!setting.autoLabelEnabled} loading={saving} onChange={change} />
    </Space>
  );
}

/** 录运单号发货弹窗（商家配送与平台配送共用）：选承运商（OTHER 须填名称与查询链接）、录入运单号；提交时带当前地址版本，买家已改地址则拒绝。 */
/** 还没发出的发货单才需要登记（FTC 延迟通知用这个日期，变更 iteration-5 #324）。 */
/** 交接仓选择“全部仓”的取值。 */
const ALL_WAREHOUSES = "ALL";

const SHIP_BY_STATUSES = new Set(["PENDING_LABEL", "PENDING_SELLER_SHIP", "PENDING_PROVIDER_PICKUP", "LABELED", "PARTIALLY_SHIPPED"]);

/**
 * 登记预计发货日（FTC Mail Order Rule 要求延迟通知给出修订后的发货日期；不登记时按默认顺延）。
 */
function ShipByModal({ row, onClose, onDone }: { row: ShipDeliveryRow; onClose: () => void; onDone: () => void }) {
  const { message } = App.useApp();
  const [date, setDate] = useState("");
  const [reason, setReason] = useState("");
  const [busy, setBusy] = useState(false);
  return (
    <Modal
      open
      title={t("登记预计发货日：{{deliveryNo}}", { deliveryNo: row.deliveryNo })}
      okText={t("登记")}
      okButtonProps={{ disabled: !date, loading: busy }}
      onCancel={onClose}
      onOk={async () => {
        setBusy(true);
        try {
          await shippingApi.registerShipBy(row.deliveryNo!, date, reason || undefined);
          message.success(t("已登记，下一次延迟通知按这个日期"));
          onDone();
        } catch (e) {
          message.error(errorText(e));
        } finally {
          setBusy(false);
        }
      }}
    >
      <Space direction="vertical" style={{ width: "100%" }}>
        <Input aria-label={t("预计发货日")} type="date" value={date} onChange={(e) => setDate(e.target.value)} />
        <Input aria-label={t("原因")} placeholder={t("原因（选填）")} maxLength={200} value={reason} onChange={(e) => setReason(e.target.value)} />
      </Space>
    </Modal>
  );
}

function SellerShipModal({ row, onClose, onDone }: { row: ShipDeliveryRow; onClose: () => void; onDone: () => void }) {
  const { message } = App.useApp();
  const [form] = Form.useForm<ShipForm>();
  const carriers = useQuery({ queryKey: ["ship-carriers"], queryFn: shippingApi.carriers });
  const chinaSite = useChinaSite();
  const code = Form.useWatch("carrierCode", form);
  const needsName = carriers.data?.find((c) => c.carrierCode === code)?.requireNameAndUrl;

  async function submit() {
    const v = await form.validateFields();
    try {
      const r = await shippingApi.shipBySeller(row.deliveryNo!, {
        addressVersion: row.addressVersion ?? 1,
        packages: [{ carrierCode: v.carrierCode, trackingNo: v.trackingNo, carrierNameOther: v.carrierNameOther, trackingUrl: v.trackingUrl, items: [] }],
      });
      message.success(t("已发货：{{value}}", { value: STATUS_LABELS[r.status ?? ""] ?? r.status }));
      onDone();
      onClose();
    } catch (e) {
      message.error(errorText(e));
    }
  }

  return (
    <Modal title={t("发货 {{deliveryNo}}", { deliveryNo: row.deliveryNo })} open onCancel={onClose} onOk={submit} okText={t("确认发货")}>
      {row.deliveryBy === "PLATFORM" && (
        <Alert
          type="info"
          message={t("用于 3PL 或人工寄出的包裹：确认后直接算已发货，会扣减库存并给买家发发货通知，系统不再为它购买面单。")}
          style={{ marginBottom: 12 }}
        />
      )}
      {row.addressChanged && <Alert type="warning" message={t("买家改过收货地址，请按最新地址发货")} style={{ marginBottom: 12 }} />}
      <Form form={form} layout="vertical" initialValues={{ carrierCode: chinaSite ? undefined : "USPS" }}>
        <Form.Item name="carrierCode" label={t("承运商")} rules={[{ required: true }]}>
          <Select aria-label={t("承运商")} options={(carriers.data ?? []).map((c) => ({ value: c.carrierCode, label: c.name }))} />
        </Form.Item>
        <Form.Item name="trackingNo" label={t("运单号")} rules={[{ required: true, message: t("请输入运单号") }]}>
          <Input aria-label={t("运单号")} />
        </Form.Item>
        {needsName && (
          <>
            <Form.Item name="carrierNameOther" label={t("承运商名称")} rules={[{ required: true }]}>
              <Input aria-label={t("承运商名称")} />
            </Form.Item>
            <Form.Item name="trackingUrl" label={t("查询链接")} rules={[{ required: true }]}>
              <Input aria-label={t("查询链接")} />
            </Form.Item>
          </>
        )}
      </Form>
    </Modal>
  );
}
