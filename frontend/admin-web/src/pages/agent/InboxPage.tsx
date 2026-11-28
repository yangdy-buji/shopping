import { useQuery, useQueryClient } from "@tanstack/react-query";
import { errorMessage } from "@yuanyuan/api-client";
import { Alert, App, Button, Card, Form, Input, Modal, Popconfirm, Select, Space, Switch, Table, Tabs, Tag, Typography } from "antd";
import { useState } from "react";
import { t as tr } from "../../i18n";
import { hasPermission } from "../../menu";
import { useStaffSession } from "../../session";
import { agentApi, type BatchApproveItem, type InboxItem } from "./agentApi";

const time = (v?: string) => (v ? new Date(v).toLocaleString("zh-CN") : "-");

/** 降级与提示标记。 */
const FLAG_TAG: Record<string, { color: string; label: string }> = {
  KILL_SWITCH: { color: "red", label: tr("总开关：只建议") },
  TAINTED: { color: "orange", label: tr("读过外部文本") },
  OVER_LIMIT: { color: "orange", label: tr("超限额") },
  SHADOW: { color: "purple", label: tr("影子模式") },
  EXECUTION_FAILED: { color: "red", label: tr("自动执行失败") },
};

const TYPE_LABEL: Record<string, string> = {
  SUGGESTION: tr("只建议"),
  PREPARED: tr("待批准"),
  EXECUTED: tr("已自动执行"),
};

const STATUS_LABEL: Record<string, string> = {
  PENDING: tr("待处理"),
  APPROVED: tr("已批准"),
  REJECTED: tr("已驳回"),
  NOTICE: tr("通知"),
};

const RUN_LABEL: Record<string, string> = {
  EXECUTED: tr("已生效"),
  ROLLED_BACK: tr("已撤销"),
  DISCARDED: tr("已放弃"),
  SHADOWED: tr("影子记录"),
};

const REASONS = [
  { value: "WRONG", label: tr("AI 判断错了") },
  { value: "NOT_NOW", label: tr("现在不做") },
  { value: "POLICY", label: tr("不符合政策") },
  { value: "OTHER", label: tr("其他") },
];

/** 级别与来源：如「L1（来自 self.vsmall.2c）」；策略是 L2 但降为 L1 时同时显示。 */
function LevelCell({ item }: { item: InboxItem }) {
  const from = item.levelSource ? tr("来自 {{code}}", { code: item.levelSource }) : tr("未配置");
  return (
    <Space direction="vertical" size={0}>
      <span>
        <Tag>{item.level}</Tag>
        {item.policyLevel !== item.level && <Typography.Text type="secondary">{tr("策略 {{level}}", { level: item.policyLevel })}</Typography.Text>}
      </span>
      <Typography.Text type="secondary" style={{ fontSize: 12 }}>
        {from}
      </Typography.Text>
    </Space>
  );
}

/** 修改后批准：直接改动作输入（JSON），提交时后端重新校验。 */
function EditModal({ item, onClose, onDone }: { item?: InboxItem; onClose: () => void; onDone: () => void }) {
  const { message } = App.useApp();
  const [form] = Form.useForm<{ inputJson: string }>();
  const [busy, setBusy] = useState(false);
  const submit = async () => {
    if (!item) return;
    setBusy(true);
    try {
      await agentApi.approveWithEdit(item.id, form.getFieldValue("inputJson"));
      message.success(tr("已修改并批准"));
      onDone();
    } catch (e) {
      message.error(errorMessage(e, tr("操作失败")));
    } finally {
      setBusy(false);
    }
  };
  return (
    <Modal
      open={!!item}
      title={tr("修改后批准")}
      okText={tr("批准")}
      okButtonProps={{ loading: busy }}
      onOk={submit}
      onCancel={onClose}
      destroyOnHidden
    >
      <Form form={form} layout="vertical" initialValues={{ inputJson: item?.inputJson }}>
        <Form.Item name="inputJson" label={tr("动作内容（JSON）")}>
          <Input.TextArea rows={6} />
        </Form.Item>
      </Form>
    </Modal>
  );
}

