import { useQuery, useQueryClient } from "@tanstack/react-query";
import { errorMessage } from "@yuanyuan/api-client";
import { Alert, App, Card, Empty, Form, Input, Modal, Popconfirm, Select, Space, Switch, Table, Tabs, Tag, Typography } from "antd";
import { Button } from "../../ui/async";
import { useState } from "react";
import { t as tr } from "../../i18n";
import { hasPermission } from "../../menu";
import { useStaffSession } from "../../session";
import { agentApi, type BatchApproveItem, type InboxItem } from "./agentApi";
import { formatSiteTime } from "../../siteTime";

const time = (v?: string) => (v ? formatSiteTime(v) : "-");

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

/** 动作输入的一个顶层字段：raw 为原 JSON 文本片段（未改动的字段原样写回，19 位 ID 等大整数不丢精度）。 */
export type InputField = { key: string; raw: string; kind: "string" | "number" | "boolean" | "null" | "complex" };

/** 把顶层 JSON 对象按字段切开（只认对象；字符串、嵌套层级按原文保留）。不是对象或不合法返回 undefined。 */
export function splitTopLevel(json: string): InputField[] | undefined {
  try {
    const v = JSON.parse(json) as unknown;
    if (!v || typeof v !== "object" || Array.isArray(v)) return undefined;
  } catch {
    return undefined;
  }
  const out: InputField[] = [];
  let i = json.indexOf("{") + 1;
  const ws = () => {
    while (i < json.length && /\s/.test(json[i])) i++;
  };
  const str = () => {
    const s = i;
    i++;
    while (json[i] !== '"') i += json[i] === "\\" ? 2 : 1;
    i++;
    return json.slice(s, i);
  };
  for (;;) {
    ws();
    if (json[i] === "}") break;
    const key = JSON.parse(str()) as string;
    ws();
    i++; // :
    ws();
    const s = i;
    let depth = 0;
    while (i < json.length) {
      const c = json[i];
      if (c === '"') {
        str();
        continue;
      }
      if (c === "{" || c === "[") depth++;
      else if (c === "}" || c === "]") {
        if (depth === 0) break;
        depth--;
      } else if (c === "," && depth === 0) break;
      i++;
    }
    const raw = json.slice(s, i).trim();
    const first = raw[0];
    const kind: InputField["kind"] =
      first === '"' ? "string" : first === "{" || first === "[" ? "complex" : raw === "true" || raw === "false" ? "boolean" : raw === "null" ? "null" : "number";
    out.push({ key, raw, kind });
    ws();
    if (json[i] === ",") i++;
  }
  return out;
}

/** 表单里的值 → JSON 片段；未改动返回原片段。数字按原文写回（保留大整数）。 */
function fieldRaw(f: InputField, value: unknown): string {
  if (f.kind === "complex") return f.raw;
  if (f.kind === "boolean") return value ? "true" : "false";
  if (f.kind === "number") {
    const text = String(value ?? "").trim();
    return text === "" ? "null" : text;
  }
  if (f.kind === "null") return value === undefined || value === "" ? "null" : JSON.stringify(value);
  return JSON.stringify(value ?? "");
}

export function joinFields(fields: InputField[], values: Record<string, unknown>): string {
  return `{${fields.map((f) => `${JSON.stringify(f.key)}:${fieldRaw(f, values[f.key])}`).join(",")}}`;
}

const initialValue = (f: InputField): unknown =>
  f.kind === "string" ? JSON.parse(f.raw) : f.kind === "boolean" ? f.raw === "true" : f.kind === "number" ? f.raw : f.kind === "null" ? "" : undefined;

/**
 * 修改后批准：动作输入按顶层字段生成表单（文字、数字、开关），嵌套内容只读预览；提交时由前端拼回 JSON，后端重新校验。
 * “高级：编辑 JSON”可整体改，实时校验，非法时不能批准（变更 iteration-5 #797）。
 */
