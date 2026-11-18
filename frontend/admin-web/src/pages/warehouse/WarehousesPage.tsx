import { useQuery, useQueryClient } from "@tanstack/react-query";
import { errorMessage } from "@yuanyuan/api-client";
import { App, Button, Card, Checkbox, Form, Input, InputNumber, Modal, Select, Space, Table, Tag } from "antd";
import { useState } from "react";
import { formatAreas, parseAreas, warehouseApi, type WarehouseItem, type WarehouseSaveRequest } from "./warehouseApi";
import { t } from "../../i18n";

const STATUS_COLOR: Record<string, string> = { ACTIVE: "green", SUSPENDED: "orange", CLOSED: "default" };
const STATUS_LABEL: Record<string, string> = { ACTIVE: t("启用"), SUSPENDED: t("暂停"), CLOSED: t("关闭") };
const CAPABILITIES = ["FOOD", "HAZMAT", "OVERSIZE", "TEMPERATURE_CONTROLLED"];

type Editing = { mode: "create" } | { mode: "edit"; id: string };

/** 仓库管理（管理后台 #6）：仓库主数据、配送区域、启停用。默认仓不可停用；配送区域整体替换。 */
export function WarehousesPage() {
  const { message, modal } = App.useApp();
  const qc = useQueryClient();
  const [editing, setEditing] = useState<Editing>();
  const [areasOf, setAreasOf] = useState<WarehouseItem>();
  const list = useQuery({ queryKey: ["wh-list"], queryFn: warehouseApi.list });
  const refresh = () => qc.invalidateQueries({ queryKey: ["wh-list"] });
  const fail = (e: unknown) => void message.error(errorMessage(e, t("操作失败")));

  const toggle = (w: WarehouseItem) => {
    const next = w.status === "ACTIVE" ? "SUSPENDED" : "ACTIVE";
    modal.confirm({
      title: t("{{value}}仓库 {{code}}？", { value: next === "ACTIVE" ? t("启用") : t("暂停"), code: w.code }),
      content: next === "ACTIVE" ? undefined : t("暂停后该仓不参与选仓，已有分配不受影响。"),
      onOk: async () => {
        try {
          await warehouseApi.changeStatus(w.warehouseId!, next);
          message.success(t("已更新"));
          refresh();
        } catch (e) {
          fail(e);
        }
      },
    });
  };

  return (
    <Card title={t("仓库管理")} extra={<Button type="primary" onClick={() => setEditing({ mode: "create" })}>{t("新建仓库")}</Button>}>
      <Table<WarehouseItem>
        rowKey="warehouseId"
        loading={list.isPending}
        dataSource={list.data}
        pagination={false}
        columns={[
          { title: t("编码"), dataIndex: "code" },
          { title: t("名称"), dataIndex: "name" },
          { title: t("运营方"), dataIndex: "operatorType", render: (v: string) => (v === "SELLER" ? t("商家自管") : t("平台")) },
          { title: t("地址"), render: (_, w) => `${w.city}, ${w.state} ${w.postalCode}` },
          { title: t("截单 / 备货"), render: (_, w) => t("{{value}}（{{timezone}}）/ {{handlingDays}} 天", { value: w.cutoffTime ?? "", timezone: w.timezone, handlingDays: w.handlingDays }) },
          { title: t("优先级"), dataIndex: "priority" },
          {
            title: t("状态"),
            render: (_, w) => (
              <Space size={4}>
                <Tag color={STATUS_COLOR[w.status ?? ""]}>{STATUS_LABEL[w.status ?? ""] ?? w.status}</Tag>
                {w.isDefault && <Tag color="blue">{t("默认仓")}</Tag>}
              </Space>
            ),
          },
          {
            title: t("操作"),
            render: (_, w) => (
              <Space>
                <Button size="small" onClick={() => setEditing({ mode: "edit", id: w.warehouseId! })}>{t("编辑")}</Button>
                <Button size="small" onClick={() => setAreasOf(w)}>{t("配送区域")}</Button>
                <Button size="small" disabled={w.isDefault} onClick={() => toggle(w)}>
                  {w.status === "ACTIVE" ? t("暂停") : t("启用")}
                </Button>
              </Space>
            ),
          },
        ]}
      />
      {editing && (
        <WarehouseForm
          editing={editing}
          onClose={() => setEditing(undefined)}
          onSaved={() => {
            setEditing(undefined);
            refresh();
          }}
        />
      )}
      {areasOf && <AreasForm warehouse={areasOf} onClose={() => setAreasOf(undefined)} />}
    </Card>
  );
}

