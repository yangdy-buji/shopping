import { errorMessage, request } from "@yuanyuan/api-client";
import { useQuery, useQueryClient } from "@tanstack/react-query";
import {
  Alert,
  App,
  Button,
  Card,
  Checkbox,
  Form,
  Input,
  InputNumber,
  Modal,
  Popconfirm,
  Radio,
  Select,
  Space,
  Switch,
  Table,
  Tabs,
  Tag,
  Typography,
} from "antd";
import { useEffect, useState } from "react";
import { Link } from "react-router";
import { t } from "../../i18n";
import { useChinaSite } from "../../site";

export type ShipSetting = {
  autoLabelEnabled?: boolean;
  coolingMinutes?: number;
  labelMode?: string;
  shipTrigger?: string;
  showTrackingBeforePickup?: boolean;
  /** 打单时通知快递员上门取件（中国站，cn-#119） */
  courierPickupEnabled?: boolean;
  version?: number;
};
export type ShipRuleItem = {
  direction?: string;
  priority?: number;
  weightMinOz?: string | null;
  weightMaxOz?: string | null;
  candidateServices?: string[];
  strategy?: string;
  maxTransitDays?: number | null;
  enabled?: boolean;
  addressTypes?: string[] | null;
  hazmatClasses?: string[] | null;
  maxLengthIn?: string | null;
  maxGirthIn?: string | null;
};
export type ShipRules = { rules?: ShipRuleItem[]; version?: number };
export type ShipPreset = {
  code?: string;
  name?: string;
  lengthIn?: string;
  widthIn?: string;
  heightIn?: string;
  tareWeightOz?: string;
  maxWeightOz?: string;
  enabled?: boolean;
};

/** 物流提供方（cn-#126）；reason：MISSING_CAPABILITY / NOT_READY，能选为空 */
export type LogisticsProviderItem = { code?: string; current?: boolean; selectable?: boolean; reason?: string | null };
export type LogisticsProviders = { providers?: LogisticsProviderItem[]; version?: number };

const base = "/api/admin/v1/fulfillment/settings";

/** 物流与发货设置接口（fulfillment:setting；后端 ShippingSettingAdminController）。 */
export const settingsApi = {
  setting: () => request<ShipSetting>(base),
  saveSetting: (body: ShipSetting) => request<void>(base, { method: "PUT", body }),
  providers: () => request<LogisticsProviders>(`${base}/logistics-provider`),
  switchProvider: (body: { code: string; version?: number }) => request<void>(`${base}/logistics-provider`, { method: "PUT", body }),
  rules: () => request<ShipRules>(`${base}/rules`),
  saveRules: (body: ShipRules) => request<void>(`${base}/rules`, { method: "PUT", body }),
  presets: () => request<ShipPreset[]>(`${base}/packaging-presets`),
  savePresets: (body: ShipPreset[]) => request<void>(`${base}/packaging-presets`, { method: "PUT", body }),
};

/** 履约支持的服务代码（与后端 DeliveryQueries.SERVICES 一致）。 */
export const SERVICES = ["USPS_GROUND_ADVANTAGE", "USPS_PRIORITY", "USPS_EXPRESS", "UPS_GROUND", "UPS_2ND_DAY_AIR", "FEDEX_GROUND"];
export const LABEL_MODE: Record<string, string> = { PER_ORDER: t("冷静期后逐单打单"), BATCH_AT_CUTOFF: t("按揽收截单批量打单") };
export const SHIP_TRIGGER: Record<string, string> = { SCAN: t("扫码出库即发货"), FIRST_PICKUP: t("承运商首次揽收"), EITHER: t("两者先到为准") };
const ADDRESS_TYPES = ["RESIDENTIAL", "COMMERCIAL", "PO_BOX"];
const HAZMAT = ["LIMITED_QUANTITY", "LITHIUM_ION_CONTAINED", "LITHIUM_ION_PACKED_WITH"];

/** 重量区间展示（盎司，空为不限）。 */
export const weightRange = (r: ShipRuleItem) => `${r.weightMinOz ?? "0"} – ${r.weightMaxOz ?? "∞"} oz`;

