import { useQuery, useQueryClient } from "@tanstack/react-query";
import { errorMessage } from "@yuanyuan/api-client";
import { App, Button, Card, Checkbox, Form, Input, InputNumber, Modal, Select, Space, Table, Tag } from "antd";
import { useState } from "react";
import {
  CHARGE_MODE_LABELS,
  DELIVERY_BY_LABELS,
  SERVICE_LEVEL_LABELS,
  freightApi,
  type FreightRuleItem,
  type FreightTemplateItem,
  type FreightTemplateRequest,
} from "./freightApi";
import { t as tr } from "../../i18n";

type RuleRow = {
  serviceLevel: string;
  regionType: string;
  regionCodes?: string;
  undeliverable?: boolean;
  firstUnit: string;
  firstFee?: string;
  additionalUnit?: string;
  additionalFee?: string;
};
type FormValues = { name: string; deliveryBy: string; chargeMode: string; isDefault?: boolean; rules: RuleRow[] };

/** 表单行 → 接口规则（按行序给 priority；州代码逗号分隔）。 */
export function toRules(rows: RuleRow[]): FreightRuleItem[] {
  return rows.map((r, i) => ({
    serviceLevel: r.serviceLevel,
    regionType: r.regionType,
    regionCodes:
      r.regionType === "STATE"
        ? (r.regionCodes ?? "").split(/[,\s]+/).map((c) => c.trim().toUpperCase()).filter(Boolean)
        : undefined,
    undeliverable: !!r.undeliverable,
    firstUnit: r.firstUnit,
    firstFee: { amount: r.firstFee || "0", currency: "USD" },
    additionalUnit: r.additionalUnit || "0",
    additionalFee: { amount: r.additionalFee || "0", currency: "USD" },
    priority: i + 1,
  }));
}

function toRows(rules: FreightRuleItem[] | undefined): RuleRow[] {
  return [...(rules ?? [])]
    .sort((a, b) => (a.priority ?? 0) - (b.priority ?? 0))
    .map((r) => ({
      serviceLevel: r.serviceLevel!,
      regionType: r.regionType!,
      regionCodes: (r.regionCodes ?? []).join(", "),
      undeliverable: r.undeliverable,
      firstUnit: r.firstUnit!,
      firstFee: r.firstFee?.amount,
      additionalUnit: r.additionalUnit,
      additionalFee: r.additionalFee?.amount,
    }));
}

/** 首重 / 续重带单位：按重量是 oz，按件数是件（fulfillment FreightCalculator）。 */
function withUnit(n: string | undefined, chargeMode?: string): string {
  if (chargeMode === "BY_WEIGHT") return `${n ?? ""} oz`;
  if (chargeMode === "BY_QUANTITY") return tr("{{n}} 件", { n });
  return n ?? "";
}

function describeRule(r: FreightRuleItem, chargeMode?: string): string {
  const value = SERVICE_LEVEL_LABELS[r.serviceLevel!] ?? r.serviceLevel;
  const region = r.regionType === "ALL" ? tr("其他地区") : (r.regionCodes ?? []).join("/");
  if (r.undeliverable) return tr("{{value}} · {{region}}：不配送", { value, region });
  // 固定运费只取首费（FreightCalculator：FIXED 取首费）
  if (chargeMode === "FIXED") return tr("{{value}} · {{region}}：固定 ${{amount}}", { value, region, amount: r.firstFee?.amount });
  const extra =
    Number(r.additionalFee?.amount ?? 0) > 0
      ? tr("，每续 {{additionalUnit}} 加 ${{amount}}", { additionalUnit: withUnit(r.additionalUnit, chargeMode), amount: r.additionalFee?.amount })
      : "";
  return tr("{{value}} · {{region}}：首 {{firstUnit}} ${{amount}}{{extra}}", {
    value,
    region,
    firstUnit: withUnit(r.firstUnit, chargeMode),
    amount: r.firstFee?.amount,
    extra,
  });
}