type FormValues = Omit<WarehouseSaveRequest, "version" | "handlingDays" | "priority"> & {
  handlingDays?: number;
  priority?: number;
};

function WarehouseForm({ editing, onClose, onSaved }: { editing: Editing; onClose: () => void; onSaved: () => void }) {
  const { message } = App.useApp();
  const detail = useQuery({
    queryKey: ["wh-detail", editing.mode === "edit" ? editing.id : ""],
    queryFn: () => warehouseApi.detail((editing as { id: string }).id),
    enabled: editing.mode === "edit",
  });
  const [form] = Form.useForm<FormValues>();
  if (editing.mode === "edit" && !detail.data) return null;
  const d = detail.data;
  const initial: Partial<FormValues> = d
    ? {
        code: d.code,
        name: d.name,
        type: d.type,
        operatorType: d.operatorType,
        line1: d.line1,
        line2: d.line2,
        city: d.city,
        state: d.state,
        postalCode: d.postalCode,
        timezone: d.timezone,
        cutoffTime: d.cutoffTime?.slice(0, 5),
        handlingDays: d.handlingDays,
        capabilities: d.capabilities,
        priority: d.priority,
        isDefault: d.isDefault,
      }
    : { type: "SELF_OPERATED", operatorType: "PLATFORM", timezone: "America/Los_Angeles", cutoffTime: "14:00", handlingDays: 1, priority: 100 };

  return (
    <Modal title={editing.mode === "create" ? t("新建仓库") : t("编辑仓库 {{code}}", { code: d?.code })} open onCancel={onClose} footer={null} destroyOnHidden width={640}>
      <Form<FormValues>
        form={form}
        layout="vertical"
        initialValues={initial}
        onValuesChange={(changed: Partial<FormValues>) => {
          // 供应商虚拟仓（供应链 S1）：缺省优先级 500，选仓平手时排在自营仓之后；运营方只能是平台
          if (changed.type === "SUPPLIER") {
            if (form.getFieldValue("priority") === 100) form.setFieldsValue({ priority: 500 });
            form.setFieldsValue({ operatorType: "PLATFORM", isDefault: false });
          }
        }}
        onFinish={async (v) => {
          const body: WarehouseSaveRequest = { ...v, isDefault: !!v.isDefault, version: d?.version };
          try {
            if (editing.mode === "create") await warehouseApi.create(body);
            else await warehouseApi.update(editing.id, body);
            message.success(t("已保存"));
            onSaved();
          } catch (e) {
            message.error(errorMessage(e, t("保存失败")));
          }
        }}
      >
        <Space wrap>
          <Form.Item label={t("编码")} name="code" rules={[{ required: true, message: t("请输入编码") }]}>
            <Input disabled={editing.mode === "edit"} />
          </Form.Item>
          <Form.Item label={t("名称")} name="name" rules={[{ required: true, message: t("请输入名称") }]}>
            <Input />
          </Form.Item>
        </Space>
        <Space wrap>
          <Form.Item label={t("类型")} name="type">
            <Select
              aria-label={t("类型")}
              style={{ width: 160 }}
              options={[
                { value: "SELF_OPERATED", label: t("自营仓") },
                { value: "THIRD_PARTY", label: t("第三方仓") },
                { value: "SELLER_SITE", label: t("商家自有 / 直发点") },
                { value: "SUPPLIER", label: t("供应商虚拟仓") },
              ]}
            />
          </Form.Item>
          <Form.Item label={t("运营方")} name="operatorType">
            <Select
              aria-label={t("运营方")}
              style={{ width: 160 }}
              options={[
                { value: "PLATFORM", label: t("平台配送") },
                { value: "SELLER", label: t("商家配送") },
              ]}
            />
          </Form.Item>
        </Space>
        <Form.Item label={t("地址")} name="line1" rules={[{ required: true, message: t("请输入地址") }]}>
          <Input />
        </Form.Item>
        <Space wrap>
          <Form.Item label={t("城市")} name="city" rules={[{ required: true, message: t("请输入城市") }]}>
            <Input />
          </Form.Item>
          <Form.Item label={t("州")} name="state" rules={[{ required: true, pattern: /^[A-Za-z]{2}$/, message: t("两位州代码") }]}>
            <Input style={{ width: 80 }} />
          </Form.Item>
          <Form.Item label={t("邮编")} name="postalCode" rules={[{ required: true, pattern: /^\d{5}$/, message: t("5 位邮编") }]}>
            <Input style={{ width: 100 }} />
          </Form.Item>
        </Space>
        <Space wrap>
          <Form.Item label={t("时区")} name="timezone" rules={[{ required: true, message: t("请输入时区") }]}>
            <Input style={{ width: 200 }} />
          </Form.Item>
          <Form.Item label={t("截单时间")} name="cutoffTime" rules={[{ required: true, pattern: /^\d{2}:\d{2}$/, message: "HH:mm" }]}>
            <Input style={{ width: 90 }} />
          </Form.Item>
          <Form.Item label={t("备货天数")} name="handlingDays">
            <InputNumber aria-label={t("备货天数")} min={0} max={30} />
          </Form.Item>
          <Form.Item label={t("优先级")} name="priority" extra={t("越小越优先")}>
            <InputNumber aria-label={t("优先级")} min={0} />
          </Form.Item>
        </Space>
        <Form.Item label={t("能力")} name="capabilities">
          <Checkbox.Group options={CAPABILITIES} />
        </Form.Item>
        <Form.Item name="isDefault" valuePropName="checked">
          <Checkbox>{t("设为该运营方的默认仓")}</Checkbox>
        </Form.Item>
        <Button type="primary" htmlType="submit">{t("保存")}</Button>
      </Form>
    </Modal>
  );
}

