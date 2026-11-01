import { useQuery, useQueryClient } from "@tanstack/react-query";
import { ApiError, newIdempotencyKey } from "@yuanyuan/api-client";
import { App, Button, Form, Input, Modal, Select, Space, Table, Tag } from "antd";
import { useState } from "react";
import { adminApi, type AdjustmentRecord } from "../../api";
import { ADJUSTMENT_TYPES, typeLabel } from "./adjustmentTypes";

const STATUS: Record<string, { label: string; color?: string }> = {
  DRAFT: { label: "待确认", color: "blue" },
  CONFIRMED: { label: "已确认", color: "green" },
  CANCELLED: { label: "已取消" },
};

interface FormValues {
  warehouseId: string;
  type: string;
  lines: { offerId: string; quantity: string; unitCost?: string }[];
  remark?: string;
  supplierName?: string;
  poRef?: string;
  recoveryAmount?: string;
}

/** 调整单：先提交为待确认，确认后才变更库存（幂等键为打开表单时生成的 Idempotency-Key）。 */
export function AdjustmentTab() {
  const { message, modal } = App.useApp();
  const qc = useQueryClient();
  const [page, setPage] = useState(1);
  const [status, setStatus] = useState<string>();
  const [creating, setCreating] = useState<string>();
  const adjustments = useQuery({
    queryKey: ["inv-adjustments", page, status],
    queryFn: () => adminApi.adjustments({ page, size: 20, status }),
  });
  const warehouses = useQuery({ queryKey: ["inv-warehouses"], queryFn: adminApi.warehouses });
  const refresh = () => {
    qc.invalidateQueries({ queryKey: ["inv-adjustments"] });
    qc.invalidateQueries({ queryKey: ["inv-stocks"] });
    qc.invalidateQueries({ queryKey: ["inv-logs"] });
  };
  const fail = (e: unknown) => message.error(e instanceof ApiError ? e.message : "操作失败");
  const [form] = Form.useForm<FormValues>();
  const type = Form.useWatch("type", form);

  const act = (title: string, f: () => Promise<void>) =>
    modal.confirm({
      title,
      onOk: async () => {
        try {
          await f();
          refresh();
        } catch (e) {
          fail(e);
        }
      },
    });

  return (
    <>
      <Space style={{ marginBottom: 16 }}>
        <Select
          aria-label="状态"
          placeholder="全部状态"
          allowClear
          style={{ width: 160 }}
          value={status}
          onChange={(v) => { setPage(1); setStatus(v); }}
          options={Object.entries(STATUS).map(([value, s]) => ({ value, label: s.label }))}
        />
        <Button type="primary" onClick={() => setCreating(newIdempotencyKey())}>新建调整单</Button>
      </Space>
      <Table<AdjustmentRecord>
        rowKey="adjustmentNo"
        loading={adjustments.isPending}
        dataSource={adjustments.data?.items}
        pagination={{ current: page, pageSize: 20, total: adjustments.data?.total, onChange: setPage }}
        columns={[
          { title: "调整单号", dataIndex: "adjustmentNo" },
          { title: "类型", dataIndex: "type", render: (v: string) => typeLabel(v) },
          { title: "状态", dataIndex: "status", render: (v: string) => <Tag color={STATUS[v]?.color}>{STATUS[v]?.label ?? v}</Tag> },
          {
            title: "明细",
            render: (_, r) =>
              r.items?.map((i) => (
                <div key={i.offerId}>
                  offer {i.offerId}：{i.quantity}
                  {i.unitCost ? ` @ ${i.unitCost}` : ""}
                  {i.afterAvailable !== undefined && i.afterAvailable !== null ? `（可售 ${i.beforeAvailable} → ${i.afterAvailable}）` : ""}
                </div>
              )),
          },
          { title: "备注", dataIndex: "remark" },
          { title: "创建时间", dataIndex: "createdAt", render: (v: string) => (v ? new Date(v).toLocaleString("zh-CN") : "") },
          {
            title: "操作",
            render: (_, r) =>
              r.status === "DRAFT" && (
                <Space>
                  <Button size="small" type="primary" onClick={() => act(`确认调整单 ${r.adjustmentNo}？确认后立即变更库存。`, () => adminApi.confirmAdjustment(r.adjustmentNo!))}>
                    确认
                  </Button>
                  <Button size="small" onClick={() => act(`取消调整单 ${r.adjustmentNo}？`, () => adminApi.cancelAdjustment(r.adjustmentNo!))}>
                    取消
                  </Button>
                </Space>
              ),
          },
        ]}
      />
      <Modal title="新建调整单" open={!!creating} onCancel={() => setCreating(undefined)} footer={null} destroyOnHidden width={640}>
        <Form<FormValues>
          form={form}
          layout="vertical"
          initialValues={{ type: "INBOUND", lines: [{ offerId: "", quantity: "" }], warehouseId: warehouses.data?.find((w) => w.isDefault)?.warehouseId }}
          onFinish={async (v) => {
            try {
              const r = await adminApi.submitAdjustment(
                {
                  warehouseId: v.warehouseId,
                  type: v.type,
                  lines: v.lines.map((l) => ({ offerId: l.offerId, quantity: l.quantity, unitCost: v.type === "INBOUND" ? l.unitCost : undefined })),
                  remark: v.remark,
                  supplierName: v.supplierName,
                  poRef: v.poRef,
                  recoveryAmount: v.recoveryAmount,
                },
                creating!,
              );
              message.success(`已提交 ${r.adjustmentNo}，确认后生效`);
              setCreating(undefined);
              refresh();
            } catch (e) {
              fail(e);
            }
          }}
        >
          <Space wrap>
            <Form.Item label="仓库" name="warehouseId" rules={[{ required: true, message: "请选择仓库" }]}>
              <Select aria-label="调整仓库" style={{ width: 220 }} options={(warehouses.data ?? []).map((w) => ({ value: w.warehouseId!, label: `${w.code} ${w.name}` }))} />
            </Form.Item>
            <Form.Item label="类型" name="type" rules={[{ required: true }]} extra={ADJUSTMENT_TYPES.find((t) => t.value === type)?.hint}>
              <Select aria-label="调整类型" style={{ width: 200 }} options={ADJUSTMENT_TYPES.map((t) => ({ value: t.value, label: t.label }))} />
            </Form.Item>
          </Space>
          <Form.List name="lines">
            {(fields, { add, remove }) => (
              <>
                {fields.map((f, idx) => (
                  <Space key={f.key} align="baseline">
                    <Form.Item name={[f.name, "offerId"]} rules={[{ required: true, pattern: /^\d+$/, message: "offerId" }]}>
                      <Input aria-label={`offerId ${idx + 1}`} placeholder="offerId" />
                    </Form.Item>
                    <Form.Item name={[f.name, "quantity"]} rules={[{ required: true, pattern: /^-?\d+$/, message: "整数" }]}>
                      <Input aria-label={`数量 ${idx + 1}`} placeholder="数量" style={{ width: 110 }} />
                    </Form.Item>
                    {type === "INBOUND" && (
                      <Form.Item name={[f.name, "unitCost"]} rules={[{ required: true, pattern: /^\d+(\.\d{1,4})?$/, message: "单价" }]}>
                        <Input aria-label={`采购单价 ${idx + 1}`} placeholder="采购单价" style={{ width: 120 }} />
                      </Form.Item>
                    )}
                    {fields.length > 1 && <Button type="link" onClick={() => remove(f.name)}>删除</Button>}
                  </Space>
                ))}
                <Form.Item>
                  <Button onClick={() => add({ offerId: "", quantity: "" })}>添加一行</Button>
                </Form.Item>
              </>
            )}
          </Form.List>
          {type === "INBOUND" && (
            <Space wrap>
              <Form.Item label="供应商" name="supplierName"><Input /></Form.Item>
              <Form.Item label="采购单号" name="poRef"><Input /></Form.Item>
            </Space>
          )}
          {(type === "RTV" || type === "LIQUIDATE") && (
            <Form.Item label={type === "RTV" ? "索赔金额" : "回收金额"} name="recoveryAmount" rules={[{ pattern: /^\d+(\.\d{1,2})?$/, message: "金额" }]}>
              <Input />
            </Form.Item>
          )}
          <Form.Item label="备注" name="remark"><Input maxLength={255} /></Form.Item>
          <Button type="primary" htmlType="submit">提交</Button>
        </Form>
      </Modal>
    </>
  );
}
