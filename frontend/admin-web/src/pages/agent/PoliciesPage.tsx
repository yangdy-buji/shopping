import { useQuery, useQueryClient } from "@tanstack/react-query";
import { errorMessage, newIdempotencyKey } from "@yuanyuan/api-client";
import { Alert, App, Button, Card, Col, Collapse, Form, Input, InputNumber, Modal, Popconfirm, Row, Select, Space, Switch, Table, Tag, Typography } from "antd";
import { useMemo, useState } from "react";
import { t as tr } from "../../i18n";
import { agentApi, type ActionItem, type PolicyNode } from "./agentApi";

const LEVELS = [
  { value: "L0", label: tr("L0 只建议") },
  { value: "L1", label: tr("L1 自动准备（人批准）") },
  { value: "L2", label: tr("L2 限额内自动生效") },
  { value: "L3", label: tr("L3 自主") },
];

const LIMIT_LABEL: Record<string, string> = {
  COUNT_PER_DAY: tr("每日次数"),
  AMOUNT_PER_DAY: tr("每日金额"),
  AMOUNT_PER_CALL: tr("单次金额上限"),
  MAGNITUDE_MAX: tr("单次幅度上限"),
  COUNT_PER_TARGET_PER_WEEK: tr("同一对象每周次数"),
  COUNT_PER_TARGET_PER_DAY: tr("同一对象每天次数"),
  COUNT_PER_TARGET_PER_MONTH: tr("同一对象每月次数"),
};

/** 限额单位：次数类按“次”，金额类按“美元”；幅度上限的含义由动作决定（如调价百分比、库存上限），不加单位。 */
function limitUnit(kind?: string): string | undefined {
  if (kind?.startsWith("COUNT_")) return tr("次");
  if (kind?.startsWith("AMOUNT_")) return tr("美元");
  return undefined;
}

/** 限额的中文名；同一动作里两个键同类型时补上键名区分。 */
function limitName(k: string, action?: ActionItem): string {
  const kind = action?.limitKeys?.[k];
  const name = LIMIT_LABEL[kind ?? ""] ?? k;
  const sameKind = Object.values(action?.limitKeys ?? {}).filter((x) => x === kind).length > 1;
  return sameKind ? `${name}（${k}）` : name;
}

const RISK_LABEL: Record<string, string> = {
  irreversible: tr("做了收不回"),
  money: tr("金额高"),
  buyerVisible: tr("买家看得到"),
  legal: tr("法律或平台规则风险"),
};

/** 身份在树里的层级（根 0），用于缩进显示。 */
function depth(code: string): number {
  return code.split(".").length - 1;
}

/** 生效策略的来源：本身配置 / 继承自父身份 / 整条链未配置（L0）。 */
export function sourceLabel(node: PolicyNode): string {
  if (!node.source) return tr("未配置（L0）");
  if (node.source === node.bizCode) return tr("本身配置");
  return tr("继承自 {{code}}", { code: node.source });
}

function limitsText(limits: Record<string, number> | undefined, action?: ActionItem): string {
  const entries = Object.entries(limits ?? {});
  if (!entries.length) return tr("不限");
  return entries.map(([k, v]) => `${limitName(k, action)} ${v}${limitUnit(action?.limitKeys?.[k]) ? ` ${limitUnit(action?.limitKeys?.[k])}` : ""}`).join(" · ");
}

type Editing = { node: PolicyNode };

function PolicyModal({ action, editing, onClose, onDone }: { action?: ActionItem; editing?: Editing; onClose: () => void; onDone: () => void }) {
  const { message } = App.useApp();
  const [form] = Form.useForm<{ level: string; shadow: boolean; reason?: string; limits: Record<string, number | null> }>();
  const [busy, setBusy] = useState(false);
  const own = editing?.node.own;
  const keys = Object.keys(action?.limitKeys ?? {});
  const submit = async () => {
    if (!action || !editing) return;
    const v = form.getFieldsValue();
    const limits: Record<string, number> = {};
    for (const k of keys) {
      const n = v.limits?.[k];
      if (n !== null && n !== undefined) limits[k] = n;
    }
    setBusy(true);
    try {
      await agentApi.setPolicy({
        actionCode: action.code,
        bizCode: editing.node.bizCode,
        level: v.level,
        limits,
        shadow: !!v.shadow,
        version: own?.version,
        reason: v.reason,
      });
      message.success(tr("已保存"));
      onDone();
    } catch (e) {
      message.error(errorMessage(e, tr("保存失败")));
    } finally {
      setBusy(false);
    }
  };
  return (
    <Modal
      open={!!editing}
      title={tr("设置 {{code}} 的级别", { code: editing?.node.bizCode })}
      okText={tr("保存")}
      okButtonProps={{ loading: busy }}
      onOk={submit}
      onCancel={onClose}
      destroyOnHidden
    >
      {!!action?.risks?.length && (
        <Alert
          type="warning"
          showIcon
          style={{ marginBottom: 12 }}
          message={tr("风险较高（{{risks}}）：建议起始级别不超过 L1。", {
            risks: action.risks.map((r) => RISK_LABEL[r] ?? r).join("、"),
          })}
        />
      )}
      <Form
        form={form}
        layout="vertical"
        initialValues={{
          level: own?.level ?? editing?.node.effectiveLevel ?? "L1",
          shadow: own?.shadow ?? false,
          limits: { ...(own?.limits ?? editing?.node.effectiveLimits ?? {}) },
        }}
      >
        <Form.Item name="level" label={tr("级别")}>
          <Select options={LEVELS} aria-label={tr("级别")} />
        </Form.Item>
        {keys.map((k) => (
          <Form.Item key={k} name={["limits", k]} label={limitName(k, action)}>
            <InputNumber
              min={0}
              precision={action?.limitKeys?.[k]?.startsWith("COUNT_") ? 0 : undefined}
              suffix={limitUnit(action?.limitKeys?.[k])}
              style={{ width: "100%" }}
              placeholder={tr("不填为不限")}
            />
          </Form.Item>
        ))}
        <Form.Item name="shadow" label={tr("影子模式（按 L2 试跑，只记录不执行）")} valuePropName="checked">
          <Switch />
        </Form.Item>
        <Form.Item name="reason" label={tr("原因（记入审计）")}>
          <Input.TextArea rows={2} maxLength={200} />
        </Form.Item>
      </Form>
    </Modal>
  );
}