/**
 * 物流与发货设置（管理后台 #8；变更 iteration-4 #388）：自动打单开关与冷静期、打单模式、发货时点、揽收前是否展示运单号；
 * 承运商与服务选择规则（出库与退货方向，整组替换，version 乐观锁）；常用箱规。发货 / 退货地址与揽收截单时间属于仓库主数据，在“仓库管理”维护；
 * 运费模板在“运费模板”页。EasyPost 账号、面单余额与承运商字典随真实账号接入（外部条件）。
 */
/** 页签里的卡片（放在页面卡片内）：无边框、无内边距，头部只留右侧按钮。 */
const INNER_CARD = { header: { padding: 0, minHeight: 40, borderBottom: "none" }, body: { padding: 0 } };

export function ShippingSettingsPage() {
  return (
    <Card title={t("物流与发货设置")}>
      <Alert
        style={{ marginBottom: 16 }}
        type="info"
        showIcon
        message={
          <span>
            {t("发货地址、退货地址与揽收截单时间按仓库维护：")}<Link to="/warehouses">{t("仓库管理")}</Link>{t("；运费与时效承诺：")}<Link to="/fulfillment/freight-templates">{t("运费模板")}</Link>。
          </span>
        }
      />
      <Tabs
        items={[
          { key: "setting", label: t("发货设置"), children: <><ProviderSection /><SettingTab /></> },
          { key: "rules", label: t("承运商与服务规则"), children: <RulesTab /> },
          { key: "presets", label: t("常用箱规"), children: <PresetsTab /> },
        ]}
      />
    </Card>
  );
}

const PROVIDER_NAME: Record<string, string> = { kdniao: t("快递鸟"), sf: t("顺丰开放平台"), easypost: "EasyPost" };
const PROVIDER_REASON: Record<string, string> = {
  MISSING_CAPABILITY: t("还不能打单或查轨迹"),
  NOT_READY: t("凭证没配齐"),
};

/** 当前物流提供方（cn-#126）：同一时间只用一家；本部署只启用一家时不显示。 */
function ProviderSection() {
  const { message, modal } = App.useApp();
  const qc = useQueryClient();
  const q = useQuery({ meta: { silentError: true }, queryKey: ["logistics-providers"], queryFn: settingsApi.providers });
  const [choice, setChoice] = useState<string | null>(null);
  if (q.error) return <Alert type="error" message={errorMessage(q.error, t("加载失败"))} style={{ marginBottom: 16 }} />;
  const providers = q.data?.providers ?? [];
  if (providers.length < 2) return null;
  const name = (code?: string) => PROVIDER_NAME[code ?? ""] ?? code ?? "";
  const current = providers.find((p) => p.current)?.code;
  const value = choice ?? current;
  const confirm = () => {
    if (!value) return;
    modal.confirm({
      title: t("切换物流提供方"),
      content: t("之后新打的面单都走这家。已经打好的面单仍由原来那家跟踪和取消，原来的凭证和推送地址要保留到这些包裹签收。"),
      okText: t("确认切换"),
      cancelText: t("取消"),
      onOk: async () => {
        try {
          await settingsApi.switchProvider({ code: value, version: q.data?.version });
          message.success(t("已切换"));
          setChoice(null);
        } catch (e) {
          message.error(errorMessage(e, t("保存失败")));
        }
        await qc.invalidateQueries({ queryKey: ["logistics-providers"] });
      },
    });
  };
  return (
    <Form layout="vertical" style={{ maxWidth: 520 }}>
      <Form.Item label={t("当前物流提供方")} extra={t("打单、取消、轨迹和预计送达都用这一家。")}>
        <Radio.Group value={value} onChange={(e) => setChoice(e.target.value)}>
          <Space direction="vertical">
            {providers.map((p) => (
              <Radio key={p.code} value={p.code} disabled={!p.selectable && !p.current}>
                {name(p.code)}
                {!p.selectable && <Typography.Text type="secondary">{`（${PROVIDER_REASON[p.reason ?? ""] ?? p.reason ?? ""}）`}</Typography.Text>}
              </Radio>
            ))}
          </Space>
        </Radio.Group>
      </Form.Item>
      <Form.Item>
        <Button onClick={confirm} disabled={!value || value === current}>
          {t("切换")}</Button>
      </Form.Item>
    </Form>
  );
}

