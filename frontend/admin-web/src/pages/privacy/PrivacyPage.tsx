import { useMutation, useQuery, useQueryClient } from "@tanstack/react-query";
import { errorMessage, randomUuid } from "@yuanyuan/api-client";
import { App, Button, Card, Descriptions, Form, Input, InputNumber, Modal, Select, Space, Switch, Table, Tabs, Tag, Typography } from "antd";
import { useState } from "react";
import { Link, useNavigate, useParams } from "react-router";
import { label } from "../../dict";
import {
  CONSENT_PURPOSE,
  CONSENT_SOURCE,
  CONSENT_STATUS,
  HOLD_SCOPE,
  REQUEST_CHANNEL,
  retainedText,
  TASK_ACTION,
  TASK_MODULE,
  VERIFICATION_STATUS,
  dueTag,
  privacyApi,
  STATUS_LABEL,
  TASK_STATUS,
  TYPE_LABEL,
  type ConsentLookup,
  type LegalHold,
  type PrivacyFilter,
  type PrivacyRequestRow,
  type PrivacyTask,
} from "./privacyApi";
import { t as tr } from "../../i18n";
import { formatSiteTime } from "../../siteTime";

const time = (v?: string) => (v ? formatSiteTime(v) : "-");
const open = (s?: string) => s === "RECEIVED" || s === "IN_PROGRESS";

function useFail() {
  const { message } = App.useApp();
  return (e: unknown) => void message.error(errorMessage(e, tr("操作失败")));
}

/**
 * 隐私与同意（管理后台 #14，权限 privacy:handle；一期收尾 A1，设计变更 iteration-4 #305–#309）：权利请求工单（临期优先）、
 * 法律保留、同意记录查询、个人数据清单。请求详情在 /privacy/requests/:requestNo。
 */
export function PrivacyPage() {
  return (
    <Card title={tr("隐私与同意")}>
      <Tabs
        items={[
          { key: "requests", label: tr("权利请求"), children: <RequestsTab /> },
          { key: "holds", label: tr("法律保留"), children: <HoldsTab /> },
          { key: "consents", label: tr("同意记录"), children: <ConsentsTab /> },
          { key: "inventory", label: tr("个人数据清单"), children: <InventoryTab /> },
        ]}
      />
    </Card>
  );
}

