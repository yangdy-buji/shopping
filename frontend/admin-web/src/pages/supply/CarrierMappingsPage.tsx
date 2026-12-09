import { useQuery, useQueryClient } from "@tanstack/react-query";
import { errorMessage } from "@yuanyuan/api-client";
import { Alert, App, Card, Form, Input, Select, Space, Switch, Table, Tag, Typography } from "antd";
import { Button, Modal } from "../../ui/async";
import { useState } from "react";
import { FeatureOffNotice } from "../../featureFlags";
import { t } from "../../i18n";
import { type CarrierMapping, supplyApi, useSupplyPerms } from "./supplyApi";

/**
 * 供应链 / 承运商映射（平台 SPI 计划 S8 步骤 6）：供应商写的承运商名称 → 平台承运商编码（来自履约的承运商字典，保存时后端再校验）。
 * 映射不上的运单会开「承运商未映射」工单、直发单不推进发货；停用即关闭开关。
 */
export function CarrierMappingsPage() {
  const { message } = App.useApp();
  const qc = useQueryClient();
  const { canManage } = useSupplyPerms();
  const [supplierId, setSupplierId] = useState<string>();
  const [editing, setEditing] = useState<Partial<CarrierMapping> | null>(null);
  const [form] = Form.useForm();
  const suppliers = useQuery({ queryKey: ["supply-suppliers"], queryFn: supplyApi.suppliers });
  const carriers = useQuery({ queryKey: ["supply-platform-carriers"], queryFn: supplyApi.platformCarriers });
  const list = useQuery({ meta: { silentError: true }, queryKey: ["supply-carrier-mappings", supplierId], queryFn: () => supplyApi.carrierMappings(supplierId!), enabled: !!supplierId });
  const refresh = () => qc.invalidateQueries({ queryKey: ["supply-carrier-mappings"] });

  const save = async (body: { extCarrierName: string; carrierCode: string; active: boolean }) => {
    try {
      await supplyApi.saveCarrierMapping({ supplierId: supplierId!, ...body });
      message.success(t("已保存"));
      setEditing(null);
      void refresh();
    } catch (e) {
      message.error(errorMessage(e, t("保存失败")));
    }
  };

  return (
    <Card
      title={t("承运商映射")}
      extra={
        canManage &&
        supplierId && (
          <Button
            type="primary"
            onClick={() => {
              form.resetFields();
              setEditing({ active: true });
            }}
          >
            {t("新增映射")}
          </Button>
        )
      }
    >
      <FeatureOffNotice
        type="info"
        items={[
          { flags: ["supply.enabled"], message: t("供应链未开启（开关 supply.enabled）：映射可以先维护，开启前不会处理供应商回传的运单") },
        ]}
      />
      <Typography.Paragraph type="secondary">{t("名称按去首尾空白、小写匹配；人工供应商录运单时直接选平台承运商，不需要映射。")}</Typography.Paragraph>
      <Select
        placeholder={t("选择供应商")}
        style={{ width: 240, marginBottom: 12 }}
        value={supplierId}
        onChange={setSupplierId}
        options={(suppliers.data ?? []).map((s) => ({ value: s.supplierId!, label: s.name }))}
      />
      {list.error && <Alert type="error" showIcon message={errorMessage(list.error, t("加载失败"))} />}
      <Table<CarrierMapping>
        size="middle"
        sticky={{ offsetHeader: 56 }}
        scroll={{ x: "max-content", y: "calc(100vh - 314px)" }}
        rowKey="id"
        loading={list.isFetching}
        dataSource={list.data ?? []}
        columns={[
          { title: t("供应商写的名称"), dataIndex: "extCarrierName", render: (v: string) => <code>{v}</code> },
          { title: t("平台承运商"), dataIndex: "carrierCode", render: (v: string) => carriers.data?.find((c) => c.carrierCode === v)?.name ?? v },
          { title: t("状态"), dataIndex: "active", render: (v: boolean) => (v ? <Tag color="green">{t("启用")}</Tag> : <Tag>{t("停用")}</Tag>) },
          {
            title: t("操作"),
            key: "op",
            render: (_: unknown, m) =>
              canManage && (
                <Space>
                  <Button
                    size="small"
                    onClick={() => {
                      form.setFieldsValue(m);
                      setEditing(m);
                    }}
                  >
                    {t("编辑")}
                  </Button>
                  <Button size="small" onClick={() => save({ extCarrierName: m.extCarrierName!, carrierCode: m.carrierCode!, active: !m.active })}>
                    {m.active ? t("停用") : t("启用")}
                  </Button>
                </Space>
              ),
          },
        ]}
      />
      <Modal
        open={editing !== null}
        title={editing?.id ? t("编辑映射") : t("新增映射")}
        okText={t("保存")}
        cancelText={t("取消")}
        onOk={async () => save(await form.validateFields())}
        onCancel={() => setEditing(null)}
        destroyOnHidden
      >
        <Form form={form} layout="vertical" preserve={false} initialValues={{ active: true }}>
          <Form.Item label={t("供应商写的名称")} name="extCarrierName" rules={[{ required: true, message: t("请填写名称") }]}>
            <Input disabled={!!editing?.id} />
          </Form.Item>
          <Form.Item label={t("平台承运商")} name="carrierCode" rules={[{ required: true, message: t("请选择承运商") }]}>
            <Select loading={carriers.isPending} options={(carriers.data ?? []).map((c) => ({ value: c.carrierCode, label: c.name }))} />
          </Form.Item>
          <Form.Item label={t("启用")} name="active" valuePropName="checked">
            <Switch />
          </Form.Item>
        </Form>
      </Modal>
    </Card>
  );
}