function SettingTab() {
  const { message } = App.useApp();
  const qc = useQueryClient();
  const china = useChinaSite();
  const q = useQuery({ meta: { silentError: true }, queryKey: ["ship-setting"], queryFn: settingsApi.setting });
  const [form] = Form.useForm<ShipSetting>();
  const [saving, setSaving] = useState(false);
  useEffect(() => {
    if (q.data) form.setFieldsValue(q.data);
  }, [q.data, form]);
  if (q.error) return <Alert type="error" message={errorMessage(q.error, t("加载失败"))} />;
  const save = async () => {
    const v = await form.validateFields().catch(() => null);
    if (!v) return;
    setSaving(true);
    try {
      await settingsApi.saveSetting({ ...v, version: q.data?.version });
      message.success(t("已保存"));
      qc.invalidateQueries({ queryKey: ["ship-setting"] });
    } catch (e) {
      message.error(errorMessage(e, t("保存失败")));
    } finally {
      setSaving(false);
    }
  };
  return (
    <Card loading={q.isLoading} variant="borderless" styles={INNER_CARD} style={{ boxShadow: "none" }}>
      <Form form={form} layout="vertical" style={{ maxWidth: 520 }}>
        <Form.Item name="autoLabelEnabled" label={t("自动打单")} valuePropName="checked">
          <Switch aria-label={t("自动打单")} />
        </Form.Item>
        <Form.Item
          name="coolingMinutes"
          label={t("付款后冷静期")}
          extra={t("冷静期内买家可一键取消，期满才打单；0–1440 分钟")}
          rules={[{ required: true, type: "number", min: 0, max: 1440, message: t("0–1440 分钟") }]}
        >
          {/* 不设 min / max：InputNumber 失焦时会把越界值静默钳位后保存；越界交给上面的校验规则报错、不允许保存（变更 iteration-5 #793） */}
          <InputNumber aria-label={t("冷静期")} precision={0} addonAfter={t("分钟")} style={{ width: 180 }} />
        </Form.Item>
        <Form.Item name="labelMode" label={t("打单模式")}>
          <Radio.Group options={Object.entries(LABEL_MODE).map(([value, label]) => ({ value, label }))} />
        </Form.Item>
        <Form.Item name="shipTrigger" label={t("发货时点（订单转为已发货）")}>
          <Radio.Group options={Object.entries(SHIP_TRIGGER).map(([value, label]) => ({ value, label }))} />
        </Form.Item>
        <Form.Item name="showTrackingBeforePickup" valuePropName="checked">
          <Checkbox>{t("揽收前向买家展示运单号")}</Checkbox>
        </Form.Item>
        {china && (
          <Form.Item
            name="courierPickupEnabled"
            valuePropName="checked"
            extra={t("每打一单就约一次：北京时间 16 点前约当天，之后约次日 9–18 点。已和快递公司约好每天固定来收时不要打开。")}
          >
            <Checkbox>{t("打单时通知快递员上门取件")}</Checkbox>
          </Form.Item>
        )}
        <Button type="primary" onClick={save} loading={saving}>
          {t("保存设置")}</Button>
      </Form>
    </Card>
  );
}

type RuleForm = Omit<ShipRuleItem, "weightMinOz" | "weightMaxOz" | "maxLengthIn" | "maxGirthIn"> & {
  weightMinOz?: string;
  weightMaxOz?: string;
  maxLengthIn?: string;
  maxGirthIn?: string;
};