function RejectModal({ item, onClose, onDone }: { item?: InboxItem; onClose: () => void; onDone: () => void }) {
  const { message } = App.useApp();
  const [form] = Form.useForm<{ reason: string; note?: string }>();
  const [busy, setBusy] = useState(false);
  const submit = async () => {
    if (!item) return;
    const v = form.getFieldsValue();
    setBusy(true);
    try {
      await agentApi.reject(item.id, v.reason ?? "OTHER", v.note);
      message.success(tr("已驳回"));
      onDone();
    } catch (e) {
      message.error(errorMessage(e, tr("操作失败")));
    } finally {
      setBusy(false);
    }
  };
  return (
    <Modal
      open={!!item}
      title={item?.type === "SUGGESTION" ? tr("忽略这条建议") : tr("驳回")}
      okText={tr("确定")}
      okButtonProps={{ loading: busy }}
      onOk={submit}
      onCancel={onClose}
      destroyOnHidden
    >
      <Form form={form} layout="vertical" initialValues={{ reason: "WRONG" }}>
        <Form.Item name="reason" label={tr("原因")}>
          <Select options={REASONS} aria-label={tr("原因")} />
        </Form.Item>
        <Form.Item name="note" label={tr("说明（可空）")}>
          <Input.TextArea rows={2} maxLength={200} />
        </Form.Item>
      </Form>
    </Modal>
  );
}

/** AI 角色（AI 自动化页「角色」）与规则触发；按动作记录的来源筛选。 */
const ROLES = [
  { value: "cs", label: tr("客服") },
  { value: "order-steward", label: tr("订单管家") },
  { value: "pricing", label: tr("定价员") },
  { value: "selector", label: tr("选品员") },
  { value: "editor", label: tr("商品编辑") },
  { value: "marketer", label: tr("营销员") },
  { value: "finance", label: tr("财务助理") },
  { value: "system", label: tr("规则触发") },
];

const TABS: { key: string; label: string; query: { status?: string; type?: string; actionCode?: string } }[] = [
  { key: "pending", label: tr("待处理"), query: { status: "PENDING" } },
  { key: "patrol", label: tr("巡检发现"), query: { actionCode: "patrol.finding" } },
  { key: "auto", label: tr("已自动执行"), query: { type: "EXECUTED" } },
  { key: "all", label: tr("全部"), query: {} },
];

/** 巡检建议是否带可转的动作（输入里的 suggestedAction）。 */
function suggestedAction(i: InboxItem): string | undefined {
  try {
    const v = JSON.parse(i.inputJson ?? "{}") as { suggestedAction?: string | null };
    return v.suggestedAction ?? undefined;
  } catch {
    return undefined;
  }
}

/** 巡检规则：开关（需 agent:policy）与立刻巡检。 */
function PatrolRules() {
  const { message } = App.useApp();
  const qc = useQueryClient();
  const rules = useQuery({ queryKey: ["agent-patrol-rules"], queryFn: agentApi.patrolRules });
  const toggle = async (code: string | undefined, enabled: boolean) => {
    try {
      await agentApi.setPatrolRule(code, enabled);
      void qc.invalidateQueries({ queryKey: ["agent-patrol-rules"] });
    } catch (e) {
      message.error(errorMessage(e, tr("操作失败")));
    }
  };
  const run = async () => {
    try {
      const r = await agentApi.runPatrol();
      if (!r.ran) message.warning(tr("巡检开关未打开，没有执行"));
      else message.success(tr("巡检完成：发现 {{n}} 条，新进收件箱 {{m}} 条", { n: r.findings, m: r.submitted }));
      void qc.invalidateQueries({ queryKey: ["agent-inbox"] });
    } catch (e) {
      message.error(errorMessage(e, tr("操作失败")));
    }
  };
  return (
    <Card size="small" title={tr("巡检规则")} style={{ marginBottom: 12 }} extra={<Button onClick={run}>{tr("立刻巡检")}</Button>}>
      <Space wrap>
        {(Array.isArray(rules.data) ? rules.data : []).map((r) => (
          <Space key={r.code} size={4}>
            <Switch size="small" checked={r.enabled} aria-label={r.name} onChange={(v) => toggle(r.code, v)} />
            <span>{r.name}</span>
          </Space>
        ))}
      </Space>
    </Card>
  );
}

/**
 * 待我处理（平台 SPI 计划 N2，变更 platform-spi #520–#539）：AI 准备好的动作逐条或批量批准、修改后批准、驳回（选原因）；
 * 已生效的动作（自动执行的与人批准的）可一键撤销。只建议的条目不能在这里批准，请自行操作后忽略。
 */
