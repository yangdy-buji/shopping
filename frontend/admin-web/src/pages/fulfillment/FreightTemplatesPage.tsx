import { useQuery, useQueryClient } from "@tanstack/react-query";
import { errorMessage } from "@yuanyuan/api-client";
import { App, Button, Card, Checkbox, Form, Input, InputNumber, Modal, Select, Space, Table, Tag } from "antd";
import { useState } from "react";
import {
  DELIVERY_BY_LABELS,
  chargeModeLabels,
  SERVICE_LEVEL_LABELS,
  freightApi,
  type FreightRuleItem,
  type FreightTemplateItem,
  type FreightTemplateRequest,
} from "./freightApi";
import { t as tr } from "../../i18n";
import { useProvinces } from "../../ChinaRegionSelect";
import { currencySymbol, kgToOz, ozToKg, siteCurrency, useChinaSite } from "../../site";

type RuleRow = {
  serviceLevel: string;
  regionType: string;
  regionCodes?: string;
  /** 中国站 PROVINCE 规则：省级区划代码前两位 */
  provinceCodes?: string[];
  undeliverable?: boolean;
  firstUnit: string;
  firstFee?: string;
  additionalUnit?: string;
  additionalFee?: string;
};
type FormValues = { name: string; deliveryBy: string; chargeMode: string; isDefault?: boolean; rules: RuleRow[] };

/** 站点相关的录入方式（中国站 cn-#47：公斤、省份、人民币；缺省美国站）。 */
export type SiteUnits = { china?: boolean; chargeMode?: string };

const byKg = (o?: SiteUnits) => !!o?.china && o.chargeMode === "BY_WEIGHT";

/** 表单行 → 接口规则（按行序给 priority；州代码逗号分隔；中国站省份代码、按重量时公斤换成盎司）。 */
export function toRules(rows: RuleRow[], site?: SiteUnits): FreightRuleItem[] {
  const currency = siteCurrency(!!site?.china);
  const unit = (v: string | undefined) => (byKg(site) ? kgToOz(v) : v);
  return rows.map((r, i) => ({
    serviceLevel: r.serviceLevel,
    regionType: r.regionType,
    regionCodes:
      r.regionType === "STATE"
        ? (r.regionCodes ?? "").split(/[,\s]+/).map((c) => c.trim().toUpperCase()).filter(Boolean)
        : r.regionType === "PROVINCE"
          ? (r.provinceCodes ?? [])
          : undefined,
    undeliverable: !!r.undeliverable,
    firstUnit: unit(r.firstUnit)!,
    firstFee: { amount: r.firstFee || "0", currency },
    additionalUnit: unit(r.additionalUnit) || "0",
    additionalFee: { amount: r.additionalFee || "0", currency },
    priority: i + 1,
  }));
}

export function toRows(rules: FreightRuleItem[] | undefined, site?: SiteUnits): RuleRow[] {
  const unit = (v: string | undefined) => (byKg(site) ? ozToKg(v) : v);
  return [...(rules ?? [])]
    .sort((a, b) => (a.priority ?? 0) - (b.priority ?? 0))
    .map((r) => ({
      serviceLevel: r.serviceLevel!,
      regionType: r.regionType!,
      regionCodes: r.regionType === "PROVINCE" ? undefined : (r.regionCodes ?? []).join(", "),
      provinceCodes: r.regionType === "PROVINCE" ? (r.regionCodes ?? []) : undefined,
      undeliverable: r.undeliverable,
      firstUnit: unit(r.firstUnit)!,
      firstFee: r.firstFee?.amount,
      additionalUnit: unit(r.additionalUnit),
      additionalFee: r.additionalFee?.amount,
    }));
}

/** 首重 / 续重带单位：按重量是 oz（中国站换成 kg 展示），按件数是件（fulfillment FreightCalculator）。 */
function withUnit(n: string | undefined, chargeMode?: string, china = false): string {
  if (chargeMode === "BY_WEIGHT") return china ? `${ozToKg(n) ?? ""} kg` : `${n ?? ""} oz`;
  if (chargeMode === "BY_QUANTITY") return tr("{{n}} 件", { n });
  return n ?? "";
}

