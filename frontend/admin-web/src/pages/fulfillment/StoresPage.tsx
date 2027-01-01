import { useQuery, useQueryClient } from "@tanstack/react-query";
import { errorMessage } from "@yuanyuan/api-client";
import { Alert, App, Button, Card, Divider, Form, Input, InputNumber, Modal, Select, Space, Switch, Table, Tag } from "antd";
import type { Dayjs } from "dayjs";
import { useState } from "react";
import { storeApi, type StoreItem, type StorePhoto, type StoreSaveRequest } from "./virtualApi";
import { t } from "../../i18n";
import { ChinaRegionSelect } from "../../ChinaRegionSelect";
import { useBusinessZone, useChinaSite } from "../../site";
import { ClosedDatesField, toClosedDates, toHoursRows, toStoreHours, WeeklyHoursField, type HoursRow } from "./StoreHoursFields";
import { StoreInstantFields, toInstant, toInstantForm, type InstantForm } from "./StoreInstantFields";
import { parseLocation, StorePlaceFields } from "./StorePlaceFields";

/** 表单值：地址等基本字段，加上摊平的自提设置（中国站，cn-#144）。 */
interface StoreForm extends Omit<StoreSaveRequest, "pickup" | "instant" | "version">, InstantForm {
  pickupEnabled?: boolean;
  selfServiceEnabled?: boolean;
  warehouseId?: string;
  prepMinutes?: number | null;
  cutoffTime?: string;
  readyTime?: string;
  note?: string;
  businessRows?: HoursRow[];
  staffedRows?: HoursRow[];
  closedDates?: Dayjs[];
  location?: string;
  photos?: StorePhoto[];
}

const toForm = (s: StoreItem): StoreForm => ({
  ...s,
  pickupEnabled: s.pickup?.enabled,
  selfServiceEnabled: s.pickup?.selfServiceEnabled,
  warehouseId: s.pickup?.warehouseId,
  prepMinutes: s.pickup?.prepMinutes,
  cutoffTime: s.pickup?.cutoffTime,
  readyTime: s.pickup?.readyTime,
  note: s.pickup?.note,
  businessRows: toHoursRows(s.pickup?.businessHours),
  staffedRows: toHoursRows(s.pickup?.staffedHours),
  closedDates: toClosedDates(s.pickup?.businessHours),
  location: s.pickup?.longitude && s.pickup.latitude ? `${s.pickup.longitude},${s.pickup.latitude}` : undefined,
  photos: s.pickup?.photos,
  ...toInstantForm(s.instant),
});

const toRequest = (v: StoreForm, china: boolean): StoreSaveRequest => {
  const base = { name: v.name, address: v.address, zip: v.zip, timezone: v.timezone, status: v.status };
  if (!china) return { ...base, city: v.city, state: v.state };
  return {
    ...base,
    regionCode: v.regionCode,
    phone: v.phone,
    pickup: {
      enabled: !!v.pickupEnabled,
      selfServiceEnabled: !!v.pickupEnabled && !!v.selfServiceEnabled,
      warehouseId: v.warehouseId,
      businessHours: toStoreHours(v.businessRows, v.closedDates),
      staffedHours: toStoreHours(v.staffedRows),
      prepMinutes: v.prepMinutes ?? undefined,
      cutoffTime: v.cutoffTime || undefined,
      readyTime: v.readyTime || undefined,
      note: v.note,
      ...parseLocation(v.location),
      photos: (v.photos ?? []).map((p) => ({ key: p.key })),
    },
    instant: toInstant(v),
  };
};

