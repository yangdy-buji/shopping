import { useQuery, useQueryClient } from "@tanstack/react-query";
import { errorMessage } from "@yuanyuan/api-client";
import { App, Card, Checkbox, Input, Modal, Select, Space, Table, Tag, Tooltip } from "antd";
import { Button, Form } from "../../ui/async";
import { useState } from "react";
import { useSearchParams } from "react-router";
import { adminApi, type StockItem } from "../../api";
import { t } from "../../i18n";

/** 库存列表：按仓查看可售、预占、已扣减未出库、残次与安全库存；低库存筛选；设置安全库存与低库存阈值。 */
export function StockTab() {
  const { message } = App.useApp();
  const qc = useQueryClient();
  const [page, setPage] = useState(1);
  // 工作台“库存预警”卡片带 ?lowStock=1、商品编辑抽屉带 ?keyword=offerId 进来（后台验收 2026-12-18 D4）
  const [params] = useSearchParams();
  const [keyword, setKeyword] = useState<string | undefined>(params.get("keyword") ?? undefined);
  const [warehouseId, setWarehouseId] = useState<string>();
  const [lowStockOnly, setLowStockOnly] = useState(params.get("lowStock") === "1");
  const [editing, setEditing] = useState<StockItem>();
  const warehouses = useQuery({ queryKey: ["inv-warehouses"], queryFn: adminApi.warehouses });
  const stocks = useQuery({
    queryKey: ["inv-stocks", page, keyword, warehouseId, lowStockOnly],
    queryFn: () => adminApi.stocks({ page, size: 20, keyword, warehouseId, lowStockOnly: lowStockOnly || undefined }),
  });

  return (
    <>
      <Card size="small" style={{ marginBottom: 16 }}>
        <Space wrap>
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
            placeholder={t("商品 ID 或产品 ID")}
            allowClear
            defaultValue={params.get("keyword") ?? undefined}
            style={{ width: 260 }}
            onSearch={(v) => { setPage(1); setKeyword(v || undefined); }}
          />
          <Checkbox checked={lowStockOnly} onChange={(e) => { setPage(1); setLowStockOnly(e.target.checked); }}>
            {t("只看低库存")}</Checkbox>
        </Space>
      </Card>
      <Table<StockItem>
        rowKey={(r) => `${r.offerId}-${r.warehouseId}`}
        size="middle"
        sticky={{ offsetHeader: 56 }}
        scroll={{ x: 1105, y: "calc(100vh - 450px)" }}
        loading={stocks.isPending}
        dataSource={stocks.data?.items}
        pagination={{ current: page, pageSize: 20, total: stocks.data?.total, onChange: setPage, showTotal: (n) => t("共 {{n}} 条", { n }) }}
        columns={[
          { title: t("商品 ID"), dataIndex: "offerId", width: 175 },
          { title: t("商品"), ellipsis: true, minWidth: 150, render: (_, r) => r.title ?? r.sellerSku ?? t("产品 {{productId}}", { productId: r.productId }) },
          { title: t("仓库"), dataIndex: "warehouseCode", width: 100, ellipsis: true },
          { title: t("可售"), dataIndex: "available", width: 70, align: "right" },
          { title: t("预占"), dataIndex: "locked", width: 70, align: "right" },
          { title: t("待出库"), dataIndex: "committed", width: 80, align: "right", onHeaderCell: () => ({ title: t("已扣减未出库") }) },
          { title: t("残次"), dataIndex: "defective", width: 70, align: "right" },
          { title: t("安全库存"), dataIndex: "safetyStock", width: 90, align: "right" },
          { title: t("到货通知"), dataIndex: "stockAlertSubscribers", width: 90, align: "right", onHeaderCell: () => ({ title: t("到货通知订阅") }), render: (v?: number | string) => v ?? 0 },
          {
            title: t("状态"),
            width: 120,
            render: (_, r) => (
              <Space size={4} style={{ whiteSpace: "nowrap" }}>
                {r.inStock ? <Tag color="green">{t("有货")}</Tag> : <Tag>{t("无货")}</Tag>}
                {r.lowStock && (
                  <Tooltip title={t("低于阈值 {{value}}", { value: r.lowStockThreshold })}>
                    <Tag color="orange">{t("低库存")}</Tag>
                  </Tooltip>
                )}
              </Space>
            ),
          },
          { title: t("操作"), width: 90, fixed: "right", render: (_, r) => <Button size="small" type="link" onClick={() => setEditing(r)}>{t("安全库存")}</Button> },
        ]}
      />
      <Modal title={t("设置安全库存：商品 {{value}}", { value: editing?.offerId ?? "" })} open={!!editing} onCancel={() => setEditing(undefined)} footer={null} destroyOnHidden>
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
            <Form.Item label={t("安全库存")} name="safetyStock" extra={t("预留不对外售卖的件数：对外可售 = 可售 − 安全库存")} rules={[{ required: true, pattern: /^\d+$/, message: t("请输入非负整数") }]}>
              <Input addonAfter={t("件")} />
            </Form.Item>
            <Form.Item label={t("低库存阈值")} name="lowStockThreshold" extra={t("留空使用默认阈值")} rules={[{ pattern: /^\d+$/, message: t("请输入非负整数") }]}>
              <Input addonAfter={t("件")} />
            </Form.Item>
            <Button type="primary" htmlType="submit">{t("保存")}</Button>
          </Form>
        )}
      </Modal>
    </>
  );
}