function RulesTab() {
  const { message } = App.useApp();
  const qc = useQueryClient();
  const q = useQuery({ meta: { silentError: true }, queryKey: ["ship-rules"], queryFn: settingsApi.rules });
  // 本地草稿：未修改时直接用服务端数据，保存成功后清空草稿重新读取
  const [draft, setRules] = useState<ShipRuleItem[] | null>(null);
  const rules = draft ?? q.data?.rules ?? [];
  const [editing, setEditing] = useState<{ index: number; rule: ShipRuleItem } | null>(null);
  const [saving, setSaving] = useState(false);
  if (q.error) return <Alert type="error" message={errorMessage(q.error, t("加载失败"))} />;
  const save = async () => {
    setSaving(true);
    try {
      await settingsApi.saveRules({ rules, version: q.data?.version });
      message.success(t("规则已保存"));
      setRules(null);
      qc.invalidateQueries({ queryKey: ["ship-rules"] });
    } catch (e) {
      message.error(errorMessage(e, t("保存失败")));
    } finally {
      setSaving(false);
    }
  };
  const sorted = rules
    .map((r, index) => ({ ...r, index }))
    .sort((a, b) => (a.direction ?? "").localeCompare(b.direction ?? "") || (a.priority ?? 0) - (b.priority ?? 0));
  return (
    <Card
      loading={q.isLoading}
      variant="borderless" styles={INNER_CARD} style={{ boxShadow: "none" }}
      extra={
        <Space>
          <Button onClick={() => setEditing({ index: -1, rule: { direction: "OUTBOUND", priority: 100, strategy: "CHEAPEST", enabled: true, candidateServices: [] } })}>
            {t("新增规则")}</Button>
          <Button type="primary" onClick={save} loading={saving}>
            {t("保存规则")}</Button>
        </Space>
      }
    >
      <Typography.Paragraph type="secondary">
        {t("按方向与优先级从小到大匹配第一条启用的规则（重量、地址类型、危险品、尺寸），FIXED 取第一个候选服务，CHEAPEST 在候选中比价（可限最长在途天数）。 修改后需点“保存规则”，整组替换。")}</Typography.Paragraph>
      <Table
        size="small"
        rowKey="index"
        pagination={false}
        dataSource={sorted}
        columns={[
          { title: t("方向"), dataIndex: "direction", render: (v: string) => (v === "RETURN" ? t("退货") : t("出库")) },
          { title: t("优先级"), dataIndex: "priority" },
          { title: t("重量"), render: (_, r) => weightRange(r) },
          { title: t("候选服务"), render: (_, r) => (r.candidateServices ?? []).map((s) => <Tag key={s}>{s}</Tag>) },
          { title: t("策略"), dataIndex: "strategy" },
          { title: t("最长在途"), dataIndex: "maxTransitDays", render: (v?: number | null) => (v ? t("{{v}} 天", { v }) : "—") },
          { title: t("启用"), dataIndex: "enabled", render: (v?: boolean) => <Tag color={v ? "green" : "default"}>{v ? t("启用") : t("停用")}</Tag> },
          {
            title: t("操作"),
            render: (_, r) => (
              <Space>
                <Button size="small" onClick={() => setEditing({ index: r.index, rule: rules[r.index] })}>
                  {t("编辑")}</Button>
                <Popconfirm title={t("删除这条规则？")} onConfirm={() => setRules(rules.filter((_, i) => i !== r.index))}>
                  <Button size="small" danger>
                    {t("删除")}</Button>
                </Popconfirm>
              </Space>
            ),
          },
        ]}
      />
      {editing && (
        <RuleModal
          rule={editing.rule}
          onCancel={() => setEditing(null)}
          onOk={(r) => {
            setRules(editing.index < 0 ? [...rules, r] : rules.map((x, i) => (i === editing.index ? r : x)));
            setEditing(null);
          }}
        />
      )}
    </Card>
  );
}

const blankToNull = (v?: string | null) => (v === undefined || v === null || String(v).trim() === "" ? null : String(v).trim());

