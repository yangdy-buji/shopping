import { moneyText } from "../../site";
import { useQuery, useQueryClient } from "@tanstack/react-query";
import { type AdminComponents, errorMessage, request } from "@yuanyuan/api-client";
import { Alert, App, Button, Card, Col, Collapse, Form, Input, InputNumber, Row, Select, Space, Switch, Table, Tabs, Tag, Typography } from "antd";
import { MinusCircleOutlined, PlusOutlined } from "@ant-design/icons";
import { useState } from "react";
import {
  feeRules,
  inclusiveRates,
  JsonTableEditor,
  registeredStates,
  stateList,
  stateRates,
  type Thresholds,
  thresholdStates,
  TaxCodeMappings,
  US_STATES,
  zipRates,
} from "./TaxTables";
import { t } from "../../i18n";

type S = AdminComponents["schemas"];
type TaxSettingsResponse = S["TaxSettingsResponse"];
type TaxSettingItem = S["TaxSettingItem"];
type TaxNexusResponse = S["TaxNexusResponse"];
type TaxNexusItem = S["TaxNexusItem"];

const base = "/api/admin/v1/tax";
const taxApi = {
  settings: () => request<TaxSettingsResponse>(`${base}/settings`),
  update: (key: string, value: string, version: number) =>
    request<TaxSettingItem>(`${base}/settings/${encodeURIComponent(key)}`, { method: "PUT", body: { value, version } }),
  stripe: (enabled: boolean, version: number) => request<TaxSettingsResponse>(`${base}/stripe`, { method: "PUT", body: { enabled, version } }),
  nexus: () => request<TaxNexusResponse>(`${base}/nexus`),
};

const NEXUS: Record<string, { label: string; color: string }> = {
  OK: { label: t("未达到"), color: "default" },
  NEAR: { label: t("接近阈值"), color: "orange" },
  EXCEEDED: { label: t("已达到"), color: "red" },
};

function useSetting(settings: TaxSettingItem[] | undefined, key: string) {
  return settings?.find((s) => s.key === key);
}

/** 高级：直接编辑 JSON 原文（技术人员用）。输入时即时校验，解析失败标红并禁止保存；保存前二次确认，后端按结构校验，记审计，30 秒内全部实例生效。 */
function SettingEditor({ item, hint, json = true }: { item?: TaxSettingItem; hint: string; json?: boolean }) {
  const { message, modal } = App.useApp();
  const qc = useQueryClient();
  const [value, setValue] = useState<string>();
  if (!item) return null;
  const text = value ?? item.value ?? "";
  let invalid = false;
  if (json) {
    try {
      JSON.parse(text);
    } catch {
      invalid = true;
    }
  }
  const save = () =>
    modal.confirm({
      title: t("修改 {{key}}？", { key: item.key }),
      content: t("保存后 30 秒内全部实例生效，操作记审计。"),
      onOk: async () => {
        try {
          await taxApi.update(item.key!, text, item.version!);
          message.success(t("已保存"));
          setValue(undefined);
        } catch (e) {
          message.error(errorMessage(e, t("保存失败")));
        }
        qc.invalidateQueries({ queryKey: ["tax-settings"] });
      },
    });
  return (
    <Space direction="vertical" style={{ width: "100%" }}>
      <Typography.Text type="secondary">{hint}</Typography.Text>
      <Input.TextArea
        aria-label={item.key}
        rows={6}
        value={text}
        status={invalid ? "error" : undefined}
        onChange={(e) => setValue(e.target.value)}
        style={{ fontFamily: "monospace" }}
      />
      {invalid && <Typography.Text type="danger">{t("不是合法的 JSON，请检查括号、引号与逗号")}</Typography.Text>}
      <Button type="primary" disabled={invalid || value === undefined || value === item.value} onClick={save}>
        {t("保存")}</Button>
    </Space>
  );
}