export function RequestsTab() {
  const qc = useQueryClient();
  const fail = useFail();
  const { message } = App.useApp();
  const navigate = useNavigate();
  // 代买家提交删除请求（cn-#63）：监护人反映不满十四周岁的儿童未经同意注册等；requestId 每次打开对话框生成一次，重复提交幂等
  const [deleting, setDeleting] = useState<string | null>(null);
  const [delForm] = Form.useForm();
  const submitDelete = useMutation({
    mutationFn: (v: { userId: string; reason: string }) => privacyApi.deleteOnBehalf(v.userId.trim(), deleting!, v.reason),
    onSuccess: (d) => {
      const no = d.summary?.requestNo;
      message.success(tr("已提交删除请求 {{requestNo}}", { requestNo: no ?? "" }));
      setDeleting(null);
      qc.invalidateQueries({ queryKey: ["privacy-requests"] });
      if (no) navigate(`/privacy/requests/${no}`);
    },
    onError: fail,
  });
  const [filter, setFilter] = useState<PrivacyFilter>({ status: "IN_PROGRESS" });
  const [page, setPage] = useState(1);
  const [size, setSize] = useState(20);
  const list = useQuery({ queryKey: ["privacy-requests", filter, page, size], queryFn: () => privacyApi.list(filter, page, size) });
  return (
    <Space direction="vertical" style={{ width: "100%" }}>
      <Space wrap>
        <Select
          aria-label={tr("状态")}
          style={{ width: 140 }}
          allowClear
          placeholder={tr("全部状态")}
          value={filter.status}
          options={Object.entries(STATUS_LABEL).map(([value, v]) => ({ value, label: v.label }))}
          onChange={(status) => {
            setPage(1);
            setFilter((f) => ({ ...f, status }));
          }}
        />
        <Select
          aria-label={tr("类型")}
          style={{ width: 160 }}
          allowClear
          placeholder={tr("全部类型")}
          value={filter.type}
          options={Object.entries(TYPE_LABEL).map(([value, label]) => ({ value, label }))}
          onChange={(type) => {
            setPage(1);
            setFilter((f) => ({ ...f, type }));
          }}
        />
        <Select
          aria-label={tr("到期")}
          style={{ width: 160 }}
          allowClear
          placeholder={tr("不限到期")}
          value={filter.dueWithinDays}
          options={[
            { value: 7, label: tr("7 天内到期") },
            { value: 0, label: tr("已超期") },
          ]}
          onChange={(dueWithinDays) => {
            setPage(1);
            setFilter((f) => ({ ...f, dueWithinDays }));
          }}
        />
        <Button onClick={() => setDeleting(randomUuid())}>{tr("代买家提交删除")}</Button>
        <Input.Search
          aria-label={tr("请求号")}
          placeholder={tr("请求号 PR-…")}
          style={{ width: 200 }}
          allowClear
          onSearch={(requestNo) => {
            setPage(1);
            setFilter((f) => ({ ...f, requestNo: requestNo || undefined }));
          }}
        />
      </Space>
      <Table<PrivacyRequestRow>
        rowKey="requestNo"
        loading={list.isLoading}
        dataSource={list.data?.items ?? []}
        size="middle"
        sticky={{ offsetHeader: 56 }}
        scroll={{ y: "calc(100vh - 400px)" }}
        pagination={{
          current: page,
          pageSize: size,
          total: Number(list.data?.total ?? 0),
          showSizeChanger: true,
          pageSizeOptions: [20, 50, 100],
          showTotal: (n) => tr("共 {{n}} 条", { n }),
          onChange: (p, s) => {
            setPage(s !== size ? 1 : p);
            setSize(s);
          },
        }}
        columns={[
          { title: tr("请求号"), dataIndex: "requestNo", width: 230, render: (no: string) => <Link style={{ whiteSpace: "nowrap" }} to={`/privacy/requests/${no}`}>{no}</Link> },
          { title: tr("类型"), dataIndex: "type", width: 140, render: (t: string) => TYPE_LABEL[t] ?? t },
          { title: tr("渠道"), dataIndex: "channel", render: (v?: string) => label(REQUEST_CHANNEL, v) },
          { title: tr("州"), dataIndex: "jurisdiction", width: 70, render: (v?: string) => v ?? "-" },
          {
            title: tr("状态"),
            dataIndex: "status",
            width: 110,
            render: (s: string) => <Tag color={STATUS_LABEL[s]?.color}>{STATUS_LABEL[s]?.label ?? s}</Tag>,
          },
          { title: tr("收到"), dataIndex: "receivedAt", width: 170, render: time },
          {
            title: tr("期限"),
            width: 170,
            render: (_: unknown, r) => {
              const d = dueTag(r.daysLeft === undefined ? undefined : Number(r.daysLeft), open(r.status));
              return (
                <Space size={4}>
                  <Tag color={d.color}>{d.text}</Tag>
                  {r.extendedDueAt && <Tag>{tr("已延期")}</Tag>}
                </Space>
              );
            },
          },
        ]}
      />
      <Modal
        title={tr("代买家提交删除请求")}
        open={deleting !== null}
        onCancel={() => setDeleting(null)}
        okText={tr("提交")}
        confirmLoading={submitDelete.isPending}
        onOk={() => delForm.validateFields().then((v) => submitDelete.mutate(v))}
        destroyOnHidden
      >
        <Typography.Paragraph type="secondary">
          {tr("用于监护人反映不满十四周岁的儿童未经同意注册等情形。核实后提交，走与买家注销同一删除流程（法律要求保存的交易和税务记录除外），操作记审计。")}
        </Typography.Paragraph>
        <Form form={delForm} layout="vertical" preserve={false}>
          <Form.Item name="userId" label={tr("买家 id")} rules={[{ required: true, whitespace: true, pattern: /^\s*\d+\s*$/ }]}>
            <Input maxLength={20} />
          </Form.Item>
          <Form.Item name="reason" label={tr("原因")} rules={[{ required: true, whitespace: true }]}>
            <Input.TextArea rows={2} maxLength={255} />
          </Form.Item>
        </Form>
      </Modal>
    </Space>
  );
}

