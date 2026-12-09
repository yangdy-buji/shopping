import { useQuery, useQueryClient } from "@tanstack/react-query";
import { errorMessage } from "@yuanyuan/api-client";
import { Alert, App, Card, Checkbox, Form, Input, InputNumber, Modal, Select, Space, Table, Tag, Typography } from "antd";
import { Button } from "../../ui/async";
import { useState } from "react";
import { label } from "../../dict";
import { FeatureOffNotice } from "../../featureFlags";
import { t } from "../../i18n";
import {
  type Connection,
  FULFILLMENT_MODE,
  HEALTH,
  PAYMENT_MODE,
  SUPPLIER_STATUS,
  type Supplier,
  supplyApi,
  time,
  useSupplyPerms,
} from "./supplyApi";

type Dialog =
  | { kind: "supplier"; supplier?: Supplier }
  | { kind: "connection"; supplier: Supplier; connection?: Connection }
  | null;

const opts = (d: Record<string, string>) => Object.entries(d).map(([value, l]) => ({ value, label: l }));

/** 某供应商的连接（展开行）：健康、引用名、限流；维护权限可新建（下拉只列部署配置里未被占用的连接）、修改与启停。 */
function Connections({ supplier, canManage, onEdit }: { supplier: Supplier; canManage: boolean; onEdit: (c?: Connection) => void }) {
  const { message } = App.useApp();
  const qc = useQueryClient();
  const q = useQuery({ queryKey: ["supply-connections", supplier.supplierId], queryFn: () => supplyApi.connections(supplier.supplierId!) });
  const toggle = async (c: Connection) => {
    try {
      await supplyApi.connectionStatus(supplier.supplierId!, c.id!, c.status === "ACTIVE" ? "DISABLED" : "ACTIVE");
      message.success(t("已保存"));
      void qc.invalidateQueries({ queryKey: ["supply-connections", supplier.supplierId] });
    } catch (e) {
      message.error(errorMessage(e, t("操作失败")));
    }
  };
  return (
    <Space direction="vertical" style={{ width: "100%" }}>
      {canManage && (
        <Button size="small" onClick={() => onEdit()}>
          {t("新建连接")}
        </Button>
      )}
      <Table<Connection>
        size="small"
        rowKey="id"
        loading={q.isPending}
        dataSource={q.data ?? []}
        pagination={false}
        columns={[
          { title: t("连接"), dataIndex: "connectionId", render: (v: string) => <code>{v}</code> },
          { title: t("环境"), dataIndex: "environment" },
          { title: t("状态"), dataIndex: "status", render: (v: string) => label(SUPPLIER_STATUS, v) },
          { title: t("健康"), dataIndex: "healthStatus", render: (v: string) => <Tag color={v === "UP" ? "green" : v === "UNKNOWN" ? "default" : "red"}>{label(HEALTH, v)}</Tag> },
          { title: t("凭证引用"), dataIndex: "credentialRef", render: (v?: string) => v ?? "-" },
          { title: t("Webhook 密钥引用"), dataIndex: "webhookSecretRef", render: (v?: string) => v ?? "-" },
          { title: t("最近错误"), dataIndex: "lastError", render: (v?: string) => v ?? "-" },
          {
            title: t("操作"),
            key: "op",
            render: (_: unknown, c) =>
              canManage && (
                <Space>
                  <Button size="small" onClick={() => onEdit(c)}>
                    {t("编辑")}
                  </Button>
                  <Button size="small" onClick={() => toggle(c)}>
                    {c.status === "ACTIVE" ? t("停用") : t("启用")}
                  </Button>
                </Space>
              ),
          },
        ]}
      />
    </Space>
  );
}

/**
 * 供应链 / 供应商与连接（平台 SPI 计划 S8 步骤 1，supply:read 只读，supply:manage 维护）：供应商列表、新建（可一键建虚拟仓）、编辑与启停；
 * 展开看连接。连接只填 Secrets Manager 里的引用名，页面不显示也不接收明文密钥。
 */