function EditModal({ item, onClose, onDone }: { item?: InboxItem; onClose: () => void; onDone: () => void }) {
  const { message } = App.useApp();
  const [form] = Form.useForm<Record<string, unknown>>();
  const original = item?.inputJson ?? "{}";
  const [fields, setFields] = useState<InputField[] | undefined>(() => splitTopLevel(original));
  const [advanced, setAdvanced] = useState(() => !splitTopLevel(original));
  const [json, setJson] = useState(original);
  const [busy, setBusy] = useState(false);
  const jsonValid = (() => {
    try {
      JSON.parse(json);
      return true;
    } catch {
      return false;
    }
  })();
  const current = () => (advanced || !fields ? json : joinFields(fields, form.getFieldsValue(true)));
  const toggle = (on: boolean) => {
    if (on) {
      setJson(current());
      setAdvanced(true);
      return;
    }
    const next = splitTopLevel(json);
    if (!next) return;
    setFields(next);
    form.setFieldsValue(Object.fromEntries(next.map((f) => [f.key, initialValue(f)])));
    setAdvanced(false);
  };
  const submit = async () => {
    if (!item) return;
    if (!advanced && !(await form.validateFields().catch(() => undefined))) return;
    setBusy(true);
    try {
      await agentApi.approveWithEdit(item.id, current());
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
      title={tr("修改后批准：{{name}}", { name: item?.actionName ?? "" })}
      okText={tr("批准")}
      okButtonProps={{ loading: busy, disabled: advanced && !jsonValid }}
      onOk={submit}
      onCancel={onClose}
      width={640}
      destroyOnHidden
    >
      <Space style={{ width: "100%", justifyContent: "space-between", marginBottom: 12 }}>
        <Typography.Text type="secondary">{tr("改动后的内容由后端重新校验，通过才会生效。")}</Typography.Text>
        <Space size={4}>
          <Switch
            size="small"
            checked={advanced}
            disabled={(advanced && !splitTopLevel(json)) || (!advanced && !fields)}
            onChange={toggle}
            aria-label={tr("高级：编辑 JSON")}
          />
          <span>{tr("高级：编辑 JSON")}</span>
        </Space>
      </Space>
      {advanced ? (
        <Form layout="vertical">
          <Form.Item
            label={tr("动作内容（JSON）")}
            validateStatus={jsonValid ? undefined : "error"}
            help={jsonValid ? undefined : tr("不是合法的 JSON，改正后才能批准")}
          >
            <Input.TextArea aria-label={tr("动作内容（JSON）")} rows={10} value={json} onChange={(e) => setJson(e.target.value)} style={{ fontFamily: "monospace" }} />
          </Form.Item>
        </Form>
      ) : (
        <Form
          form={form}
          layout="horizontal"
          labelCol={{ span: 8 }}
          wrapperCol={{ span: 16 }}
          initialValues={Object.fromEntries((fields ?? []).map((f) => [f.key, initialValue(f)]))}
        >
          {(fields ?? []).length === 0 && <Empty image={Empty.PRESENTED_IMAGE_SIMPLE} description={tr("这个动作没有可改的内容")} />}
          {(fields ?? []).map((f) =>
            f.kind === "complex" ? (
              <Form.Item key={f.key} label={f.key} extra={tr("嵌套内容请用“高级：编辑 JSON”修改")}>
                <Typography.Text code style={{ whiteSpace: "pre-wrap", wordBreak: "break-all" }}>
                  {f.raw.length > 300 ? `${f.raw.slice(0, 300)}…` : f.raw}
                </Typography.Text>
              </Form.Item>
            ) : f.kind === "boolean" ? (
              <Form.Item key={f.key} name={f.key} label={f.key} valuePropName="checked">
                <Switch aria-label={f.key} />
              </Form.Item>
            ) : f.kind === "number" ? (
              <Form.Item
                key={f.key}
                name={f.key}
                label={f.key}
                rules={[{ pattern: /^-?\d+(\.\d+)?([eE][+-]?\d+)?$/, message: tr("请输入数字") }]}
              >
                <Input aria-label={f.key} inputMode="decimal" />
              </Form.Item>
            ) : (
              <Form.Item key={f.key} name={f.key} label={f.key}>
                <Input.TextArea aria-label={f.key} autoSize={{ minRows: 1, maxRows: 6 }} />
              </Form.Item>
            ),
          )}
        </Form>
      )}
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
    <Card size="small" title={tr("巡检规则")} style={{ marginBottom: 16 }} extra={<Button onClick={run}>{tr("立刻巡检")}</Button>}>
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
      <Space style={{ marginBottom: 16 }} wrap>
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
          style={{ width: 200 }}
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
          style={{ marginBottom: 16 }}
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
        size="middle"
        sticky={{ offsetHeader: 56 }}
        scroll={{ x: 1110, y: "calc(100vh - 460px)" }}
        loading={list.isPending}
        dataSource={list.data?.items ?? []}
        pagination={{
          current: page,
          pageSize: 20,
          total: list.data?.total ?? 0,
          onChange: setPage,
          showTotal: (n) => tr("共 {{n}} 条", { n }),
        }}
        rowSelection={{
          selectedRowKeys: selected,
          onChange: (keys) => setSelected(keys.map(Number)),
          getCheckboxProps: (i) => ({ disabled: !approvable(i) }),
        }}
        columns={[
          {
            title: tr("动作"),
            width: 180,
            render: (_, i) => (
              <Space direction="vertical" size={0}>
                <span>{i.actionName}</span>
                <Typography.Text type="secondary" style={{ fontSize: 12 }}>
                  {i.target} · {i.bizCode}
                </Typography.Text>
              </Space>
            ),
          },
          { title: tr("预期影响"), dataIndex: "impact", width: 160, render: (v?: string) => v ?? "-" },
          { title: tr("依据"), dataIndex: "summary", minWidth: 140, render: (v?: string) => v ?? "-" },
          { title: tr("级别"), width: 110, render: (_, i) => <LevelCell item={i} /> },
          {
            title: tr("状态"),
            width: 150,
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
          { title: tr("时间"), dataIndex: "createdAt", width: 165, render: (v?: string) => <span style={{ whiteSpace: "nowrap" }}>{time(v)}</span> },
          {
            title: tr("操作"),
            width: 170,
            fixed: "right",
            render: (_, i) => (
              <Space size={0} wrap>
                {approvable(i) && (
                  <>
                    <Button size="small" type="link" onClick={() => run(() => agentApi.approve(i.id), tr("已批准并生效"))}>
                      {tr("批准")}
                    </Button>
                    <Button size="small" type="link" onClick={() => setEditing(i)}>
                      {tr("修改后批准")}
                    </Button>
                  </>
                )}
                {i.actionCode === "patrol.finding" && i.status === "PENDING" && suggestedAction(i) && (
                  <Button size="small" type="link" onClick={() => run(() => agentApi.convertFinding(i.id), tr("已转为动作，请在待处理里批准"))}>
                    {tr("转为动作")}
                  </Button>
                )}
                {i.status === "PENDING" && (
                  <Button size="small" type="link" danger onClick={() => setRejecting(i)}>
                    {i.type === "SUGGESTION" ? tr("忽略") : tr("驳回")}
                  </Button>
                )}
                {i.rollbackable && (
                  <Popconfirm
                    title={tr("撤销这个动作？")}
                    description={tr("恢复到动作生效前的状态；之后又被改过的不能撤销。")}
                    onConfirm={() => run(() => agentApi.rollback(i.runId), tr("已撤销"))}
                  >
                    <Button size="small" type="link">{tr("撤销")}</Button>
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
