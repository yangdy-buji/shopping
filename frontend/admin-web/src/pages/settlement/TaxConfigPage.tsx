import { useQuery, useQueryClient } from "@tanstack/react-query";
import { type AdminComponents, errorMessage, request } from "@yuanyuan/api-client";
import { Alert, App, Button, Card, Collapse, Input, Space, Switch, Table, Tabs, Tag, Typography } from "antd";
import { useState } from "react";
import { feeRules, JsonTableEditor, stateRates, TaxCodeMappings, zipRates } from "./TaxTables";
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

/** JSON 参数的编辑框：保存前二次确认，后端按结构校验；所有修改记审计，30 秒内全部实例生效。 */
function SettingEditor({ item, hint }: { item?: TaxSettingItem; hint: string }) {
  const { message, modal } = App.useApp();
  const qc = useQueryClient();
  const [value, setValue] = useState<string>();
  if (!item) return null;
  const text = value ?? item.value ?? "";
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
      <Input.TextArea aria-label={item.key} rows={6} value={text} onChange={(e) => setValue(e.target.value)} style={{ fontFamily: "monospace" }} />
      <Button type="primary" disabled={value === undefined || value === item.value} onClick={save}>
        {t("保存")}</Button>
    </Space>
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
          { title: t("累计销售额"), render: (_, r) => `$${r.sales?.amount}` },
          { title: t("销售额阈值"), render: (_, r) => `$${r.salesThreshold?.amount}` },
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
    <Collapse size="small" items={[{ key: "raw", label: t("JSON 原文"), children: <SettingEditor item={item} hint={hint} /> }]} />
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
              <SettingEditor
                item={registered}
                hint={t("格式 [{\"state\":\"NJ\",\"effectiveDate\":\"2027-01-04\"}]。留空数组 = 未维护（备用税率对税率表内所有州生效）；维护后备用税率只对已生效的州计税，其余按 0。Stripe Tax 只在其 registrations 内计税，须在 Stripe 后台同步维护。")}
              />
            ),
          },
          { key: "nexus", label: t("经济关联监控"), children: <NexusTab /> },
          {
            key: "rates",
            label: t("备用税率"),
            children: (
              <Space direction="vertical" style={{ width: "100%" }} size="large">
                <JsonTableEditor
                  item={rates}
                  columns={[
                    { field: "state", title: t("州"), width: 80, placeholder: "CA" },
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
                    { field: "state", title: t("州"), width: 80, placeholder: "CA" },
                    { field: "prefix", title: t("邮编前缀（1–5 位）"), width: 160, placeholder: "900" },
                    { field: "rate", title: t("税率 %"), width: 120, placeholder: "9.50" },
                  ]}
                  {...zipRates}
                  onSave={saveTable}
                  hint={t("按邮编前缀的备用税率（含地方税的估算）：同州最长前缀优先，没有命中用州税率；州不在州税率表中仍无法估算。已登记州的限制同样适用。")}
                />
                {raw(zips, '{"CA":{"900":"9.50"}}')}
                <SettingEditor item={freight} hint={t("运费随商品计税的州（逗号分隔，估算时用）。")} />
              </Space>
            ),
          },
          {
            key: "fees",
            label: t("州规定费用"),
            children: (
              <Space direction="vertical" style={{ width: "100%" }} size="large">
                <JsonTableEditor
                  item={fees}
                  columns={[
                    { field: "code", title: t("费用代码"), width: 120, placeholder: "CO_RDF" },
                    { field: "state", title: t("州"), width: 70, placeholder: "CO" },
                    { field: "amount", title: t("金额 $"), width: 90, placeholder: "0.28" },
                    { field: "scope", title: t("范围"), width: 120, options: ["ORDER", "SHIPMENT"] },
                    { field: "minTaxableAmount", title: t("起征应税额 $"), width: 110 },
                    { field: "effectiveFrom", title: t("生效（yyyy-MM-dd）"), width: 130 },
                    { field: "effectiveTo", title: t("失效"), width: 130 },
                  ]}
                  {...feeRules}
                  onSave={saveTable}
                  hint={t("如科罗拉多零售配送费、明尼苏达零售配送费。ORDER = 每单一次，SHIPMENT = 每个发货分组一次。")}
                />
                {raw(fees, t("如科罗拉多零售配送费：[{\"code\":\"CO_RDF\",\"state\":\"CO\",\"amount\":\"0.28\",\"scope\":\"ORDER\",\"minTaxableAmount\":\"0\",\"effectiveFrom\":\"2024-07-01\"}]。"))}
              </Space>
            ),
          },
          { key: "thresholds", label: t("阈值"), children: <SettingEditor item={thresholds} hint={t("经济关联阈值：默认销售额、笔数、提醒比例、按州覆盖（待财务核实）。")} /> },
          { key: "codes", label: t("税码映射"), children: <TaxCodeMappings /> },
        ]}
      />
    </Card>
  );
}