export function InboxPage() {
  const { message } = App.useApp();
  const qc = useQueryClient();
  const session = useStaffSession();
  // 变更 5-#795：没有 agent:inbox-all（客服、客服主管）只看客服类条目，不显示巡检页签与其他角色筛选；后端按同一判定过滤与拦截
  const csOnly = !!session.data && !hasPermission("agent:inbox-all", new Set(session.data.permissions ?? []));
  const tabs = csOnly ? TABS.filter((x) => x.key !== "patrol") : TABS;
  const roles = csOnly ? ROLES.filter((r) => r.value === "cs") : ROLES;
  const [tab, setTab] = useState("pending");
  const [page, setPage] = useState(1);
  const [selected, setSelected] = useState<number[]>([]);
  const [editing, setEditing] = useState<InboxItem>();
  const [rejecting, setRejecting] = useState<InboxItem>();
  const [actionCode, setActionCode] = useState<string>();
  const [source, setSource] = useState<string>();
  const [failures, setFailures] = useState<BatchApproveItem[]>([]);
  const q = TABS.find((x) => x.key === tab)?.query ?? {};
  const list = useQuery({
    queryKey: ["agent-inbox", tab, page, actionCode, source],
    queryFn: () => agentApi.inbox({ ...q, actionCode: q.actionCode ?? actionCode, source, page }),
  });
  const actions = useQuery({ queryKey: ["agent-inbox-actions"], queryFn: agentApi.inboxActions });
  const refresh = () => {
    setSelected([]);
    void qc.invalidateQueries({ queryKey: ["agent-inbox"] });
  };
  const run = async (fn: () => Promise<unknown>, ok: string) => {
    try {
      await fn();
      message.success(ok);
      refresh();
    } catch (e) {
      message.error(errorMessage(e, tr("操作失败")));
    }
  };
  const batch = async () => {
    try {
      const results = await agentApi.batchApprove(selected);
      setFailures(results.filter((r) => !r.ok));
      const failed = results.filter((r) => !r.ok).length;
      if (failed) message.warning(tr("已批准 {{ok}} 条，{{failed}} 条失败", { ok: results.length - failed, failed }));
      else message.success(tr("已批准 {{ok}} 条", { ok: results.length }));
      refresh();
    } catch (e) {
      message.error(errorMessage(e, tr("操作失败")));
    }
  };
  const approvable = (i: InboxItem) => i.type === "PREPARED" && i.status === "PENDING";
  const selectPage = () => setSelected((list.data?.items ?? []).filter(approvable).map((i) => Number(i.id)));
  const filter = (set: (v?: string) => void) => (v?: string) => {
    set(v);
    setPage(1);
    setSelected([]);
  };
  return (
    <Card title={tr("待我处理")}>
      <Alert
        type="info"
        showIcon
        style={{ marginBottom: 16 }}
        message={tr("AI 准备好的动作在这里等你批准；在限额内自动生效的动作也会列在这里，可一键撤销。只建议的条目请自行操作后忽略。")}
      />
      {csOnly && (
        <Alert
          type="info"
          showIcon
          style={{ marginBottom: 16 }}
          message={tr("你只看得到客服类条目（工单分类、工单回复、评价回复）；其他类别由自营运营处理。")}
        />
      )}
      <Tabs
        activeKey={tab}
        onChange={(k) => {
          setTab(k);
          setPage(1);
          setSelected([]);
        }}
        items={tabs.map((x) => ({ key: x.key, label: x.label }))}
      />
      <Space style={{ marginBottom: 12 }} wrap>
        <Select
          allowClear
          showSearch
          style={{ width: 240 }}
          placeholder={tr("全部动作")}
          aria-label={tr("按动作筛选")}
          value={actionCode}
          onChange={filter(setActionCode)}
          optionFilterProp="label"
          options={(Array.isArray(actions.data) ? actions.data : []).map((a) => ({ value: a.code, label: tr("{{name}}（{{code}}）", { name: a.name, code: a.code }) }))}
        />
        <Select
          allowClear
          style={{ width: 160 }}
          placeholder={tr("全部角色")}
          aria-label={tr("按角色筛选")}
          value={source}
          onChange={filter(setSource)}
          options={roles}
        />
        <Button onClick={selectPage} disabled={!(list.data?.items ?? []).some(approvable)}>
          {tr("全选本页可批准")}
        </Button>
        <Button type="primary" disabled={!selected.length} onClick={batch}>
          {tr("批量批准（{{n}}）", { n: selected.length })}
        </Button>
      </Space>
      {tab === "patrol" && <PatrolRules />}
      {failures.length > 0 && (
        <Alert
          type="warning"
          showIcon
          closable
          onClose={() => setFailures([])}
          style={{ marginBottom: 12 }}
          message={tr("以下条目未批准，仍在待处理")}
          description={
            <ul style={{ margin: 0, paddingLeft: 20 }}>
              {failures.map((f) => (
                <li key={f.itemId}>
                  {(f.errors ?? []).length > 0
                    ? tr("条目 {{id}}：{{code}}（{{errors}}）", { id: f.itemId, code: f.errorCode ?? "-", errors: (f.errors ?? []).join(", ") })
                    : tr("条目 {{id}}：{{code}}", { id: f.itemId, code: f.errorCode ?? "-" })}
                </li>
              ))}
            </ul>
          }
        />
      )}
      <Table<InboxItem>
        rowKey="id"
        size="small"
        loading={list.isPending}
        dataSource={list.data?.items ?? []}
        pagination={{ current: page, pageSize: 20, total: list.data?.total ?? 0, onChange: setPage }}
        rowSelection={{
          selectedRowKeys: selected,
          onChange: (keys) => setSelected(keys.map(Number)),
          getCheckboxProps: (i) => ({ disabled: !approvable(i) }),
        }}
        columns={[
          {
            title: tr("动作"),
            render: (_, i) => (
              <Space direction="vertical" size={0}>
                <span>{i.actionName}</span>
                <Typography.Text type="secondary" style={{ fontSize: 12 }}>
                  {i.target} · {i.bizCode}
                </Typography.Text>
              </Space>
            ),
          },
          { title: tr("预期影响"), dataIndex: "impact", render: (v?: string) => v ?? "-" },
          { title: tr("依据"), dataIndex: "summary", render: (v?: string) => v ?? "-" },
          { title: tr("级别"), render: (_, i) => <LevelCell item={i} /> },
          {
            title: tr("状态"),
            render: (_, i) => (
              <Space size={4} wrap>
                <Tag>{TYPE_LABEL[i.type ?? ""] ?? i.type}</Tag>
                <Tag color={i.status === "PENDING" ? "blue" : "default"}>{STATUS_LABEL[i.status ?? ""] ?? i.status}</Tag>
                {RUN_LABEL[i.runStatus ?? ""] && <Tag color={i.runStatus === "EXECUTED" ? "green" : "default"}>{RUN_LABEL[i.runStatus ?? ""]}</Tag>}
                {(i.flags ?? []).map((f) => (
                  <Tag key={f} color={FLAG_TAG[f]?.color}>
                    {FLAG_TAG[f]?.label ?? f}
                  </Tag>
                ))}
              </Space>
            ),
          },
          { title: tr("时间"), dataIndex: "createdAt", render: time },
          {
            title: tr("操作"),
            render: (_, i) => (
              <Space size={4} wrap>
                {approvable(i) && (
                  <>
                    <Button size="small" type="primary" onClick={() => run(() => agentApi.approve(i.id), tr("已批准并生效"))}>
                      {tr("批准")}
                    </Button>
                    <Button size="small" onClick={() => setEditing(i)}>
                      {tr("修改后批准")}
                    </Button>
                  </>
                )}
                {i.actionCode === "patrol.finding" && i.status === "PENDING" && suggestedAction(i) && (
                  <Button size="small" type="primary" onClick={() => run(() => agentApi.convertFinding(i.id), tr("已转为动作，请在待处理里批准"))}>
                    {tr("转为动作")}
                  </Button>
                )}
                {i.status === "PENDING" && (
                  <Button size="small" danger onClick={() => setRejecting(i)}>
                    {i.type === "SUGGESTION" ? tr("忽略") : tr("驳回")}
                  </Button>
                )}
                {i.rollbackable && (
                  <Popconfirm
                    title={tr("撤销这个动作？")}
                    description={tr("恢复到动作生效前的状态；之后又被改过的不能撤销。")}
                    onConfirm={() => run(() => agentApi.rollback(i.runId), tr("已撤销"))}
                  >
                    <Button size="small">{tr("撤销")}</Button>
                  </Popconfirm>
                )}
              </Space>
            ),
          },
        ]}
      />
      <EditModal
        key={editing?.id}
        item={editing}
        onClose={() => setEditing(undefined)}
        onDone={() => {
          setEditing(undefined);
          refresh();
        }}
      />
      <RejectModal
        item={rejecting}
        onClose={() => setRejecting(undefined)}
        onDone={() => {
          setRejecting(undefined);
          refresh();
        }}
      />
    </Card>
  );
}