function describeRule(r: FreightRuleItem, chargeMode?: string, china = false, provinceNames: Record<string, string> = {}): string {
  const value = SERVICE_LEVEL_LABELS[r.serviceLevel!] ?? r.serviceLevel;
  const codes = r.regionType === "PROVINCE" ? (r.regionCodes ?? []).map((c) => provinceNames[c] ?? c) : (r.regionCodes ?? []);
  const region = r.regionType === "ALL" ? tr("其他地区") : codes.join("/");
  const sym = currencySymbol(china);
  if (r.undeliverable) return tr("{{value}} · {{region}}：不配送", { value, region });
  // 固定运费只取首费（FreightCalculator：FIXED 取首费）
  if (chargeMode === "FIXED") return tr("{{value}} · {{region}}：固定 {{sym}}{{amount}}", { value, region, sym, amount: r.firstFee?.amount });
  const extra =
    Number(r.additionalFee?.amount ?? 0) > 0
      ? tr("，每续 {{additionalUnit}} 加 {{sym}}{{amount}}", { additionalUnit: withUnit(r.additionalUnit, chargeMode, china), sym, amount: r.additionalFee?.amount })
      : "";
  return tr("{{value}} · {{region}}：首 {{firstUnit}} {{sym}}{{amount}}{{extra}}", {
    value,
    region,
    firstUnit: withUnit(r.firstUnit, chargeMode, china),
    sym,
    amount: r.firstFee?.amount,
    extra,
  });
}

/** 省级区划代码前两位 → 省份名（中国站展示 PROVINCE 规则）。 */
function useProvinceNames(china: boolean): { options: { value: string; label: string }[]; names: Record<string, string> } {
  const provinces = useProvinces(china);
  const options = (provinces.data ?? []).map((p) => ({ value: p.code!.slice(0, 2), label: p.name! }));
  return { options, names: Object.fromEntries(options.map((o) => [o.value, o.label])) };
}

/** 运费模板（管理后台 #8 物流与发货设置）：只算基础运费，满额包邮在营销；每个服务级别需要一条“其他地区”兜底规则。 */
export function FreightTemplatesPage() {
  const { message, modal } = App.useApp();
  const qc = useQueryClient();
  const [editing, setEditing] = useState<FreightTemplateItem | "new">();
  const list = useQuery({ queryKey: ["freight-templates"], queryFn: freightApi.list });
  const china = useChinaSite();
  const provinces = useProvinceNames(china);
  const refresh = () => qc.invalidateQueries({ queryKey: ["freight-templates"] });

  const disable = (t: FreightTemplateItem) =>
    modal.confirm({
      title: tr("停用运费模板「{{name}}」？", { name: t.name }),
      content: tr("引用该模板的商品将改用默认模板计算运费。"),
      onOk: async () => {
        try {
          await freightApi.disable(t.templateId!);
          message.success(tr("已停用"));
          refresh();
        } catch (e) {
          message.error(errorMessage(e, tr("停用失败")));
        }
      },
    });

  return (
    <Card title={tr("运费模板")} extra={<Button type="primary" onClick={() => setEditing("new")}>{tr("新建模板")}</Button>}>
      <Table<FreightTemplateItem>
        rowKey="templateId"
        loading={list.isPending}
        dataSource={list.data}
        pagination={false}
        columns={[
          { title: tr("名称"), dataIndex: "name" },
          { title: tr("配送方"), dataIndex: "deliveryBy", render: (v: string) => DELIVERY_BY_LABELS[v] ?? v },
          { title: tr("计费方式"), dataIndex: "chargeMode", render: (v: string) => chargeModeLabels(china)[v] ?? v },
          {
            title: tr("规则"),
            render: (_, t) => (
              <ul style={{ margin: 0, paddingLeft: 16 }}>
                {[...(t.rules ?? [])]
                  .sort((a, b) => (a.priority ?? 0) - (b.priority ?? 0))
                  .map((r, i) => (
                    <li key={i}>{describeRule(r, t.chargeMode, china, provinces.names)}</li>
                  ))}
              </ul>
            ),
          },
          {
            title: tr("状态"),
            render: (_, t) => (
              <Space size={4}>
                {t.status === "ACTIVE" ? <Tag color="green">{tr("启用")}</Tag> : <Tag>{tr("停用")}</Tag>}
                {t.isDefault && <Tag color="blue">{tr("默认")}</Tag>}
              </Space>
            ),
          },
          {
            title: tr("操作"),
            width: 140,
            render: (_, t) =>
              t.status === "ACTIVE" ? (
                <Space size={0}>
                  <Button type="link" size="small" onClick={() => setEditing(t)}>{tr("编辑")}</Button>
                  <Button type="link" size="small" disabled={t.isDefault} onClick={() => disable(t)}>{tr("停用")}</Button>
                </Space>
              ) : null,
          },
        ]}
      />
      {editing && (
        <TemplateForm
          china={china}
          provinceOptions={provinces.options}
          template={editing === "new" ? undefined : editing}
          onClose={() => setEditing(undefined)}
          onSaved={() => {
            setEditing(undefined);
            refresh();
          }}
        />
      )}
    </Card>
  );
}

