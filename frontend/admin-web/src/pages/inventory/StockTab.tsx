import { useQuery, useQueryClient } from "@tanstack/react-query";
import { errorMessage } from "@yuanyuan/api-client";
import { App, Button, Checkbox, Form, Input, Modal, Select, Space, Table, Tag } from "antd";
import { useState } from "react";
import { adminApi, type StockItem } from "../../api";
import { t } from "../../i18n";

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
          aria-label={t("仓库")}
          placeholder={t("全部仓库")}
          allowClear
          style={{ width: 200 }}
          value={warehouseId}
          onChange={(v) => { setPage(1); setWarehouseId(v); }}
          options={(warehouses.data ?? []).map((w) => ({ value: w.warehouseId!, label: `${w.code} ${w.name}` }))}
        />
        <Input.Search
          aria-label={t("按 offerId / productId 搜索")}
          placeholder={t("offerId 或 productId")}
          allowClear
          style={{ width: 240 }}
          onSearch={(v) => { setPage(1); setKeyword(v || undefined); }}
        />
        <Checkbox checked={lowStockOnly} onChange={(e) => { setPage(1); setLowStockOnly(e.target.checked); }}>
          {t("只看低库存")}</Checkbox>
      </Space>
      <Table<StockItem>
        rowKey={(r) => `${r.offerId}-${r.warehouseId}`}
        loading={stocks.isPending}
        dataSource={stocks.data?.items}
        pagination={{ current: page, pageSize: 20, total: stocks.data?.total, onChange: setPage }}
        columns={[
          { title: "offerId", dataIndex: "offerId" },
          { title: t("商品"), render: (_, r) => r.title ?? r.sellerSku ?? t("产品 {{productId}}", { productId: r.productId }) },
          { title: t("仓库"), dataIndex: "warehouseCode" },
          { title: t("可售"), dataIndex: "available" },
          { title: t("预占"), dataIndex: "locked" },
          { title: t("已扣减未出库"), dataIndex: "committed" },
          { title: t("残次"), dataIndex: "defective" },
          { title: t("安全库存"), dataIndex: "safetyStock" },
          { title: t("到货通知订阅"), dataIndex: "stockAlertSubscribers", render: (v?: number | string) => v ?? 0 },
          {
            title: t("状态"),
            render: (_, r) => (
              <Space size={4}>
                {r.inStock ? <Tag color="green">{t("有货")}</Tag> : <Tag>{t("无货")}</Tag>}
                {r.lowStock && <Tag color="orange">{t("低库存（<")}{" "}{r.lowStockThreshold}）</Tag>}
              </Space>
            ),
          },
          { title: t("操作"), render: (_, r) => <Button size="small" onClick={() => setEditing(r)}>{t("安全库存")}</Button> },
        ]}
      />
      <Modal title={t("安全库存：offer {{value}}", { value: editing?.offerId ?? "" })} open={!!editing} onCancel={() => setEditing(undefined)} footer={null} destroyOnHidden>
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
                message.success(t("已保存"));
                setEditing(undefined);
                qc.invalidateQueries({ queryKey: ["inv-stocks"] });
              } catch (e) {
                message.error(errorMessage(e, t("保存失败")));
              }
            }}
          >
            <Form.Item label={t("安全库存")} name="safetyStock" rules={[{ required: true, pattern: /^\d+$/, message: t("请输入非负整数") }]}>
              <Input />
            </Form.Item>
            <Form.Item label={t("低库存阈值")} name="lowStockThreshold" extra={t("留空使用默认阈值")} rules={[{ pattern: /^\d+$/, message: t("请输入非负整数") }]}>
              <Input />
            </Form.Item>
            <Button type="primary" htmlType="submit">{t("保存")}</Button>
          </Form>
        )}
      </Modal>
    </>
  );
}