export function SuppliersPage() {
  const { message } = App.useApp();
  const qc = useQueryClient();
  const { canManage } = useSupplyPerms();
  const [dialog, setDialog] = useState<Dialog>(null);
  const [busy, setBusy] = useState(false);
  const [form] = Form.useForm();
  const suppliers = useQuery({ meta: { silentError: true }, queryKey: ["supply-suppliers"], queryFn: supplyApi.suppliers });
  const warehouses = useQuery({ queryKey: ["supply-warehouses"], queryFn: supplyApi.supplierWarehouses, enabled: dialog?.kind === "supplier" });
  const conn = dialog?.kind === "connection" ? dialog : null;
  const available = useQuery({
    queryKey: ["supply-available-connections", conn?.supplier.supplierId],
    queryFn: () => supplyApi.availableConnections(conn!.supplier.supplierId!),
    enabled: !!conn && !conn.connection,
  });
  const [newWarehouse, setNewWarehouse] = useState(false);

  const open = (d: Dialog) => {
    form.resetFields();
    setNewWarehouse(false);
    if (d?.kind === "supplier" && d.supplier) form.setFieldsValue({ ...d.supplier });
    if (d?.kind === "connection" && d.connection) form.setFieldsValue({ ...d.connection });
    setDialog(d);
  };

  const done = (msg: string) => {
    message.success(msg);
    setDialog(null);
    void qc.invalidateQueries({ queryKey: ["supply-suppliers"] });
    void qc.invalidateQueries({ queryKey: ["supply-connections"] });
  };

  const submit = async () => {
    if (!dialog) return;
    const v = await form.validateFields();
    setBusy(true);
    try {
      if (dialog.kind === "supplier" && dialog.supplier) {
        await supplyApi.updateSupplier(dialog.supplier.supplierId!, {
          name: v.name,
          fulfillmentModes: v.fulfillmentModes,
          paymentMode: v.paymentMode,
          defaultShipFrom: v.defaultShipFrom,
          warehouseId: v.warehouseId,
          slaDays: v.slaDays,
          version: dialog.supplier.version!,
        });
      } else if (dialog.kind === "supplier") {
        await supplyApi.createSupplier({
          code: v.code,
          name: v.name,
          providerCode: v.providerCode,
          fulfillmentModes: v.fulfillmentModes,
          paymentMode: v.paymentMode,
          defaultShipFrom: v.defaultShipFrom,
          slaDays: v.slaDays,
          warehouseId: newWarehouse ? undefined : v.warehouseId,
          virtualWarehouse: newWarehouse ? { line1: v.line1, city: v.city, state: v.state, postalCode: v.postalCode } : undefined,
        });
      } else if (dialog.connection) {
        await supplyApi.updateConnection(dialog.supplier.supplierId!, dialog.connection.id!, {
          credentialRef: v.credentialRef,
          webhookSecretRef: v.webhookSecretRef,
          qpsLimit: v.qpsLimit ?? undefined,
          dailyBudget: v.dailyBudget ?? undefined,
          version: dialog.connection.version!,
        });
      } else {
        await supplyApi.createConnection(dialog.supplier.supplierId!, {
          connectionId: v.connectionId,
          credentialRef: v.credentialRef,
          webhookSecretRef: v.webhookSecretRef,
        });
      }
      done(t("已保存"));
    } catch (e) {
      message.error(errorMessage(e, t("保存失败")));
    } finally {
      setBusy(false);
    }
  };

  const toggle = async (s: Supplier) => {
    try {
      await supplyApi.supplierStatus(s.supplierId!, s.status === "ACTIVE" ? "SUSPENDED" : "ACTIVE");
      done(t("已保存"));
    } catch (e) {
      message.error(errorMessage(e, t("操作失败")));
    }
  };

  const editing = dialog?.kind === "supplier" && !!dialog.supplier;
  return (
    <Card
      title={t("供应商与连接")}
      extra={
        canManage && (
          <Button type="primary" onClick={() => open({ kind: "supplier" })}>
            {t("新建供应商")}
          </Button>
        )
      }
    >
      <FeatureOffNotice
        type="info"
        items={[
          { flags: ["supply.enabled"], message: t("供应链未开启（开关 supply.enabled）：可以先维护供应商与连接，开启前不会向供应商下单，也不处理供应商推送") },
        ]}
      />
      <Typography.Paragraph type="secondary">
        {t("一个供应商对应一个账号；连接取自部署配置里登记的连接，凭证只填引用名。停用的供应商不参与路由。")}
      </Typography.Paragraph>
      {suppliers.error && <Alert type="error" showIcon message={errorMessage(suppliers.error, t("加载失败"))} />}
      <Table<Supplier>
        size="middle"
        sticky={{ offsetHeader: 56 }}
        scroll={{ x: "max-content", y: "calc(100vh - 384px)" }}
        rowKey="supplierId"
        loading={suppliers.isPending}
        dataSource={suppliers.data ?? []}
        expandable={{
          expandedRowRender: (s) => <Connections supplier={s} canManage={canManage} onEdit={(c) => open({ kind: "connection", supplier: s, connection: c })} />,
        }}
        columns={[
          { title: t("编码"), dataIndex: "code", render: (v: string) => <code>{v}</code> },
          { title: t("名称"), dataIndex: "name" },
          { title: t("提供方"), dataIndex: "providerCode" },
          { title: t("履约方式"), dataIndex: "fulfillmentModes", render: (v: string[] = []) => v.map((m) => label(FULFILLMENT_MODE, m)).join("、") },
          { title: t("付款方式"), dataIndex: "paymentMode", render: (v: string) => label(PAYMENT_MODE, v) },
          { title: t("虚拟仓"), dataIndex: "warehouseId", render: (v?: string) => v ?? "-" },
          { title: t("发货天数"), dataIndex: "slaDays" },
          { title: t("状态"), dataIndex: "status", render: (v: string) => <Tag color={v === "ACTIVE" ? "green" : "default"}>{label(SUPPLIER_STATUS, v)}</Tag> },
          { title: t("更新时间"), dataIndex: "updatedAt", render: time },
          {
            title: t("操作"),
            key: "op",
            render: (_: unknown, s) =>
              canManage && (
                <Space>
                  <Button size="small" onClick={() => open({ kind: "supplier", supplier: s })}>
                    {t("编辑")}
                  </Button>
                  <Button size="small" onClick={() => toggle(s)}>
                    {s.status === "ACTIVE" ? t("停用") : t("启用")}
                  </Button>
                </Space>
              ),
          },
        ]}
      />
      <Modal
        open={dialog !== null}
        title={dialog?.kind === "connection" ? (dialog.connection ? t("编辑连接") : t("新建连接")) : editing ? t("编辑供应商") : t("新建供应商")}
        okText={t("保存")}
        cancelText={t("取消")}
        confirmLoading={busy}
        onOk={submit}
        onCancel={() => setDialog(null)}
        destroyOnHidden
      >
        <Form form={form} layout="vertical" preserve={false}>
          {dialog?.kind === "supplier" && (
            <>
              <Form.Item label={t("编码")} name="code" rules={[{ required: !editing, message: t("请填写编码") }]}>
                <Input disabled={editing} />
              </Form.Item>
              <Form.Item label={t("名称")} name="name" rules={[{ required: true, message: t("请填写名称") }]}>
                <Input />
              </Form.Item>
              <Form.Item label={t("提供方")} name="providerCode" initialValue="manual" rules={[{ required: !editing, message: t("请填写提供方") }]}>
                <Input disabled={editing} />
              </Form.Item>
              <Form.Item label={t("履约方式")} name="fulfillmentModes" initialValue={["DROPSHIP_TO_CONSUMER"]} rules={[{ required: true, message: t("请选择履约方式") }]}>
                <Select mode="multiple" options={opts(FULFILLMENT_MODE)} />
              </Form.Item>
              <Form.Item label={t("付款方式")} name="paymentMode" initialValue="OFFLINE" rules={[{ required: true, message: t("请选择付款方式") }]}>
                <Select options={opts(PAYMENT_MODE)} />
              </Form.Item>
              <Form.Item label={t("默认发货地")} name="defaultShipFrom" initialValue="US">
                <Input />
              </Form.Item>
              <Form.Item label={t("承诺发货天数")} name="slaDays" initialValue={2} rules={[{ required: true, message: t("请填写发货天数") }]}>
                <InputNumber min={0} max={30} />
              </Form.Item>
              {!editing && (
                <Checkbox checked={newWarehouse} onChange={(e) => setNewWarehouse(e.target.checked)} style={{ marginBottom: 12 }}>
                  {t("同时新建虚拟仓")}
                </Checkbox>
              )}
              {newWarehouse ? (
                <>
                  <Form.Item label={t("发货地址")} name="line1" rules={[{ required: true, message: t("请填写地址") }]}>
                    <Input />
                  </Form.Item>
                  <Space>
                    <Form.Item label={t("城市")} name="city" rules={[{ required: true, message: t("请填写城市") }]}>
                      <Input />
                    </Form.Item>
                    <Form.Item label={t("州")} name="state" rules={[{ required: true, pattern: /^[A-Za-z]{2}$/, message: t("两位州代码") }]}>
                      <Input style={{ width: 80 }} />
                    </Form.Item>
                    <Form.Item label={t("邮编")} name="postalCode" rules={[{ required: true, pattern: /^\d{5}$/, message: t("5 位邮编") }]}>
                      <Input style={{ width: 100 }} />
                    </Form.Item>
                  </Space>
                </>
              ) : (
                <Form.Item label={t("虚拟仓")} name="warehouseId">
                  <Select
                    allowClear
                    loading={warehouses.isPending}
                    options={(warehouses.data ?? []).map((w) => ({ value: w.warehouseId, label: `${w.name}（${w.code}）` }))}
                  />
                </Form.Item>
              )}
            </>
          )}
          {dialog?.kind === "connection" && (
            <>
              <Form.Item label={t("连接")} name="connectionId" rules={[{ required: !dialog.connection, message: t("请选择连接") }]}>
                {dialog.connection ? (
                  <Input disabled />
                ) : (
                  <Select loading={available.isPending} options={(available.data ?? []).map((c) => ({ value: c, label: c }))} notFoundContent={t("部署配置里没有可用的连接")} />
                )}
              </Form.Item>
              <Form.Item label={t("凭证引用（Secrets Manager 名）")} name="credentialRef">
                <Input placeholder="prod/supply/cj/api-key" />
              </Form.Item>
              <Form.Item label={t("Webhook 密钥引用")} name="webhookSecretRef">
                <Input />
              </Form.Item>
              {dialog.connection && (
                <Space>
                  <Form.Item label={t("每秒调用上限")} name="qpsLimit">
                    <InputNumber min={1} max={10000} />
                  </Form.Item>
                  <Form.Item label={t("每日调用预算")} name="dailyBudget">
                    <InputNumber min={0} />
                  </Form.Item>
                </Space>
              )}
            </>
          )}
        </Form>
      </Modal>
    </Card>
  );
}