/** 运费随商品计税的州：多选州代码，保存为逗号分隔（sys_config STRING，格式不变）。 */
function FreightStatesEditor({ item, onSave }: { item?: TaxSettingItem; onSave: (item: TaxSettingItem, value: string) => void }) {
  const [states, setStates] = useState<string[]>();
  if (!item) return null;
  const current = states ?? stateList.parse(item.value ?? "");
  return (
    <Space direction="vertical" style={{ width: "100%" }}>
      <Typography.Text strong>{t("运费随商品计税的州")}</Typography.Text>
      <Typography.Text type="secondary">{t("估算税额时，这些州的运费与商品一起计税；不在列表中的州运费不计税。")}</Typography.Text>
      <Select
        mode="multiple"
        aria-label={t("运费随商品计税的州")}
        value={current}
        style={{ width: "100%" }}
        options={US_STATES.map((s) => ({ value: s, label: s }))}
        onChange={setStates}
      />
      <Space>
        {states !== undefined && <Button onClick={() => setStates(undefined)}>{t("放弃修改")}</Button>}
        <Button
          type="primary"
          disabled={states === undefined}
          onClick={() => {
            onSave(item, stateList.serialize(current));
            setStates(undefined);
          }}
        >
          {t("保存")}</Button>
      </Space>
    </Space>
  );
}

type ThresholdForm = {
  defaultSales?: string;
  defaultOrders?: number | null;
  nearPercent?: number;
  states?: { state?: string; sales?: string; orders?: number | null }[];
};

/** 经济关联阈值：默认销售额 / 笔数、提醒比例与按州覆盖用表单编辑，保存时组装回 tax.nexus.thresholds 的 JSON（结构不变，未识别的字段原样保留）。 */
export function thresholdsToJson(original: string, v: ThresholdForm): string {
  let base: Thresholds & Record<string, unknown>;
  try {
    base = JSON.parse(original || "{}");
  } catch {
    base = {};
  }
  const out: Thresholds & Record<string, unknown> = { ...base, defaultSales: String(v.defaultSales ?? "").trim() };
  if (v.defaultOrders == null) delete out.defaultOrders;
  else out.defaultOrders = Number(v.defaultOrders);
  out.nearRatio = String(Number(((v.nearPercent ?? 80) / 100).toFixed(4)));
  out.states = thresholdStates.toStates(
    (v.states ?? []).map((r) => ({ state: r.state ?? "", sales: r.sales == null ? "" : String(r.sales), orders: r.orders == null ? "" : String(r.orders) })),
  );
  return JSON.stringify(out);
}