/** 请求详情：各模块任务与保留例外；延期（一次，≤ 45 天）、驳回、重新派发、标记任务、人工完成。 */
export function PrivacyRequestPage() {
  const { requestNo = "" } = useParams();
  const qc = useQueryClient();
  const fail = useFail();
  const { message } = App.useApp();
  const detail = useQuery({ queryKey: ["privacy-request", requestNo], queryFn: () => privacyApi.detail(requestNo) });
  const [dialog, setDialog] = useState<"extend" | "reject" | "complete" | null>(null);
  const [marking, setMarking] = useState<PrivacyTask | null>(null);
  const [form] = Form.useForm();
  const done = (text: string) => () => {
    message.success(text);
    setDialog(null);
    setMarking(null);
    form.resetFields();
    qc.invalidateQueries({ queryKey: ["privacy-request", requestNo] });
  };
  const extend = useMutation({
    mutationFn: (v: { days: number; reason: string }) => privacyApi.extend(requestNo, v.days, v.reason),
    onSuccess: done(tr("已延期并通知买家")),
    onError: fail,
  });
  const reject = useMutation({
    mutationFn: (v: { reason: string }) => privacyApi.reject(requestNo, v.reason),
    onSuccess: done(tr("已驳回并通知买家")),
    onError: fail,
  });
  const complete = useMutation({
    mutationFn: (v: { note?: string }) => privacyApi.complete(requestNo, v.note),
    onSuccess: done(tr("已完成")),
    onError: fail,
  });
  const retry = useMutation({ mutationFn: () => privacyApi.retry(requestNo), onSuccess: done(tr("已重新派发")), onError: fail });
  const mark = useMutation({
    mutationFn: (v: { status: string; note?: string }) =>
      privacyApi.markTask(requestNo, { module: marking!.module!, action: marking!.action!, status: v.status, note: v.note }),
    onSuccess: done(tr("已标记")),
    onError: fail,
  });

  const d = detail.data;
  const s = d?.summary;
  const isOpen = open(s?.status);
  const pending = (d?.tasks ?? []).some((t) => t.status === "PENDING" || t.status === "FAILED");
  return (
    <Card
      title={tr("隐私请求 {{requestNo}}", { requestNo })}
      loading={detail.isLoading}
      extra={
        isOpen && (
          <Space>
            <Button onClick={() => setDialog("extend")} disabled={!!s?.extendedDueAt}>
              {tr("延期")}</Button>
            <Button onClick={() => retry.mutate()} loading={retry.isPending} disabled={!pending}>
              {tr("重新派发")}</Button>
            <Button type="primary" onClick={() => setDialog("complete")} disabled={pending}>
              {tr("完成")}</Button>
            <Button danger onClick={() => setDialog("reject")}>
              {tr("驳回")}</Button>
          </Space>
        )
      }
    >
      {s && (
        <Descriptions column={2} size="small" bordered>
          <Descriptions.Item label={tr("类型")}>{TYPE_LABEL[s.type ?? ""] ?? s.type}</Descriptions.Item>
          <Descriptions.Item label={tr("状态")}>
            <Tag color={STATUS_LABEL[s.status ?? ""]?.color}>{STATUS_LABEL[s.status ?? ""]?.label ?? s.status}</Tag>
          </Descriptions.Item>
          <Descriptions.Item label={tr("买家 id")}>{s.userId ?? tr("-（游客）")}</Descriptions.Item>
          <Descriptions.Item label={tr("身份验证")}>{label(VERIFICATION_STATUS, s.verificationStatus)}</Descriptions.Item>
          <Descriptions.Item label={tr("收到")}>{time(s.receivedAt)}</Descriptions.Item>
          <Descriptions.Item label={tr("期限")}>
            {time(s.extendedDueAt ?? s.dueAt)} {s.extendedDueAt && <Tag>{tr("已延期：")}{d?.extensionReason}</Tag>}
          </Descriptions.Item>
          <Descriptions.Item label={tr("法律保留")}>{d?.legalHold ? <Tag color="red">{tr("生效中")}</Tag> : tr("无")}</Descriptions.Item>
          <Descriptions.Item label={tr("完成")}>{time(s.completedAt)}</Descriptions.Item>
          {d?.completionNote && (
            <Descriptions.Item label={tr("完成说明")} span={2}>
              {d.completionNote}
            </Descriptions.Item>
          )}
          {d?.rejectReason && (
            <Descriptions.Item label={tr("驳回原因")} span={2}>
              {d.rejectReason}
            </Descriptions.Item>
          )}
        </Descriptions>
      )}
      <Typography.Title level={5} style={{ marginTop: 16 }}>
        {tr("各模块执行进度")}</Typography.Title>
      <Table<PrivacyTask>
        rowKey={(t) => `${t.module}:${t.action}`}
        pagination={false}
        dataSource={d?.tasks ?? []}
        columns={[
          { title: tr("模块"), dataIndex: "module", render: (v?: string) => label(TASK_MODULE, v) },
          { title: tr("动作"), dataIndex: "action", render: (v?: string) => label(TASK_ACTION, v) },
          {
            title: tr("状态"),
            dataIndex: "status",
            render: (st: string) => <Tag color={TASK_STATUS[st]?.color}>{TASK_STATUS[st]?.label ?? st}</Tag>,
          },
          { title: tr("处理条数"), dataIndex: "affectedRows", render: (v?: number) => v ?? "-" },
          { title: tr("保留说明"), dataIndex: "retainedReason", render: (v?: string) => retainedText(v) },
          { title: tr("处理备注"), dataIndex: "handlerNote", render: (v?: string) => v ?? "-" },
          { title: tr("错误"), dataIndex: "lastError", render: (v?: string) => v ?? "-" },
          {
            title: tr("操作"),
            render: (_: unknown, t) =>
              isOpen && (t.status === "PENDING" || t.status === "FAILED") ? (
                <Button type="link" size="small" onClick={() => setMarking(t)}>
                  {tr("标记结果")}</Button>
              ) : null,
          },
        ]}
      />
      <Modal
        title={dialog === "extend" ? tr("延期（只能一次）") : dialog === "reject" ? tr("驳回请求") : tr("完成请求")}
        open={dialog !== null}
        onCancel={() => setDialog(null)}
        okText={tr("确定")}
        confirmLoading={extend.isPending || reject.isPending || complete.isPending}
        onOk={() =>
          form.validateFields().then((v) => {
            if (dialog === "extend") extend.mutate(v);
            else if (dialog === "reject") reject.mutate(v);
            else complete.mutate(v);
          })
        }
        destroyOnHidden
      >
        <Form form={form} layout="vertical" preserve={false}>
          {dialog === "extend" && (
            <Form.Item name="days" label={tr("延期天数")} initialValue={45} rules={[{ required: true }]}>
              <InputNumber min={1} max={45} />
            </Form.Item>
          )}
          {dialog !== "complete" ? (
            <Form.Item name="reason" label={tr("原因（英文，会写进给买家的邮件）")} rules={[{ required: true, whitespace: true }]}>
              <Input.TextArea rows={3} maxLength={255} />
            </Form.Item>
          ) : (
            <Form.Item name="note" label={tr("完成说明（可选，英文，会写进给买家的完成通知）")}>
              <Input.TextArea rows={3} maxLength={500} />
            </Form.Item>
          )}
        </Form>
      </Modal>
      <Modal
        title={tr("标记任务：{{value}} {{value2}}", { value: label(TASK_MODULE, marking?.module), value2: label(TASK_ACTION, marking?.action) })}
        open={marking !== null}
        onCancel={() => setMarking(null)}
        okText={tr("确定")}
        confirmLoading={mark.isPending}
        onOk={() => form.validateFields().then((v) => mark.mutate(v))}
        destroyOnHidden
      >
        <Form form={form} layout="vertical" preserve={false}>
          <Form.Item name="status" label={tr("结果")} initialValue="DONE" rules={[{ required: true }]}>
            <Select
              aria-label={tr("结果")}
              options={[
                { value: "DONE", label: tr("已完成") },
                { value: "NOT_APPLICABLE", label: tr("不适用") },
                { value: "FAILED", label: tr("失败") },
              ]}
            />
          </Form.Item>
          <Form.Item name="note" label={tr("内部备注（只在后台显示，不会发给买家）")}>
            <Input.TextArea rows={2} maxLength={255} />
          </Form.Item>
        </Form>
      </Modal>
    </Card>
  );
}

