import { useQuery, useQueryClient } from "@tanstack/react-query";
import { ApiError } from "@yuanyuan/api-client";
import { App, Button, Card, Checkbox, Form, Input, InputNumber, Modal, Select, Space, Table, Tag } from "antd";
import { useState } from "react";
import { formatAreas, parseAreas, warehouseApi, type WarehouseItem, type WarehouseSaveRequest } from "./warehouseApi";

const STATUS_COLOR: Record<string, string> = { ACTIVE: "green", SUSPENDED: "orange", CLOSED: "default" };
const STATUS_LABEL: Record<string, string> = { ACTIVE: "启用", SUSPENDED: "暂停", CLOSED: "关闭" };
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
  const fail = (e: unknown) => message.error(e instanceof ApiError ? e.message : "操作失败");

  const toggle = (w: WarehouseItem) => {
    const next = w.status === "ACTIVE" ? "SUSPENDED" : "ACTIVE";
    modal.confirm({
      title: `${next === "ACTIVE" ? "启用" : "暂停"}仓库 ${w.code}？`,
      content: next === "ACTIVE" ? undefined : "暂停后该仓不参与选仓，已有分配不受影响。",
      onOk: async () => {
        try {
          await warehouseApi.changeStatus(w.warehouseId!, next);
          message.success("已更新");
          refresh();
        } catch (e) {
          fail(e);
        }
      },
    });
  };

  return (
    <Card title="仓库管理" extra={<Button type="primary" onClick={() => setEditing({ mode: "create" })}>新建仓库</Button>}>
      <Table<WarehouseItem>
        rowKey="warehouseId"
        loading={list.isPending}
        dataSource={list.data}
        pagination={false}
        columns={[
          { title: "编码", dataIndex: "code" },
          { title: "名称", dataIndex: "name" },
          { title: "运营方", dataIndex: "operatorType", render: (v: string) => (v === "SELLER" ? "商家自管" : "平台") },
          { title: "地址", render: (_, w) => `${w.city}, ${w.state} ${w.postalCode}` },
          { title: "截单 / 备货", render: (_, w) => `${w.cutoffTime ?? ""}（${w.timezone}）/ ${w.handlingDays} 天` },
          { title: "优先级", dataIndex: "priority" },
          {
            title: "状态",
            render: (_, w) => (
              <Space size={4}>
                <Tag color={STATUS_COLOR[w.status ?? ""]}>{STATUS_LABEL[w.status ?? ""] ?? w.status}</Tag>
                {w.isDefault && <Tag color="blue">默认仓</Tag>}
              </Space>
            ),
          },
          {
            title: "操作",
            render: (_, w) => (
              <Space>
                <Button size="small" onClick={() => setEditing({ mode: "edit", id: w.warehouseId! })}>编辑</Button>
                <Button size="small" onClick={() => setAreasOf(w)}>配送区域</Button>
                <Button size="small" disabled={w.isDefault} onClick={() => toggle(w)}>
                  {w.status === "ACTIVE" ? "暂停" : "启用"}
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
    <Modal title={editing.mode === "create" ? "新建仓库" : `编辑仓库 ${d?.code}`} open onCancel={onClose} footer={null} destroyOnHidden width={640}>
      <Form<FormValues>
        layout="vertical"
        initialValues={initial}
        onFinish={async (v) => {
          const body: WarehouseSaveRequest = { ...v, isDefault: !!v.isDefault, version: d?.version };
          try {
            if (editing.mode === "create") await warehouseApi.create(body);
            else await warehouseApi.update(editing.id, body);
            message.success("已保存");
            onSaved();
          } catch (e) {
            message.error(e instanceof ApiError ? e.message : "保存失败");
          }
        }}
      >
        <Space wrap>
          <Form.Item label="编码" name="code" rules={[{ required: true, message: "请输入编码" }]}>
            <Input disabled={editing.mode === "edit"} />
          </Form.Item>
          <Form.Item label="名称" name="name" rules={[{ required: true, message: "请输入名称" }]}>
            <Input />
          </Form.Item>
        </Space>
        <Space wrap>
          <Form.Item label="类型" name="type">
            <Select
              aria-label="类型"
              style={{ width: 160 }}
              options={[
                { value: "SELF_OPERATED", label: "自营仓" },
                { value: "THIRD_PARTY", label: "第三方仓" },
                { value: "SELLER_SITE", label: "商家自有 / 直发点" },
              ]}
            />
          </Form.Item>
          <Form.Item label="运营方" name="operatorType">
            <Select
              aria-label="运营方"
              style={{ width: 160 }}
              options={[
                { value: "PLATFORM", label: "平台配送" },
                { value: "SELLER", label: "商家配送" },
              ]}
            />
          </Form.Item>
        </Space>
        <Form.Item label="地址" name="line1" rules={[{ required: true, message: "请输入地址" }]}>
          <Input />
        </Form.Item>
        <Space wrap>
          <Form.Item label="城市" name="city" rules={[{ required: true, message: "请输入城市" }]}>
            <Input />
          </Form.Item>
          <Form.Item label="州" name="state" rules={[{ required: true, pattern: /^[A-Za-z]{2}$/, message: "两位州代码" }]}>
            <Input style={{ width: 80 }} />
          </Form.Item>
          <Form.Item label="邮编" name="postalCode" rules={[{ required: true, pattern: /^\d{5}$/, message: "5 位邮编" }]}>
            <Input style={{ width: 100 }} />
          </Form.Item>
        </Space>
        <Space wrap>
          <Form.Item label="时区" name="timezone" rules={[{ required: true, message: "请输入时区" }]}>
            <Input style={{ width: 200 }} />
          </Form.Item>
          <Form.Item label="截单时间" name="cutoffTime" rules={[{ required: true, pattern: /^\d{2}:\d{2}$/, message: "HH:mm" }]}>
            <Input style={{ width: 90 }} />
          </Form.Item>
          <Form.Item label="备货天数" name="handlingDays">
            <InputNumber aria-label="备货天数" min={0} max={30} />
          </Form.Item>
          <Form.Item label="优先级" name="priority" extra="越小越优先">
            <InputNumber aria-label="优先级" min={0} />
          </Form.Item>
        </Space>
        <Form.Item label="能力" name="capabilities">
          <Checkbox.Group options={CAPABILITIES} />
        </Form.Item>
        <Form.Item name="isDefault" valuePropName="checked">
          <Checkbox>设为该运营方的默认仓</Checkbox>
        </Form.Item>
        <Button type="primary" htmlType="submit">保存</Button>
      </Form>
    </Modal>
  );
}

function AreasForm({ warehouse, onClose }: { warehouse: WarehouseItem; onClose: () => void }) {
  const { message } = App.useApp();
  const detail = useQuery({ queryKey: ["wh-detail", warehouse.warehouseId], queryFn: () => warehouseApi.detail(warehouse.warehouseId!) });
  if (!detail.data) return null;
  return (
    <Modal title={`配送区域：${warehouse.code}`} open onCancel={onClose} footer={null} destroyOnHidden>
      <Form<{ areas: string }>
        layout="vertical"
        initialValues={{ areas: formatAreas(detail.data.serviceAreas) }}
        onFinish={async (v) => {
          try {
            await warehouseApi.replaceAreas(warehouse.warehouseId!, parseAreas(v.areas ?? ""));
            message.success("已保存");
            onClose();
          } catch (e) {
            message.error(e instanceof ApiError ? e.message : "保存失败");
          }
        }}
      >
        <Form.Item
          label="区域"
          name="areas"
          extra="逗号分隔：州代码（CA）、邮编前 3 位（941）或 5 位邮编；前加 ! 表示排除。留空表示全国配送。"
        >
          <Input.TextArea rows={3} />
        </Form.Item>
        <Button type="primary" htmlType="submit">保存</Button>
      </Form>
    </Modal>
  );
}
