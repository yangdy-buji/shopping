import { useQuery, useQueryClient } from "@tanstack/react-query";
import { ApiError, errorMessage } from "@yuanyuan/api-client";
import { Alert, App, Card, DatePicker, Descriptions, Drawer, Empty, Input, InputNumber, Modal, Select, Space, Table, Tabs, Tag } from "antd";
import { Button, Form } from "../../ui/async";
import dayjs from "dayjs";
import { useRef, useState } from "react";
import { label } from "../../dict";
import {
  LICENSE_STATUS,
  LICENSE_TYPES,
  PROVIDER_STATUS,
  recordOptions,
  SERVICE_TYPES,
  serviceAdminApi,
  serviceTypeText,
  SLOT_STATUS,
  SUSPEND_REASON,
  TECHNICIAN_STATUS,
  WORK_ORDER_ACTION,
  WORK_ORDER_OPERATOR,
  WORK_ORDER_STATUS,
  type SvcProvider,
  type SvcWorkOrder,
} from "./serviceApi";
import { t as tr } from "../../i18n";

/** 状态码 → Tag 颜色（成功 green、处理中 blue、警告 orange、失败 red、已结束 default）。 */
const STATUS_COLOR: Record<string, string> = {
  AVAILABLE: "green", VALID: "green", ACTIVE: "green", OPEN: "green", SUCCEEDED: "green",
  ALLOCATED: "blue", PENDING_REVIEW: "blue", PENDING: "blue", PROCESSING: "processing", CREATED: "blue",
  EXPIRING: "orange", ON_LEAVE: "orange", SUSPENDED: "orange",
  EXPIRED: "red", REJECTED: "red", FAILED: "red",
  VOIDED: "default", LEFT: "default", CLOSED: "default", CANCELED: "default",
};