export function HoldsTab() {
  const qc = useQueryClient();
  const fail = useFail();
  const { message, modal } = App.useApp();
  const [activeOnly, setActiveOnly] = useState(true);
  const [adding, setAdding] = useState(false);
  const [form] = Form.useForm();
  const holds = useQuery({ queryKey: ["privacy-holds", activeOnly], queryFn: () => privacyApi.holds(activeOnly) });
  const refresh = () => qc.invalidateQueries({ queryKey: ["privacy-holds"] });
  const create = useMutation({
    mutationFn: (v: { scopeType: string; scopeId: string; reason: string }) => privacyApi.createHold(v.scopeType, v.scopeId, v.reason),
    onSuccess: () => {
      message.success(tr("已建立法律保留"));
      setAdding(false);
      form.resetFields();
      refresh();
    },
    onError: fail,
  });
  const release = (h: LegalHold) => {
    let reason = "";
    modal.confirm({
      title: tr("解除法律保留 {{holdNo}}", { holdNo: h.holdNo }),
      content: <Input.TextArea aria-label={tr("解除原因")} rows={2} onChange={(e) => (reason = e.target.value)} />,
      okText: tr("解除"),
      onOk: () =>
        privacyApi.releaseHold(h.holdNo!, reason).then(() => {
          message.success(tr("已解除"));
          refresh();
        }, fail),
    });
  };
  return (
    <Space direction="vertical" style={{ width: "100%" }}>
      <Space>
        <Button type="primary" onClick={() => setAdding(true)}>
          {tr("建立法律保留")}</Button>
        <Switch checked={activeOnly} onChange={setActiveOnly} aria-label={tr("只看生效中")} /> {" "}{tr("只看生效中")}</Space>
      <Table<LegalHold>
        rowKey="holdNo"
        loading={holds.isLoading}
        dataSource={holds.data ?? []}
        pagination={false}
        columns={[
          { title: tr("编号"), dataIndex: "holdNo" },
          { title: tr("范围"), render: (_: unknown, h) => `${label(HOLD_SCOPE, h.scopeType)}：${h.scopeId}` },
          { title: tr("原因"), dataIndex: "reason" },
          { title: tr("建立"), dataIndex: "createdAt", render: time },
          {
            title: tr("状态"),
            render: (_: unknown, h) => (h.releasedAt ? <Tag>{tr("已解除")}{" "}{time(h.releasedAt)}</Tag> : <Tag color="red">{tr("生效中")}</Tag>),
          },
          {
            title: tr("操作"),
            render: (_: unknown, h) =>
              !h.releasedAt && (
                <Button type="link" size="small" onClick={() => release(h)}>
                  {tr("解除")}</Button>
              ),
          },
        ]}
      />
      <Modal
        title={tr("建立法律保留")}
        open={adding}
        onCancel={() => setAdding(false)}
        okText={tr("建立")}
        confirmLoading={create.isPending}
        onOk={() => form.validateFields().then((v) => create.mutate(v))}
        destroyOnHidden
      >
        <Form form={form} layout="vertical" preserve={false}>
          <Form.Item name="scopeType" label={tr("范围")} initialValue="USER" rules={[{ required: true }]}>
            <Select
              aria-label={tr("范围")}
              options={[
                { value: "USER", label: tr("买家（买家 id）") },
                { value: "ORDER", label: tr("订单（订单号）") },
                { value: "CASE", label: tr("客服工单（工单号）") },
              ]}
            />
          </Form.Item>
          <Form.Item name="scopeId" label={tr("编号")} rules={[{ required: true, whitespace: true }]}>
            <Input maxLength={64} />
          </Form.Item>
          <Form.Item name="reason" label={tr("原因")} rules={[{ required: true, whitespace: true }]}>
            <Input.TextArea rows={2} maxLength={255} />
          </Form.Item>
        </Form>
      </Modal>
    </Space>
  );
}

