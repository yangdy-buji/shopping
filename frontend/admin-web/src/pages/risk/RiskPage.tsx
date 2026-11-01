import { useMutation, useQuery, useQueryClient } from "@tanstack/react-query";
import { ApiError } from "@yuanyuan/api-client";
import { App, Button, Card, DatePicker, Form, Input, InputNumber, Modal, Select, Space, Table, Tabs, Tag, Typography } from "antd";
import { useState } from "react";
import {
  riskApi,
  type RiskBlockItem,
  type RiskBlockType,
  type RiskConfigItem,
  type RiskDecisionItem,
  type RiskScene,
  type RiskVerdict,
  type VelocityRule,
} from "../../api";

const BLOCK_TYPES: { value: RiskBlockType; label: string; placeholder: string }[] = [
  { value: "ACCOUNT", label: "账号", placeholder: "买家 id，如 1234567890" },
  { value: "EMAIL_DOMAIN", label: "邮箱域名", placeholder: "如 mailinator.com" },
  { value: "ADDRESS", label: "地址", placeholder: "line1|line2|city|state|zip，如 123 Main St||San Jose|CA|95112" },
  { value: "DEVICE", label: "设备", placeholder: "设备标识" },
  { value: "IP", label: "IP", placeholder: "IPv4 或 IPv6" },
  { value: "CARD", label: "支付方式身份", placeholder: "类型:指纹哈希，如 CARD:fp_xxx（类型 CARD / WALLET / PAYPAL）" },
];
const typeLabel = (t?: string) => BLOCK_TYPES.find((b) => b.value === t)?.label ?? t;

const SCENES: { value: RiskScene; label: string }[] = [
  { value: "SEND_OTP", label: "发送验证码" },
  { value: "SIGN_UP", label: "注册" },
  { value: "SUBMIT_ORDER", label: "提交订单" },
  { value: "CONFIRM_PAYMENT", label: "付款确认" },
  { value: "ORDER_ADDRESS_CHANGE", label: "付款后改地址" },
  { value: "CLAIM_COUPON", label: "领券" },
  { value: "REDEEM_CODE", label: "兑换码" },
];
const sceneLabel = (s?: string) => SCENES.find((x) => x.value === s)?.label ?? s;

const VERDICT: Record<RiskVerdict, { label: string; color: string }> = {
  ALLOW: { label: "放行", color: "green" },
  CHALLENGE: { label: "需验证", color: "orange" },
  BLOCK: { label: "拦截", color: "red" },
};

const DIMS = ["IP", "DEVICE", "ACCOUNT", "ADDRESS", "CARD"].map((d) => ({ value: d, label: d }));
const WINDOWS = [
  { value: "1m", label: "1 分钟" },
  { value: "1h", label: "1 小时" },
  { value: "24h", label: "24 小时" },
];

const time = (v?: string) => (v ? new Date(v).toLocaleString("zh-CN") : "-");

function useFail() {
  const { message } = App.useApp();
  return (e: unknown) => message.error(e instanceof ApiError ? e.message : "操作失败");
}

/** 用户与风控（管理后台 #13，权限 risk:manage）：六类黑名单、频率阈值、判定记录。修改即时生效（各实例最长 30 秒），均记审计。 */
export function RiskPage() {
  return (
    <Card title="用户与风控">
      <Tabs
        items={[
          { key: "blocks", label: "黑名单", children: <BlocklistTab /> },
          { key: "rules", label: "频率规则", children: <RulesTab /> },
          { key: "decisions", label: "判定记录", children: <DecisionsTab /> },
        ]}
      />
    </Card>
  );
}

