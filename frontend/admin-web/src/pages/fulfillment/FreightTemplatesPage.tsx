import { useQuery, useQueryClient } from "@tanstack/react-query";
import { ApiError } from "@yuanyuan/api-client";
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

function describeRule(r: FreightRuleItem): string {
  const region = r.regionType === "ALL" ? "其他地区" : (r.regionCodes ?? []).join("/");
  if (r.undeliverable) return `${SERVICE_LEVEL_LABELS[r.serviceLevel!] ?? r.serviceLevel} · ${region}：不配送`;
  const extra = Number(r.additionalFee?.amount ?? 0) > 0 ? `，每续 ${r.additionalUnit} 加 $${r.additionalFee?.amount}` : "";
  return `${SERVICE_LEVEL_LABELS[r.serviceLevel!] ?? r.serviceLevel} · ${region}：首 ${r.firstUnit} $${r.firstFee?.amount}${extra}`;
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
      title: `停用运费模板「${t.name}」？`,
      content: "引用该模板的商品将改用默认模板计算运费。",
      onOk: async () => {
        try {
          await freightApi.disable(t.templateId!);
          message.success("已停用");
          refresh();
        } catch (e) {
          message.error(e instanceof ApiError ? e.message : "停用失败");
        }
      },
    });

  return (
    <Card title="运费模板" extra={<Button type="primary" onClick={() => setEditing("new")}>新建模板</Button>}>
      <Table<FreightTemplateItem>
        rowKey="templateId"
        loading={list.isPending}
        dataSource={list.data}
        pagination={false}
        columns={[
          { title: "名称", dataIndex: "name" },
          { title: "配送方", dataIndex: "deliveryBy", render: (v: string) => DELIVERY_BY_LABELS[v] ?? v },
          { title: "计费方式", dataIndex: "chargeMode", render: (v: string) => CHARGE_MODE_LABELS[v] ?? v },
          {
            title: "规则",
            render: (_, t) => (
              <ul style={{ margin: 0, paddingLeft: 16 }}>
                {[...(t.rules ?? [])]
                  .sort((a, b) => (a.priority ?? 0) - (b.priority ?? 0))
                  .map((r, i) => (
                    <li key={i}>{describeRule(r)}</li>
                  ))}
              </ul>
            ),
          },
          {
            title: "状态",
            render: (_, t) => (
              <Space size={4}>
                {t.status === "ACTIVE" ? <Tag color="green">启用</Tag> : <Tag>停用</Tag>}
                {t.isDefault && <Tag color="blue">默认</Tag>}
              </Space>
            ),
          },
          {
            title: "操作",
            render: (_, t) =>
              t.status === "ACTIVE" ? (
                <Space>
                  <Button size="small" onClick={() => setEditing(t)}>编辑</Button>
                  <Button size="small" disabled={t.isDefault} onClick={() => disable(t)}>停用</Button>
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
    <Modal title={template ? `编辑运费模板 ${template.name}` : "新建运费模板"} open onCancel={onClose} footer={null} destroyOnHidden width={900}>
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
            message.success("已保存");
            onSaved();
          } catch (e) {
            message.error(e instanceof ApiError ? e.message : "保存失败");
          }
        }}
      >
        <Space wrap>
          <Form.Item label="名称" name="name" rules={[{ required: true, message: "请输入名称" }]}>
            <Input style={{ width: 240 }} />
          </Form.Item>
          <Form.Item label="配送方" name="deliveryBy">
            <Select aria-label="配送方" style={{ width: 140 }} options={Object.entries(DELIVERY_BY_LABELS).map(([value, label]) => ({ value, label }))} />
          </Form.Item>
          <Form.Item label="计费方式" name="chargeMode">
            <Select aria-label="计费方式" style={{ width: 160 }} options={Object.entries(CHARGE_MODE_LABELS).map(([value, label]) => ({ value, label }))} />
          </Form.Item>
          <Form.Item label=" " name="isDefault" valuePropName="checked">
            <Checkbox>设为默认模板</Checkbox>
          </Form.Item>
        </Space>
        <Form.List name="rules">
          {(fields, { add, remove }) => (
            <>
              {fields.map((f) => (
                <Space key={f.key} wrap align="end">
                  <Form.Item label="服务级别" name={[f.name, "serviceLevel"]}>
                    <Select aria-label="服务级别" style={{ width: 100 }} options={Object.entries(SERVICE_LEVEL_LABELS).map(([value, label]) => ({ value, label }))} />
                  </Form.Item>
                  <Form.Item label="区域" name={[f.name, "regionType"]}>
                    <Select
                      aria-label="区域"
                      style={{ width: 110 }}
                      options={[
                        { value: "ALL", label: "其他地区" },
                        { value: "STATE", label: "指定州" },
                      ]}
                    />
                  </Form.Item>
                  <Form.Item label="州" name={[f.name, "regionCodes"]}>
                    <Input aria-label="州" placeholder="AK, HI" style={{ width: 110 }} />
                  </Form.Item>
                  <Form.Item label="首重/首件" name={[f.name, "firstUnit"]} rules={[{ required: true, message: "必填" }]}>
                    <Input aria-label="首重/首件" style={{ width: 80 }} />
                  </Form.Item>
                  <Form.Item label="首费 $" name={[f.name, "firstFee"]}>
                    <Input aria-label="首费" style={{ width: 80 }} />
                  </Form.Item>
                  <Form.Item label="续重/续件" name={[f.name, "additionalUnit"]}>
                    <InputNumber aria-label="续重/续件" min={0} stringMode style={{ width: 80 }} />
                  </Form.Item>
                  <Form.Item label="续费 $" name={[f.name, "additionalFee"]}>
                    <Input aria-label="续费" style={{ width: 80 }} />
                  </Form.Item>
                  <Form.Item name={[f.name, "undeliverable"]} valuePropName="checked">
                    <Checkbox>不配送</Checkbox>
                  </Form.Item>
                  <Form.Item>
                    <Button onClick={() => remove(f.name)}>删除</Button>
                  </Form.Item>
                </Space>
              ))}
              <div>
                <Button onClick={() => add({ serviceLevel: "STANDARD", regionType: "STATE", firstUnit: "16" })}>添加规则</Button>
              </div>
            </>
          )}
        </Form.List>
        <Button type="primary" htmlType="submit" style={{ marginTop: 16 }}>保存</Button>
      </Form>
    </Modal>
  );
}
