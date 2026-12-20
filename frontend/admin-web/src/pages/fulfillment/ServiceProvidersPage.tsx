import { useQuery, useQueryClient } from "@tanstack/react-query";
import { errorMessage } from "@yuanyuan/api-client";
import {
  App,
  Card,
  DatePicker,
  Drawer,
  Input,
  InputNumber,
  Modal,
  Select,
  Space,
  Table,
  Tabs,
  Tag,
} from "antd";
import { Button, Form } from "../../ui/async";
import dayjs from "dayjs";
import { useState } from "react";
import { label } from "../../dict";
import {
  LICENSE_STATUS,
  LICENSE_TYPES,
  PROVIDER_STATUS,
  SERVICE_TYPES,
  serviceAdminApi,
  serviceTypeText,
  SLOT_STATUS,
  SUSPEND_REASON,
  TECHNICIAN_STATUS,
  type SvcProvider,
} from "./serviceApi";
import { t as tr } from "../../i18n";
import { STATUS_COLOR } from "./serviceShared";
import { useBusinessZone } from "../../site";
import { useCloseGuard } from "../../ui/useCloseGuard";

/** 服务方管理页与服务方抽屉（从 ServicePages 拆出）。 */
/** 服务商管理（页面 19；迭代 6 切片 6A）：服务方、资质审核、技师、服务区域、产能，暂停与恢复。 */
export function ServiceProvidersPage() {
  const { message } = App.useApp();
  const qc = useQueryClient();
  const list = useQuery({ meta: { silentError: true }, queryKey: ["svc-providers"], queryFn: serviceAdminApi.providers });
  const [creating, setCreating] = useState(false);
  const [current, setCurrent] = useState<string | null>(null);
  const [form] = Form.useForm();
  // 新建表单填过没保存就关弹窗先确认（外部 review 2026-12-19）
  const [createDirty, setCreateDirty] = useState(false);
  const endCreating = () => {
    setCreateDirty(false);
    setCreating(false);
  };
  const closeCreating = useCloseGuard(createDirty, endCreating);

  const create = async () => {
    const v = await form.validateFields();
    try {
      await serviceAdminApi.createProvider(v);
      message.success(tr("已创建，登记并审核基础资质后启用"));
      endCreating();
      form.resetFields();
      await qc.invalidateQueries({ queryKey: ["svc-providers"] });
    } catch (e) {
      message.error(errorMessage(e, tr("创建失败")));
    }
  };

  return (
    <Card
      title={tr("服务商管理")}
      extra={
        <Button type="primary" onClick={() => setCreating(true)}>
          {tr("新建服务方")}</Button>
      }
    >
      <Table<SvcProvider>
        rowKey="id"
        loading={list.isLoading}
        dataSource={list.data ?? []}
        pagination={false}
        columns={[
          { title: tr("编码"), dataIndex: "providerCode" },
          { title: tr("名称"), dataIndex: "name" },
          { title: tr("类型"), dataIndex: "providerType", render: (t) => (t === "SELF" ? tr("自营") : tr("第三方")) },
          { title: tr("对接"), dataIndex: "integrationMode", render: (t) => (t === "APP" ? tr("技师端") : tr("运营代录")) },
          { title: tr("优先级"), dataIndex: "priority" },
          {
            title: tr("状态"),
            dataIndex: "status",
            render: (s, r) => (
              <Tag color={s === "ACTIVE" ? "green" : s === "SUSPENDED" ? "red" : "default"}>
                {label(PROVIDER_STATUS, s)}
                {r.suspendReason ? ` · ${label(SUSPEND_REASON, r.suspendReason)}` : ""}
              </Tag>
            ),
          },
          {
            title: tr("操作"),
            render: (_, r) => <Button onClick={() => setCurrent(r.id ?? null)}>{tr("管理")}</Button>,
          },
        ]}
      />
      <Modal title={tr("新建服务方")} open={creating} onOk={create} onCancel={closeCreating}>
        <Form form={form} layout="vertical" initialValues={{ providerType: "SELF", integrationMode: "MANUAL" }} onValuesChange={() => setCreateDirty(true)}>
          <Form.Item name="providerCode" label={tr("编码")} rules={[{ required: true }]}>
            <Input />
          </Form.Item>
          <Form.Item name="name" label={tr("名称")} rules={[{ required: true }]}>
            <Input />
          </Form.Item>
          <Form.Item name="providerType" label={tr("类型")}>
            <Select options={[{ value: "SELF", label: tr("自营") }, { value: "THIRD_PARTY", label: tr("第三方") }]} />
          </Form.Item>
          <Form.Item name="integrationMode" label={tr("对接方式")}>
            <Select options={[{ value: "APP", label: tr("技师端") }, { value: "MANUAL", label: tr("运营代录") }]} />
          </Form.Item>
          <Form.Item name="contactPhone" label={tr("联系电话")}>
            <Input />
          </Form.Item>
          <Form.Item name="contactEmail" label={tr("联系邮箱")}>
            <Input />
          </Form.Item>
          <Form.Item name="priority" label={tr("优先级（越小越优先）")}>
            <InputNumber min={0} />
          </Form.Item>
        </Form>
      </Modal>
      {current && <ProviderDrawer id={current} onClose={() => setCurrent(null)} />}
    </Card>
  );
}