function TemplateForm({
  template,
  china = false,
  provinceOptions = [],
  onClose,
  onSaved,
}: {
  template?: FreightTemplateItem;
  china?: boolean;
  provinceOptions?: { value: string; label: string }[];
  onClose: () => void;
  onSaved: () => void;
}) {
  const { message } = App.useApp();
  const [form] = Form.useForm<FormValues>();
  const chargeMode = Form.useWatch("chargeMode", form);
  const sym = currencySymbol(china);
  const initial: FormValues = template
    ? {
        name: template.name!,
        deliveryBy: template.deliveryBy!,
        chargeMode: template.chargeMode!,
        isDefault: template.isDefault,
        rules: toRows(template.rules, { china, chargeMode: template.chargeMode }),
      }
    : {
        name: "",
        deliveryBy: "PLATFORM",
        chargeMode: "BY_WEIGHT",
        isDefault: false,
        // 中国站缺省首重 1 kg ¥10、续重 1 kg ¥5（运营按快递协议价改）
        rules: [
          china
            ? { serviceLevel: "STANDARD", regionType: "ALL", firstUnit: "1", firstFee: "10.00", additionalUnit: "1", additionalFee: "5.00" }
            : { serviceLevel: "STANDARD", regionType: "ALL", firstUnit: "16", firstFee: "5.99", additionalUnit: "16", additionalFee: "1.00" },
        ],
      };
  return (
    <Modal title={template ? tr("编辑运费模板 {{name}}", { name: template.name }) : tr("新建运费模板")} open onCancel={onClose} footer={null} destroyOnHidden width={900}>
      <Form<FormValues>
        form={form}
        layout="vertical"
        initialValues={initial}
        onFinish={async (v) => {
          const body: FreightTemplateRequest = {
            name: v.name,
            deliveryBy: v.deliveryBy,
            chargeMode: v.chargeMode,
            isDefault: !!v.isDefault,
            rules: toRules(v.rules ?? [], { china, chargeMode: v.chargeMode }),
            version: template?.version,
          };
          try {
            if (template) await freightApi.update(template.templateId!, body);
            else await freightApi.create(body);
            message.success(tr("已保存"));
            onSaved();
          } catch (e) {
            message.error(errorMessage(e, tr("保存失败")));
          }
        }}
      >
        <Space wrap>
          <Form.Item label={tr("名称")} name="name" rules={[{ required: true, message: tr("请输入名称") }]}>
            <Input style={{ width: 240 }} />
          </Form.Item>
          <Form.Item label={tr("配送方")} name="deliveryBy">
            <Select aria-label={tr("配送方")} style={{ width: 140 }} options={Object.entries(DELIVERY_BY_LABELS).map(([value, label]) => ({ value, label }))} />
          </Form.Item>
          <Form.Item label={tr("计费方式")} name="chargeMode">
            <Select aria-label={tr("计费方式")} style={{ width: 160 }} options={Object.entries(chargeModeLabels(china)).map(([value, label]) => ({ value, label }))} />
          </Form.Item>
          <Form.Item label=" " name="isDefault" valuePropName="checked">
            <Checkbox>{tr("设为默认模板")}</Checkbox>
          </Form.Item>
        </Space>
        <Form.List name="rules">
          {(fields, { add, remove }) => (
            <>
              {fields.map((f) => (
                <Space key={f.key} wrap align="end">
                  <Form.Item label={tr("服务级别")} name={[f.name, "serviceLevel"]}>
                    <Select aria-label={tr("服务级别")} style={{ width: 100 }} options={Object.entries(SERVICE_LEVEL_LABELS).map(([value, label]) => ({ value, label }))} />
                  </Form.Item>
                  <Form.Item label={tr("区域")} name={[f.name, "regionType"]}>
                    <Select
                      aria-label={tr("区域")}
                      style={{ width: 110 }}
                      options={[
                        { value: "ALL", label: tr("其他地区") },
                        china ? { value: "PROVINCE", label: tr("指定省份") } : { value: "STATE", label: tr("指定州") },
                      ]}
                    />
                  </Form.Item>
                  {china ? (
                    <Form.Item label={tr("省份")} name={[f.name, "provinceCodes"]}>
                      <Select aria-label={tr("省份")} mode="multiple" optionFilterProp="label" placeholder={tr("如 西藏、新疆")} style={{ width: 220 }} options={provinceOptions} />
                    </Form.Item>
                  ) : (
                    <Form.Item label={tr("州")} name={[f.name, "regionCodes"]}>
                      <Input aria-label={tr("州")} placeholder="AK, HI" style={{ width: 110 }} />
                    </Form.Item>
                  )}
                  <Form.Item label={china && chargeMode === "BY_WEIGHT" ? tr("首重 kg") : tr("首重/首件")} name={[f.name, "firstUnit"]} rules={[{ required: true, message: tr("必填") }]}>
                    <Input aria-label={tr("首重/首件")} style={{ width: 80 }} />
                  </Form.Item>
                  <Form.Item label={tr("首费 {{sym}}", { sym })} name={[f.name, "firstFee"]}>
                    <Input aria-label={tr("首费")} style={{ width: 80 }} />
                  </Form.Item>
                  <Form.Item label={china && chargeMode === "BY_WEIGHT" ? tr("续重 kg") : tr("续重/续件")} name={[f.name, "additionalUnit"]}>
                    <InputNumber aria-label={tr("续重/续件")} min={0} stringMode style={{ width: 80 }} />
                  </Form.Item>
                  <Form.Item label={tr("续费 {{sym}}", { sym })} name={[f.name, "additionalFee"]}>
                    <Input aria-label={tr("续费")} style={{ width: 80 }} />
                  </Form.Item>
                  <Form.Item name={[f.name, "undeliverable"]} valuePropName="checked">
                    <Checkbox>{tr("不配送")}</Checkbox>
                  </Form.Item>
                  <Form.Item>
                    <Button onClick={() => remove(f.name)}>{tr("删除")}</Button>
                  </Form.Item>
                </Space>
              ))}
              <div>
                <Button onClick={() => add(china ? { serviceLevel: "STANDARD", regionType: "PROVINCE", firstUnit: "1" } : { serviceLevel: "STANDARD", regionType: "STATE", firstUnit: "16" })}>{tr("添加规则")}</Button>
              </div>
            </>
          )}
        </Form.List>
        <Button type="primary" htmlType="submit" style={{ marginTop: 16 }}>{tr("保存")}</Button>
      </Form>
    </Modal>
  );
}