export function BlocklistTab() {
  const { modal } = App.useApp();
  const fail = useFail();
  const qc = useQueryClient();
  const [type, setType] = useState<string>();
  const [page, setPage] = useState(1);
  const [adding, setAdding] = useState(false);
  const [form] = Form.useForm();
  const addType = Form.useWatch("type", form) as RiskBlockType | undefined;
  const blocks = useQuery({ queryKey: ["risk-blocks", type, page], queryFn: () => riskApi.blocks({ page, size: 20, type }) });
  const refresh = () => qc.invalidateQueries({ queryKey: ["risk-blocks"] });
  const remove = useMutation({ mutationFn: (id: string) => riskApi.removeBlock(id), onSuccess: refresh, onError: fail });

  return (
    <>
      <Space style={{ marginBottom: 12 }}>
        <Select
          aria-label="类型筛选"
          allowClear
          placeholder="全部类型"
          style={{ width: 160 }}
          options={BLOCK_TYPES.map(({ value, label }) => ({ value, label }))}
          value={type}
          onChange={(v) => {
            setType(v);
            setPage(1);
          }}
        />
        <Button type="primary" onClick={() => setAdding(true)}>加入黑名单</Button>
      </Space>
      <Table<RiskBlockItem>
        rowKey="id"
        loading={blocks.isPending}
        dataSource={blocks.data?.items}
        pagination={{ current: page, pageSize: 20, total: blocks.data?.total, onChange: setPage }}
        columns={[
          { title: "类型", dataIndex: "type", render: typeLabel },
          { title: "值（脱敏）", dataIndex: "valueDisplay", render: (v: string) => <code>{v}</code> },
          { title: "原因", dataIndex: "reason" },
          { title: "来源", dataIndex: "source" },
          {
            title: "到期",
            dataIndex: "expiresAt",
            render: (v: string | undefined, b) => (b.expired ? <Tag>已到期</Tag> : v ? time(v) : "长期"),
          },
          { title: "加入时间", dataIndex: "createdAt", render: time },
          {
            title: "操作",
            render: (_, b) => (
              <Button
                size="small"
                danger
                onClick={() =>
                  modal.confirm({
                    title: `移出黑名单：${b.valueDisplay}？`,
                    content: "移出后立即不再拦截，操作记审计。",
                    onOk: () => remove.mutateAsync(b.id!),
                  })
                }
              >
                移出
              </Button>
            ),
          },
        ]}
      />
      <Modal title="加入黑名单" open={adding} onCancel={() => setAdding(false)} footer={null} destroyOnHidden>
        <Form
          form={form}
          layout="vertical"
          initialValues={{ type: "IP" }}
          onFinish={async (v: { type: RiskBlockType; value: string; reason: string; expiresAt?: { toISOString(): string } }) => {
            try {
              await riskApi.addBlock(
                { type: v.type, value: v.value, reason: v.reason, expiresAt: v.expiresAt?.toISOString() },
                crypto.randomUUID(),
              );
              setAdding(false);
              form.resetFields();
              refresh();
            } catch (e) {
              fail(e);
            }
          }}
        >
          <Form.Item name="type" label="类型" rules={[{ required: true }]}>
            <Select options={BLOCK_TYPES.map(({ value, label }) => ({ value, label }))} />
          </Form.Item>
          <Form.Item name="value" label="值" rules={[{ required: true, message: "请填写要拦截的值" }]}>
            <Input placeholder={BLOCK_TYPES.find((b) => b.value === addType)?.placeholder} />
          </Form.Item>
          <Form.Item name="reason" label="原因" rules={[{ required: true, message: "请填写原因" }]}>
            <Input maxLength={255} />
          </Form.Item>
          <Form.Item name="expiresAt" label="到期时间（可选）">
            <DatePicker showTime style={{ width: "100%" }} />
          </Form.Item>
          <Typography.Paragraph type="secondary">库中只存哈希与脱敏展示值，原值不落库、不进日志。</Typography.Paragraph>
          <Button type="primary" htmlType="submit">加入</Button>
        </Form>
      </Modal>
    </>
  );
}

const rulesOf = (c: RiskConfigItem) => ((c.value?.rules as VelocityRule[] | undefined) ?? []);
const describeRule = (r: VelocityRule) =>
  `${r.dim} 每 ${WINDOWS.find((w) => w.value === r.window)?.label ?? r.window}` +
  (r.challengeAt ? ` 超过 ${r.challengeAt} 次需验证` : "") +
  (r.blockAt ? ` 超过 ${r.blockAt} 次拦截` : "");