function ThresholdsEditor({ item, onSave }: { item?: TaxSettingItem; onSave: (item: TaxSettingItem, value: string) => void }) {
  if (!item) return null;
  let parsed: Thresholds | undefined;
  try {
    parsed = JSON.parse(item.value || "{}");
  } catch {
    parsed = undefined;
  }
  if (!parsed) {
    return <Typography.Text type="danger">{t("当前值不是表单能识别的结构，请在下方“高级：编辑 JSON”里修改。")}</Typography.Text>;
  }
  const initial: ThresholdForm = {
    defaultSales: parsed.defaultSales == null ? undefined : String(parsed.defaultSales),
    defaultOrders: parsed.defaultOrders ?? null,
    nearPercent: Math.round(Number(parsed.nearRatio ?? "0.8") * 10000) / 100,
    states: thresholdStates
      .parse(item.value ?? "")
      .map((r) => ({ state: r.state, sales: r.sales || undefined, orders: r.orders ? Number(r.orders) : null })),
  };
  return (
    <Form<ThresholdForm> key={`${item.version}`} layout="vertical" initialValues={initial} onFinish={(v) => onSave(item, thresholdsToJson(item.value ?? "", v))}>
      <Typography.Paragraph type="secondary">{t("经济关联阈值（待财务核实）：任一州的累计销售额或笔数达到阈值即视为达到；达到“提醒比例”时标为接近阈值。")}</Typography.Paragraph>
      <Row gutter={16}>
        <Col xs={24} md={8}>
          <Form.Item name="defaultSales" label={t("默认销售额阈值")} rules={[{ required: true, message: t("请输入销售额阈值") }]}>
            <InputNumber<string> aria-label={t("默认销售额阈值")} stringMode min="1" precision={2} addonAfter={t("美元")} style={{ width: "100%" }} />
          </Form.Item>
        </Col>
        <Col xs={24} md={8}>
          <Form.Item name="defaultOrders" label={t("默认笔数阈值")} extra={t("留空表示不按笔数判定")}>
            <InputNumber aria-label={t("默认笔数阈值")} min={1} precision={0} addonAfter={t("笔")} style={{ width: "100%" }} />
          </Form.Item>
        </Col>
        <Col xs={24} md={8}>
          <Form.Item name="nearPercent" label={t("提醒比例")} rules={[{ required: true, message: t("请输入提醒比例") }]}>
            <InputNumber aria-label={t("提醒比例")} min={1} max={100} addonAfter="%" style={{ width: "100%" }} />
          </Form.Item>
        </Col>
      </Row>
      <Form.Item label={t("按州覆盖")} extra={t("只填需要与默认不同的州；笔数留空表示该州不按笔数判定。")}>
        <Form.List name="states">
          {(fields, { add, remove }) => (
            <Space direction="vertical" style={{ width: "100%" }}>
              {fields.map((f, i) => (
                <Space key={f.key} align="baseline" wrap>
                  <Form.Item name={[f.name, "state"]} noStyle rules={[{ required: true, message: t("请选择州") }]}>
                    <Select aria-label={t("覆盖州 {{n}}", { n: i + 1 })} showSearch placeholder={t("州")} style={{ width: 100 }} options={US_STATES.map((s) => ({ value: s, label: s }))} />
                  </Form.Item>
                  <Form.Item name={[f.name, "sales"]} noStyle>
                    <InputNumber<string> aria-label={t("覆盖销售额 {{n}}", { n: i + 1 })} stringMode min="1" precision={2} placeholder={t("销售额")} addonAfter={t("美元")} style={{ width: 200 }} />
                  </Form.Item>
                  <Form.Item name={[f.name, "orders"]} noStyle>
                    <InputNumber aria-label={t("覆盖笔数 {{n}}", { n: i + 1 })} min={1} precision={0} placeholder={t("笔数")} addonAfter={t("笔")} style={{ width: 150 }} />
                  </Form.Item>
                  <Button type="text" aria-label={t("删除覆盖 {{n}}", { n: i + 1 })} icon={<MinusCircleOutlined />} onClick={() => remove(f.name)} />
                </Space>
              ))}
              <Button type="dashed" icon={<PlusOutlined />} onClick={() => add({})}>
                {t("添加州")}</Button>
            </Space>
          )}
        </Form.List>
      </Form.Item>
      <Button type="primary" htmlType="submit">
        {t("保存")}</Button>
    </Form>
  );
}

function NexusTab() {
  const q = useQuery({ queryKey: ["tax-nexus"], queryFn: taxApi.nexus });
  return (
    <Space direction="vertical" style={{ width: "100%" }}>
      <Alert
        type="warning"
        showIcon
        message={t("阈值为常见口径（待财务或税务顾问核实）；销售额为付款子单税前金额，不扣退款，各州实际口径不同。")}
        description={q.data ? t("统计窗口：{{from}} 至 {{to}}", { from: q.data.from, to: q.data.to }) : undefined}
      />
      <Table<TaxNexusItem>
        rowKey="state"
        size="small"
        loading={q.isPending}
        dataSource={q.data?.rows}
        pagination={false}
        columns={[
          { title: t("州"), dataIndex: "state" },
          { title: t("累计销售额"), render: (_, r) => moneyText(r.sales) },
          { title: t("销售额阈值"), render: (_, r) => moneyText(r.salesThreshold) },
          { title: t("子单数"), dataIndex: "orders" },
          { title: t("笔数阈值"), dataIndex: "ordersThreshold", render: (v?: number) => v ?? t("无") },
          { title: t("比例"), dataIndex: "ratio", render: (v: number) => `${Math.round(v * 100)}%` },
          { title: t("状态"), dataIndex: "status", render: (s: string) => <Tag color={NEXUS[s]?.color}>{NEXUS[s]?.label ?? s}</Tag> },
          {
            title: t("已登记"),
            render: (_, r) => (r.registered ? <Tag color="green">{t("自")}{" "}{r.registeredFrom}</Tag> : r.registeredFrom ? t("将于 {{registeredFrom}}", { registeredFrom: r.registeredFrom }) : t("未登记")),
          },
        ]}
      />
    </Space>
  );
}