function RuleModal({ rule, onOk, onCancel }: { rule: ShipRuleItem; onOk: (r: ShipRuleItem) => void; onCancel: () => void }) {
  const [form] = Form.useForm<RuleForm>();
  const submit = async () => {
    const v = await form.validateFields().catch(() => null);
    if (!v) return;
    onOk({
      ...v,
      weightMinOz: blankToNull(v.weightMinOz),
      weightMaxOz: blankToNull(v.weightMaxOz),
      maxLengthIn: blankToNull(v.maxLengthIn),
      maxGirthIn: blankToNull(v.maxGirthIn),
      maxTransitDays: v.maxTransitDays ?? null,
      addressTypes: v.addressTypes && v.addressTypes.length > 0 ? v.addressTypes : null,
      hazmatClasses: v.hazmatClasses && v.hazmatClasses.length > 0 ? v.hazmatClasses : null,
    });
  };
  return (
    <Modal open title={t("发货规则")} onCancel={onCancel} onOk={submit} width={640}>
      <Form form={form} layout="vertical" initialValues={{ ...rule } as RuleForm}>
        <Space wrap>
          <Form.Item name="direction" label={t("方向")}>
            <Radio.Group
              options={[
                { value: "OUTBOUND", label: t("出库") },
                { value: "RETURN", label: t("退货") },
              ]}
            />
          </Form.Item>
          <Form.Item name="priority" label={t("优先级（小的先匹配）")} rules={[{ required: true, message: t("请输入优先级") }]}>
            <InputNumber aria-label={t("优先级")} min={0} />
          </Form.Item>
          <Form.Item name="enabled" label={t("启用")} valuePropName="checked">
            <Switch aria-label={t("启用规则")} />
          </Form.Item>
        </Space>
        <Space wrap>
          <Form.Item name="weightMinOz" label={t("最小重量（oz）")}>
            <Input aria-label={t("最小重量")} style={{ width: 140 }} />
          </Form.Item>
          <Form.Item name="weightMaxOz" label={t("最大重量（oz，空为不限）")}>
            <Input aria-label={t("最大重量")} style={{ width: 140 }} />
          </Form.Item>
          <Form.Item name="maxLengthIn" label={t("最长边（in）")}>
            <Input aria-label={t("最长边")} style={{ width: 120 }} />
          </Form.Item>
          <Form.Item name="maxGirthIn" label={t("长 + 围长（in）")}>
            <Input aria-label={t("长加围长")} style={{ width: 120 }} />
          </Form.Item>
        </Space>
        <Form.Item name="candidateServices" label={t("候选服务（按顺序）")} rules={[{ required: true, type: "array", min: 1, message: t("至少一个候选服务") }]}>
          <Select aria-label={t("候选服务")} mode="multiple" options={SERVICES.map((s) => ({ value: s, label: s }))} />
        </Form.Item>
        <Space wrap>
          <Form.Item name="strategy" label={t("策略")}>
            <Radio.Group
              options={[
                { value: "FIXED", label: t("固定第一个") },
                { value: "CHEAPEST", label: t("比价最便宜") },
              ]}
            />
          </Form.Item>
          <Form.Item name="maxTransitDays" label={t("最长在途天数（CHEAPEST）")}>
            <InputNumber aria-label={t("最长在途天数")} min={1} />
          </Form.Item>
        </Space>
        <Form.Item name="addressTypes" label={t("限地址类型（空为不限）")}>
          <Select aria-label={t("地址类型")} mode="multiple" options={ADDRESS_TYPES.map((s) => ({ value: s, label: s }))} />
        </Form.Item>
        <Form.Item name="hazmatClasses" label={t("限危险品类别（空为不限）")}>
          <Select aria-label={t("危险品类别")} mode="multiple" options={HAZMAT.map((s) => ({ value: s, label: s }))} />
        </Form.Item>
      </Form>
    </Modal>
  );
}