/** 服务商管理（页面 19；迭代 6 切片 6A）：服务方、资质审核、技师、服务区域、产能，暂停与恢复。 */
export function ServiceProvidersPage() {
  const { message } = App.useApp();
  const qc = useQueryClient();
  const list = useQuery({ meta: { silentError: true }, queryKey: ["svc-providers"], queryFn: serviceAdminApi.providers });
  const [creating, setCreating] = useState(false);
  const [current, setCurrent] = useState<string | null>(null);
  const [form] = Form.useForm();

  const create = async () => {
    const v = await form.validateFields();
    try {
      await serviceAdminApi.createProvider(v);
      message.success(tr("已创建，登记并审核基础资质后启用"));
      setCreating(false);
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
      <Modal title={tr("新建服务方")} open={creating} onOk={create} onCancel={() => setCreating(false)}>
        <Form form={form} layout="vertical" initialValues={{ providerType: "SELF", integrationMode: "MANUAL" }}>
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

function ProviderDrawer({ id, onClose }: { id: string; onClose: () => void }) {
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

  return (
    <Drawer open width={860} title={d?.provider?.name ?? tr("服务方")} onClose={onClose}>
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
                  onFinish={async (v) => {
                    // 成功后清空：表单留着上一条的值时，再按一次回车或“登记”会多出一条重复资质
                    const ok = await run(() =>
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
                  onFinish={(v) => run(() => serviceAdminApi.addTechnician(id, v))}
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
                  initialValues={{ timeZone: "America/Los_Angeles", leadDays: 2 }}
                  onFinish={(v) => run(() => serviceAdminApi.saveAreas(id, [...(d?.areas ?? []), v] as Record<string, unknown>[]))}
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
                  onFinish={(v) =>
                    run(() =>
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

/** 服务工单（页面 36）：待派、超时未预约、异常、今日看板；手工派单与改派、代约、代录、提货。 */
export function WorkOrdersPage() {
  const [queue, setQueue] = useState("PENDING_DISPATCH");
  const [page, setPage] = useState(1);
  const [orderNo, setOrderNo] = useState("");
  const [current, setCurrent] = useState<string | null>(null);
  const list = useQuery({ meta: { silentError: true },
    queryKey: ["work-orders", queue, page, orderNo],
    queryFn: () => serviceAdminApi.workOrders({ queue: queue === "ALL" ? undefined : queue, orderNo: orderNo || undefined, page }),
  });
  return (
    <Card
      title={tr("服务工单")}
      extra={<Input.Search aria-label={tr("订单号")} placeholder={tr("订单号")} allowClear onSearch={(v) => { setOrderNo(v); setPage(1); }} />}
    >
      <Tabs
        activeKey={queue}
        onChange={(k) => {
          setQueue(k);
          setPage(1);
        }}
        items={[
          { key: "PENDING_DISPATCH", label: tr("待派") },
          { key: "OVERDUE_SCHEDULE", label: tr("超时未预约") },
          { key: "EXCEPTION", label: tr("异常") },
          { key: "TODAY", label: tr("今日") },
          { key: "ALL", label: tr("全部") },
        ]}
      />
      <Table<SvcWorkOrder>
        rowKey="workOrderNo"
        loading={list.isLoading}
        dataSource={list.data?.items ?? []}
        size="middle"
        sticky={{ offsetHeader: 56 }}
        scroll={{ y: "calc(100vh - 344px)" }}
        pagination={{ current: page, pageSize: 20, total: Number(list.data?.total ?? 0), onChange: setPage, showSizeChanger: false, showTotal: (n) => tr("共 {{n}} 条", { n }) }}
        columns={[
          { title: tr("工单号"), dataIndex: "workOrderNo" },
          { title: tr("订单号"), dataIndex: "orderNo" },
          { title: tr("服务"), dataIndex: "serviceType", render: (t) => serviceTypeText(t) },
          { title: tr("状态"), dataIndex: "status", render: (s) => <Tag>{WORK_ORDER_STATUS[s ?? ""] ?? s}</Tag> },
          { title: tr("预约"), render: (_, r) => (r.scheduledDate ? `${r.scheduledDate} ${r.windowCode ?? ""}` : "—") },
          { title: tr("服务方"), dataIndex: "providerName" },
          { title: tr("邮编"), dataIndex: "serviceZip" },
          { title: tr("暂停"), dataIndex: "onHold", render: (v) => (v ? <Tag color="orange">{tr("售后暂停")}</Tag> : null) },
          { title: tr("操作"), render: (_, r) => <Button onClick={() => setCurrent(r.workOrderNo ?? null)}>{tr("处理")}</Button> },
        ]}
      />
      {current && <WorkOrderDrawer no={current} row={list.data?.items?.find((x) => x.workOrderNo === current)} onClose={() => setCurrent(null)} />}
    </Card>
  );
}

function WorkOrderDrawer({ no, row, onClose }: { no: string; row?: SvcWorkOrder; onClose: () => void }) {
  const { message } = App.useApp();
  const qc = useQueryClient();
  const detail = useQuery({ queryKey: ["work-order", no], queryFn: () => serviceAdminApi.workOrder(no) });
  const providers = useQuery({ queryKey: ["svc-providers"], queryFn: serviceAdminApi.providers });
  const slots = useQuery({ queryKey: ["work-order-slots", no], queryFn: () => serviceAdminApi.slots(no) });
  const [providerId, setProviderId] = useState<string>();
  const [slotId, setSlotId] = useState<string>();
  const [status, setStatus] = useState<string>();
  const [fileKey, setFileKey] = useState("");
  const [remark, setRemark] = useState("");
  const w = detail.data?.workOrder;

  const run = async (fn: () => Promise<unknown>) => {
    try {
      await fn();
      message.success(tr("已处理"));
      await qc.invalidateQueries({ queryKey: ["work-order", no] });
      await qc.invalidateQueries({ queryKey: ["work-orders"] });
    } catch (e) {
      message.error(errorMessage(e, tr("操作失败")));
    }
  };

  return (
    <Drawer open width={720} title={tr("工单 {{no}}", { no })} onClose={onClose}>
      <Descriptions column={2} size="small" bordered>
        <Descriptions.Item label={tr("状态")}>{WORK_ORDER_STATUS[w?.status ?? ""] ?? w?.status}</Descriptions.Item>
        <Descriptions.Item label={tr("订单")}>{w?.orderNo}</Descriptions.Item>
        <Descriptions.Item label={tr("服务方")}>{w?.providerName ?? "—"}</Descriptions.Item>
        <Descriptions.Item label={tr("技师")}>{w?.technicianName ?? "—"}</Descriptions.Item>
        <Descriptions.Item label={tr("预约")}>{w?.scheduledDate ? `${w.scheduledDate} ${w.windowCode}` : "—"}</Descriptions.Item>
        <Descriptions.Item label={tr("地址（派单后可见）")}>{detail.data?.addressLine ?? "—"}</Descriptions.Item>
        <Descriptions.Item label={tr("爽约 / 改约 / 改派")}>
          {detail.data?.noShowCount ?? 0} / {detail.data?.rescheduleCount ?? 0} / {detail.data?.reassignCount ?? 0}
        </Descriptions.Item>
        <Descriptions.Item label={tr("失败 / 取消原因")}>{w?.failReason ?? w?.cancelReason ?? "—"}</Descriptions.Item>
      </Descriptions>
      <Card size="small" title={tr("预约 / 改约（不受 24 小时限制）")} style={{ marginTop: 12 }}>
        <Space>
          <Select
            aria-label={tr("时段")}
            style={{ width: 320 }}
            value={slotId}
            onChange={setSlotId}
            options={(slots.data ?? []).map((s) => ({
              value: s.slotId,
              disabled: !s.available,
              label: `${s.date} ${s.windowCode} ${s.start}–${s.end}`,
            }))}
          />
          <Button disabled={!slotId} onClick={() => run(() => serviceAdminApi.schedule(no, slotId ?? ""))}>
            {tr("确认时段")}</Button>
        </Space>
      </Card>
      <Card size="small" title={tr("派单 / 改派")} style={{ marginTop: 12 }}>
        <Space>
          <Select
            aria-label={tr("服务方")}
            style={{ width: 240 }}
            showSearch
            optionFilterProp="label"
            value={providerId}
            onChange={setProviderId}
            options={(providers.data ?? []).map((p) => ({ value: p.id, label: p.name }))}
          />
          <Button disabled={!providerId} onClick={() => run(() => serviceAdminApi.dispatch(no, providerId ?? ""))}>
            {tr("派单")}</Button>
          {row?.deliveryNo && (
            <Button onClick={() => run(() => serviceAdminApi.pickup(row.deliveryNo ?? ""))}>{tr("代录到仓提货")}</Button>
          )}
        </Space>
      </Card>
      <Card size="small" title={tr("代录（开工、完工、爽约、失败）")} style={{ marginTop: 12 }}>
        <Space direction="vertical" style={{ width: "100%" }}>
          <Select
            aria-label={tr("结果")}
            style={{ width: 240 }}
            value={status}
            onChange={setStatus}
            options={recordOptions(w?.status)}
          />
          <ProofUpload label={tr("凭证照片（完工、现场不具备条件必填）")} value={fileKey} upload={(f) => serviceAdminApi.uploadProof(no, f)} onChange={setFileKey} />
          <Input aria-label={tr("备注")} placeholder={tr("备注")} value={remark} onChange={(e) => setRemark(e.target.value)} />
          <Button
            type="primary"
            disabled={!status}
            onClick={() =>
              run(() =>
                serviceAdminApi.record(no, {
                  status: status ?? "",
                  fileKeys: fileKey ? [fileKey] : [],
                  remark: remark || undefined,
                }),
              )
            }
          >
            {tr("提交")}</Button>
        </Space>
      </Card>
      <Table
        style={{ marginTop: 12 }}
        rowKey={(l) => `${l.action}-${l.at}`}
        size="small"
        pagination={false}
        dataSource={detail.data?.timeline ?? []}
        columns={[
          { title: tr("动作"), dataIndex: "action", render: (v?: string) => label(WORK_ORDER_ACTION, v) },
          { title: tr("状态"), dataIndex: "toStatus", render: (v?: string) => label(WORK_ORDER_STATUS, v) },
          { title: tr("操作人"), dataIndex: "operatorType", render: (v?: string) => label(WORK_ORDER_OPERATOR, v) },
          { title: tr("时间"), dataIndex: "at" },
          { title: tr("备注"), dataIndex: "remark" },
        ]}
      />
    </Drawer>
  );
}

/** 凭证照片：选择文件后由后端签发预签名上传、浏览器直传对象存储，回填文件键（变更 iteration-5 #283）。 */
function ProofUpload({ label, value, upload, onChange }: { label: string; value: string; upload: (file: File) => Promise<string>; onChange: (key: string) => void }) {
  const { message } = App.useApp();
  const ref = useRef<HTMLInputElement>(null);
  const [busy, setBusy] = useState(false);

  const pick = async (file: File) => {
    setBusy(true);
    try {
      onChange(await upload(file));
    } catch (e) {
      message.error(errorMessage(e, tr("上传失败")));
    } finally {
      setBusy(false);
    }
  };

  return (
    <Space>
      <Button loading={busy} onClick={() => ref.current?.click()}>
        {value ? tr("{{label}}：已上传，重新选择", { label }) : tr("上传{{label}}", { label })}
      </Button>
      <input
        ref={ref}
        type="file"
        accept="image/jpeg,image/png,image/webp"
        capture="environment"
        hidden
        aria-label={label}
        onChange={(e) => {
          const f = e.target.files?.[0];
          if (f) void pick(f);
          e.target.value = "";
        }}
      />
    </Space>
  );
}

/** 一张工单的技师操作：凭证按工单签发，状态放在卡片里，不能串到别的工单。 */
function TechnicianCard({ w, run }: { w: SvcWorkOrder; run: (fn: () => Promise<unknown>) => Promise<void> }) {
  const no = w.workOrderNo ?? "";
  const [fileKey, setFileKey] = useState("");
  const [signature, setSignature] = useState("");
  return (
    <Card size="small" title={`${w.windowCode ?? ""} ${w.title ?? ""}`} extra={<Tag>{WORK_ORDER_STATUS[w.status ?? ""]}</Tag>}>
      <Space direction="vertical" style={{ width: "100%" }}>
        {w.status === "DISPATCHED" && (
          <Button type="primary" onClick={() => run(() => serviceAdminApi.techStart(no))}>
            {tr("开工")}</Button>
        )}
        {(w.status === "DISPATCHED" || w.status === "IN_PROGRESS") && (
          <ProofUpload label={tr("现场照片或完工照片")} value={fileKey} upload={(f) => serviceAdminApi.techUploadProof(no, f)} onChange={setFileKey} />
        )}
        {w.status === "IN_PROGRESS" && (
          <>
            <ProofUpload label={tr("买家签字照片")} value={signature} upload={(f) => serviceAdminApi.techUploadProof(no, f)} onChange={setSignature} />
            <Button
              type="primary"
              disabled={!fileKey || !signature}
              onClick={() =>
                run(async () => {
                  await serviceAdminApi.techProof(no, "AFTER_PHOTO", fileKey);
                  await serviceAdminApi.techProof(no, "SIGNATURE", signature);
                  await serviceAdminApi.techComplete(no);
                })
              }
            >
              {tr("完工")}</Button>
          </>
        )}
        {(w.status === "DISPATCHED" || w.status === "IN_PROGRESS") && (
          <Space>
            <Button onClick={() => run(() => serviceAdminApi.techException(no, "BUYER_NO_SHOW", []))}>{tr("客户不在")}</Button>
            <Button danger disabled={!fileKey} onClick={() => run(() => serviceAdminApi.techException(no, "SITE_NOT_READY", [fileKey]))}>
              {tr("不具备安装条件")}</Button>
          </Space>
        )}
      </Space>
    </Card>
  );
}

/** 技师端（页面 36 手机适配）：今日工单、开工、上传凭证、完工、上报爽约或现场不具备条件。 */
export function TechnicianPage() {
  const { message } = App.useApp();
  const qc = useQueryClient();
  const list = useQuery({ meta: { silentError: true }, queryKey: ["my-work-orders"], queryFn: () => serviceAdminApi.myWorkOrders(dayjs().format("YYYY-MM-DD")) });

  const run = async (fn: () => Promise<unknown>) => {
    try {
      await fn();
      message.success(tr("已提交"));
      await qc.invalidateQueries({ queryKey: ["my-work-orders"] });
    } catch (e) {
      message.error(errorMessage(e, tr("操作失败")));
    }
  };

  return (
    <Card title={tr("技师工单（今天 {{day}}）", { day: dayjs().format("YYYY-MM-DD") })} loading={list.isPending}>
      <Space direction="vertical" size={16} style={{ width: "100%" }}>
        {/* 取数失败不能显示成“今天没有工单”：账号没绑定技师时后端是 404，其余错误原样提示（功能验证 #397） */}
        {list.error ? (
          <Alert
            type="warning"
            showIcon
            message={list.error instanceof ApiError && list.error.status === 404 ? tr("当前账号没有绑定服务技师") : errorMessage(list.error, tr("工单加载失败"))}
            description={list.error instanceof ApiError && list.error.status === 404 ? tr("本页供上门技师查看自己的当天工单；请管理员在“服务商管理”的技师信息里填写你的后台账号 ID。") : undefined}
          />
        ) : (
          (list.data ?? []).length === 0 && <Empty description={tr("今天没有工单")} />
        )}
        {(list.data ?? []).map((w) => (
          <TechnicianCard key={w.workOrderNo} w={w} run={run} />
        ))}
      </Space>
    </Card>
  );
}
