import { useQuery, useQueryClient } from "@tanstack/react-query";
import { errorMessage } from "@yuanyuan/api-client";
import { App, Button, Card, Checkbox, Col, Form, Input, InputNumber, Modal, Row, Select, Space, Table, Tag, Tooltip, Typography } from "antd";
import { useState } from "react";
import { parseAreas, warehouseApi, type WarehouseItem, type WarehouseSaveRequest } from "./warehouseApi";
import { t } from "../../i18n";
import { ChinaRegionSelect } from "../../ChinaRegionSelect";
import { useChinaSite } from "../../site";
import { ProvinceTransitForm, ShipFromForm } from "./WarehouseShippingForms";

const STATUS_COLOR: Record<string, string> = { ACTIVE: "green", SUSPENDED: "orange", CLOSED: "default" };
const STATUS_LABEL: Record<string, string> = { ACTIVE: t("启用"), SUSPENDED: t("暂停"), CLOSED: t("关闭") };
const CAPABILITIES = ["FOOD", "HAZMAT", "OVERSIZE", "TEMPERATURE_CONTROLLED"];

/** 美国常用时区的缩写（列表里省地方；完整时区名放悬浮提示）。未列出的取 IANA 名最后一段。 */
const TZ_SHORT: Record<string, string> = {
  "America/Los_Angeles": "PT",
  "America/Denver": "MT",
  "America/Phoenix": "MST",
  "America/Chicago": "CT",
  "America/New_York": "ET",
  "America/Anchorage": "AKT",
  "Pacific/Honolulu": "HT",
  "Asia/Shanghai": t("北京时间"),
};
const tzShort = (tz?: string) => (tz ? (TZ_SHORT[tz] ?? tz.split("/").pop()!.replace(/_/g, " ")) : "");

type Editing = { mode: "create" } | { mode: "edit"; id: string };

