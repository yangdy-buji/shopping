import { useQuery, useQueryClient } from "@tanstack/react-query";
import { type AdminComponents, errorMessage, request } from "@yuanyuan/api-client";
import { Alert, App, Button, Card, Input, Space, Switch, Table, Tabs, Tag, Typography } from "antd";
import { useState } from "react";
import { Link } from "react-router";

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
  OK: { label: "未达到", color: "default" },
  NEAR: { label: "接近阈值", color: "orange" },
  EXCEEDED: { label: "已达到", color: "red" },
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
      title: `修改 ${item.key}？`,
      content: "保存后 30 秒内全部实例生效，操作记审计。",
      onOk: async () => {
        try {
          await taxApi.update(item.key!, text, item.version!);
          message.success("已保存");
          setValue(undefined);
        } catch (e) {
          message.error(errorMessage(e, "保存失败"));
        }
        qc.invalidateQueries({ queryKey: ["tax-settings"] });
      },
    });
  return (
    <Space direction="vertical" style={{ width: "100%" }}>
      <Typography.Text type="secondary">{hint}</Typography.Text>
      <Input.TextArea aria-label={item.key} rows={6} value={text} onChange={(e) => setValue(e.target.value)} style={{ fontFamily: "monospace" }} />
      <Button type="primary" disabled={value === undefined || value === item.value} onClick={save}>
        保存
      </Button>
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
        message="阈值为常见口径（待财务或税务顾问核实）；销售额为付款子单税前金额，不扣退款，各州实际口径不同。"
        description={q.data ? `统计窗口：${q.data.from} 至 ${q.data.to}` : undefined}
      />
      <Table<TaxNexusItem>
        rowKey="state"
        size="small"
        loading={q.isPending}
        dataSource={q.data?.rows}
        pagination={false}
        columns={[
          { title: "州", dataIndex: "state" },
          { title: "累计销售额", render: (_, r) => `$${r.sales?.amount}` },
          { title: "销售额阈值", render: (_, r) => `$${r.salesThreshold?.amount}` },
          { title: "子单数", dataIndex: "orders" },
          { title: "笔数阈值", dataIndex: "ordersThreshold", render: (v?: number) => v ?? "无" },
          { title: "比例", dataIndex: "ratio", render: (v: number) => `${Math.round(v * 100)}%` },
          { title: "状态", dataIndex: "status", render: (s: string) => <Tag color={NEXUS[s]?.color}>{NEXUS[s]?.label ?? s}</Tag> },
          {
            title: "已登记",
            render: (_, r) => (r.registered ? <Tag color="green">自 {r.registeredFrom}</Tag> : r.registeredFrom ? `将于 ${r.registeredFrom}` : "未登记"),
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
  const thresholds = useSetting(settings, "tax.nexus.thresholds");

  const toggleStripe = (enabled: boolean) =>
    modal.confirm({
      title: `${enabled ? "打开" : "关闭"} Stripe Tax？`,
      content: enabled ? "打开后按 Stripe Tax 计税（须已配置密钥并在 Stripe 后台维护 registrations）。" : "关闭后一律按备用税率估算并打标，事后补算。",
      onOk: async () => {
        try {
          await taxApi.stripe(enabled, q.data!.stripeVersion!);
          message.success("已修改，30 秒内全部实例生效");
        } catch (e) {
          message.error(errorMessage(e, "修改失败"));
        }
        qc.invalidateQueries({ queryKey: ["tax-settings"] });
      },
    });

  return (
    <Card
      title="税务配置"
      loading={q.isPending}
      extra={
        <Space>
          <span>Stripe Tax</span>
          <Switch aria-label="Stripe Tax 开关" checked={q.data?.stripeEnabled} disabled={!q.data} onChange={toggleStripe} />
        </Space>
      }
    >
      <Tabs
        items={[
          {
            key: "registered",
            label: "已登记州",
            children: (
              <SettingEditor
                item={registered}
                hint='格式 [{"state":"NJ","effectiveDate":"2027-01-04"}]。留空数组 = 未维护（备用税率对税率表内所有州生效）；维护后备用税率只对已生效的州计税，其余按 0。Stripe Tax 只在其 registrations 内计税，须在 Stripe 后台同步维护。'
              />
            ),
          },
          { key: "nexus", label: "经济关联监控", children: <NexusTab /> },
          {
            key: "rates",
            label: "备用税率",
            children: (
              <Space direction="vertical" style={{ width: "100%" }} size="large">
                <SettingEditor item={rates} hint='州基础税率百分数 {"CA":"7.25"}。计税引擎不可用时按它估算并打标，事后补算（差异见财务报表）。无销售税的州写 0；不在表中的州无法估算。' />
                <SettingEditor item={freight} hint="运费随商品计税的州（逗号分隔，估算时用）。" />
              </Space>
            ),
          },
          {
            key: "fees",
            label: "州规定费用",
            children: <SettingEditor item={fees} hint='如科罗拉多零售配送费：[{"code":"CO_RDF","state":"CO","amount":"0.28","scope":"ORDER","minTaxableAmount":"0","effectiveFrom":"2024-07-01"}]。' />,
          },
          { key: "thresholds", label: "阈值", children: <SettingEditor item={thresholds} hint="经济关联阈值：默认销售额、笔数、提醒比例、按州覆盖（待财务核实）。" /> },
          {
            key: "codes",
            label: "税码映射",
            children: (
              <Typography.Paragraph>
                商品税码在 <Link to="/categories">类目与属性</Link> 维护（类目默认税码）。补算差异见 <Link to="/settlement/reports">财务报表</Link>。
              </Typography.Paragraph>
            ),
          },
        ]}
      />
    </Card>
  );
}
