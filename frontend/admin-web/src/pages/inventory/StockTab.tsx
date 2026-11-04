import { useQuery, useQueryClient } from "@tanstack/react-query";
import { errorMessage } from "@yuanyuan/api-client";
import { App, Button, Checkbox, Form, Input, Modal, Select, Space, Table, Tag } from "antd";
import { useState } from "react";
import { adminApi, type StockItem } from "../../api";

/** 库存列表：按仓查看可售、预占、已扣减未出库、残次与安全库存；低库存筛选；设置安全库存与低库存阈值。 */
export function StockTab() {
  const { message } = App.useApp();
  const qc = useQueryClient();
  const [page, setPage] = useState(1);
  const [keyword, setKeyword] = useState<string>();
  const [warehouseId, setWarehouseId] = useState<string>();
  const [lowStockOnly, setLowStockOnly] = useState(false);
  const [editing, setEditing] = useState<StockItem>();
  const warehouses = useQuery({ queryKey: ["inv-warehouses"], queryFn: adminApi.warehouses });
  const stocks = useQuery({
    queryKey: ["inv-stocks", page, keyword, warehouseId, lowStockOnly],
    queryFn: () => adminApi.stocks({ page, size: 20, keyword, warehouseId, lowStockOnly: lowStockOnly || undefined }),
  });

  return (
    <>
      <Space style={{ marginBottom: 16 }} wrap>
        <Select
          aria-label="仓库"
          placeholder="全部仓库"
          allowClear
          style={{ width: 200 }}
          value={warehouseId}
          onChange={(v) => { setPage(1); setWarehouseId(v); }}
          options={(warehouses.data ?? []).map((w) => ({ value: w.warehouseId!, label: `${w.code} ${w.name}` }))}
        />
        <Input.Search
          aria-label="按 offerId / productId 搜索"
          placeholder="offerId 或 productId"
          allowClear
          style={{ width: 240 }}
          onSearch={(v) => { setPage(1); setKeyword(v || undefined); }}
        />
        <Checkbox checked={lowStockOnly} onChange={(e) => { setPage(1); setLowStockOnly(e.target.checked); }}>
          只看低库存
        </Checkbox>
      </Space>
      <Table<StockItem>
        rowKey={(r) => `${r.offerId}-${r.warehouseId}`}
        loading={stocks.isPending}
        dataSource={stocks.data?.items}
        pagination={{ current: page, pageSize: 20, total: stocks.data?.total, onChange: setPage }}
        columns={[
          { title: "offerId", dataIndex: "offerId" },
          { title: "商品", render: (_, r) => r.title ?? r.sellerSku ?? `产品 ${r.productId}` },
          { title: "仓库", dataIndex: "warehouseCode" },
          { title: "可售", dataIndex: "available" },
          { title: "预占", dataIndex: "locked" },
          { title: "已扣减未出库", dataIndex: "committed" },
          { title: "残次", dataIndex: "defective" },
          { title: "安全库存", dataIndex: "safetyStock" },
          { title: "到货通知订阅", dataIndex: "stockAlertSubscribers", render: (v?: number | string) => v ?? 0 },
          {
            title: "状态",
            render: (_, r) => (
              <Space size={4}>
                {r.inStock ? <Tag color="green">有货</Tag> : <Tag>无货</Tag>}
                {r.lowStock && <Tag color="orange">低库存（&lt; {r.lowStockThreshold}）</Tag>}
              </Space>
            ),
          },
          { title: "操作", render: (_, r) => <Button size="small" onClick={() => setEditing(r)}>安全库存</Button> },
        ]}
      />
      <Modal title={`安全库存：offer ${editing?.offerId ?? ""}`} open={!!editing} onCancel={() => setEditing(undefined)} footer={null} destroyOnHidden>
        {editing && (
          <Form
            layout="vertical"
            initialValues={{ safetyStock: editing.safetyStock }}
            onFinish={async (v: { safetyStock: string; lowStockThreshold?: string }) => {
              try {
                await adminApi.setSafetyStock(editing.offerId!, {
                  warehouseId: editing.warehouseId!,
                  safetyStock: v.safetyStock,
                  lowStockThreshold: v.lowStockThreshold || undefined,
                });
                message.success("已保存");
                setEditing(undefined);
                qc.invalidateQueries({ queryKey: ["inv-stocks"] });
              } catch (e) {
                message.error(errorMessage(e, "保存失败"));
              }
            }}
          >
            <Form.Item label="安全库存" name="safetyStock" rules={[{ required: true, pattern: /^\d+$/, message: "请输入非负整数" }]}>
              <Input />
            </Form.Item>
            <Form.Item label="低库存阈值" name="lowStockThreshold" extra="留空使用默认阈值" rules={[{ pattern: /^\d+$/, message: "请输入非负整数" }]}>
              <Input />
            </Form.Item>
            <Button type="primary" htmlType="submit">保存</Button>
          </Form>
        )}
      </Modal>
    </>
  );
}
