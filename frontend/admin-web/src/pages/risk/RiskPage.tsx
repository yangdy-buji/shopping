import { useMutation, useQuery, useQueryClient } from "@tanstack/react-query";
import { errorMessage, randomUuid } from "@yuanyuan/api-client";
import { App, Card, DatePicker, Input, InputNumber, Modal, Select, Space, Table, Tabs, Tag, Typography } from "antd";
import { Button, Form } from "../../ui/async";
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
import { t as tr } from "../../i18n";
import { formatSiteTime } from "../../siteTime";

const BLOCK_TYPES: { value: RiskBlockType; label: string; placeholder: string }[] = [
  { value: "ACCOUNT", label: tr("账号"), placeholder: tr("买家 id，如 1234567890") },
  { value: "EMAIL_DOMAIN", label: tr("邮箱域名"), placeholder: tr("如 mailinator.com") },
  { value: "ADDRESS", label: tr("地址"), placeholder: tr("line1|line2|city|state|zip，如 123 Main St||San Jose|CA|95112") },
  { value: "DEVICE", label: tr("设备"), placeholder: tr("设备标识") },
  { value: "IP", label: "IP", placeholder: tr("IPv4 或 IPv6") },
  { value: "CARD", label: tr("支付方式身份"), placeholder: tr("类型:指纹哈希，如 CARD:fp_xxx（类型 CARD / WALLET / PAYPAL）") },
];
const typeLabel = (t?: string) => BLOCK_TYPES.find((b) => b.value === t)?.label ?? t;

const SCENES: { value: RiskScene; label: string }[] = [
  { value: "SEND_OTP", label: tr("发送验证码") },
  { value: "SIGN_UP", label: tr("注册") },
  { value: "SUBMIT_ORDER", label: tr("提交订单") },
  { value: "CONFIRM_PAYMENT", label: tr("付款确认") },
  { value: "ORDER_ADDRESS_CHANGE", label: tr("付款后改地址") },
  { value: "CLAIM_COUPON", label: tr("领券") },
  { value: "REDEEM_CODE", label: tr("兑换码") },
  { value: "B2B_INQUIRY", label: tr("B2B 询盘") },
];
const sceneLabel = (s?: string) => SCENES.find((x) => x.value === s)?.label ?? s;

const VERDICT: Record<RiskVerdict, { label: string; color: string }> = {
  ALLOW: { label: tr("放行"), color: "green" },
  CHALLENGE: { label: tr("需验证"), color: "orange" },
  BLOCK: { label: tr("拦截"), color: "red" },
};

const DIMS = ["IP", "DEVICE", "ACCOUNT", "ADDRESS", "CARD"].map((d) => ({ value: d, label: d }));
const WINDOWS = [
  { value: "1m", label: tr("1 分钟") },
  { value: "10m", label: tr("10 分钟") },
  { value: "1h", label: tr("1 小时") },
  { value: "24h", label: tr("24 小时") },
];

const time = (v?: string) => (v ? formatSiteTime(v) : "-");

function useFail() {
  const { message } = App.useApp();
  return (e: unknown) => void message.error(errorMessage(e, tr("操作失败")));
}

/** 用户与风控（管理后台 #13，权限 risk:manage）：六类黑名单、频率阈值、判定记录。修改即时生效（各实例最长 30 秒），均记审计。 */
export function RiskPage() {
  const [tab, setTab] = useState("blocks");
  const [adding, setAdding] = useState(false);
  return (
    <Card
      title={tr("用户与风控")}
      extra={
        tab === "blocks" ? (
          <Button type="primary" onClick={() => setAdding(true)}>
            {tr("加入黑名单")}</Button>
        ) : undefined
      }
    >
      <Tabs
        activeKey={tab}
        onChange={setTab}
        items={[
          { key: "blocks", label: tr("黑名单"), children: <BlocklistTab adding={adding} onAddingChange={setAdding} /> },
          { key: "rules", label: tr("频率规则"), children: <RulesTab /> },
          { key: "decisions", label: tr("判定记录"), children: <DecisionsTab /> },
        ]}
      />
    </Card>
  );
}

