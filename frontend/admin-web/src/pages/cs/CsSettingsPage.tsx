import { useQuery, useQueryClient } from "@tanstack/react-query";
import { type AdminComponents, errorMessage, request } from "@yuanyuan/api-client";
import { Alert, App, Button, Card, Col, Form, InputNumber, Modal, Row, Select, Space, Switch, Table, Tabs, Tag, TimePicker } from "antd";
import { MinusCircleOutlined, PlusOutlined } from "@ant-design/icons";
import dayjs, { type Dayjs } from "dayjs";
import { useState } from "react";
import { Link } from "react-router";
import { label } from "../../dict";
import { CASE_CHANNEL, CASE_TYPE, NOTIFY_ROLE, POLICY_CHANNEL } from "./csApi";
import { t } from "../../i18n";

type S = AdminComponents["schemas"];
type Overview = S["CsSettingsOverview"];
type Queue = S["CsQueueItem"];
type Policy = S["CsSlaPolicyItem"];
type Member = S["CsQueueMemberItem"];

const base = "/api/admin/v1/cs/settings";
const MODE: Record<string, string> = { MANUAL: t("手动"), ROUND_ROBIN: t("轮流"), LEAST_LOAD: t("最少未结") };
const HM = "HH:mm";
/** 美国站常用时区（服务时间按渠道的本地时间计）；已存的其他时区回显时追加进选项。 */
const ZONES: Record<string, string> = {
  "America/New_York": t("美东（纽约）"),
  "America/Chicago": t("美中（芝加哥）"),
  "America/Denver": t("山地（丹佛）"),
  "America/Los_Angeles": t("美西（洛杉矶）"),
  "Asia/Shanghai": t("北京时间"),
  UTC: "UTC",
};
const clock = (v?: string) => dayjs(`2026-01-01T${v ?? "09:00"}`);
const opts = (dict: Record<string, string>, extra: (string | undefined)[] = []) => {
  const o = Object.entries(dict).map(([value, label]) => ({ value, label }));
  for (const v of extra) if (v && !(v in dict)) o.push({ value: v, label: v });
  return o;
};

/** 服务时间：cs_queue.business_hours = {渠道: {zone, open, close}}，表单按行编辑，保存时组装回原结构（接口不变）。 */
type HoursRow = { channel?: string; zone?: string; range?: [Dayjs, Dayjs] };
type RawHours = Record<string, { zone?: string; open?: string; close?: string }>;
export function hoursToRows(raw: unknown): HoursRow[] {
  return Object.entries((raw ?? {}) as RawHours).map(([channel, h]) => ({ channel, zone: h?.zone, range: [clock(h?.open), clock(h?.close)] }));
}
export function rowsToHours(rows: HoursRow[] | undefined): RawHours {
  const out: RawHours = {};
  for (const r of rows ?? []) {
    if (r.channel && r.zone && r.range) out[r.channel] = { zone: r.zone, open: r.range[0].format(HM), close: r.range[1].format(HM) };
  }
  return out;
}

/** 升级：sla_policy.escalation = [{level, notifyRole}]，按级别排序保存。 */
type EscalationRow = { level?: number; notifyRole?: string };
export function rowsToEscalation(rows: EscalationRow[] | undefined) {
  return (rows ?? [])
    .filter((r) => r.level != null && r.notifyRole)
    .map((r) => ({ level: Number(r.level), notifyRole: r.notifyRole! }))
    .sort((a, b) => a.level - b.level);
}

