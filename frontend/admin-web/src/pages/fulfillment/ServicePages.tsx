import { useQuery, useQueryClient } from "@tanstack/react-query";
import { ApiError, errorMessage } from "@yuanyuan/api-client";
import { Alert, App, Button, Card, DatePicker, Descriptions, Drawer, Form, Input, InputNumber, Modal, Select, Space, Table, Tabs, Tag } from "antd";
import dayjs from "dayjs";
import { useRef, useState } from "react";
import {
  LICENSE_TYPES,
  recordOptions,
  SERVICE_TYPES,
  serviceAdminApi,
  WORK_ORDER_STATUS,
  type SvcProvider,
  type SvcWorkOrder,
} from "./serviceApi";

/** 服务商管理（页面 19；迭代 6 切片 6A）：服务方、资质审核、技师、服务区域、产能，暂停与恢复。 */
export function ServiceProvidersPage() {
  const { message } = App.useApp();
  const qc = useQueryClient();
  const list = useQuery({ queryKey: ["svc-providers"], queryFn: serviceAdminApi.providers });
  const [creating, setCreating] = useState(false);
  const [current, setCurrent] = useState<string | null>(null);
  const [form] = Form.useForm();

  const create = async () => {
    const v = await form.validateFields();
    try {
      await serviceAdminApi.createProvider(v);
      message.success("已创建，登记并审核基础资质后启用");
      setCreating(false);
      form.resetFields();
      await qc.invalidateQueries({ queryKey: ["svc-providers"] });
    } catch (e) {
      message.error(errorMessage(e, "创建失败"));
    }
  };

  return (
    <Card
      title="服务商管理"
      extra={
        <Button type="primary" onClick={() => setCreating(true)}>
          新建服务方
        </Button>
      }
    >
      <Table<SvcProvider>
        rowKey="id"
        loading={list.isLoading}
        dataSource={list.data ?? []}
        pagination={false}
        columns={[
          { title: "编码", dataIndex: "providerCode" },
          { title: "名称", dataIndex: "name" },
          { title: "类型", dataIndex: "providerType", render: (t) => (t === "SELF" ? "自营" : "第三方") },
          { title: "对接", dataIndex: "integrationMode", render: (t) => (t === "APP" ? "技师端" : "运营代录") },
          { title: "优先级", dataIndex: "priority" },
          {
            title: "状态",
            dataIndex: "status",
            render: (s, r) => (
              <Tag color={s === "ACTIVE" ? "green" : s === "SUSPENDED" ? "red" : "default"}>
                {s}
                {r.suspendReason ? ` · ${r.suspendReason}` : ""}
              </Tag>
            ),
          },
          {
            title: "操作",
            render: (_, r) => <Button onClick={() => setCurrent(r.id ?? null)}>管理</Button>,
          },
        ]}
      />
      <Modal title="新建服务方" open={creating} onOk={create} onCancel={() => setCreating(false)}>
        <Form form={form} layout="vertical" initialValues={{ providerType: "SELF", integrationMode: "MANUAL" }}>
          <Form.Item name="providerCode" label="编码" rules={[{ required: true }]}>
            <Input />
          </Form.Item>
          <Form.Item name="name" label="名称" rules={[{ required: true }]}>
            <Input />
          </Form.Item>
          <Form.Item name="providerType" label="类型">
            <Select options={[{ value: "SELF", label: "自营" }, { value: "THIRD_PARTY", label: "第三方" }]} />
          </Form.Item>
          <Form.Item name="integrationMode" label="对接方式">
            <Select options={[{ value: "APP", label: "技师端" }, { value: "MANUAL", label: "运营代录" }]} />
          </Form.Item>
          <Form.Item name="contactPhone" label="联系电话">
            <Input />
          </Form.Item>
          <Form.Item name="contactEmail" label="联系邮箱">
            <Input />
          </Form.Item>
          <Form.Item name="priority" label="优先级（越小越优先）">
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
  const run = async (fn: () => Promise<unknown>, ok = "已保存") => {
    try {
      await fn();
      message.success(ok);
      await refresh();
      return true;
    } catch (e) {
      message.error(errorMessage(e, "操作失败"));
      return false;
    }
  };
  const d = detail.data;
  const [licenseForm] = Form.useForm();
  const [techForm] = Form.useForm();
  const [areaForm] = Form.useForm();
  const [capForm] = Form.useForm();

  return (
    <Drawer open width={860} title={d?.provider?.name ?? "服务方"} onClose={onClose}>
      <Space style={{ marginBottom: 12 }}>
        <Button onClick={() => run(() => serviceAdminApi.resume(id), "已启用")}>启用 / 恢复</Button>
        <Button danger onClick={() => run(() => serviceAdminApi.suspend(id, "MANUAL"), "已暂停，已派未开工的工单转人工改派")}>
          暂停
        </Button>
        <span>{d?.contactMasked}</span>
      </Space>
      <Tabs
        items={[
          {
            key: "licenses",
            label: "资质",
            children: (
              <>
                <Table
                  rowKey="id"
                  size="small"
                  pagination={false}
                  dataSource={d?.licenses ?? []}
                  columns={[
                    { title: "类型", dataIndex: "licenseType" },
                    { title: "编号", dataIndex: "licenseNo" },
                    { title: "州", dataIndex: "issuingState" },
                    { title: "到期", dataIndex: "validTo" },
                    { title: "状态", dataIndex: "status" },
                    {
                      title: "审核",
                      render: (_, l) =>
                        l.status === "PENDING_REVIEW" ? (
                          <Space>
                            <Button size="small" onClick={() => run(() => serviceAdminApi.reviewLicense(l.id ?? "", true))}>
                              通过
                            </Button>
                            <Button size="small" danger onClick={() => run(() => serviceAdminApi.reviewLicense(l.id ?? "", false))}>
                              驳回
                            </Button>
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
                    <Select style={{ width: 180 }} placeholder="类型" options={LICENSE_TYPES.map((value) => ({ value, label: value }))} />
                  </Form.Item>
                  <Form.Item name="licenseNo" rules={[{ required: true }]}>
                    <Input placeholder="编号" />
                  </Form.Item>
                  <Form.Item name="issuingState">
                    <Input placeholder="州" style={{ width: 70 }} />
                  </Form.Item>
                  <Form.Item name="validFrom" rules={[{ required: true }]}>
                    <DatePicker placeholder="生效" />
                  </Form.Item>
                  <Form.Item name="validTo" rules={[{ required: true }]}>
                    <DatePicker placeholder="到期" />
                  </Form.Item>
                  <Button htmlType="submit">登记</Button>
                </Form>
              </>
            ),
          },
          {
            key: "technicians",
            label: "技师",
            children: (
              <>
                <Table
                  rowKey="id"
                  size="small"
                  pagination={false}
                  dataSource={d?.technicians ?? []}
                  columns={[
                    { title: "姓名", dataIndex: "name" },
                    { title: "电话", dataIndex: "phoneMasked" },
                    { title: "账号 id", dataIndex: "userId" },
                    { title: "技能", dataIndex: "skills", render: (s?: string[]) => (s ?? []).join(", ") },
                    { title: "状态", dataIndex: "status" },
                  ]}
                />
                <Form
                  form={techForm}
                  layout="inline"
                  style={{ marginTop: 12 }}
                  onFinish={(v) => run(() => serviceAdminApi.addTechnician(id, v))}
                >
                  <Form.Item name="name" rules={[{ required: true }]}>
                    <Input placeholder="姓名" />
                  </Form.Item>
                  <Form.Item name="phone" rules={[{ required: true }]}>
                    <Input placeholder="电话" />
                  </Form.Item>
                  <Form.Item name="userId">
                    <Input placeholder="后台账号 id（技师端）" />
                  </Form.Item>
                  <Form.Item name="skills" rules={[{ required: true }]}>
                    <Select mode="multiple" style={{ width: 200 }} placeholder="技能" options={SERVICE_TYPES} />
                  </Form.Item>
                  <Form.Item name="homeZip" rules={[{ required: true }]}>
                    <Input placeholder="常驻邮编" style={{ width: 100 }} />
                  </Form.Item>
                  <Button htmlType="submit">添加</Button>
                </Form>
              </>
            ),
          },
          {
            key: "areas",
            label: "服务区域",
            children: (
              <>
                <Table
                  rowKey={(a) => `${a.zipPrefix}-${a.serviceType}`}
                  size="small"
                  pagination={false}
                  dataSource={d?.areas ?? []}
                  columns={[
                    { title: "邮编前缀", dataIndex: "zipPrefix" },
                    { title: "服务类型", dataIndex: "serviceType" },
                    { title: "时区", dataIndex: "timeZone" },
                    { title: "最早可约（天）", dataIndex: "leadDays" },
                  ]}
                />
                <Form
                  form={areaForm}
                  layout="inline"
                  style={{ marginTop: 12 }}
                  initialValues={{ timeZone: "America/Los_Angeles", leadDays: 2 }}
                  onFinish={(v) => run(() => serviceAdminApi.saveAreas(id, [...(d?.areas ?? []), v] as Record<string, unknown>[]))}
                >
                  <Form.Item name="zipPrefix" rules={[{ required: true, pattern: /^(\d{3}|\d{5})$/, message: "3 或 5 位" }]}>
                    <Input placeholder="邮编前缀" style={{ width: 100 }} />
                  </Form.Item>
                  <Form.Item name="serviceType" rules={[{ required: true }]}>
                    <Select style={{ width: 150 }} placeholder="服务类型" options={SERVICE_TYPES} />
                  </Form.Item>
                  <Form.Item name="timeZone" rules={[{ required: true }]}>
                    <Input style={{ width: 180 }} />
                  </Form.Item>
                  <Form.Item name="leadDays">
                    <InputNumber min={0} />
                  </Form.Item>
                  <Button htmlType="submit">添加</Button>
                </Form>
              </>
            ),
          },
          {
            key: "capacity",
            label: "时段与产能",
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
                    <DatePicker placeholder="开始" />
                  </Form.Item>
                  <Form.Item name="to" rules={[{ required: true }]}>
                    <DatePicker placeholder="结束" />
                  </Form.Item>
                  <Form.Item name="capacity" label="每窗容量">
                    <InputNumber min={0} />
                  </Form.Item>
                  <Button htmlType="submit">批量设置</Button>
                </Form>
                <Table
                  rowKey="id"
                  size="small"
                  dataSource={capacity.data ?? []}
                  columns={[
                    { title: "日期", dataIndex: "date" },
                    { title: "时间窗", dataIndex: "windowCode" },
                    { title: "容量", dataIndex: "capacity" },
                    { title: "占用中", dataIndex: "held" },
                    { title: "已预订", dataIndex: "booked" },
                    { title: "状态", dataIndex: "status" },
                    {
                      title: "操作",
                      render: (_, s) => (
                        <Button
                          size="small"
                          onClick={() => run(() => serviceAdminApi.setSlotOpen(s.id ?? "", s.status !== "OPEN"))}
                        >
                          {s.status === "OPEN" ? "关闭" : "开放"}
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
  const list = useQuery({
    queryKey: ["work-orders", queue, page, orderNo],
    queryFn: () => serviceAdminApi.workOrders({ queue: queue === "ALL" ? undefined : queue, orderNo: orderNo || undefined, page }),
  });
  return (
    <Card
      title="服务工单"
      extra={<Input.Search aria-label="订单号" placeholder="订单号" allowClear onSearch={(v) => { setOrderNo(v); setPage(1); }} />}
    >
      <Tabs
        activeKey={queue}
        onChange={(k) => {
          setQueue(k);
          setPage(1);
        }}
        items={[
          { key: "PENDING_DISPATCH", label: "待派" },
          { key: "OVERDUE_SCHEDULE", label: "超时未预约" },
          { key: "EXCEPTION", label: "异常" },
          { key: "TODAY", label: "今日" },
          { key: "ALL", label: "全部" },
        ]}
      />
      <Table<SvcWorkOrder>
        rowKey="workOrderNo"
        loading={list.isLoading}
        dataSource={list.data?.items ?? []}
        pagination={{ current: page, total: Number(list.data?.total ?? 0), onChange: setPage, pageSize: 20 }}
        columns={[
          { title: "工单号", dataIndex: "workOrderNo" },
          { title: "订单号", dataIndex: "orderNo" },
          { title: "服务", dataIndex: "serviceType", render: (t) => SERVICE_TYPES.find((x) => x.value === t)?.label ?? t },
          { title: "状态", dataIndex: "status", render: (s) => <Tag>{WORK_ORDER_STATUS[s ?? ""] ?? s}</Tag> },
          { title: "预约", render: (_, r) => (r.scheduledDate ? `${r.scheduledDate} ${r.windowCode ?? ""}` : "—") },
          { title: "服务方", dataIndex: "providerName" },
          { title: "邮编", dataIndex: "serviceZip" },
          { title: "暂停", dataIndex: "onHold", render: (v) => (v ? <Tag color="orange">售后暂停</Tag> : null) },
          { title: "操作", render: (_, r) => <Button onClick={() => setCurrent(r.workOrderNo ?? null)}>处理</Button> },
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
      message.success("已处理");
      await qc.invalidateQueries({ queryKey: ["work-order", no] });
      await qc.invalidateQueries({ queryKey: ["work-orders"] });
    } catch (e) {
      message.error(errorMessage(e, "操作失败"));
    }
  };

  return (
    <Drawer open width={720} title={`工单 ${no}`} onClose={onClose}>
      <Descriptions column={2} size="small" bordered>
        <Descriptions.Item label="状态">{WORK_ORDER_STATUS[w?.status ?? ""] ?? w?.status}</Descriptions.Item>
        <Descriptions.Item label="订单">{w?.orderNo}</Descriptions.Item>
        <Descriptions.Item label="服务方">{w?.providerName ?? "—"}</Descriptions.Item>
        <Descriptions.Item label="技师">{w?.technicianName ?? "—"}</Descriptions.Item>
        <Descriptions.Item label="预约">{w?.scheduledDate ? `${w.scheduledDate} ${w.windowCode}` : "—"}</Descriptions.Item>
        <Descriptions.Item label="地址（派单后可见）">{detail.data?.addressLine ?? "—"}</Descriptions.Item>
        <Descriptions.Item label="爽约 / 改约 / 改派">
          {detail.data?.noShowCount ?? 0} / {detail.data?.rescheduleCount ?? 0} / {detail.data?.reassignCount ?? 0}
        </Descriptions.Item>
        <Descriptions.Item label="失败 / 取消原因">{w?.failReason ?? w?.cancelReason ?? "—"}</Descriptions.Item>
      </Descriptions>
      <Card size="small" title="预约 / 改约（不受 24 小时限制）" style={{ marginTop: 12 }}>
        <Space>
          <Select
            aria-label="时段"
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
            确认时段
          </Button>
        </Space>
      </Card>
      <Card size="small" title="派单 / 改派" style={{ marginTop: 12 }}>
        <Space>
          <Select
            aria-label="服务方"
            style={{ width: 240 }}
            showSearch
            optionFilterProp="label"
            value={providerId}
            onChange={setProviderId}
            options={(providers.data ?? []).map((p) => ({ value: p.id, label: p.name }))}
          />
          <Button disabled={!providerId} onClick={() => run(() => serviceAdminApi.dispatch(no, providerId ?? ""))}>
            派单
          </Button>
          {row?.deliveryNo && (
            <Button onClick={() => run(() => serviceAdminApi.pickup(row.deliveryNo ?? ""))}>代录到仓提货</Button>
          )}
        </Space>
      </Card>
      <Card size="small" title="代录（开工、完工、爽约、失败）" style={{ marginTop: 12 }}>
        <Space direction="vertical" style={{ width: "100%" }}>
          <Select
            aria-label="结果"
            style={{ width: 240 }}
            value={status}
            onChange={setStatus}
            options={recordOptions(w?.status)}
          />
          <ProofUpload label="凭证照片（完工、现场不具备条件必填）" value={fileKey} upload={(f) => serviceAdminApi.uploadProof(no, f)} onChange={setFileKey} />
          <Input aria-label="备注" placeholder="备注" value={remark} onChange={(e) => setRemark(e.target.value)} />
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
            提交
          </Button>
        </Space>
      </Card>
      <Table
        style={{ marginTop: 12 }}
        rowKey={(l) => `${l.action}-${l.at}`}
        size="small"
        pagination={false}
        dataSource={detail.data?.timeline ?? []}
        columns={[
          { title: "动作", dataIndex: "action" },
          { title: "状态", dataIndex: "toStatus" },
          { title: "操作人", dataIndex: "operatorType" },
          { title: "时间", dataIndex: "at" },
          { title: "备注", dataIndex: "remark" },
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
      message.error(errorMessage(e, "上传失败"));
    } finally {
      setBusy(false);
    }
  };

  return (
    <Space>
      <Button loading={busy} onClick={() => ref.current?.click()}>
        {value ? `${label}：已上传，重新选择` : `上传${label}`}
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
            开工
          </Button>
        )}
        {(w.status === "DISPATCHED" || w.status === "IN_PROGRESS") && (
          <ProofUpload label="现场照片或完工照片" value={fileKey} upload={(f) => serviceAdminApi.techUploadProof(no, f)} onChange={setFileKey} />
        )}
        {w.status === "IN_PROGRESS" && (
          <>
            <ProofUpload label="买家签字照片" value={signature} upload={(f) => serviceAdminApi.techUploadProof(no, f)} onChange={setSignature} />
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
              完工
            </Button>
          </>
        )}
        {(w.status === "DISPATCHED" || w.status === "IN_PROGRESS") && (
          <Space>
            <Button onClick={() => run(() => serviceAdminApi.techException(no, "BUYER_NO_SHOW", []))}>客户不在</Button>
            <Button danger disabled={!fileKey} onClick={() => run(() => serviceAdminApi.techException(no, "SITE_NOT_READY", [fileKey]))}>
              不具备安装条件
            </Button>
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
  const list = useQuery({ queryKey: ["my-work-orders"], queryFn: () => serviceAdminApi.myWorkOrders(dayjs().format("YYYY-MM-DD")) });

  const run = async (fn: () => Promise<unknown>) => {
    try {
      await fn();
      message.success("已提交");
      await qc.invalidateQueries({ queryKey: ["my-work-orders"] });
    } catch (e) {
      message.error(errorMessage(e, "操作失败"));
    }
  };

  return (
    <Space direction="vertical" style={{ width: "100%" }}>
      {/* 取数失败不能显示成“今天没有工单”：账号没绑定技师时后端是 404，其余错误原样提示（功能验证 #397） */}
      {list.error ? (
        <Alert
          type="warning"
          showIcon
          message={list.error instanceof ApiError && list.error.status === 404 ? "当前账号没有绑定服务技师" : errorMessage(list.error, "工单加载失败")}
        />
      ) : (
        (list.data ?? []).length === 0 && <Card>今天没有工单</Card>
      )}
      {(list.data ?? []).map((w) => (
        <TechnicianCard key={w.workOrderNo} w={w} run={run} />
      ))}
    </Space>
  );
}
