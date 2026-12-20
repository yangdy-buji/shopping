import { currencySymbol, useChinaSite } from "../../site";
import { useQuery, useQueryClient } from "@tanstack/react-query";
import { errorMessage, newIdempotencyKey } from "@yuanyuan/api-client";
import { App, Button, Card, Col, Form, Input, Modal, Row, Select, Space, Table, Tag } from "antd";
import { useState } from "react";
import { adminApi, type AdjustmentRecord } from "../../api";
import { ADJUSTMENT_TYPES, typeLabel } from "./adjustmentTypes";
import { t as tr } from "../../i18n";
import { formatSiteTime } from "../../siteTime";

const STATUS: Record<string, { label: string; color?: string }> = {
  DRAFT: { label: tr("待确认"), color: "blue" },
  CONFIRMED: { label: tr("已确认"), color: "green" },
  CANCELLED: { label: tr("已取消") },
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
  const sym = currencySymbol(useChinaSite());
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
  const fail = (e: unknown) => void message.error(errorMessage(e, tr("操作失败")));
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
      <Card size="small" style={{ marginBottom: 16 }}>
        <Space style={{ width: "100%", justifyContent: "space-between" }}>
          <Select
            aria-label={tr("状态")}
            placeholder={tr("全部状态")}
            allowClear
            style={{ width: 200 }}
            value={status}
            onChange={(v) => { setPage(1); setStatus(v); }}
            options={Object.entries(STATUS).map(([value, s]) => ({ value, label: s.label }))}
          />
          <Button type="primary" onClick={() => setCreating(newIdempotencyKey())}>{tr("新建调整单")}</Button>
        </Space>
      </Card>
      <Table<AdjustmentRecord>
        rowKey="adjustmentNo"
        size="middle"
        sticky={{ offsetHeader: 56 }}
        scroll={{ x: 1150, y: "calc(100vh - 450px)" }}
        loading={adjustments.isPending}
        dataSource={adjustments.data?.items}
        pagination={{ current: page, pageSize: 20, total: adjustments.data?.total, onChange: setPage, showTotal: (n) => tr("共 {{n}} 条", { n }) }}
        columns={[
          { title: tr("调整单号"), dataIndex: "adjustmentNo", width: 190 },
          { title: tr("类型"), dataIndex: "type", width: 120, render: (v: string) => typeLabel(v) },
          { title: tr("状态"), dataIndex: "status", width: 90, render: (v: string) => <Tag color={STATUS[v]?.color}>{STATUS[v]?.label ?? v}</Tag> },
          {
            title: tr("明细"),
            render: (_, r) =>
              r.items?.map((i) => (
                <div key={i.offerId}>
                  {tr("商品 {{id}}", { id: i.offerId })}：{i.quantity}
                  {i.unitCost ? ` @ ${i.unitCost}` : ""}
                  {i.afterAvailable !== undefined && i.afterAvailable !== null ? tr("（可售 {{beforeAvailable}} → {{afterAvailable}}）", { beforeAvailable: i.beforeAvailable, afterAvailable: i.afterAvailable }) : ""}
                </div>
              )),
          },
          { title: tr("备注"), dataIndex: "remark", width: 160, ellipsis: true },
          { title: tr("创建时间"), dataIndex: "createdAt", width: 170, render: (v: string) => (v ? formatSiteTime(v) : "") },
          {
            title: tr("操作"),
            width: 120,
            fixed: "right",
            render: (_, r) =>
              r.status === "DRAFT" && (
                <Space size={0}>
                  <Button size="small" type="link" onClick={() => act(tr("确认调整单 {{adjustmentNo}}？确认后立即变更库存。", { adjustmentNo: r.adjustmentNo }), () => adminApi.confirmAdjustment(r.adjustmentNo!))}>
                    {tr("确认")}</Button>
                  <Button size="small" type="link" danger onClick={() => act(tr("取消调整单 {{adjustmentNo}}？", { adjustmentNo: r.adjustmentNo }), () => adminApi.cancelAdjustment(r.adjustmentNo!))}>
                    {tr("取消")}</Button>
                </Space>
              ),
          },
        ]}
      />
      <Modal title={tr("新建调整单")} open={!!creating} onCancel={() => setCreating(undefined)} footer={null} destroyOnHidden width={640}>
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
              message.success(tr("已提交 {{adjustmentNo}}，确认后生效", { adjustmentNo: r.adjustmentNo }));
              setCreating(undefined);
              refresh();
            } catch (e) {
              fail(e);
            }
          }}
        >
          <Row gutter={16}>
            <Col span={12}>
              <Form.Item label={tr("仓库")} name="warehouseId" rules={[{ required: true, message: tr("请选择仓库") }]}>
                <Select aria-label={tr("调整仓库")} options={(warehouses.data ?? []).map((w) => ({ value: w.warehouseId!, label: `${w.code} ${w.name}` }))} />
              </Form.Item>
            </Col>
            <Col span={12}>
              <Form.Item label={tr("类型")} name="type" rules={[{ required: true }]} extra={ADJUSTMENT_TYPES.find((t) => t.value === type)?.hint}>
                <Select aria-label={tr("调整类型")} options={ADJUSTMENT_TYPES.map((t) => ({ value: t.value, label: t.label }))} />
              </Form.Item>
            </Col>
          </Row>
          <Form.List name="lines">
            {(fields, { add, remove }) => (
              <>
                {fields.map((f, idx) => (
                  <Space key={f.key} align="baseline">
                    <Form.Item name={[f.name, "offerId"]} rules={[{ required: true, pattern: /^\d+$/, message: tr("请输入商品 ID（数字）") }]}>
                      <Input aria-label={`offerId ${idx + 1}`} placeholder={tr("商品 ID")} style={{ width: 200 }} />
                    </Form.Item>
                    <Form.Item name={[f.name, "quantity"]} rules={[{ required: true, pattern: /^-?\d+$/, message: tr("请输入整数") }]}>
                      <Input aria-label={tr("数量 {{value}}", { value: idx + 1 })} placeholder={tr("数量")} addonAfter={tr("件")} style={{ width: 140 }} />
                    </Form.Item>
                    {type === "INBOUND" && (
                      <Form.Item name={[f.name, "unitCost"]} rules={[{ required: true, pattern: /^\d+(\.\d{1,4})?$/, message: tr("请输入单价，最多 4 位小数") }]}>
                        <Input aria-label={tr("采购单价 {{value}}", { value: idx + 1 })} placeholder={tr("采购单价")} addonBefore={sym} style={{ width: 150 }} />
                      </Form.Item>
                    )}
                    {fields.length > 1 && <Button type="link" onClick={() => remove(f.name)}>{tr("删除")}</Button>}
                  </Space>
                ))}
                <Form.Item>
                  <Button onClick={() => add({ offerId: "", quantity: "" })}>{tr("添加一行")}</Button>
                </Form.Item>
              </>
            )}
          </Form.List>
          {type === "INBOUND" && (
            <Space wrap>
              <Form.Item label={tr("供应商")} name="supplierName"><Input style={{ width: 240 }} /></Form.Item>
              <Form.Item label={tr("采购单号")} name="poRef"><Input style={{ width: 240 }} /></Form.Item>
            </Space>
          )}
          {(type === "RTV" || type === "LIQUIDATE") && (
            <Form.Item label={type === "RTV" ? tr("索赔金额") : tr("回收金额")} name="recoveryAmount" rules={[{ pattern: /^\d+(\.\d{1,2})?$/, message: tr("请输入金额，最多 2 位小数") }]}>
              <Input addonBefore={sym} style={{ width: 200 }} />
            </Form.Item>
          )}
          <Form.Item label={tr("备注")} name="remark"><Input maxLength={255} /></Form.Item>
          <Button type="primary" htmlType="submit">{tr("提交")}</Button>
        </Form>
      </Modal>
    </>
  );
}