export function ProviderDrawer({ id, onClose }: { id: string; onClose: () => void }) {
  const zone = useBusinessZone();
  const { message } = App.useApp();
  const qc = useQueryClient();
  const detail = useQuery({ queryKey: ["svc-provider", id], queryFn: () => serviceAdminApi.provider(id) });
  const capacity = useQuery({
    queryKey: ["svc-capacity", id],
    queryFn: () => serviceAdminApi.capacity(id, dayjs().format("YYYY-MM-DD"), dayjs().add(30, "day").format("YYYY-MM-DD")),
  });
  const refresh = async () => {
    await qc.invalidateQueries({ queryKey: ["svc-provider", id] });
    await qc.invalidateQueries({ queryKey: ["svc-capacity", id] });
    await qc.invalidateQueries({ queryKey: ["svc-providers"] });
  };
  const run = async (fn: () => Promise<unknown>, ok = tr("已保存")) => {
    try {
      await fn();
      message.success(ok);
      await refresh();
      return true;
    } catch (e) {
      message.error(errorMessage(e, tr("操作失败")));
      return false;
    }
  };
  const d = detail.data;
  const [licenseForm] = Form.useForm();
  const [techForm] = Form.useForm();
  const [areaForm] = Form.useForm();
  const [capForm] = Form.useForm();
  // 资质 / 技师 / 服务区域 / 容量四个录入行：填过还没提交就关抽屉先确认；任一行提交成功后清掉（外部 review 2026-12-19）
  const [dirty, setDirty] = useState(false);
  const close = useCloseGuard(dirty, onClose);
  const touch = () => setDirty(true);
  const submit = async (fn: () => Promise<unknown>) => {
    const ok = await run(fn);
    if (ok) setDirty(false);
    return ok;
  };

  return (
    <Drawer open width={860} title={d?.provider?.name ?? tr("服务方")} onClose={close}>
      <Space style={{ marginBottom: 12 }}>
        <Button onClick={() => run(() => serviceAdminApi.resume(id), tr("已启用"))}>{tr("启用 / 恢复")}</Button>
        <Button danger onClick={() => run(() => serviceAdminApi.suspend(id, "MANUAL"), tr("已暂停，已派未开工的工单转人工改派"))}>
          {tr("暂停")}</Button>
        <span>{d?.contactMasked}</span>
      </Space>
      <Tabs
        items={[
          {
            key: "licenses",
            label: tr("资质"),
            children: (
              <>
                <Table
                  rowKey="id"
                  size="small"
                  pagination={false}
                  dataSource={d?.licenses ?? []}
                  columns={[
                    { title: tr("类型"), dataIndex: "licenseType" },
                    { title: tr("编号"), dataIndex: "licenseNo" },
                    { title: tr("州"), dataIndex: "issuingState" },
                    { title: tr("到期"), dataIndex: "validTo" },
                    { title: tr("状态"), dataIndex: "status", render: (v?: string) => <Tag color={STATUS_COLOR[v ?? ""]}>{label(LICENSE_STATUS, v)}</Tag> },
                    {
                      title: tr("审核"),
                      render: (_, l) =>
                        l.status === "PENDING_REVIEW" ? (
                          <Space>
                            <Button size="small" onClick={() => run(() => serviceAdminApi.reviewLicense(l.id ?? "", true))}>
                              {tr("通过")}</Button>
                            <Button size="small" danger onClick={() => run(() => serviceAdminApi.reviewLicense(l.id ?? "", false))}>
                              {tr("驳回")}</Button>
                          </Space>
                        ) : null,
                    },
                  ]}
                />
                <Form
                  form={licenseForm}
                  layout="inline"
                  style={{ marginTop: 12 }}
                  onValuesChange={touch}
                  onFinish={async (v) => {
                    // 成功后清空：表单留着上一条的值时，再按一次回车或“登记”会多出一条重复资质
                    const ok = await submit(() =>
                      serviceAdminApi.addLicense(id, {
                        ...v,
                        validFrom: v.validFrom.format("YYYY-MM-DD"),
                        validTo: v.validTo.format("YYYY-MM-DD"),
                      }),
                    );
                    if (ok) licenseForm.resetFields();
                  }}
                >
                  <Form.Item name="licenseType" rules={[{ required: true }]}>
                    <Select style={{ width: 180 }} placeholder={tr("类型")} options={LICENSE_TYPES.map((value) => ({ value, label: value }))} />
                  </Form.Item>
                  <Form.Item name="licenseNo" rules={[{ required: true }]}>
                    <Input placeholder={tr("编号")} />
                  </Form.Item>
                  <Form.Item name="issuingState">
                    <Input placeholder={tr("州")} style={{ width: 70 }} />
                  </Form.Item>
                  <Form.Item name="validFrom" rules={[{ required: true }]}>
                    <DatePicker placeholder={tr("生效")} />
                  </Form.Item>
                  <Form.Item name="validTo" rules={[{ required: true }]}>
                    <DatePicker placeholder={tr("到期")} />
                  </Form.Item>
                  <Button htmlType="submit">{tr("登记")}</Button>
                </Form>
              </>
            ),
          },
          {
            key: "technicians",
            label: tr("技师"),
            children: (
              <>
                <Table
                  rowKey="id"
                  size="small"
                  pagination={false}
                  dataSource={d?.technicians ?? []}
                  columns={[
                    { title: tr("姓名"), dataIndex: "name" },
                    { title: tr("电话"), dataIndex: "phoneMasked" },
                    { title: tr("账号 id"), dataIndex: "userId" },
                    { title: tr("技能"), dataIndex: "skills", render: (s?: string[]) => (s ?? []).map(serviceTypeText).join(", ") },
                    { title: tr("状态"), dataIndex: "status", render: (v?: string) => <Tag color={STATUS_COLOR[v ?? ""]}>{label(TECHNICIAN_STATUS, v)}</Tag> },
                  ]}
                />
                <Form
                  form={techForm}
                  layout="inline"
                  style={{ marginTop: 12 }}
                  onValuesChange={touch}
                  onFinish={(v) => submit(() => serviceAdminApi.addTechnician(id, v))}
                >
                  <Form.Item name="name" rules={[{ required: true }]}>
                    <Input placeholder={tr("姓名")} />
                  </Form.Item>
                  <Form.Item name="phone" rules={[{ required: true }]}>
                    <Input placeholder={tr("电话")} />
                  </Form.Item>
                  <Form.Item name="userId">
                    <Input placeholder={tr("后台账号 id（技师端）")} />
                  </Form.Item>
                  <Form.Item name="skills" rules={[{ required: true }]}>
                    <Select mode="multiple" style={{ width: 200 }} placeholder={tr("技能")} options={SERVICE_TYPES} />
                  </Form.Item>
                  <Form.Item name="homeZip" rules={[{ required: true }]}>
                    <Input placeholder={tr("常驻邮编")} style={{ width: 100 }} />
                  </Form.Item>
                  <Button htmlType="submit">{tr("添加")}</Button>
                </Form>
              </>
            ),
          },
          {
            key: "areas",
            label: tr("服务区域"),
            children: (
              <>
                <Table
                  rowKey={(a) => `${a.zipPrefix}-${a.serviceType}`}
                  size="small"
                  pagination={false}
                  dataSource={d?.areas ?? []}
                  columns={[
                    { title: tr("邮编前缀"), dataIndex: "zipPrefix" },
                    { title: tr("服务类型"), dataIndex: "serviceType", render: (v?: string) => serviceTypeText(v) },
                    { title: tr("时区"), dataIndex: "timeZone" },
                    { title: tr("最早可约（天）"), dataIndex: "leadDays" },
                  ]}
                />
                <Form
                  form={areaForm}
                  layout="inline"
                  style={{ marginTop: 12 }}
                  initialValues={{ timeZone: zone, leadDays: 2 }}
                  onValuesChange={touch}
                  onFinish={(v) => submit(() => serviceAdminApi.saveAreas(id, [...(d?.areas ?? []), v] as Record<string, unknown>[]))}
                >
                  <Form.Item name="zipPrefix" rules={[{ required: true, pattern: /^(\d{3}|\d{5})$/, message: tr("3 或 5 位") }]}>
                    <Input placeholder={tr("邮编前缀")} style={{ width: 100 }} />
                  </Form.Item>
                  <Form.Item name="serviceType" rules={[{ required: true }]}>
                    <Select style={{ width: 150 }} placeholder={tr("服务类型")} options={SERVICE_TYPES} />
                  </Form.Item>
                  <Form.Item name="timeZone" rules={[{ required: true }]}>
                    <Input style={{ width: 180 }} />
                  </Form.Item>
                  <Form.Item name="leadDays">
                    <InputNumber min={0} />
                  </Form.Item>
                  <Button htmlType="submit">{tr("添加")}</Button>
                </Form>
              </>
            ),
          },
          {
            key: "capacity",
            label: tr("时段与产能"),
            children: (
              <>
                <Form
                  form={capForm}
                  layout="inline"
                  style={{ marginBottom: 12 }}
                  initialValues={{ capacity: 4 }}
                  onValuesChange={touch}
                  onFinish={(v) =>
                    submit(() =>
                      serviceAdminApi.saveCapacity(id, {
                        from: v.from.format("YYYY-MM-DD"),
                        to: v.to.format("YYYY-MM-DD"),
                        windows: [
                          { windowCode: "AM", start: "08:00", end: "12:00", capacity: v.capacity },
                          { windowCode: "MID", start: "12:00", end: "16:00", capacity: v.capacity },
                          { windowCode: "PM", start: "16:00", end: "20:00", capacity: v.capacity },
                        ],
                      }),
                    )
                  }
                >
                  <Form.Item name="from" rules={[{ required: true }]}>
                    <DatePicker placeholder={tr("开始")} />
                  </Form.Item>
                  <Form.Item name="to" rules={[{ required: true }]}>
                    <DatePicker placeholder={tr("结束")} />
                  </Form.Item>
                  <Form.Item name="capacity" label={tr("每窗容量")}>
                    <InputNumber min={0} />
                  </Form.Item>
                  <Button htmlType="submit">{tr("批量设置")}</Button>
                </Form>
                <Table
                  rowKey="id"
                  size="small"
                  dataSource={capacity.data ?? []}
                  columns={[
                    { title: tr("日期"), dataIndex: "date" },
                    { title: tr("时间窗"), dataIndex: "windowCode" },
                    { title: tr("容量"), dataIndex: "capacity" },
                    { title: tr("占用中"), dataIndex: "held" },
                    { title: tr("已预订"), dataIndex: "booked" },
                    { title: tr("状态"), dataIndex: "status", render: (v?: string) => <Tag color={STATUS_COLOR[v ?? ""]}>{label(SLOT_STATUS, v)}</Tag> },
                    {
                      title: tr("操作"),
                      render: (_, s) => (
                        <Button
                          size="small"
                          onClick={() => run(() => serviceAdminApi.setSlotOpen(s.id ?? "", s.status !== "OPEN"))}
                        >
                          {s.status === "OPEN" ? tr("关闭") : tr("开放")}
                        </Button>
                      ),
                    },
                  ]}
                />
              </>
            ),
          },
        ]}
      />
    </Drawer>
  );
}
