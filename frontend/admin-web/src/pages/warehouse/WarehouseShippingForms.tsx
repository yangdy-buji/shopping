import { useQuery } from "@tanstack/react-query";
import { errorMessage } from "@yuanyuan/api-client";
import { Alert, App, Form, Input, InputNumber, Modal, Space, Table } from "antd";
import { Button } from "../../ui/async";
import { useState } from "react";
import { ChinaRegionSelect, useProvinces } from "../../ChinaRegionSelect";
import { t } from "../../i18n";
import { warehouseApi, type ShipFromSaveRequest, type WarehouseItem } from "./warehouseApi";

const notConfiguredCn = () => t("未登记发货地址：快递鸟电子面单需要寄件人姓名、手机号与省市区，打单前请先登记。");
const notConfiguredUs = () => t("未登记发货地址：打单时用仓库地址，寄件人显示为 Shipping Dept。");
const transitHint = () => t("选仓规则“就近（省份时效）”按这里的天数挑仓；不填的省份排在填了的仓之后。天数 1–30。");

/** 发货地址（同时是退货收件地址、电子面单寄件人；变更 cn-#47）。中国站按省市区选择、手机号 11 位、邮编选填；美国站两位州代码与 5 位邮编。 */
export function ShipFromForm({ warehouse, china, onClose }: { warehouse: WarehouseItem; china: boolean; onClose: () => void }) {
  const { message } = App.useApp();
  const current = useQuery({
    queryKey: ["wh-ship-from", warehouse.warehouseId],
    queryFn: () => warehouseApi.shipFrom(warehouse.warehouseId!),
  });
  if (!current.data) return null;
  const a = current.data.address;
  return (
    <Modal title={t("发货地址：{{code}}", { code: warehouse.code })} open onCancel={onClose} footer={null} destroyOnHidden width={600}>
      {!current.data.configured && <Alert type="warning" showIcon style={{ marginBottom: 16 }} message={china ? notConfiguredCn() : notConfiguredUs()} />}
      <Form<ShipFromSaveRequest>
        layout="vertical"
        initialValues={a ?? {}}
        onFinish={async (v) => {
          const body: ShipFromSaveRequest = china ? { ...v, country: "CN", state: undefined, city: undefined, district: undefined } : { ...v, country: "US", regionCode: undefined, district: undefined };
          try {
            await warehouseApi.saveShipFrom(warehouse.warehouseId!, body);
            message.success(t("已保存"));
            onClose();
          } catch (e) {
            message.error(errorMessage(e, t("保存失败")));
          }
        }}
      >
        <Space wrap>
          <Form.Item label={t("联系人")} name="name" rules={[{ required: true, message: t("请输入联系人") }]}>
            <Input style={{ width: 180 }} />
          </Form.Item>
          <Form.Item label={t("公司")} name="company">
            <Input style={{ width: 200 }} />
          </Form.Item>
          <Form.Item
            label={t("电话")}
            name="phone"
            rules={[china ? { required: true, pattern: /^1\d{10}$/, message: t("请输入 11 位手机号") } : { required: true, message: t("请输入电话") }]}
          >
            <Input style={{ width: 160 }} />
          </Form.Item>
        </Space>
        {china && (
          <Form.Item label={t("省市区")} name="regionCode" rules={[{ required: true, message: t("请选择到区县") }]}>
            <ChinaRegionSelect />
          </Form.Item>
        )}
        <Form.Item label={t("详细地址")} name="street1" rules={[{ required: true, message: t("请输入地址") }]}>
          <Input />
        </Form.Item>
        <Form.Item label={t("地址第二行")} name="street2">
          <Input />
        </Form.Item>
        {china ? (
          <Form.Item label={t("邮编（选填）")} name="zip" rules={[{ pattern: /^\d{6}$/, message: t("请输入 6 位邮编") }]}>
            <Input style={{ width: 120 }} />
          </Form.Item>
        ) : (
          <Space wrap>
            <Form.Item label={t("城市")} name="city" rules={[{ required: true, message: t("请输入城市") }]}>
              <Input />
            </Form.Item>
            <Form.Item label={t("州")} name="state" rules={[{ required: true, pattern: /^[A-Z]{2}$/, message: t("请输入两位州代码，如 CA") }]}>
              <Input style={{ width: 80 }} />
            </Form.Item>
            <Form.Item label={t("邮编")} name="zip" rules={[{ required: true, message: t("请输入邮编") }]}>
              <Input style={{ width: 100 }} />
            </Form.Item>
          </Space>
        )}
        <Button type="primary" htmlType="submit">{t("保存")}</Button>
      </Form>
    </Modal>
  );
}

/** 仓到省份时效（中国站选仓规则 NEAREST_PROVINCE，cn-#35、cn-#47）：每个省填常规时效天数，留空不保存该省。 */
export function ProvinceTransitForm({ warehouse, onClose }: { warehouse: WarehouseItem; onClose: () => void }) {
  const { message } = App.useApp();
  const provinces = useProvinces();
  const current = useQuery({
    queryKey: ["wh-province-transit", warehouse.warehouseId],
    queryFn: () => warehouseApi.provinceTransit(warehouse.warehouseId!),
  });
  const [days, setDays] = useState<Record<string, number | null>>();
  if (!current.data || !provinces.data) return null;
  const values = days ?? Object.fromEntries(current.data.map((r) => [r.provinceCode!, r.transitDays!]));
  const save = async () => {
    const rows = Object.entries(values)
      .filter(([, d]) => d !== null && d !== undefined)
      .map(([provinceCode, d]) => ({ provinceCode, transitDays: d as number }));
    try {
      await warehouseApi.replaceProvinceTransit(warehouse.warehouseId!, rows);
      message.success(t("已保存"));
      onClose();
    } catch (e) {
      message.error(errorMessage(e, t("保存失败")));
    }
  };
  return (
    <Modal title={t("省份时效：{{code}}", { code: warehouse.code })} open onCancel={onClose} footer={null} destroyOnHidden width={520}>
      <Alert type="info" showIcon style={{ marginBottom: 12 }} message={transitHint()} />
      <Table
        size="small"
        rowKey="code"
        pagination={false}
        scroll={{ y: 420 }}
        dataSource={provinces.data}
        columns={[
          { title: t("省份"), dataIndex: "name" },
          {
            title: t("时效（天）"),
            width: 160,
            render: (_, p) => {
              const code = p.code!.slice(0, 2);
              return (
                <InputNumber
                  aria-label={t("{{name}}时效", { name: p.name })}
                  min={1}
                  max={30}
                  precision={0}
                  value={values[code] ?? null}
                  onChange={(v) => setDays({ ...values, [code]: v })}
                />
              );
            },
          },
        ]}
      />
      <Button type="primary" style={{ marginTop: 12 }} onClick={save}>{t("保存")}</Button>
    </Modal>
  );
}