/** 仓库管理（管理后台 #6）：仓库主数据、配送区域、启停用。默认仓不可停用；配送区域整体替换。 */
export function WarehousesPage() {
  const { message, modal } = App.useApp();
  const qc = useQueryClient();
  const [editing, setEditing] = useState<Editing>();
  const [areasOf, setAreasOf] = useState<WarehouseItem>();
  const [shipFromOf, setShipFromOf] = useState<WarehouseItem>();
  const [transitOf, setTransitOf] = useState<WarehouseItem>();
  const china = useChinaSite();
  const list = useQuery({ queryKey: ["wh-list"], queryFn: warehouseApi.list });
  const refresh = () => qc.invalidateQueries({ queryKey: ["wh-list"] });
  const fail = (e: unknown) => void message.error(errorMessage(e, t("操作失败")));

  const toggle = (w: WarehouseItem) => {
    const next = w.status === "ACTIVE" ? "SUSPENDED" : "ACTIVE";
    modal.confirm({
      title: t("{{value}}仓库 {{code}}？", { value: next === "ACTIVE" ? t("启用") : t("暂停"), code: w.code }),
      content: next === "ACTIVE" ? undefined : t("暂停后该仓不参与选仓，已有分配不受影响。"),
      onOk: async () => {
        try {
          await warehouseApi.changeStatus(w.warehouseId!, next);
          message.success(t("已更新"));
          refresh();
        } catch (e) {
          fail(e);
        }
      },
    });
  };

  return (
    <Card title={t("仓库管理")} extra={<Button type="primary" onClick={() => setEditing({ mode: "create" })}>{t("新建仓库")}</Button>}>
      <Table<WarehouseItem>
        rowKey="warehouseId"
        size="middle"
        sticky={{ offsetHeader: 56 }}
        scroll={{ x: 1060, y: "calc(100vh - 300px)" }}
        loading={list.isPending}
        dataSource={list.data}
        pagination={false}
        columns={[
          { title: t("编码"), dataIndex: "code", width: 110, ellipsis: true },
          {
            title: t("名称"),
            dataIndex: "name",
            minWidth: 200,
            render: (name: string, w) => (
              <Space size={4} style={{ maxWidth: "100%" }}>
                <Typography.Text ellipsis={{ tooltip: name }} style={{ maxWidth: w.isDefault ? 190 : 250 }}>
                  {name}
                </Typography.Text>
                {w.isDefault && (
                  <Tag color="blue" style={{ marginInlineEnd: 0 }}>
                    {t("默认仓")}
                  </Tag>
                )}
              </Space>
            ),
          },
          { title: t("运营方"), dataIndex: "operatorType", width: 80, render: (v: string) => (v === "SELLER" ? t("商家自管") : t("平台")) },
          { title: t("地址"), width: 170, ellipsis: true, render: (_, w) => (china ? `${w.state ?? ""}${w.city ?? ""}` : `${w.city}, ${w.state} ${w.postalCode}`) },
          {
            title: t("截单 / 备货"),
            width: 150,
            render: (_, w) => (
              <Tooltip title={w.timezone}>
                <span style={{ whiteSpace: "nowrap" }}>
                  {t("{{value}} {{timezone}} · {{handlingDays}} 天", { value: w.cutoffTime?.slice(0, 5) ?? "", timezone: tzShort(w.timezone), handlingDays: w.handlingDays })}
                </span>
              </Tooltip>
            ),
          },
          { title: t("优先级"), dataIndex: "priority", width: 70, align: "right" },
          {
            title: t("状态"),
            width: 80,
            render: (_, w) => <Tag color={STATUS_COLOR[w.status ?? ""]}>{STATUS_LABEL[w.status ?? ""] ?? w.status}</Tag>,
          },
          {
            title: t("操作"),
            width: 280,
            fixed: "right",
            render: (_, w) => (
              <Space size={0}>
                <Button size="small" type="link" onClick={() => setEditing({ mode: "edit", id: w.warehouseId! })}>{t("编辑")}</Button>
                {china ? (
                  <Button size="small" type="link" onClick={() => setTransitOf(w)}>{t("省份时效")}</Button>
                ) : (
                  <Button size="small" type="link" onClick={() => setAreasOf(w)}>{t("配送区域")}</Button>
                )}
                <Button size="small" type="link" onClick={() => setShipFromOf(w)}>{t("发货地址")}</Button>
                <Button size="small" type="link" danger={w.status === "ACTIVE"} disabled={w.isDefault} title={w.isDefault ? t("默认仓不能暂停") : undefined} onClick={() => toggle(w)}>
                  {w.status === "ACTIVE" ? t("暂停") : t("启用")}
                </Button>
              </Space>
            ),
          },
        ]}
      />
      {editing && (
        <WarehouseForm
          editing={editing}
          onClose={() => setEditing(undefined)}
          onSaved={() => {
            setEditing(undefined);
            refresh();
          }}
        />
      )}
      {areasOf && <AreasForm warehouse={areasOf} onClose={() => setAreasOf(undefined)} />}
      {shipFromOf && <ShipFromForm warehouse={shipFromOf} china={china} onClose={() => setShipFromOf(undefined)} />}
      {transitOf && <ProvinceTransitForm warehouse={transitOf} onClose={() => setTransitOf(undefined)} />}
    </Card>
  );
}

type FormValues = Omit<WarehouseSaveRequest, "version" | "handlingDays" | "priority"> & {
  handlingDays?: number;
  priority?: number;
};

