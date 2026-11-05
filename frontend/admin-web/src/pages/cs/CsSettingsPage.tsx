import { useQuery, useQueryClient } from "@tanstack/react-query";
import { type AdminComponents, errorMessage, request } from "@yuanyuan/api-client";
import { Alert, App, Button, Card, Form, Input, Modal, Select, Space, Switch, Table, Tag, Typography } from "antd";
import { useState } from "react";
import { Link } from "react-router";
import { CASE_TYPE } from "./csApi";

type S = AdminComponents["schemas"];
type Overview = S["CsSettingsOverview"];
type Queue = S["CsQueueItem"];
type Policy = S["CsSlaPolicyItem"];
type Member = S["CsQueueMemberItem"];

const base = "/api/admin/v1/cs/settings";
const MODE: Record<string, string> = { MANUAL: "手动", ROUND_ROBIN: "轮流", LEAST_LOAD: "最少未结" };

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
    <Modal title={`队列：${queue.name}`} open footer={null} destroyOnHidden onCancel={onClose}>
      <Form<{ assignMode: string; staffIds: string[]; hours: string; enabled: boolean }>
        layout="vertical"
        initialValues={{
          assignMode: queue.assignMode,
          staffIds: (members.data ?? []).map((m) => m.staffId),
          hours: JSON.stringify(queue.businessHours ?? {}, null, 2),
          enabled: queue.enabled,
        }}
        onFinish={async (v) => {
          let businessHours: unknown;
          try {
            businessHours = JSON.parse(v.hours || "{}");
          } catch {
            message.error("服务时间不是合法的 JSON");
            return;
          }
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
            message.success("已保存");
            qc.invalidateQueries({ queryKey: ["cs-settings"] });
            qc.invalidateQueries({ queryKey: ["cs-queue-members", queue.code] });
            onClose();
          } catch (e) {
            message.error(errorMessage(e, "操作失败"));
          }
        }}
      >
        <Form.Item name="assignMode" label="分派方式">
          <Select aria-label="分派方式" options={Object.entries(MODE).map(([value, label]) => ({ value, label }))} />
        </Form.Item>
        <Form.Item name="staffIds" label="成员（自动分派时的候选坐席）">
          <Select
            aria-label="队列成员"
            mode="multiple"
            options={(staff ?? []).map((a) => ({ value: a.staffId, label: a.name ?? a.staffId }))}
          />
        </Form.Item>
        {(members.data ?? []).length > 0 && (
          <Form.Item label="成员技能（能处理的工单类型，空表示全部；在线且会处理的优先，没人在线时工单留在队列）">
            <Space direction="vertical" style={{ width: "100%" }}>
              {(members.data ?? []).map((m) => (
                <Space key={m.staffId} wrap>
                  <Tag color={m.online ? "green" : "default"}>
                    {`${m.name ?? m.staffId}：${m.online ? "在线" : "离线"}`}
                  </Tag>
                  <Select
                    aria-label={`${m.name ?? m.staffId} 的技能`}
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
                        message.error(errorMessage(e, "操作失败"));
                      }
                    }}
                  />
                </Space>
              ))}
            </Space>
          </Form.Item>
        )}
        <Form.Item name="hours" label={'服务时间（按渠道，如 {"CHAT":{"zone":"America/New_York","open":"08:00","close":"20:00"}}）'}>
          <Input.TextArea aria-label="服务时间" rows={4} style={{ fontFamily: "monospace" }} />
        </Form.Item>
        <Form.Item name="enabled" label="启用" valuePropName="checked">
          <Switch aria-label="启用队列" />
        </Form.Item>
        <Button type="primary" htmlType="submit">
          保存
        </Button>
      </Form>
    </Modal>
  );
}