/** 资金与风控 / 税务配置（管理后台 #9，变更 iteration-5 #253–#255）。 */
export function TaxConfigPage() {
  const { message, modal } = App.useApp();
  const qc = useQueryClient();
  const q = useQuery({ queryKey: ["tax-settings"], queryFn: taxApi.settings });
  const settings = q.data?.settings;
  const registered = useSetting(settings, "tax.registered-states");
  const rates = useSetting(settings, "tax.fallback.state-rates");
  const freight = useSetting(settings, "tax.fallback.freight-taxable-states");
  const fees = useSetting(settings, "tax.regulatory-fee.rules");
  const zips = useSetting(settings, "tax.fallback.zip-rates");
  const cnRates = useSetting(settings, "tax.cn-inclusive.rates");
  const saveTable = (item: TaxSettingItem, value: string) =>
    modal.confirm({
      title: t("修改 {{key}}？", { key: item.key }),
      content: t("保存后 30 秒内全部实例生效，操作记审计。"),
      onOk: async () => {
        try {
          await taxApi.update(item.key!, value, item.version!);
          message.success(t("已保存"));
        } catch (e) {
          message.error(errorMessage(e, t("保存失败")));
        }
        qc.invalidateQueries({ queryKey: ["tax-settings"] });
      },
    });
  const raw = (item: TaxSettingItem | undefined, hint: string) => (
    <Collapse size="small" items={[{ key: "raw", label: t("高级：编辑 JSON"), children: <SettingEditor item={item} hint={hint} /> }]} />
  );
  const thresholds = useSetting(settings, "tax.nexus.thresholds");

  const toggleStripe = (enabled: boolean) =>
    modal.confirm({
      title: `${enabled ? t("打开") : t("关闭")} Stripe Tax？`,
      content: enabled ? t("打开后按 Stripe Tax 计税（须已配置密钥并在 Stripe 后台维护 registrations）。") : t("关闭后一律按备用税率估算并打标，事后补算。"),
      onOk: async () => {
        try {
          await taxApi.stripe(enabled, q.data!.stripeVersion!);
          message.success(t("已修改，30 秒内全部实例生效"));
        } catch (e) {
          message.error(errorMessage(e, t("修改失败")));
        }
        qc.invalidateQueries({ queryKey: ["tax-settings"] });
      },
    });

  return (
    <Card
      title={t("税务配置")}
      loading={q.isPending}
      extra={
        <Space>
          <span>Stripe Tax</span>
          <Switch aria-label={t("Stripe Tax 开关")} checked={q.data?.stripeEnabled} disabled={!q.data} onChange={toggleStripe} />
        </Space>
      }
    >
      <Tabs
        items={[
          {
            key: "registered",
            label: t("已登记州"),
            children: (
              <Space direction="vertical" style={{ width: "100%" }} size={16}>
                <JsonTableEditor
                  item={registered}
                  columns={[
                    { field: "state", title: t("州"), width: 100, kind: "state", placeholder: "NJ" },
                    { field: "effectiveDate", title: t("生效日期"), width: 160, kind: "date" },
                  ]}
                  {...registeredStates}
                  onSave={saveTable}
                  hint={t("没有任何行 = 未维护（备用税率对税率表内所有州生效）；维护后备用税率只对已生效的州计税，其余按 0。Stripe Tax 只在其 registrations 内计税，须在 Stripe 后台同步维护。")}
                />
                {raw(registered, '[{"state":"NJ","effectiveDate":"2027-01-04"}]')}
              </Space>
            ),
          },
          { key: "nexus", label: t("经济关联监控"), children: <NexusTab /> },
          {
            key: "rates",
            label: t("备用税率"),
            children: (
              <Space direction="vertical" style={{ width: "100%" }} size={16}>
                <JsonTableEditor
                  item={rates}
                  columns={[
                    { field: "state", title: t("州"), width: 100, kind: "state", placeholder: "CA" },
                    { field: "rate", title: t("税率 %"), width: 120, placeholder: "7.25" },
                  ]}
                  {...stateRates}
                  onSave={saveTable}
                  hint={t("州基础税率百分数。计税引擎不可用时按它估算并打标，事后补算（差异见财务报表）。无销售税的州写 0；不在表中的州无法估算。")}
                />
                {raw(rates, t("州基础税率百分数 {\"CA\":\"7.25\"}"))}
                <JsonTableEditor
                  item={zips}
                  columns={[
                    { field: "state", title: t("州"), width: 100, kind: "state", placeholder: "CA" },
                    { field: "prefix", title: t("邮编前缀（1–5 位）"), width: 160, placeholder: "900" },
                    { field: "rate", title: t("税率 %"), width: 120, placeholder: "9.50" },
                  ]}
                  {...zipRates}
                  onSave={saveTable}
                  hint={t("按邮编前缀的备用税率（含地方税的估算）：同州最长前缀优先，没有命中用州税率；州不在州税率表中仍无法估算。已登记州的限制同样适用。")}
                />
                {raw(zips, '{"CA":{"900":"9.50"}}')}
                <FreightStatesEditor item={freight} onSave={saveTable} />
              </Space>
            ),
          },
          {
            key: "fees",
            label: t("州规定费用"),
            children: (
              <Space direction="vertical" style={{ width: "100%" }} size={16}>
                <JsonTableEditor
                  item={fees}
                  columns={[
                    { field: "code", title: t("费用代码"), width: 120, placeholder: "CO_RDF" },
                    { field: "state", title: t("州"), width: 100, kind: "state", placeholder: "CO" },
                    { field: "amount", title: t("金额（美元）"), width: 100, placeholder: "0.28" },
                    { field: "scope", title: t("收取方式"), width: 150, options: ["ORDER", "SHIPMENT"], optionLabels: { ORDER: t("每单一次"), SHIPMENT: t("每个发货分组一次") } },
                    { field: "minTaxableAmount", title: t("起征应税额（美元）"), width: 120 },
                    { field: "effectiveFrom", title: t("生效日期"), width: 150, kind: "date" },
                    { field: "effectiveTo", title: t("失效日期"), width: 150, kind: "date" },
                  ]}
                  {...feeRules}
                  onSave={saveTable}
                  hint={t("如科罗拉多零售配送费、明尼苏达零售配送费。失效日期留空表示长期有效。")}
                />
                {raw(fees, t("如科罗拉多零售配送费：[{\"code\":\"CO_RDF\",\"state\":\"CO\",\"amount\":\"0.28\",\"scope\":\"ORDER\",\"minTaxableAmount\":\"0\",\"effectiveFrom\":\"2024-07-01\"}]。"))}
              </Space>
            ),
          },
          {
            key: "thresholds",
            label: t("阈值"),
            children: (
              <Space direction="vertical" style={{ width: "100%" }} size={16}>
                <ThresholdsEditor item={thresholds} onSave={saveTable} />
                {raw(thresholds, t("经济关联阈值：默认销售额、笔数、提醒比例、按州覆盖（待财务核实）。"))}
              </Space>
            ),
          },
          { key: "codes", label: t("税码映射"), children: <TaxCodeMappings /> },
          {
            // 中国站价内含税（cn-#37；后台页 C4-2d1，cn-#46）：美国站不用，留空即可
            key: "cn-inclusive",
            label: t("价内税税率（中国站）"),
            children: (
              <JsonTableEditor
                item={cnRates}
                columns={[
                  { field: "code", title: t("税收分类编码"), width: 260, placeholder: "1090511010000000000" },
                  { field: "rate", title: t("税率 %"), width: 120, placeholder: "13" },
                ]}
                {...inclusiveRates}
                onSave={saveTable}
                hint={t("中国站商品价格已含税，按这里的税率拆出价内税额并开票。编码填类目 / 产品上配置的税收分类编码，运费填 SHIPPING。不设缺省税率：没配税率的税码不能上架、不能结算。税率取决于一般纳税人或小规模纳税人，请按会计确认的口径填写。")}
              />
            ),
          },
        ]}
      />
    </Card>
  );
}