/** 总开关：打开后所有动作只建议（L0），须二次确认。 */
function KillSwitch() {
  const { message, modal } = App.useApp();
  const qc = useQueryClient();
  const sw = useQuery({ queryKey: ["agent-switches"], queryFn: agentApi.switches });
  const toggle = (enabled: boolean) => {
    if (!sw.data) return;
    modal.confirm({
      title: enabled ? tr("把所有 AI 动作降为只建议？") : tr("恢复按级别执行？"),
      content: enabled
        ? tr("打开后 AI 不再准备或执行任何动作，只在收件箱留下建议；已生效的动作不受影响。")
        : tr("关闭后各动作恢复按配置的级别处理。"),
      okText: tr("确认"),
      okButtonProps: { danger: enabled },
      onOk: async () => {
        try {
          await agentApi.setSuggestOnly(enabled, sw.data.suggestOnlyVersion);
          message.success(enabled ? tr("已切换为只建议") : tr("已恢复按级别执行"));
          void qc.invalidateQueries({ queryKey: ["agent-switches"] });
        } catch (e) {
          message.error(errorMessage(e, tr("操作失败")));
        }
      },
    });
  };
  return (
    <Space wrap>
      <span>{tr("动作网关")}</span>
      <Tag color={sw.data?.gatewayOn ? "green" : "default"}>{sw.data?.gatewayOn ? tr("已开启") : tr("未开启")}</Tag>
      <span>{tr("全部只建议（总开关）")}</span>
      <Switch aria-label={tr("全部只建议（总开关）")} checked={!!sw.data?.suggestOnly} loading={sw.isPending} onChange={toggle} />
    </Space>
  );
}

/** 人在后台手动提交一个动作：走同一个动作网关（级别、限额、收件箱），用于验证配置。 */
function ManualSubmit({ action, nodes }: { action: ActionItem; nodes: PolicyNode[] }) {
  const { message } = App.useApp();
  const qc = useQueryClient();
  const [form] = Form.useForm<{ bizCode: string; inputJson: string; evidence?: string }>();
  const [busy, setBusy] = useState(false);
  const submit = async () => {
    const v = form.getFieldsValue();
    setBusy(true);
    try {
      const r = await agentApi.submit({ actionCode: action.code, bizCode: v.bizCode, inputJson: v.inputJson, evidence: v.evidence }, newIdempotencyKey());
      if (r.status === "REJECTED") message.warning(tr("校验不通过：{{errors}}", { errors: (r.errors ?? []).join(", ") }));
      else message.success(tr("已提交：{{status}}（{{level}}）", { status: r.status, level: r.level }));
      void qc.invalidateQueries({ queryKey: ["agent-inbox"] });
    } catch (e) {
      message.error(errorMessage(e, tr("提交失败")));
    } finally {
      setBusy(false);
    }
  };
  return (
    <Form form={form} layout="vertical" initialValues={{ bizCode: "self.vsmall.2c", inputJson: "{}" }} onFinish={submit}>
      <Row gutter={16}>
        <Col xs={24} md={12}>
          <Form.Item name="bizCode" label={tr("业务身份")}>
            <Select aria-label={tr("业务身份")} options={nodes.map((n) => ({ value: n.bizCode, label: n.name ? `${n.name}（${n.bizCode}）` : n.bizCode }))} />
          </Form.Item>
        </Col>
        <Col xs={24} md={12}>
          <Form.Item name="evidence" label={tr("依据（可空）")}>
            <Input />
          </Form.Item>
        </Col>
      </Row>
      <Form.Item
        name="inputJson"
        label={tr("动作内容（JSON）")}
        extra={tr("各动作的入参字段不同，这里供技术人员验证配置用；格式不对时不能提交。")}
        rules={[
          {
            validator: (_, v?: string) => {
              try {
                const parsed = JSON.parse(v ?? "");
                return parsed && typeof parsed === "object" && !Array.isArray(parsed) ? Promise.resolve() : Promise.reject(new Error(tr("动作内容须为 JSON 对象，如 {}")));
              } catch {
                return Promise.reject(new Error(tr("JSON 格式不正确，请检查括号、引号与逗号")));
              }
            },
          },
        ]}
      >
        <Input.TextArea rows={4} style={{ fontFamily: "monospace" }} />
      </Form.Item>
      <Button htmlType="submit" loading={busy}>
        {tr("提交")}
      </Button>
    </Form>
  );
}