function WarehouseForm({ editing, onClose, onSaved }: { editing: Editing; onClose: () => void; onSaved: () => void }) {
  const { message } = App.useApp();
  const detail = useQuery({
    queryKey: ["wh-detail", editing.mode === "edit" ? editing.id : ""],
    queryFn: () => warehouseApi.detail((editing as { id: string }).id),
    enabled: editing.mode === "edit",
  });
  const [form] = Form.useForm<FormValues>();
  const china = useChinaSite();
  if (editing.mode === "edit" && !detail.data) return null;
  const d = detail.data;
  const initial: Partial<FormValues> = d
    ? {
        code: d.code,
        name: d.name,
        type: d.type,
        operatorType: d.operatorType,
        line1: d.line1,
        line2: d.line2,
        city: d.city,
        state: d.state,
        postalCode: d.postalCode,
        regionCode: d.regionCode,
        timezone: d.timezone,
        cutoffTime: d.cutoffTime?.slice(0, 5),
        handlingDays: d.handlingDays,
        capabilities: d.capabilities,
        priority: d.priority,
        isDefault: d.isDefault,
      }
    : { type: "SELF_OPERATED", operatorType: "PLATFORM", timezone: china ? "Asia/Shanghai" : "America/Los_Angeles", cutoffTime: "14:00", handlingDays: 1, priority: 100 };

  return (
    <Modal title={editing.mode === "create" ? t("新建仓库") : t("编辑仓库 {{code}}", { code: d?.code })} open onCancel={onClose} footer={null} destroyOnHidden width={640}>
      <Form<FormValues>
        form={form}
        layout="vertical"
        initialValues={initial}
        onValuesChange={(changed: Partial<FormValues>) => {
          // 供应商虚拟仓（供应链 S1）：缺省优先级 500，选仓平手时排在自营仓之后；运营方只能是平台
          if (changed.type === "SUPPLIER") {
            if (form.getFieldValue("priority") === 100) form.setFieldsValue({ priority: 500 });
            form.setFieldsValue({ operatorType: "PLATFORM", isDefault: false });
          }
        }}
        onFinish={async (v) => {
          // 中国站省市区名称由服务端按区划代码回填（cn-#47）
          const body: WarehouseSaveRequest = china
            ? { ...v, city: undefined, state: undefined, isDefault: !!v.isDefault, version: d?.version }
            : { ...v, isDefault: !!v.isDefault, version: d?.version };
          try {
            if (editing.mode === "create") await warehouseApi.create(body);
            else await warehouseApi.update(editing.id, body);
            message.success(t("已保存"));
            onSaved();
          } catch (e) {
            message.error(errorMessage(e, t("保存失败")));
          }
        }}
      >
        <Row gutter={16}>
          <Col span={12}>
          <Form.Item label={t("编码")} name="code" rules={[{ required: true, message: t("请输入编码") }]}>
            <Input disabled={editing.mode === "edit"} />
          </Form.Item>
          </Col>
          <Col span={12}>
          <Form.Item label={t("名称")} name="name" rules={[{ required: true, message: t("请输入名称") }]}>
            <Input />
          </Form.Item>
          </Col>
          <Col span={12}>
          <Form.Item label={t("类型")} name="type">
            <Select
              aria-label={t("类型")}
              options={[
                { value: "SELF_OPERATED", label: t("自营仓") },
                { value: "THIRD_PARTY", label: t("第三方仓") },
                { value: "SELLER_SITE", label: t("商家自有 / 直发点") },
                { value: "SUPPLIER", label: t("供应商虚拟仓") },
              ]}
            />
          </Form.Item>
          </Col>
          <Col span={12}>
          <Form.Item label={t("运营方")} name="operatorType">
            <Select
              aria-label={t("运营方")}
              options={[
                { value: "PLATFORM", label: t("平台配送") },
                { value: "SELLER", label: t("商家配送") },
              ]}
            />
          </Form.Item>
          </Col>
        </Row>
        <Form.Item label={t("地址")} name="line1" rules={[{ required: true, message: t("请输入地址") }]}>
          <Input />
        </Form.Item>
        {china ? (
          <Space wrap style={{ width: "100%" }}>
            <Form.Item label={t("省市区")} name="regionCode" rules={[{ required: true, message: t("请选择到区县") }]} style={{ width: 420 }}>
              <ChinaRegionSelect />
            </Form.Item>
            <Form.Item label={t("邮编（选填）")} name="postalCode" rules={[{ pattern: /^\d{6}$/, message: t("请输入 6 位邮编") }]}>
              <Input style={{ width: 100 }} />
            </Form.Item>
          </Space>
        ) : (
        <Space wrap>
          <Form.Item label={t("城市")} name="city" rules={[{ required: true, message: t("请输入城市") }]}>
            <Input />
          </Form.Item>
          <Form.Item label={t("州")} name="state" rules={[{ required: true, pattern: /^[A-Za-z]{2}$/, message: t("请输入两位州代码，如 CA") }]}>
            <Input style={{ width: 80 }} />
          </Form.Item>
          <Form.Item label={t("邮编")} name="postalCode" rules={[{ required: true, pattern: /^\d{5}$/, message: t("请输入 5 位邮编") }]}>
            <Input style={{ width: 100 }} />
          </Form.Item>
        </Space>
        )}
        <Space wrap>
          <Form.Item label={t("时区")} name="timezone" rules={[{ required: true, message: t("请输入时区") }]}>
            <Select
              aria-label={t("时区")}
              showSearch
              style={{ width: 220 }}
              options={(china ? ["Asia/Shanghai"] : ["America/New_York", "America/Chicago", "America/Denver", "America/Phoenix", "America/Los_Angeles", "America/Anchorage", "Pacific/Honolulu"]).map((v) => ({ value: v, label: v }))}
            />
          </Form.Item>
          <Form.Item label={t("截单时间")} name="cutoffTime" rules={[{ required: true, pattern: /^\d{2}:\d{2}$/, message: t("请按 24 小时制填写，如 14:00") }]}>
            <Input style={{ width: 90 }} />
          </Form.Item>
          <Form.Item label={t("备货天数")} name="handlingDays">
            <InputNumber aria-label={t("备货天数")} min={0} max={30} addonAfter={t("天")} style={{ width: 120 }} />
          </Form.Item>
          <Form.Item label={t("优先级")} name="priority" extra={t("越小越优先")}>
            <InputNumber aria-label={t("优先级")} min={0} />
          </Form.Item>
        </Space>
        <Form.Item label={t("能力")} name="capabilities">
          <Checkbox.Group options={CAPABILITIES} />
        </Form.Item>
        <Form.Item name="isDefault" valuePropName="checked">
          <Checkbox>{t("设为该运营方的默认仓")}</Checkbox>
        </Form.Item>
        <Button type="primary" htmlType="submit">{t("保存")}</Button>
      </Form>
    </Modal>
  );
}

