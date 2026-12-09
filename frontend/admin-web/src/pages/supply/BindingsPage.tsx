import { useQuery, useQueryClient } from "@tanstack/react-query";
import { errorMessage } from "@yuanyuan/api-client";
import { Alert, App, Button, Card, Form, Input, InputNumber, Modal, Popconfirm, Select, Space, Table, Tag, Typography } from "antd";
import { useState } from "react";
import { FeatureOffNotice } from "../../featureFlags";
import { t } from "../../i18n";
import { type Binding, supplyApi, useSupplyPerms } from "./supplyApi";

/**
 * 供应链 / 商品绑定（平台 SPI 计划 S8 步骤 3）：平台商品（offer）↔ 货源变体、平台 1 件 = 货源几件、优先级、虚拟仓、可售上限。写入只经供应链的绑定接口；
 * 停用不删除（历史采购单仍引用），同一 offer + 供应商 + 变体再绑定即修改并重新启用。
 */
export function BindingsPage() {
  const { message } = App.useApp();
  const qc = useQueryClient();
  const { canManage } = useSupplyPerms();
  const [supplierId, setSupplierId] = useState<string>();
  const [offerId, setOfferId] = useState("");
  const [creating, setCreating] = useState(false);
  const [busy, setBusy] = useState(false);
  const [form] = Form.useForm();
  const formSupplier = Form.useWatch("supplierId", form) as string | undefined;
  const suppliers = useQuery({ queryKey: ["supply-suppliers"], queryFn: supplyApi.suppliers });
  const list = useQuery({ meta: { silentError: true }, queryKey: ["supply-bindings", supplierId, offerId], queryFn: () => supplyApi.bindings({ supplierId, offerId: offerId || undefined }) });
  const sources = useQuery({
    queryKey: ["supply-sources-of", formSupplier],
    queryFn: () => supplyApi.sourceProducts({ supplierId: formSupplier }),
    enabled: creating && !!formSupplier,
  });
  const warehouses = useQuery({ queryKey: ["supply-warehouses"], queryFn: supplyApi.supplierWarehouses, enabled: creating });
  const supplierOptions = (suppliers.data ?? []).map((s) => ({ value: s.supplierId!, label: s.name }));
  const variantOptions = (sources.data ?? []).flatMap((p) =>
    (p.variants ?? []).map((v) => ({ value: v.sourceVariantId!, label: `${p.title} · ${v.extVariantId}` })),
  );
  const refresh = () => qc.invalidateQueries({ queryKey: ["supply-bindings"] });

  const submit = async () => {
    const v = await form.validateFields();
    setBusy(true);
    try {
      await supplyApi.bind({
        offerId: v.offerId,
        productId: v.productId,
        supplierId: v.supplierId,
        sourceVariantId: v.sourceVariantId,
        packQty: v.packQty,
        priority: v.priority,
        warehouseId: v.warehouseId,
        stockCap: v.stockCap ? String(v.stockCap) : undefined,
      });
      message.success(t("已保存"));
      setCreating(false);
      void refresh();
    } catch (e) {
      message.error(errorMessage(e, t("保存失败")));
    } finally {
      setBusy(false);
    }
  };

  const unbind = async (b: Binding) => {
    try {
      await supplyApi.unbind(b);
      message.success(t("已停用"));
      void refresh();
    } catch (e) {
      message.error(errorMessage(e, t("操作失败")));
    }
  };

  return (
    <Card
      title={t("商品绑定")}
      extra={
        canManage && (
          <Button
            type="primary"
            onClick={() => {
              form.resetFields();
              setCreating(true);
            }}
          >
            {t("新建绑定")}
          </Button>
        )
      }
    >
      <FeatureOffNotice
        type="info"
        items={[
          { flags: ["supply.enabled"], message: t("供应链未开启（开关 supply.enabled）：绑定可以先维护，开启前不会按绑定向供应商下单") },
          { flags: ["inventory.supplier-warehouse"], message: t("供应商虚拟仓未开启（开关 inventory.supplier-warehouse）：绑定可以先维护，但虚拟仓可售数不会同步") },
        ]}
      />
      <Space style={{ marginBottom: 16 }} size={16} wrap>
        <Select allowClear placeholder={t("全部供应商")} style={{ width: 200 }} value={supplierId} onChange={setSupplierId} options={supplierOptions} />
        <Input.Search allowClear placeholder={t("按商品 ID 查")} style={{ width: 200 }} onSearch={(v) => setOfferId(v.trim())} />
      </Space>
      {list.error && <Alert type="error" showIcon message={errorMessage(list.error, t("加载失败"))} />}
      <Table<Binding>
        size="middle"
        sticky={{ offsetHeader: 56 }}
        scroll={{ x: "max-content", y: "calc(100vh - 324px)" }}
        rowKey="bindingId"
        loading={list.isPending}
        dataSource={list.data ?? []}
        columns={[
          { title: t("商品 ID"), dataIndex: "offerId", render: (v: string) => <code>{v}</code> },
          { title: t("供应商"), dataIndex: "supplierId", render: (v: string) => supplierOptions.find((o) => o.value === v)?.label ?? v },
          { title: t("货源变体"), dataIndex: "extVariantId", render: (v: string) => <code>{v}</code> },
          { title: t("每件货源数"), dataIndex: "packQty" },
          { title: t("优先级"), dataIndex: "priority" },
          { title: t("虚拟仓"), dataIndex: "warehouseId" },
          { title: t("可售上限"), dataIndex: "stockCap", render: (v?: string) => v ?? "-" },
          { title: t("状态"), dataIndex: "active", render: (v: boolean) => (v ? <Tag color="green">{t("启用")}</Tag> : <Tag>{t("停用")}</Tag>) },
          {
            title: t("操作"),
            key: "op",
            render: (_: unknown, b) =>
              canManage &&
              b.active && (
                <Popconfirm title={t("停用后该货源不再参与路由，确定停用？")} onConfirm={() => unbind(b)}>
                  <Button type="link" size="small" danger>
                    {t("停用")}
                  </Button>
                </Popconfirm>
              ),
          },
        ]}
      />
      <Modal open={creating} title={t("新建绑定")} okText={t("保存")} cancelText={t("取消")} confirmLoading={busy} onOk={submit} onCancel={() => setCreating(false)} destroyOnHidden>
        <Typography.Paragraph type="secondary">{t("虚拟仓须是该供应商登记的虚拟仓；同一商品可绑定多个货源，优先级小的先用。")}</Typography.Paragraph>
        <Form form={form} layout="vertical" preserve={false} initialValues={{ packQty: 1, priority: 1 }}>
          <Space>
            <Form.Item label={t("商品 ID")} name="offerId" rules={[{ required: true, pattern: /^\d+$/, message: t("请填写数字 id") }]}>
              <Input />
            </Form.Item>
            <Form.Item label={t("产品 ID")} name="productId" rules={[{ required: true, pattern: /^\d+$/, message: t("请填写数字 id") }]}>
              <Input />
            </Form.Item>
          </Space>
          <Form.Item label={t("供应商")} name="supplierId" rules={[{ required: true, message: t("请选择供应商") }]}>
            <Select options={supplierOptions} />
          </Form.Item>
          <Form.Item label={t("货源变体")} name="sourceVariantId" rules={[{ required: true, message: t("请选择货源变体") }]}>
            <Select loading={sources.isFetching} options={variantOptions} showSearch optionFilterProp="label" />
          </Form.Item>
          <Form.Item label={t("虚拟仓")} name="warehouseId" rules={[{ required: true, message: t("请选择虚拟仓") }]}>
            <Select loading={warehouses.isPending} options={(warehouses.data ?? []).map((w) => ({ value: w.warehouseId, label: `${w.name}（${w.code}）` }))} />
          </Form.Item>
          <Space>
            <Form.Item label={t("每件货源数")} name="packQty">
              <InputNumber min={1} max={1000} />
            </Form.Item>
            <Form.Item label={t("优先级")} name="priority">
              <InputNumber min={0} max={100} />
            </Form.Item>
            <Form.Item label={t("可售上限")} name="stockCap">
              <InputNumber min={0} />
            </Form.Item>
          </Space>
        </Form>
      </Modal>
    </Card>
  );
}