function QueueModal({ queue, staff, onClose }: { queue: Queue; staff: Overview["staff"]; onClose: () => void }) {
  const { message } = App.useApp();
  const qc = useQueryClient();
  const members = useQuery({
    queryKey: ["cs-queue-members", queue.code],
    queryFn: () => request<Member[]>(`${base}/queues/${queue.code}/members`),
  });
  if (members.isPending) {
    return null;
  }
  return (
    <Modal title={t("队列：{{name}}", { name: queue.name })} open footer={null} destroyOnHidden onCancel={onClose}>
      <Form<{ assignMode: string; staffIds: string[]; hours: HoursRow[]; enabled: boolean }>
        layout="vertical"
        initialValues={{
          assignMode: queue.assignMode,
          staffIds: (members.data ?? []).map((m) => m.staffId),
          hours: hoursToRows(queue.businessHours),
          enabled: queue.enabled,
        }}
        onFinish={async (v) => {
          const businessHours = rowsToHours(v.hours);
          try {
            await request(`${base}/queues/${queue.code}`, {
              method: "PUT",
              body: {
                name: queue.name,
                caseTypes: queue.caseTypes,
                assignMode: v.assignMode,
                businessHours,
                enabled: v.enabled,
              },
            });
            await request(`${base}/queues/${queue.code}/members`, { method: "PUT", body: { staffIds: v.staffIds ?? [] } });
            message.success(t("已保存"));
            qc.invalidateQueries({ queryKey: ["cs-settings"] });
            qc.invalidateQueries({ queryKey: ["cs-queue-members", queue.code] });
            onClose();
          } catch (e) {
            message.error(errorMessage(e, t("操作失败")));
          }
        }}
      >
        <Form.Item name="assignMode" label={t("分派方式")}>
          <Select aria-label={t("分派方式")} options={Object.entries(MODE).map(([value, label]) => ({ value, label }))} />
        </Form.Item>
        <Form.Item name="staffIds" label={t("成员（自动分派时的候选坐席）")}>
          <Select
            aria-label={t("队列成员")}
            mode="multiple"
            options={(staff ?? []).map((a) => ({ value: a.staffId, label: a.name ?? a.staffId }))}
          />
        </Form.Item>
        {(members.data ?? []).length > 0 && (
          <Form.Item label={t("成员技能（能处理的工单类型，空表示全部；在线且会处理的优先，没人在线时工单留在队列）")}>
            <Space direction="vertical" style={{ width: "100%" }}>
              {(members.data ?? []).map((m) => (
                <Space key={m.staffId} wrap>
                  <Tag color={m.online ? "green" : "default"}>
                    {`${m.name ?? m.staffId}：${m.online ? t("在线") : t("离线")}`}
                  </Tag>
                  <Select
                    aria-label={t("{{value}} 的技能", { value: m.name ?? m.staffId })}
                    mode="multiple"
                    style={{ minWidth: 220 }}
                    defaultValue={m.skills ?? []}
                    options={Object.entries(CASE_TYPE).map(([value, label]) => ({ value, label }))}
                    onChange={async (skills: string[]) => {
                      try {
                        await request(`${base}/queues/${queue.code}/members/${m.staffId}/skills`, {
                          method: "PUT",
                          body: { skills },
                        });
                      } catch (e) {
                        message.error(errorMessage(e, t("操作失败")));
                      }
                    }}
                  />
                </Space>
              ))}
            </Space>
          </Form.Item>
        )}
        <Form.Item label={t("服务时间")} extra={t("按渠道设置每天的服务时段；开启“只按服务时间计时”的时限只在这些时段内计时。没有设置的渠道按自然时间计时。")}>
          <Form.List name="hours">
            {(fields, { add, remove }) => (
              <Space direction="vertical" style={{ width: "100%" }}>
                {fields.map((f, i) => (
                  <Space key={f.key} align="baseline" wrap>
                    <Form.Item name={[f.name, "channel"]} noStyle rules={[{ required: true, message: t("请选择渠道") }]}>
                      <Select aria-label={t("服务时间渠道 {{n}}", { n: i + 1 })} placeholder={t("渠道")} style={{ width: 120 }} options={opts(CASE_CHANNEL)} />
                    </Form.Item>
                    <Form.Item name={[f.name, "zone"]} noStyle rules={[{ required: true, message: t("请选择时区") }]}>
                      <Select
                        aria-label={t("服务时间时区 {{n}}", { n: i + 1 })}
                        placeholder={t("时区")}
                        style={{ width: 160 }}
                        options={opts(ZONES, Object.values((queue.businessHours ?? {}) as RawHours).map((h) => h?.zone))}
                      />
                    </Form.Item>
                    <Form.Item name={[f.name, "range"]} noStyle rules={[{ required: true, message: t("请选择时段") }]}>
                      <TimePicker.RangePicker format={HM} minuteStep={15} allowClear={false} />
                    </Form.Item>
                    <Button type="text" aria-label={t("删除服务时间 {{n}}", { n: i + 1 })} icon={<MinusCircleOutlined />} onClick={() => remove(f.name)} />
                  </Space>
                ))}
                <Button type="dashed" icon={<PlusOutlined />} onClick={() => add({ zone: "America/New_York", range: [clock("08:00"), clock("20:00")] })}>
                  {t("添加服务时间")}</Button>
              </Space>
            )}
          </Form.List>
        </Form.Item>
        <Form.Item name="enabled" label={t("启用")} valuePropName="checked">
          <Switch aria-label={t("启用队列")} />
        </Form.Item>
        <Button type="primary" htmlType="submit">
          {t("保存")}</Button>
      </Form>
    </Modal>
  );
}