/** 门店管理（服务券适用门店，迭代 5 切片 5A；中国站另设到店自提 cn-#144、同城即时配送 cn-#170）：新建、修改（version 乐观锁）、启用 / 停用。 */
export function StoresPage() {
  const { message } = App.useApp();
  const qc = useQueryClient();
  const stores = useQuery({ queryKey: ["stores"], queryFn: storeApi.list });
  const [editing, setEditing] = useState<StoreItem | "new" | null>(null);
  const [form] = Form.useForm<StoreForm>();
  const zone = useBusinessZone();
  const china = useChinaSite();
  const warehouses = useQuery({ queryKey: ["store-warehouses"], queryFn: storeApi.pickupWarehouses, enabled: china && editing !== null });
  const pickupEnabled = Form.useWatch("pickupEnabled", form);
  const instantEnabled = Form.useWatch("instantEnabled", form);
  const fromStore = !!pickupEnabled || !!instantEnabled;

  const open = (s: StoreItem | "new") => {
    form.resetFields();
    setEditing(s);
    form.setFieldsValue(
      s === "new"
        ? { name: "", address: "", city: "", state: "", zip: "", timezone: zone, status: "ACTIVE", ...toInstantForm(undefined) }
        : toForm(s),
    );
  };

  const save = async () => {
    await form.validateFields();
    // 关掉自提或即时配送时相关字段不显示，但已填的值保留，再开通不用重填
    const v = form.getFieldsValue(true) as StoreForm;
    try {
      if (editing === "new") {
        await storeApi.create(toRequest(v, china));
      } else if (editing) {
        await storeApi.update(editing.id ?? "", { ...toRequest(v, china), version: editing.version });
      }
      message.success(t("已保存"));
      setEditing(null);
      await qc.invalidateQueries({ queryKey: ["stores"] });
    } catch (e) {
      message.error(errorMessage(e, t("保存失败")));
    }
  };

  return (
    <Card
      title={t("门店管理")}
      extra={
        <Button type="primary" onClick={() => open("new")}>
          {t("新建门店")}</Button>
      }
    >
      <Table<StoreItem>
        rowKey="id"
        size="small"
        loading={stores.isLoading}
        dataSource={stores.data ?? []}
        pagination={false}
        columns={[
          { title: "ID", dataIndex: "id" },
          { title: t("名称"), dataIndex: "name" },
          { title: t("地址"), render: (_, s) => (china ? `${s.state ?? ""}${s.city === s.state ? "" : (s.city ?? "")}${s.district ?? ""}${s.address ?? ""}` : `${s.address}, ${s.city}, ${s.state} ${s.zip}`) },
          ...(china
            ? [
                {
                  title: t("到店自提"),
                  render: (_: unknown, s: StoreItem) =>
                    !s.pickup?.enabled ? <Tag>{t("未开通")}</Tag> : <Tag color="green">{s.pickup.selfServiceEnabled ? t("店员 + 自助") : t("店员核销")}</Tag>,
                },
                {
                  title: t("即时配送"),
                  render: (_: unknown, s: StoreItem) => (s.instant?.enabled ? <Tag color="green">{t("已开通")}</Tag> : <Tag>{t("未开通")}</Tag>),
                },
              ]
            : []),
          { title: t("时区"), dataIndex: "timezone" },
          {
            title: t("状态"),
            dataIndex: "status",
            render: (v: string) => (v === "ACTIVE" ? <Tag color="green">{t("启用")}</Tag> : <Tag>{t("停用")}</Tag>),
          },
          {
            title: t("操作"),
            width: 80,
            render: (_, s) => (
              <Button type="link" size="small" onClick={() => open(s)}>
                {t("编辑")}</Button>
            ),
          },
        ]}
      />
      <Modal width={china ? 720 : undefined} open={editing !== null} title={editing === "new" ? t("新建门店") : t("编辑门店")} onOk={save} onCancel={() => setEditing(null)}>
        <Form form={form} layout="vertical">
          <Form.Item name="name" label={t("名称")} rules={[{ required: true, max: 128 }]}>
            <Input aria-label={t("名称")} />
          </Form.Item>
          <Form.Item name="address" label={t("街道地址")} rules={[{ required: true, max: 255 }]}>
            <Input aria-label={t("街道地址")} />
          </Form.Item>
          {china ? (
            <>
              <Form.Item name="regionCode" label={t("省市区")} rules={[{ required: true, message: t("请选择到区县") }]}>
                <ChinaRegionSelect key={editing === "new" || editing === null ? "new" : editing.id} />
              </Form.Item>
              <Form.Item name="phone" label={t("门店电话")} rules={[{ required: fromStore, message: t("请输入电话") }, { max: 32 }]}>
                <Input aria-label={t("门店电话")} />
              </Form.Item>
            </>
          ) : (
            <>
          <Form.Item name="city" label={t("城市")} rules={[{ required: true }]}>
            <Input aria-label={t("城市")} />
          </Form.Item>
          <Form.Item name="state" label={t("州（两位字母）")} rules={[{ required: true, pattern: /^[A-Za-z]{2}$/ }]}>
            <Input aria-label={t("州")} maxLength={2} />
          </Form.Item>
          <Form.Item name="zip" label={t("邮编")} rules={[{ required: true }]}>
            <Input aria-label={t("邮编")} />
          </Form.Item>
            </>
          )}
          <Form.Item name="timezone" label={t("时区")}>
            <Input aria-label={t("时区")} />
          </Form.Item>
          <Form.Item name="status" label={t("状态")}>
            <Select
              aria-label={t("状态")}
              options={[
                { value: "ACTIVE", label: t("启用") },
                { value: "DISABLED", label: t("停用") },
              ]}
            />
          </Form.Item>
          {china && (
            <>
              <Divider titlePlacement="start">{t("营业时间与发货点")}</Divider>
              <WeeklyHoursField name="businessRows" label={t("营业时间")} />
              <ClosedDatesField name="closedDates" />
              {fromStore && (
                <>
                  <Form.Item
                    name="warehouseId"
                    label={t("关联发货点")}
                    extra={t("到店自提和即时配送都从这个发货点出库，和快递共用库存")}
                    rules={[{ required: true, message: t("请选择发货点") }]}
                  >
                    <Select
                      aria-label={t("关联发货点")}
                      loading={warehouses.isLoading}
                      showSearch
                      optionFilterProp="label"
                      options={(warehouses.data ?? []).map((w) => ({ value: w.warehouseId, label: `${w.name}（${w.code}）` }))}
                    />
                  </Form.Item>
                  <StorePlaceFields required={!!instantEnabled} />
                </>
              )}
              <Divider titlePlacement="start">{t("到店自提")}</Divider>
              <Form.Item name="pickupEnabled" label={t("开通到店自提")} valuePropName="checked">
                <Switch aria-label={t("开通到店自提")} />
              </Form.Item>
              {pickupEnabled && (
                <>
                  <Form.Item name="prepMinutes" label={t("备货时长（分钟）")} extra={t("只算营业时间；不填按平台默认")}>
                    <InputNumber aria-label={t("备货时长（分钟）")} min={1} max={14400} precision={0} />
                  </Form.Item>
                  <Space wrap align="start">
                    <Form.Item name="cutoffTime" label={t("每日截单时间")} extra={t("当天截单、次日到货；和右边一起填，填了就不按备货时长算")}>
                      <Input type="time" aria-label={t("每日截单时间")} allowClear />
                    </Form.Item>
                    <Form.Item name="readyTime" label={t("次日几点后可取")}>
                      <Input type="time" aria-label={t("次日几点后可取")} allowClear />
                    </Form.Item>
                  </Space>
                  <Form.Item name="selfServiceEnabled" label={t("允许买家自助扫码取件")} valuePropName="checked">
                    <Switch aria-label={t("允许买家自助扫码取件")} />
                  </Form.Item>
                  <WeeklyHoursField name="staffedRows" label={t("店员在店时间")} />
                  <Alert type="info" showIcon style={{ marginBottom: 16 }} message={t("代取和超过金额上限的订单要由店员交货，买家会看到店员在店时间。")} />
                  <Form.Item name="note" label={t("取货说明")} rules={[{ max: 255 }]}>
                    <Input.TextArea aria-label={t("取货说明")} rows={2} />
                  </Form.Item>
                </>
              )}
              <Divider titlePlacement="start">{t("同城即时配送")}</Divider>
              <Form.Item name="instantEnabled" label={t("开通同城即时配送")} valuePropName="checked">
                <Switch aria-label={t("开通同城即时配送")} />
              </Form.Item>
              {instantEnabled && <StoreInstantFields />}
            </>
          )}
        </Form>
      </Modal>
    </Card>
  );
}