const AREA_CODE = /^([A-Za-z]{2}|\d{3}|\d{5})$/;
const areaRule = {
  validator: async (_: unknown, v?: string[]) => {
    const bad = (v ?? []).filter((x) => !AREA_CODE.test(x.trim()));
    if (bad.length) throw new Error(t("无法识别：{{codes}}。请填两位州代码、邮编前 3 位或 5 位邮编", { codes: bad.join("、") }));
  },
};

/** 配送区域：包含与排除分开填（州代码、邮编前 3 位或 5 位邮编），提交时仍按原格式组装（变更 iteration-5 #797）。 */
function AreasForm({ warehouse, onClose }: { warehouse: WarehouseItem; onClose: () => void }) {
  const { message } = App.useApp();
  const detail = useQuery({ queryKey: ["wh-detail", warehouse.warehouseId], queryFn: () => warehouseApi.detail(warehouse.warehouseId!) });
  if (!detail.data) return null;
  const areas = detail.data.serviceAreas ?? [];
  const tagSelect = (label: string, placeholder: string) => (
    <Select
      mode="tags"
      aria-label={label}
      placeholder={placeholder}
      tokenSeparators={[",", " "]}
      open={false}
      suffixIcon={null}
      style={{ width: "100%" }}
    />
  );
  return (
    <Modal title={t("配送区域：{{code}}", { code: warehouse.code })} open onCancel={onClose} footer={null} destroyOnHidden width={560}>
      <Form<{ include?: string[]; exclude?: string[] }>
        layout="vertical"
        initialValues={{
          include: areas.filter((a) => !a.excluded).map((a) => a.areaCode!),
          exclude: areas.filter((a) => a.excluded).map((a) => a.areaCode!),
        }}
        onFinish={async (v) => {
          const text = [...(v.include ?? []), ...(v.exclude ?? []).map((x) => `!${x}`)].join(", ");
          try {
            await warehouseApi.replaceAreas(warehouse.warehouseId!, parseAreas(text));
            message.success(t("已保存"));
            onClose();
          } catch (e) {
            message.error(errorMessage(e, t("保存失败")));
          }
        }}
      >
        <Form.Item label={t("配送范围")} name="include" rules={[areaRule]} extra={t("州代码（CA）、邮编前 3 位（941）或 5 位邮编，输入后回车；不填表示全国配送。")}>
          {tagSelect(t("配送范围"), t("全国"))}
        </Form.Item>
        <Form.Item label={t("排除范围")} name="exclude" rules={[areaRule]} extra={t("在配送范围内但不送的地区，如 AK、HI。")}>
          {tagSelect(t("排除范围"), t("不排除"))}
        </Form.Item>
        <Button type="primary" htmlType="submit">{t("保存")}</Button>
      </Form>
    </Modal>
  );
}