function PolicyModal({ policy, onClose }: { policy: Policy; onClose: () => void }) {
  const { message } = App.useApp();
  const qc = useQueryClient();
  return (
    <Modal
      title={t("时限：{{queueCode}} / {{priority}} / {{channel}}", { queueCode: policy.queueCode, priority: policy.priority, channel: label(POLICY_CHANNEL, policy.channel) })}
      open
      footer={null}
      destroyOnHidden
      onCancel={onClose}
    >
      <Form<{ first: number; resolve: number; businessHoursOnly: boolean; escalation: EscalationRow[] }>
        layout="vertical"
        initialValues={{
          first: policy.firstResponseMinutes,
          resolve: policy.resolveMinutes,
          businessHoursOnly: policy.businessHoursOnly,
          escalation: (policy.escalation ?? []).map((e) => ({ level: Number(e.level), notifyRole: String(e.notifyRole) })),
        }}
        onFinish={async (v) => {
          const escalation = rowsToEscalation(v.escalation);
          try {
            await request(`${base}/policies`, {
              method: "POST",
              body: {
                queueCode: policy.queueCode,
                priority: policy.priority,
                channel: policy.channel,
                firstResponseMinutes: Number(v.first),
                resolveMinutes: Number(v.resolve),
                businessHoursOnly: v.businessHoursOnly,
                escalation,
              },
            });
            message.success(t("已保存，对之后新建的工单生效"));
            qc.invalidateQueries({ queryKey: ["cs-settings"] });
            onClose();
          } catch (e) {
            message.error(errorMessage(e, t("操作失败")));
          }
        }}
      >
        <Row gutter={16}>
          <Col span={12}>
            <Form.Item name="first" label={t("首次响应时限")} rules={[{ required: true, message: t("请输入") }]}>
              <InputNumber aria-label={t("首次响应分钟")} min={1} precision={0} addonAfter={t("分钟")} style={{ width: "100%" }} />
            </Form.Item>
          </Col>
          <Col span={12}>
            <Form.Item name="resolve" label={t("解决时限")} rules={[{ required: true, message: t("请输入") }]}>
              <InputNumber aria-label={t("解决分钟")} min={1} precision={0} addonAfter={t("分钟")} style={{ width: "100%" }} />
            </Form.Item>
          </Col>
        </Row>
        <Form.Item name="businessHoursOnly" label={t("只按服务时间计时")} valuePropName="checked">
          <Switch aria-label={t("只按服务时间计时")} />
        </Form.Item>
        <Form.Item label={t("超时升级")} extra={t("过截止升第 1 级，之后仍未处理逐级上升；每级通知对应角色。")}>
          <Form.List name="escalation">
            {(fields, { add, remove }) => (
              <Space direction="vertical" style={{ width: "100%" }}>
                {fields.map((f, i) => (
                  <Space key={f.key} align="baseline">
                    <Form.Item name={[f.name, "level"]} noStyle rules={[{ required: true, message: t("请输入级别") }]}>
                      <InputNumber aria-label={t("升级级别 {{n}}", { n: i + 1 })} min={1} max={9} precision={0} addonBefore={t("第")} addonAfter={t("级")} style={{ width: 140 }} />
                    </Form.Item>
                    <Form.Item name={[f.name, "notifyRole"]} noStyle rules={[{ required: true, message: t("请选择通知角色") }]}>
                      <Select
                        aria-label={t("通知角色 {{n}}", { n: i + 1 })}
                        placeholder={t("通知角色")}
                        style={{ width: 160 }}
                        options={opts(NOTIFY_ROLE, (policy.escalation ?? []).map((e) => String(e.notifyRole)))}
                      />
                    </Form.Item>
                    <Button type="text" aria-label={t("删除升级 {{n}}", { n: i + 1 })} icon={<MinusCircleOutlined />} onClick={() => remove(f.name)} />
                  </Space>
                ))}
                <Button type="dashed" icon={<PlusOutlined />} onClick={() => add({ level: fields.length + 1, notifyRole: "CS_LEAD" })}>
                  {t("添加升级级别")}</Button>
              </Space>
            )}
          </Form.List>
        </Form.Item>
        <Button type="primary" htmlType="submit">
          {t("保存")}</Button>
      </Form>
    </Modal>
  );
}