function PolicyModal({ policy, onClose }: { policy: Policy; onClose: () => void }) {
  const { message } = App.useApp();
  const qc = useQueryClient();
  return (
    <Modal
      title={`时限：${policy.queueCode} / ${policy.priority} / ${policy.channel}`}
      open
      footer={null}
      destroyOnHidden
      onCancel={onClose}
    >
      <Form<{ first: string; resolve: string; businessHoursOnly: boolean; escalation: string }>
        layout="vertical"
        initialValues={{
          first: String(policy.firstResponseMinutes),
          resolve: String(policy.resolveMinutes),
          businessHoursOnly: policy.businessHoursOnly,
          escalation: JSON.stringify(policy.escalation ?? []),
        }}
        onFinish={async (v) => {
          let escalation: unknown;
          try {
            escalation = JSON.parse(v.escalation || "[]");
          } catch {
            message.error("升级配置不是合法的 JSON");
            return;
          }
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
            message.success("已保存，对之后新建的工单生效");
            qc.invalidateQueries({ queryKey: ["cs-settings"] });
            onClose();
          } catch (e) {
            message.error(errorMessage(e, "操作失败"));
          }
        }}
      >
        <Form.Item name="first" label="首次响应（分钟）" rules={[{ required: true, message: "请输入" }]}>
          <Input aria-label="首次响应分钟" type="number" />
        </Form.Item>
        <Form.Item name="resolve" label="解决（分钟）" rules={[{ required: true, message: "请输入" }]}>
          <Input aria-label="解决分钟" type="number" />
        </Form.Item>
        <Form.Item name="businessHoursOnly" label="只按服务时间计时" valuePropName="checked">
          <Switch aria-label="只按服务时间计时" />
        </Form.Item>
        <Form.Item name="escalation" label={'升级（如 [{"level":1,"notifyRole":"CS_LEAD"}]）'}>
          <Input aria-label="升级配置" style={{ fontFamily: "monospace" }} />
        </Form.Item>
        <Button type="primary" htmlType="submit">
          保存
        </Button>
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
    <Card title="队列与时限">
      <Space direction="vertical" style={{ width: "100%" }} size="large">
        <Alert
          type="info"
          showIcon
          message={
            <>
              超时后每 5 分钟扫描升级：过截止升第 1 级，再过 cs.sla.re-escalate-minutes 仍未处理升下一级。节假日表与再升级间隔在
              <Link to="/system/config">参数与功能开关</Link>（cs.sla.holidays、cs.sla.re-escalate-minutes）。
            </>
          }
        />
        <div>
          <Typography.Title level={5}>队列</Typography.Title>
          <Table<Queue>
            rowKey="code"
            size="small"
            loading={q.isPending}
            pagination={false}
            dataSource={q.data?.queues}
            columns={[
              { title: "编码", dataIndex: "code" },
              { title: "名称", dataIndex: "name" },
              { title: "分派方式", dataIndex: "assignMode", render: (m: string) => MODE[m] ?? m },
              { title: "状态", dataIndex: "enabled", render: (v: boolean) => <Tag color={v ? "green" : "default"}>{v ? "启用" : "停用"}</Tag> },
              {
                title: "操作",
                render: (_, r) => (
                  <Button size="small" onClick={() => setQueue(r)}>
                    设置
                  </Button>
                ),
              },
            ]}
          />
        </div>
        <div>
          <Typography.Title level={5}>处理时限</Typography.Title>
          <Table<Policy>
            rowKey={(r) => `${r.queueCode}:${r.priority}:${r.channel}`}
            size="small"
            loading={q.isPending}
            pagination={false}
            dataSource={q.data?.policies}
            columns={[
              { title: "队列", dataIndex: "queueCode" },
              { title: "优先级", dataIndex: "priority" },
              { title: "渠道", dataIndex: "channel" },
              { title: "首次响应（分钟）", dataIndex: "firstResponseMinutes" },
              { title: "解决（分钟）", dataIndex: "resolveMinutes" },
              { title: "服务时间计时", dataIndex: "businessHoursOnly", render: (v: boolean) => (v ? "是" : "否") },
              {
                title: "升级",
                render: (_, r) =>
                  (r.escalation ?? []).map((e) => `${String(e.level)}:${String(e.notifyRole)}`).join("、") || "—",
              },
              {
                title: "操作",
                render: (_, r) => (
                  <Button size="small" onClick={() => setPolicy(r)}>
                    修改
                  </Button>
                ),
              },
            ]}
          />
        </div>
      </Space>
      {queue && <QueueModal queue={queue} staff={q.data?.staff} onClose={() => setQueue(undefined)} />}
      {policy && <PolicyModal policy={policy} onClose={() => setPolicy(undefined)} />}
    </Card>
  );
}