/** 运费模板（管理后台 #8 物流与发货设置）：只算基础运费，满额包邮在营销；每个服务级别需要一条“其他地区”兜底规则。 */
export function FreightTemplatesPage() {
  const { message, modal } = App.useApp();
  const qc = useQueryClient();
  const [editing, setEditing] = useState<FreightTemplateItem | "new">();
  const list = useQuery({ queryKey: ["freight-templates"], queryFn: freightApi.list });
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
          { title: tr("计费方式"), dataIndex: "chargeMode", render: (v: string) => CHARGE_MODE_LABELS[v] ?? v },
          {
            title: tr("规则"),
            render: (_, t) => (
              <ul style={{ margin: 0, paddingLeft: 16 }}>
                {[...(t.rules ?? [])]
                  .sort((a, b) => (a.priority ?? 0) - (b.priority ?? 0))
                  .map((r, i) => (
                    <li key={i}>{describeRule(r, t.chargeMode)}</li>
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

function TemplateForm({ template, onClose, onSaved }: { template?: FreightTemplateItem; onClose: () => void; onSaved: () => void }) {
  const { message } = App.useApp();
  const initial: FormValues = template
    ? { name: template.name!, deliveryBy: template.deliveryBy!, chargeMode: template.chargeMode!, isDefault: template.isDefault, rules: toRows(template.rules) }
    : {
        name: "",
        deliveryBy: "PLATFORM",
        chargeMode: "BY_WEIGHT",
        isDefault: false,
        rules: [{ serviceLevel: "STANDARD", regionType: "ALL", firstUnit: "16", firstFee: "5.99", additionalUnit: "16", additionalFee: "1.00" }],
      };
  return (
    <Modal title={template ? tr("编辑运费模板 {{name}}", { name: template.name }) : tr("新建运费模板")} open onCancel={onClose} footer={null} destroyOnHidden width={900}>
      <Form<FormValues>
        layout="vertical"
        initialValues={initial}
        onFinish={async (v) => {
          const body: FreightTemplateRequest = {
            name: v.name,
            deliveryBy: v.deliveryBy,
            chargeMode: v.chargeMode,
            isDefault: !!v.isDefault,
            rules: toRules(v.rules ?? []),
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
            <Select aria-label={tr("计费方式")} style={{ width: 160 }} options={Object.entries(CHARGE_MODE_LABELS).map(([value, label]) => ({ value, label }))} />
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
                        { value: "STATE", label: tr("指定州") },
                      ]}
                    />
                  </Form.Item>
                  <Form.Item label={tr("州")} name={[f.name, "regionCodes"]}>
                    <Input aria-label={tr("州")} placeholder="AK, HI" style={{ width: 110 }} />
                  </Form.Item>
                  <Form.Item label={tr("首重/首件")} name={[f.name, "firstUnit"]} rules={[{ required: true, message: tr("必填") }]}>
                    <Input aria-label={tr("首重/首件")} style={{ width: 80 }} />
                  </Form.Item>
                  <Form.Item label={tr("首费 $")} name={[f.name, "firstFee"]}>
                    <Input aria-label={tr("首费")} style={{ width: 80 }} />
                  </Form.Item>
                  <Form.Item label={tr("续重/续件")} name={[f.name, "additionalUnit"]}>
                    <InputNumber aria-label={tr("续重/续件")} min={0} stringMode style={{ width: 80 }} />
                  </Form.Item>
                  <Form.Item label={tr("续费 $")} name={[f.name, "additionalFee"]}>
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
                <Button onClick={() => add({ serviceLevel: "STANDARD", regionType: "STATE", firstUnit: "16" })}>{tr("添加规则")}</Button>
              </div>
            </>
          )}
        </Form.List>
        <Button type="primary" htmlType="submit" style={{ marginTop: 16 }}>{tr("保存")}</Button>
      </Form>
    </Modal>
  );
}