/** 客服队列与处理时限（客服 §6）：分派方式、成员、服务时间、时限策略与升级。节假日在系统参数 cs.sla.holidays。 */
export function CsSettingsPage() {
  const [queue, setQueue] = useState<Queue>();
  const [policy, setPolicy] = useState<Policy>();
  const q = useQuery({ queryKey: ["cs-settings"], queryFn: () => request<Overview>(base) });
  return (
    <Card title={t("队列与时限")}>
      <Space direction="vertical" style={{ width: "100%" }} size={16}>
        <Alert
          type="info"
          showIcon
          message={
            <>
              {t("超时后每 5 分钟扫描升级：过截止升第 1 级，再过 cs.sla.re-escalate-minutes 仍未处理升下一级。节假日表与再升级间隔在")}<Link to="/system/config">{t("参数与功能开关")}</Link>（cs.sla.holidays、cs.sla.re-escalate-minutes）。
            </>
          }
        />
        <Tabs
          items={[
            {
              key: "queues",
              label: t("队列"),
              children: (
                <Table<Queue>
                  rowKey="code"
                  size="small"
                  loading={q.isPending}
                  pagination={false}
                  dataSource={q.data?.queues}
                  columns={[
                    { title: t("编码"), dataIndex: "code" },
                    { title: t("名称"), dataIndex: "name" },
                    { title: t("分派方式"), dataIndex: "assignMode", render: (m: string) => MODE[m] ?? m },
                    { title: t("状态"), dataIndex: "enabled", render: (v: boolean) => <Tag color={v ? "green" : "default"}>{v ? t("启用") : t("停用")}</Tag> },
                    {
                      title: t("操作"),
                      render: (_, r) => (
                        <Button type="link" size="small" onClick={() => setQueue(r)}>
                          {t("设置")}</Button>
                      ),
                    },
                  ]}
                />
              ),
            },
            {
              key: "policies",
              label: t("处理时限"),
              forceRender: true,
              children: (
                <Table<Policy>
                  rowKey={(r) => `${r.queueCode}:${r.priority}:${r.channel}`}
                  size="small"
                  loading={q.isPending}
                  pagination={false}
                  dataSource={q.data?.policies}
                  columns={[
                    { title: t("队列"), dataIndex: "queueCode", render: (c: string) => q.data?.queues?.find((x) => x.code === c)?.name ?? c },
                    { title: t("优先级"), dataIndex: "priority" },
                    { title: t("渠道"), dataIndex: "channel", render: (v?: string) => label(POLICY_CHANNEL, v) },
                    { title: t("首次响应（分钟）"), dataIndex: "firstResponseMinutes" },
                    { title: t("解决（分钟）"), dataIndex: "resolveMinutes" },
                    { title: t("计时方式"), dataIndex: "businessHoursOnly", render: (v: boolean) => (v ? <Tag color="blue">{t("服务时间")}</Tag> : <Tag>{t("自然时间")}</Tag>) },
                    {
                      title: t("升级"),
                      render: (_, r) =>
                        (r.escalation ?? []).map((e) => `L${String(e.level)} ${label(NOTIFY_ROLE, String(e.notifyRole))}`).join("、") || "—",
                    },
                    {
                      title: t("操作"),
                      render: (_, r) => (
                        <Button type="link" size="small" onClick={() => setPolicy(r)}>
                          {t("修改")}</Button>
                      ),
                    },
                  ]}
                />
              ),
            },
          ]}
        />
      </Space>
      {queue && <QueueModal queue={queue} staff={q.data?.staff} onClose={() => setQueue(undefined)} />}
      {policy && <PolicyModal policy={policy} onClose={() => setPolicy(undefined)} />}
    </Card>
  );
}
