import { useMutation, useQuery, useQueryClient } from "@tanstack/react-query";
import { errorMessage } from "@yuanyuan/api-client";
import { App, Button, Card, Descriptions, Form, Input, InputNumber, Modal, Select, Space, Switch, Table, Tabs, Tag, Typography } from "antd";
import { useState } from "react";
import { Link, useParams } from "react-router";
import {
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

const time = (v?: string) => (v ? new Date(v).toLocaleString("zh-CN") : "-");
const open = (s?: string) => s === "RECEIVED" || s === "IN_PROGRESS";

function useFail() {
  const { message } = App.useApp();
  return (e: unknown) => message.error(errorMessage(e, "操作失败"));
}

/**
 * 隐私与同意（管理后台 #14，权限 privacy:handle；一期收尾 A1，设计变更 iteration-4 #305–#309）：权利请求工单（临期优先）、
 * 法律保留、同意记录查询、个人数据清单。请求详情在 /privacy/requests/:requestNo。
 */
export function PrivacyPage() {
  return (
    <Card title="隐私与同意">
      <Tabs
        items={[
          { key: "requests", label: "权利请求", children: <RequestsTab /> },
          { key: "holds", label: "法律保留", children: <HoldsTab /> },
          { key: "consents", label: "同意记录", children: <ConsentsTab /> },
          { key: "inventory", label: "个人数据清单", children: <InventoryTab /> },
        ]}
      />
    </Card>
  );
}

export function RequestsTab() {
  const [filter, setFilter] = useState<PrivacyFilter>({ status: "IN_PROGRESS" });
  const [page, setPage] = useState(1);
  const list = useQuery({ queryKey: ["privacy-requests", filter, page], queryFn: () => privacyApi.list(filter, page) });
  return (
    <Space direction="vertical" style={{ width: "100%" }}>
      <Space wrap>
        <Select
          aria-label="状态"
          style={{ width: 140 }}
          allowClear
          placeholder="全部状态"
          value={filter.status}
          options={Object.entries(STATUS_LABEL).map(([value, v]) => ({ value, label: v.label }))}
          onChange={(status) => {
            setPage(1);
            setFilter((f) => ({ ...f, status }));
          }}
        />
        <Select
          aria-label="类型"
          style={{ width: 160 }}
          allowClear
          placeholder="全部类型"
          value={filter.type}
          options={Object.entries(TYPE_LABEL).map(([value, label]) => ({ value, label }))}
          onChange={(type) => {
            setPage(1);
            setFilter((f) => ({ ...f, type }));
          }}
        />
        <Select
          aria-label="到期"
          style={{ width: 160 }}
          allowClear
          placeholder="不限到期"
          value={filter.dueWithinDays}
          options={[
            { value: 7, label: "7 天内到期" },
            { value: 0, label: "已超期" },
          ]}
          onChange={(dueWithinDays) => {
            setPage(1);
            setFilter((f) => ({ ...f, dueWithinDays }));
          }}
        />
        <Input.Search
          aria-label="请求号"
          placeholder="请求号 PR-…"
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
        pagination={{ current: page, pageSize: 20, total: Number(list.data?.total ?? 0), onChange: setPage }}
        columns={[
          { title: "请求号", dataIndex: "requestNo", render: (no: string) => <Link to={`/privacy/requests/${no}`}>{no}</Link> },
          { title: "类型", dataIndex: "type", render: (t: string) => TYPE_LABEL[t] ?? t },
          { title: "渠道", dataIndex: "channel" },
          { title: "州", dataIndex: "jurisdiction", render: (v?: string) => v ?? "-" },
          {
            title: "状态",
            dataIndex: "status",
            render: (s: string) => <Tag color={STATUS_LABEL[s]?.color}>{STATUS_LABEL[s]?.label ?? s}</Tag>,
          },
          { title: "收到", dataIndex: "receivedAt", render: time },
          {
            title: "期限",
            render: (_: unknown, r) => {
              const d = dueTag(r.daysLeft === undefined ? undefined : Number(r.daysLeft), open(r.status));
              return (
                <Space size={4}>
                  <Tag color={d.color}>{d.text}</Tag>
                  {r.extendedDueAt && <Tag>已延期</Tag>}
                </Space>
              );
            },
          },
        ]}
      />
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
    onSuccess: done("已延期并通知买家"),
    onError: fail,
  });
  const reject = useMutation({
    mutationFn: (v: { reason: string }) => privacyApi.reject(requestNo, v.reason),
    onSuccess: done("已驳回并通知买家"),
    onError: fail,
  });
  const complete = useMutation({
    mutationFn: (v: { note?: string }) => privacyApi.complete(requestNo, v.note),
    onSuccess: done("已完成"),
    onError: fail,
  });
  const retry = useMutation({ mutationFn: () => privacyApi.retry(requestNo), onSuccess: done("已重新派发"), onError: fail });
  const mark = useMutation({
    mutationFn: (v: { status: string; note?: string }) =>
      privacyApi.markTask(requestNo, { module: marking!.module!, action: marking!.action!, status: v.status, note: v.note }),
    onSuccess: done("已标记"),
    onError: fail,
  });

  const d = detail.data;
  const s = d?.summary;
  const isOpen = open(s?.status);
  const pending = (d?.tasks ?? []).some((t) => t.status === "PENDING" || t.status === "FAILED");
  return (
    <Card
      title={`隐私请求 ${requestNo}`}
      loading={detail.isLoading}
      extra={
        isOpen && (
          <Space>
            <Button onClick={() => setDialog("extend")} disabled={!!s?.extendedDueAt}>
              延期
            </Button>
            <Button onClick={() => retry.mutate()} loading={retry.isPending} disabled={!pending}>
              重新派发
            </Button>
            <Button type="primary" onClick={() => setDialog("complete")} disabled={pending}>
              完成
            </Button>
            <Button danger onClick={() => setDialog("reject")}>
              驳回
            </Button>
          </Space>
        )
      }
    >
      {s && (
        <Descriptions column={2} size="small" bordered>
          <Descriptions.Item label="类型">{TYPE_LABEL[s.type ?? ""] ?? s.type}</Descriptions.Item>
          <Descriptions.Item label="状态">
            <Tag color={STATUS_LABEL[s.status ?? ""]?.color}>{STATUS_LABEL[s.status ?? ""]?.label ?? s.status}</Tag>
          </Descriptions.Item>
          <Descriptions.Item label="买家 id">{s.userId ?? "-（游客）"}</Descriptions.Item>
          <Descriptions.Item label="身份验证">{s.verificationStatus}</Descriptions.Item>
          <Descriptions.Item label="收到">{time(s.receivedAt)}</Descriptions.Item>
          <Descriptions.Item label="期限">
            {time(s.extendedDueAt ?? s.dueAt)} {s.extendedDueAt && <Tag>已延期：{d?.extensionReason}</Tag>}
          </Descriptions.Item>
          <Descriptions.Item label="法律保留">{d?.legalHold ? <Tag color="red">生效中</Tag> : "无"}</Descriptions.Item>
          <Descriptions.Item label="完成">{time(s.completedAt)}</Descriptions.Item>
          {d?.completionNote && (
            <Descriptions.Item label="完成说明" span={2}>
              {d.completionNote}
            </Descriptions.Item>
          )}
          {d?.rejectReason && (
            <Descriptions.Item label="驳回原因" span={2}>
              {d.rejectReason}
            </Descriptions.Item>
          )}
        </Descriptions>
      )}
      <Typography.Title level={5} style={{ marginTop: 16 }}>
        各模块执行进度
      </Typography.Title>
      <Table<PrivacyTask>
        rowKey={(t) => `${t.module}:${t.action}`}
        pagination={false}
        dataSource={d?.tasks ?? []}
        columns={[
          { title: "模块", dataIndex: "module" },
          { title: "动作", dataIndex: "action" },
          {
            title: "状态",
            dataIndex: "status",
            render: (st: string) => <Tag color={TASK_STATUS[st]?.color}>{TASK_STATUS[st]?.label ?? st}</Tag>,
          },
          { title: "处理条数", dataIndex: "affectedRows", render: (v?: number) => v ?? "-" },
          { title: "保留说明", dataIndex: "retainedReason", render: (v?: string) => v ?? "-" },
          { title: "错误", dataIndex: "lastError", render: (v?: string) => v ?? "-" },
          {
            title: "操作",
            render: (_: unknown, t) =>
              isOpen && (t.status === "PENDING" || t.status === "FAILED") ? (
                <Button size="small" onClick={() => setMarking(t)}>
                  标记结果
                </Button>
              ) : null,
          },
        ]}
      />
      <Modal
        title={dialog === "extend" ? "延期（只能一次）" : dialog === "reject" ? "驳回请求" : "完成请求"}
        open={dialog !== null}
        onCancel={() => setDialog(null)}
        okText="确定"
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
            <Form.Item name="days" label="延期天数" initialValue={45} rules={[{ required: true }]}>
              <InputNumber min={1} max={45} />
            </Form.Item>
          )}
          {dialog !== "complete" ? (
            <Form.Item name="reason" label="原因（会写进给买家的邮件）" rules={[{ required: true, whitespace: true }]}>
              <Input.TextArea rows={3} maxLength={255} />
            </Form.Item>
          ) : (
            <Form.Item name="note" label="完成说明（可选，会写进完成通知）">
              <Input.TextArea rows={3} maxLength={500} />
            </Form.Item>
          )}
        </Form>
      </Modal>
      <Modal
        title={`标记任务：${marking?.module ?? ""} ${marking?.action ?? ""}`}
        open={marking !== null}
        onCancel={() => setMarking(null)}
        okText="确定"
        confirmLoading={mark.isPending}
        onOk={() => form.validateFields().then((v) => mark.mutate(v))}
        destroyOnHidden
      >
        <Form form={form} layout="vertical" preserve={false}>
          <Form.Item name="status" label="结果" initialValue="DONE" rules={[{ required: true }]}>
            <Select
              aria-label="结果"
              options={[
                { value: "DONE", label: "已完成" },
                { value: "NOT_APPLICABLE", label: "不适用" },
                { value: "FAILED", label: "失败" },
              ]}
            />
          </Form.Item>
          <Form.Item name="note" label="说明">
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
      message.success("已建立法律保留");
      setAdding(false);
      form.resetFields();
      refresh();
    },
    onError: fail,
  });
  const release = (h: LegalHold) => {
    let reason = "";
    modal.confirm({
      title: `解除法律保留 ${h.holdNo}`,
      content: <Input.TextArea aria-label="解除原因" rows={2} onChange={(e) => (reason = e.target.value)} />,
      okText: "解除",
      onOk: () =>
        privacyApi.releaseHold(h.holdNo!, reason).then(() => {
          message.success("已解除");
          refresh();
        }, fail),
    });
  };
  return (
    <Space direction="vertical" style={{ width: "100%" }}>
      <Space>
        <Button type="primary" onClick={() => setAdding(true)}>
          建立法律保留
        </Button>
        <Switch checked={activeOnly} onChange={setActiveOnly} aria-label="只看生效中" /> 只看生效中
      </Space>
      <Table<LegalHold>
        rowKey="holdNo"
        loading={holds.isLoading}
        dataSource={holds.data ?? []}
        pagination={false}
        columns={[
          { title: "编号", dataIndex: "holdNo" },
          { title: "范围", render: (_: unknown, h) => `${h.scopeType}：${h.scopeId}` },
          { title: "原因", dataIndex: "reason" },
          { title: "建立", dataIndex: "createdAt", render: time },
          {
            title: "状态",
            render: (_: unknown, h) => (h.releasedAt ? <Tag>已解除 {time(h.releasedAt)}</Tag> : <Tag color="red">生效中</Tag>),
          },
          {
            title: "操作",
            render: (_: unknown, h) =>
              !h.releasedAt && (
                <Button size="small" onClick={() => release(h)}>
                  解除
                </Button>
              ),
          },
        ]}
      />
      <Modal
        title="建立法律保留"
        open={adding}
        onCancel={() => setAdding(false)}
        okText="建立"
        confirmLoading={create.isPending}
        onOk={() => form.validateFields().then((v) => create.mutate(v))}
        destroyOnHidden
      >
        <Form form={form} layout="vertical" preserve={false}>
          <Form.Item name="scopeType" label="范围" initialValue="USER" rules={[{ required: true }]}>
            <Select
              aria-label="范围"
              options={[
                { value: "USER", label: "买家（买家 id）" },
                { value: "ORDER", label: "订单（订单号）" },
                { value: "CASE", label: "客服工单（工单号）" },
              ]}
            />
          </Form.Item>
          <Form.Item name="scopeId" label="编号" rules={[{ required: true, whitespace: true }]}>
            <Input maxLength={64} />
          </Form.Item>
          <Form.Item name="reason" label="原因" rules={[{ required: true, whitespace: true }]}>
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
          aria-label="主体类型"
          style={{ width: 140 }}
          value={subjectType}
          onChange={setSubjectType}
          options={[
            { value: "USER", label: "买家 id" },
            { value: "VISITOR", label: "访客 id" },
          ]}
        />
        <Input.Search aria-label="主体编号" placeholder="输入后查询（记审计）" onSearch={lookup} style={{ width: 280 }} />
      </Space>
      {result && (
        <>
          <Typography.Title level={5}>当前状态</Typography.Title>
          <Table
            rowKey="purpose"
            size="small"
            pagination={false}
            dataSource={result.current ?? []}
            columns={[
              { title: "用途", dataIndex: "purpose" },
              { title: "状态", dataIndex: "status" },
              { title: "文案版本", dataIndex: "textVersion" },
              { title: "更新", dataIndex: "updatedAt", render: time },
            ]}
          />
          <Typography.Title level={5}>证据记录（最近 100 条）</Typography.Title>
          <Table
            rowKey={(r) => `${r.purpose}-${r.createdAt}-${r.status}`}
            size="small"
            pagination={false}
            dataSource={result.records ?? []}
            columns={[
              { title: "时间", dataIndex: "createdAt", render: time },
              { title: "用途", dataIndex: "purpose" },
              { title: "状态", dataIndex: "status" },
              { title: "来源", dataIndex: "source" },
              { title: "文案版本", dataIndex: "textVersion" },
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
        { title: "模块", dataIndex: "module" },
        { title: "表", dataIndex: "tableName" },
        { title: "字段", dataIndex: "fieldName" },
        { title: "类别", dataIndex: "category" },
        { title: "敏感", dataIndex: "sensitive", render: (v: boolean) => (v ? "是" : "") },
        { title: "留存", dataIndex: "retention" },
        { title: "删除方式", dataIndex: "deletionMethod" },
        {
          title: "处理",
          render: (_: unknown, r) => (r.handler === "RETAINED" ? <Tag color="blue">法定 / 安全保留</Tag> : r.handler),
        },
        { title: "保留原因", dataIndex: "retainedReason", render: (v?: string) => v ?? "" },
      ]}
    />
  );
}