/** 黑名单页签；“加入黑名单”主按钮在页头（RiskPage 的卡片 extra），单独使用时不传 adding 则在筛选栏后显示按钮。 */
export function BlocklistTab(props: { adding?: boolean; onAddingChange?: (v: boolean) => void } = {}) {
  const { modal } = App.useApp();
  const fail = useFail();
  const qc = useQueryClient();
  const [type, setType] = useState<string>();
  const [page, setPage] = useState(1);
  const [ownAdding, setOwnAdding] = useState(false);
  const controlled = props.adding !== undefined;
  const adding = controlled ? !!props.adding : ownAdding;
  const setAdding = (v: boolean) => (controlled ? props.onAddingChange?.(v) : setOwnAdding(v));
  const [form] = Form.useForm();
  const addType = Form.useWatch("type", form) as RiskBlockType | undefined;
  const blocks = useQuery({ queryKey: ["risk-blocks", type, page], queryFn: () => riskApi.blocks({ page, size: 20, type }) });
  const refresh = () => qc.invalidateQueries({ queryKey: ["risk-blocks"] });
  const remove = useMutation({ mutationFn: (id: string) => riskApi.removeBlock(id), onSuccess: refresh, onError: fail });

  return (
    <>
      <Space style={{ marginBottom: 12 }}>
        <Select
          aria-label={tr("类型筛选")}
          allowClear
          placeholder={tr("全部类型")}
          style={{ width: 200 }}
          options={BLOCK_TYPES.map(({ value, label }) => ({ value, label }))}
          value={type}
          onChange={(v) => {
            setType(v);
            setPage(1);
          }}
        />
        {!controlled && <Button type="primary" onClick={() => setAdding(true)}>{tr("加入黑名单")}</Button>}
      </Space>
      <Table<RiskBlockItem>
        rowKey="id"
        loading={blocks.isPending}
        dataSource={blocks.data?.items}
        size="middle"
        sticky={{ offsetHeader: 56 }}
        scroll={{ y: "calc(100vh - 344px)" }}
        pagination={{ current: page, pageSize: 20, total: blocks.data?.total, onChange: setPage, showSizeChanger: false, showTotal: (n) => tr("共 {{n}} 条", { n }) }}
        columns={[
          { title: tr("类型"), dataIndex: "type", render: typeLabel },
          { title: tr("值（脱敏）"), dataIndex: "valueDisplay", render: (v: string) => <code>{v}</code> },
          { title: tr("原因"), dataIndex: "reason" },
          { title: tr("来源"), dataIndex: "source" },
          {
            title: tr("到期"),
            dataIndex: "expiresAt",
            render: (v: string | undefined, b) => (b.expired ? <Tag>{tr("已到期")}</Tag> : v ? time(v) : tr("长期")),
          },
          { title: tr("加入时间"), dataIndex: "createdAt", render: time },
          {
            title: tr("操作"),
            render: (_, b) => (
              <Button
                size="small"
                danger
                onClick={() =>
                  modal.confirm({
                    title: tr("移出黑名单：{{valueDisplay}}？", { valueDisplay: b.valueDisplay }),
                    content: tr("移出后立即不再拦截，操作记审计。"),
                    onOk: () => remove.mutateAsync(b.id!),
                  })
                }
              >
                {tr("移出")}</Button>
            ),
          },
        ]}
      />
      <Modal title={tr("加入黑名单")} open={adding} onCancel={() => setAdding(false)} footer={null} destroyOnHidden>
        <Form
          form={form}
          layout="vertical"
          initialValues={{ type: "IP" }}
          onFinish={async (v: { type: RiskBlockType; value: string; reason: string; expiresAt?: { toISOString(): string } }) => {
            try {
              await riskApi.addBlock(
                { type: v.type, value: v.value, reason: v.reason, expiresAt: v.expiresAt?.toISOString() },
                randomUuid(),
              );
              setAdding(false);
              form.resetFields();
              refresh();
            } catch (e) {
              fail(e);
            }
          }}
        >
          <Form.Item name="type" label={tr("类型")} rules={[{ required: true }]}>
            <Select options={BLOCK_TYPES.map(({ value, label }) => ({ value, label }))} />
          </Form.Item>
          <Form.Item name="value" label={tr("值")} rules={[{ required: true, message: tr("请填写要拦截的值") }]}>
            <Input placeholder={BLOCK_TYPES.find((b) => b.value === addType)?.placeholder} />
          </Form.Item>
          <Form.Item name="reason" label={tr("原因")} rules={[{ required: true, message: tr("请填写原因") }]}>
            <Input maxLength={255} />
          </Form.Item>
          <Form.Item name="expiresAt" label={tr("到期时间（可选）")}>
            <DatePicker showTime style={{ width: "100%" }} />
          </Form.Item>
          <Typography.Paragraph type="secondary">{tr("库中只存哈希与脱敏展示值，原值不落库、不进日志。")}</Typography.Paragraph>
          <Button type="primary" htmlType="submit">{tr("加入")}</Button>
        </Form>
      </Modal>
    </>
  );
}