function PresetsTab() {
  const { message } = App.useApp();
  const qc = useQueryClient();
  const q = useQuery({ meta: { silentError: true }, queryKey: ["ship-presets"], queryFn: settingsApi.presets });
  const [draft, setPresets] = useState<ShipPreset[] | null>(null);
  const presets = draft ?? q.data ?? [];
  const [editing, setEditing] = useState<{ index: number; preset: ShipPreset } | null>(null);
  const [saving, setSaving] = useState(false);
  if (q.error) return <Alert type="error" message={errorMessage(q.error, t("加载失败"))} />;
  const save = async () => {
    setSaving(true);
    try {
      await settingsApi.savePresets(presets);
      message.success(t("箱规已保存"));
      setPresets(null);
      qc.invalidateQueries({ queryKey: ["ship-presets"] });
    } catch (e) {
      message.error(errorMessage(e, t("保存失败")));
    } finally {
      setSaving(false);
    }
  };
  return (
    <Card
      loading={q.isLoading}
      variant="borderless" styles={INNER_CARD} style={{ boxShadow: "none" }}
      extra={
        <Space>
          <Button onClick={() => setEditing({ index: -1, preset: { enabled: true } })}>{t("新增箱规")}</Button>
          <Button type="primary" onClick={save} loading={saving}>
            {t("保存箱规")}</Button>
        </Space>
      }
    >
      <Typography.Paragraph type="secondary">{t("估算包裹时按商品重量选最小可装的启用箱规，并加上箱子皮重。")}</Typography.Paragraph>
      <Table
        size="small"
        rowKey={(r) => r.code ?? ""}
        pagination={false}
        dataSource={presets.map((p, index) => ({ ...p, index }))}
        columns={[
          { title: t("编码"), dataIndex: "code" },
          { title: t("名称"), dataIndex: "name" },
          { title: t("尺寸（in）"), render: (_, r) => `${r.lengthIn} × ${r.widthIn} × ${r.heightIn}` },
          { title: t("皮重（oz）"), dataIndex: "tareWeightOz" },
          { title: t("最大装载（oz）"), dataIndex: "maxWeightOz" },
          { title: t("启用"), dataIndex: "enabled", render: (v?: boolean) => <Tag color={v ? "green" : "default"}>{v ? t("启用") : t("停用")}</Tag> },
          {
            title: t("操作"),
            render: (_, r) => (
              <Space>
                <Button size="small" onClick={() => setEditing({ index: r.index, preset: presets[r.index] })}>
                  {t("编辑")}</Button>
                <Popconfirm title={t("删除这个箱规？")} onConfirm={() => setPresets(presets.filter((_, i) => i !== r.index))}>
                  <Button size="small" danger>
                    {t("删除")}</Button>
                </Popconfirm>
              </Space>
            ),
          },
        ]}
      />
      {editing && (
        <PresetModal
          preset={editing.preset}
          onCancel={() => setEditing(null)}
          onOk={(p) => {
            setPresets(editing.index < 0 ? [...presets, p] : presets.map((x, i) => (i === editing.index ? p : x)));
            setEditing(null);
          }}
        />
      )}
    </Card>
  );
}

function PresetModal({ preset, onOk, onCancel }: { preset: ShipPreset; onOk: (p: ShipPreset) => void; onCancel: () => void }) {
  const [form] = Form.useForm<ShipPreset>();
  const num = [{ required: true, pattern: /^\d+(\.\d+)?$/, message: t("请输入数字") }];
  const submit = async () => {
    const v = await form.validateFields().catch(() => null);
    if (v) onOk(v);
  };
  return (
    <Modal open title={t("箱规")} onCancel={onCancel} onOk={submit}>
      <Form form={form} layout="vertical" initialValues={preset}>
        <Space wrap>
          <Form.Item name="code" label={t("编码")} rules={[{ required: true, message: t("请输入编码") }]}>
            <Input aria-label={t("箱规编码")} />
          </Form.Item>
          <Form.Item name="name" label={t("名称")} rules={[{ required: true, message: t("请输入名称") }]}>
            <Input aria-label={t("箱规名称")} />
          </Form.Item>
        </Space>
        <Space wrap>
          <Form.Item name="lengthIn" label={t("长（in）")} rules={num}>
            <Input aria-label={t("长")} style={{ width: 100 }} />
          </Form.Item>
          <Form.Item name="widthIn" label={t("宽（in）")} rules={num}>
            <Input aria-label={t("宽")} style={{ width: 100 }} />
          </Form.Item>
          <Form.Item name="heightIn" label={t("高（in）")} rules={num}>
            <Input aria-label={t("高")} style={{ width: 100 }} />
          </Form.Item>
        </Space>
        <Space wrap>
          <Form.Item name="tareWeightOz" label={t("皮重（oz）")} rules={num}>
            <Input aria-label={t("皮重")} style={{ width: 120 }} />
          </Form.Item>
          <Form.Item name="maxWeightOz" label={t("最大装载（oz）")} rules={num}>
            <Input aria-label={t("最大装载")} style={{ width: 120 }} />
          </Form.Item>
          <Form.Item name="enabled" label={t("启用")} valuePropName="checked">
            <Switch aria-label={t("启用箱规")} />
          </Form.Item>
        </Space>
      </Form>
    </Modal>
  );
}