/**
 * 平台配置 / 自动化级别（平台 SPI 计划 N2，变更 platform-spi #520–#539）：按动作 × 业务身份树显示生效级别与继承来源，
 * 子身份没配置时整条取父身份的策略（级别与限额一起，不按项合并）；总开关一键把所有动作降为只建议。
 */
export function PoliciesPage() {
  const qc = useQueryClient();
  const { message } = App.useApp();
  const actions = useQuery({ queryKey: ["agent-actions"], queryFn: agentApi.actions });
  const [code, setCode] = useState<string>();
  const current = code ?? actions.data?.[0]?.code;
  const action = useMemo(() => actions.data?.find((a) => a.code === current), [actions.data, current]);
  const tree = useQuery({ queryKey: ["agent-policies", current], queryFn: () => agentApi.tree(current!), enabled: !!current });
  const [editing, setEditing] = useState<Editing>();
  const refresh = () => void qc.invalidateQueries({ queryKey: ["agent-policies"] });
  const remove = async (node: PolicyNode) => {
    if (!current || !node.own) return;
    try {
      await agentApi.removePolicy(current, node.bizCode, node.own.version);
      message.success(tr("已删除，改为继承"));
      refresh();
    } catch (e) {
      message.error(errorMessage(e, tr("操作失败")));
    }
  };
  return (
    <Card title={tr("自动化级别")} extra={<KillSwitch />}>
      <Alert
        type="info"
        showIcon
        style={{ marginBottom: 16 }}
        message={tr("级别与限额按「动作 × 业务身份」配置：子身份没配置时整条取父身份的设置；整条链都没配置时只建议（L0）。")}
      />
      <Space style={{ marginBottom: 12 }} wrap>
        <span>{tr("动作")}</span>
        <Select
          aria-label={tr("动作")}
          style={{ minWidth: 260 }}
          value={current}
          onChange={setCode}
          options={(actions.data ?? []).map((a) => ({ value: a.code, label: `${a.name}（${a.code}）` }))}
        />
        {action && !!action.risks?.length && (
          <Typography.Text type="secondary">
            {tr("风险：{{risks}}", { risks: action.risks.map((r) => RISK_LABEL[r] ?? r).join("、") })}
          </Typography.Text>
        )}
      </Space>
      <Table<PolicyNode>
        rowKey="bizCode"
        size="middle"
        pagination={false}
        loading={tree.isPending && !!current}
        dataSource={tree.data ?? []}
        columns={[
          {
            title: tr("业务身份"),
            dataIndex: "bizCode",
            render: (c: string, n) => (
              <span style={{ paddingLeft: depth(c) * 16 }}>
                <code>{c}</code> {n.name}
              </span>
            ),
          },
          { title: tr("生效级别"), dataIndex: "effectiveLevel", render: (l: string) => <Tag color={l === "L0" ? "default" : "blue"}>{l}</Tag> },
          { title: tr("来源"), render: (_, n) => sourceLabel(n) },
          { title: tr("限额"), render: (_, n) => limitsText(n.effectiveLimits, action) },
          { title: tr("影子模式"), render: (_, n) => (n.effectiveShadow ? <Tag color="purple">{tr("是")}</Tag> : "-") },
          {
            title: tr("操作"),
            width: 160,
            render: (_, n) => (
              <Space size={0}>
                <Button type="link" size="small" onClick={() => setEditing({ node: n })}>
                  {n.own ? tr("修改") : tr("单独设置")}
                </Button>
                {n.own && (
                  <Popconfirm title={tr("删除本身份的设置，改为继承父身份？")} onConfirm={() => remove(n)}>
                    <Button type="link" size="small" danger>
                      {tr("删除")}
                    </Button>
                  </Popconfirm>
                )}
              </Space>
            ),
          },
        ]}
      />
      <PolicyModal
        key={editing?.node.bizCode}
        action={action}
        editing={editing}
        onClose={() => setEditing(undefined)}
        onDone={() => {
          setEditing(undefined);
          refresh();
        }}
      />
      {action && (
        // 只有技术人员验证配置时才用：默认收起，不占一屏
        <Collapse
          style={{ marginTop: 16 }}
          items={[{ key: "manual", label: tr("手动提交一个动作（验证配置）"), forceRender: true, children: <ManualSubmit action={action} nodes={tree.data ?? []} /> }]}
        />
      )}
    </Card>
  );
}