const rulesOf = (c: RiskConfigItem) => ((c.value?.rules as VelocityRule[] | undefined) ?? []);
const describeRule = (r: VelocityRule) =>
  tr("{{dim}} 每 {{value}}", { dim: r.dim, value: WINDOWS.find((w) => w.value === r.window)?.label ?? r.window }) +
  (r.challengeAt ? tr(" 超过 {{challengeAt}} 次需验证", { challengeAt: r.challengeAt }) : "") +
  (r.blockAt ? tr(" 超过 {{blockAt}} 次拦截", { blockAt: r.blockAt }) : "");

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
        {tr("按场景与维度在固定窗口内计数。迭代 2 未启用人机验证，“需验证”按“请稍后再试”拒绝（与限流相同）；“拦截”直接拒绝。修改后各实例最长 30 秒生效。")}</Typography.Paragraph>
      <Table<RiskConfigItem>
        rowKey="key"
        loading={configs.isPending}
        dataSource={configs.data}
        pagination={false}
        columns={[
          {
            title: tr("项目"),
            dataIndex: "key",
            render: (k: string) => (k.startsWith("velocity.") ? sceneLabel(k.slice("velocity.".length)) : tr("判定超时（毫秒，超时放行并告警）")),
          },
          {
            title: tr("当前值"),
            render: (_, c) =>
              c.key?.startsWith("velocity.") ? (
                rulesOf(c).length ? (
                  <Space direction="vertical" size={0}>
                    {rulesOf(c).map((r, i) => (
                      <span key={i}>{describeRule(r)}</span>
                    ))}
                  </Space>
                ) : (
                  <Typography.Text type="secondary">{tr("只查黑名单")}</Typography.Text>
                )
              ) : (
                String(c.value?.value ?? "")
              ),
          },
          { title: tr("来源"), dataIndex: "defaultValue", render: (d: boolean) => (d ? <Tag>{tr("默认值")}</Tag> : <Tag color="blue">{tr("已配置")}</Tag>) },
          { title: tr("更新时间"), dataIndex: "updatedAt", render: time },
          { title: tr("操作"), render: (_, c) => <Button size="small" onClick={() => setEditing(c)}>{tr("修改")}</Button> },
        ]}
      />
      <Modal title={tr("修改风控阈值")} open={!!editing} onCancel={() => setEditing(undefined)} footer={null} destroyOnHidden width={720}>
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
                message.success(tr("已保存"));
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
                        <Form.Item name={[f.name, "dim"]} label={tr("维度")} rules={[{ required: true }]}>
                          <Select style={{ width: 120 }} options={DIMS} />
                        </Form.Item>
                        <Form.Item name={[f.name, "window"]} label={tr("窗口")} rules={[{ required: true }]}>
                          <Select style={{ width: 110 }} options={WINDOWS} />
                        </Form.Item>
                        <Form.Item name={[f.name, "challengeAt"]} label={tr("超过次数需验证")}>
                          <InputNumber min={1} precision={0} />
                        </Form.Item>
                        <Form.Item name={[f.name, "blockAt"]} label={tr("超过次数拦截")}>
                          <InputNumber min={1} precision={0} />
                        </Form.Item>
                        <Button onClick={() => remove(f.name)}>{tr("删除")}</Button>
                      </Space>
                    ))}
                    <Form.Item>
                      <Button onClick={() => add({ dim: "IP", window: "1h" })}>{tr("添加规则")}</Button>
                    </Form.Item>
                  </>
                )}
              </Form.List>
            ) : (
              <Form.Item name="value" label={tr("超时毫秒（10–2000）")} rules={[{ required: true }]}>
                <InputNumber min={10} max={2000} precision={0} />
              </Form.Item>
            )}
            <Button type="primary" htmlType="submit">{tr("保存")}</Button>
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
          aria-label={tr("场景筛选")}
          allowClear
          placeholder={tr("全部场景")}
          style={{ width: 200 }}
          options={SCENES}
          onChange={(v) => set({ scene: v })}
        />
        <Select
          aria-label={tr("结论筛选")}
          allowClear
          placeholder={tr("全部结论")}
          style={{ width: 200 }}
          options={(Object.keys(VERDICT) as RiskVerdict[]).map((v) => ({ value: v, label: VERDICT[v].label }))}
          onChange={(v) => set({ verdict: v })}
        />
        <Input.Search aria-label={tr("主体")} placeholder={tr("买家 id / 主体标识")} allowClear style={{ width: 240 }} onSearch={(v) => set({ actorId: v || undefined })} />
      </Space>
      <Table<RiskDecisionItem>
        rowKey="id"
        loading={decisions.isPending}
        dataSource={decisions.data?.items}
        size="middle"
        sticky={{ offsetHeader: 56 }}
        scroll={{ y: "calc(100vh - 344px)" }}
        pagination={{ current: page, pageSize: 20, total: decisions.data?.total, onChange: setPage, showSizeChanger: false, showTotal: (n) => tr("共 {{n}} 条", { n }) }}
        columns={[
          { title: tr("时间"), dataIndex: "createdAt", render: time },
          { title: tr("场景"), dataIndex: "scene", render: sceneLabel },
          { title: tr("主体"), render: (_, d) => `${d.actorType}:${d.actorId}` },
          {
            title: tr("结论"),
            dataIndex: "verdict",
            render: (v: RiskVerdict) => <Tag color={VERDICT[v]?.color}>{VERDICT[v]?.label ?? v}</Tag>,
          },
          { title: tr("原因码"), dataIndex: "reasons", render: (r: string[]) => r?.map((x) => <Tag key={x}>{x}</Tag>) },
          { title: "IP", dataIndex: "ipMasked" },
          { title: tr("关联单号"), dataIndex: "bizNo" },
        ]}
      />
    </>
  );
}