function AreasForm({ warehouse, onClose }: { warehouse: WarehouseItem; onClose: () => void }) {
  const { message } = App.useApp();
  const detail = useQuery({ queryKey: ["wh-detail", warehouse.warehouseId], queryFn: () => warehouseApi.detail(warehouse.warehouseId!) });
  if (!detail.data) return null;
  return (
    <Modal title={t("配送区域：{{code}}", { code: warehouse.code })} open onCancel={onClose} footer={null} destroyOnHidden>
      <Form<{ areas: string }>
        layout="vertical"
        initialValues={{ areas: formatAreas(detail.data.serviceAreas) }}
        onFinish={async (v) => {
          try {
            await warehouseApi.replaceAreas(warehouse.warehouseId!, parseAreas(v.areas ?? ""));
            message.success(t("已保存"));
            onClose();
          } catch (e) {
            message.error(errorMessage(e, t("保存失败")));
          }
        }}
      >
        <Form.Item
          label={t("区域")}
          name="areas"
          extra={t("逗号分隔：州代码（CA）、邮编前 3 位（941）或 5 位邮编；前加 ! 表示排除。留空表示全国配送。")}
        >
          <Input.TextArea rows={3} />
        </Form.Item>
        <Button type="primary" htmlType="submit">{t("保存")}</Button>
      </Form>
    </Modal>
  );
}