export function RulesTab() {
  const { message } = App.useApp();
  const fail = useFail();
  const qc = useQueryClient();
  const configs = useQuery({ queryKey: ["risk-configs"], queryFn: riskApi.configs });
  const [editing, setEditing] = useState<RiskConfigItem>();
  const refresh = () => qc.invalidateQueries({ queryKey: ["risk-configs"] });
  const isVelocity = editing?.key?.startsWith("velocity.");

  return (
    <>
      <Typography.Paragraph type="secondary">
        按场景与维度在固定窗口内计数。迭代 2 未启用人机验证，“需验证”按“请稍后再试”拒绝（与限流相同）；“拦截”直接拒绝。修改后各实例最长 30 秒生效。
      </Typography.Paragraph>
      <Table<RiskConfigItem>
        rowKey="key"
        loading={configs.isPending}
        dataSource={configs.data}
        pagination={false}
        columns={[
          {
            title: "项目",
            dataIndex: "key",
            render: (k: string) => (k.startsWith("velocity.") ? sceneLabel(k.slice("velocity.".length)) : "判定超时（毫秒，超时放行并告警）"),
          },
          {
            title: "当前值",
            render: (_, c) =>
              c.key?.startsWith("velocity.") ? (
                rulesOf(c).length ? (
                  <Space direction="vertical" size={0}>
                    {rulesOf(c).map((r, i) => (
                      <span key={i}>{describeRule(r)}</span>
                    ))}
                  </Space>
                ) : (
                  <Typography.Text type="secondary">只查黑名单</Typography.Text>
                )
              ) : (
                String(c.value?.value ?? "")
              ),
          },
          { title: "来源", dataIndex: "defaultValue", render: (d: boolean) => (d ? <Tag>默认值</Tag> : <Tag color="blue">已配置</Tag>) },
          { title: "更新时间", dataIndex: "updatedAt", render: time },
          { title: "操作", render: (_, c) => <Button size="small" onClick={() => setEditing(c)}>修改</Button> },
        ]}
      />
      <Modal title="修改风控阈值" open={!!editing} onCancel={() => setEditing(undefined)} footer={null} destroyOnHidden width={720}>
        {editing && (
          <Form
            key={editing.key}
            layout="vertical"
            initialValues={isVelocity ? { rules: rulesOf(editing) } : { value: editing.value?.value }}
            onFinish={async (v: { rules?: VelocityRule[]; value?: number }) => {
              const value = isVelocity
                ? {
                    rules: (v.rules ?? []).map((r) => ({
                      dim: r.dim,
                      window: r.window,
                      challengeAt: r.challengeAt ?? null,
                      blockAt: r.blockAt ?? null,
                    })),
                  }
                : { value: v.value };
              try {
                await riskApi.updateConfig(editing.key!, value);
                message.success("已保存");
                setEditing(undefined);
                refresh();
              } catch (e) {
                fail(e);
              }
            }}
          >
            {isVelocity ? (
              <Form.List name="rules">
                {(fields, { add, remove }) => (
                  <>
                    {fields.map((f) => (
                      <Space key={f.key} align="baseline" wrap>
                        <Form.Item name={[f.name, "dim"]} label="维度" rules={[{ required: true }]}>
                          <Select style={{ width: 120 }} options={DIMS} />
                        </Form.Item>
                        <Form.Item name={[f.name, "window"]} label="窗口" rules={[{ required: true }]}>
                          <Select style={{ width: 110 }} options={WINDOWS} />
                        </Form.Item>
                        <Form.Item name={[f.name, "challengeAt"]} label="超过次数需验证">
                          <InputNumber min={1} precision={0} />
                        </Form.Item>
                        <Form.Item name={[f.name, "blockAt"]} label="超过次数拦截">
                          <InputNumber min={1} precision={0} />
                        </Form.Item>
                        <Button onClick={() => remove(f.name)}>删除</Button>
                      </Space>
                    ))}
                    <Form.Item>
                      <Button onClick={() => add({ dim: "IP", window: "1h" })}>添加规则</Button>
                    </Form.Item>
                  </>
                )}
              </Form.List>
            ) : (
              <Form.Item name="value" label="超时毫秒（10–2000）" rules={[{ required: true }]}>
                <InputNumber min={10} max={2000} precision={0} />
              </Form.Item>
            )}
            <Button type="primary" htmlType="submit">保存</Button>
          </Form>
        )}
      </Modal>
    </>
  );
}

export function DecisionsTab() {
  const [filter, setFilter] = useState<{ scene?: string; verdict?: string; actorId?: string }>({});
  const [page, setPage] = useState(1);
  const decisions = useQuery({
    queryKey: ["risk-decisions", filter, page],
    queryFn: () => riskApi.decisions({ page, size: 20, ...filter }),
  });
  const set = (patch: Partial<typeof filter>) => {
    setFilter((f) => ({ ...f, ...patch }));
    setPage(1);
  };
  return (
    <>
      <Space style={{ marginBottom: 12 }} wrap>
        <Select
          aria-label="场景筛选"
          allowClear
          placeholder="全部场景"
          style={{ width: 160 }}
          options={SCENES}
          onChange={(v) => set({ scene: v })}
        />
        <Select
          aria-label="结论筛选"
          allowClear
          placeholder="全部结论"
          style={{ width: 120 }}
          options={(Object.keys(VERDICT) as RiskVerdict[]).map((v) => ({ value: v, label: VERDICT[v].label }))}
          onChange={(v) => set({ verdict: v })}
        />
        <Input.Search aria-label="主体" placeholder="买家 id / 主体标识" allowClear style={{ width: 240 }} onSearch={(v) => set({ actorId: v || undefined })} />
      </Space>
      <Table<RiskDecisionItem>
        rowKey="id"
        loading={decisions.isPending}
        dataSource={decisions.data?.items}
        pagination={{ current: page, pageSize: 20, total: decisions.data?.total, onChange: setPage }}
        columns={[
          { title: "时间", dataIndex: "createdAt", render: time },
          { title: "场景", dataIndex: "scene", render: sceneLabel },
          { title: "主体", render: (_, d) => `${d.actorType}:${d.actorId}` },
          {
            title: "结论",
            dataIndex: "verdict",
            render: (v: RiskVerdict) => <Tag color={VERDICT[v]?.color}>{VERDICT[v]?.label ?? v}</Tag>,
          },
          { title: "原因码", dataIndex: "reasons", render: (r: string[]) => r?.map((x) => <Tag key={x}>{x}</Tag>) },
          { title: "IP", dataIndex: "ipMasked" },
          { title: "关联单号", dataIndex: "bizNo" },
        ]}
      />
    </>
  );
}