export function ConsentsTab() {
  const fail = useFail();
  const [subjectType, setSubjectType] = useState("USER");
  const [result, setResult] = useState<ConsentLookup | null>(null);
  const lookup = (subjectId: string) => {
    if (!subjectId.trim()) return;
    privacyApi.consents(subjectType, subjectId.trim()).then(setResult, fail);
  };
  return (
    <Space direction="vertical" style={{ width: "100%" }}>
      <Space>
        <Select
          aria-label={tr("主体类型")}
          style={{ width: 140 }}
          value={subjectType}
          onChange={setSubjectType}
          options={[
            { value: "USER", label: tr("买家 id") },
            { value: "VISITOR", label: tr("访客 id") },
          ]}
        />
        <Input.Search aria-label={tr("主体编号")} placeholder={tr("输入后查询（记审计）")} onSearch={lookup} style={{ width: 280 }} />
      </Space>
      {result && (
        <>
          <Typography.Title level={5}>{tr("当前状态")}</Typography.Title>
          <Table
            rowKey="purpose"
            size="small"
            pagination={false}
            dataSource={result.current ?? []}
            columns={[
              { title: tr("用途"), dataIndex: "purpose", render: (v?: string) => label(CONSENT_PURPOSE, v) },
              { title: tr("状态"), dataIndex: "status", render: (v?: string) => label(CONSENT_STATUS, v) },
              { title: tr("文案版本"), dataIndex: "textVersion" },
              { title: tr("更新"), dataIndex: "updatedAt", render: time },
            ]}
          />
          <Typography.Title level={5}>{tr("证据记录（最近 100 条）")}</Typography.Title>
          <Table
            rowKey={(r) => `${r.purpose}-${r.createdAt}-${r.status}`}
            size="small"
            pagination={false}
            dataSource={result.records ?? []}
            columns={[
              { title: tr("时间"), dataIndex: "createdAt", render: time },
              { title: tr("用途"), dataIndex: "purpose", render: (v?: string) => label(CONSENT_PURPOSE, v) },
              { title: tr("状态"), dataIndex: "status", render: (v?: string) => label(CONSENT_STATUS, v) },
              { title: tr("来源"), dataIndex: "source", render: (v?: string) => label(CONSENT_SOURCE, v) },
              { title: tr("文案版本"), dataIndex: "textVersion" },
              { title: tr("客户端"), dataIndex: "channel", render: (v?: string) => v ?? "" },
              { title: "IP", dataIndex: "ipMasked" },
            ]}
          />
        </>
      )}
    </Space>
  );
}

export function InventoryTab() {
  const inv = useQuery({ queryKey: ["privacy-inventory"], queryFn: () => privacyApi.inventory() });
  return (
    <Table
      rowKey={(r) => `${r.module}.${r.tableName}`}
      size="small"
      loading={inv.isLoading}
      dataSource={inv.data ?? []}
      pagination={false}
      columns={[
        { title: tr("模块"), dataIndex: "module", render: (v?: string) => label(TASK_MODULE, v) },
        { title: tr("表"), dataIndex: "tableName" },
        { title: tr("字段"), dataIndex: "fieldName" },
        { title: tr("类别"), dataIndex: "category" },
        { title: tr("敏感"), dataIndex: "sensitive", render: (v: boolean) => (v ? tr("是") : "") },
        { title: tr("留存"), dataIndex: "retention" },
        { title: tr("删除方式"), dataIndex: "deletionMethod" },
        {
          title: tr("处理"),
          render: (_: unknown, r) => (r.handler === "RETAINED" ? <Tag color="blue">{tr("法定 / 安全保留")}</Tag> : r.handler),
        },
        { title: tr("保留原因"), dataIndex: "retainedReason", render: (v?: string) => v ?? "" },
      ]}
    />
  );
}
