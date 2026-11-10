import { useQuery, useQueryClient } from "@tanstack/react-query";
import { errorMessage } from "@yuanyuan/api-client";
import { Alert, App, Button, Card, Form, Input, Modal, Select, Space, Table, Tabs, Tag, Typography } from "antd";
import { useState } from "react";
import { jobApi, type JobRunItem, type JobStatusItem } from "./opsApi";

const time = (v?: string | null) => (v ? new Date(v).toLocaleString("zh-CN") : "—");
const duration = (ms?: number | null) => (ms == null ? "—" : ms < 1000 ? `${ms} ms` : `${(ms / 1000).toFixed(1)} s`);

function overdueText(s: number) {
  if (s < 60) return `${s} 秒`;
  if (s < 3600) return `${Math.floor(s / 60)} 分钟`;
  if (s < 86400) return `${(s / 3600).toFixed(1)} 小时`;
  return `${(s / 86400).toFixed(1)} 天`;
}

const RUN_STATUS: Record<string, { label: string; color: string }> = {
  PENDING: { label: "排队中", color: "default" },
  RUNNING: { label: "执行中", color: "processing" },
  SUCCEEDED: { label: "成功", color: "green" },
  FAILED: { label: "失败", color: "red" },
  SKIPPED: { label: "跳过（任务正在运行）", color: "orange" },
  EXPIRED: { label: "已过期（无 worker 认领）", color: "orange" },
};

function JobsTab() {
  const { message } = App.useApp();
  const qc = useQueryClient();
  const [running, setRunning] = useState<JobStatusItem>();
  const list = useQuery({ queryKey: ["system-jobs"], queryFn: jobApi.list, refetchInterval: 30_000 });

  const run = async (v: { reason?: string }) => {
    try {
      await jobApi.run(running!.job!, v.reason);
      message.success("已登记，worker 10 秒内开始执行；结果见“运行记录”");
      setRunning(undefined);
      qc.invalidateQueries({ queryKey: ["system-job-runs"] });
    } catch (e) {
      message.error(errorMessage(e, "操作失败"));
    }
  };

  return (
    <>
      <Table<JobStatusItem>
        rowKey="job"
        size="small"
        loading={list.isPending}
        dataSource={list.data}
        pagination={false}
        columns={[
          {
            title: "任务",
            dataIndex: "job",
            render: (job: string, r) => (
              <Space>
                <code>{job}</code>
                {r.overdue && <Tag color="red">超期</Tag>}
                {(r.consecutiveFailures ?? 0) > 0 && <Tag color="orange">连续失败 {r.consecutiveFailures}</Tag>}
              </Space>
            ),
          },
          { title: "调度", dataIndex: "schedule", render: (s: string) => <Typography.Text type="secondary">{s}</Typography.Text> },
          { title: "上次开始", dataIndex: "lastStartedAt", render: time },
          { title: "耗时", dataIndex: "lastDurationMs", render: duration },
          {
            title: "结果",
            dataIndex: "lastResult",
            render: (v: string | undefined, r) =>
              v ? <Tag color={v === "FAILED" ? "red" : "green"} title={r.lastError}>{v === "FAILED" ? "失败" : "成功"}</Tag> : "未运行",
          },
          { title: "最近成功", dataIndex: "lastSuccessAt", render: time },
          { title: "今日成功 / 失败", render: (_, r) => `${r.successToday ?? 0} / ${r.failureToday ?? 0}` },
          { title: "今日最长", dataIndex: "maxDurationTodayMs", render: duration },
          {
            title: "今日处理",
            render: (_, r) =>
              r.processedToday == null ? (
                <Typography.Text type="secondary" title="任务没有上报处理条数">未上报</Typography.Text>
              ) : (
                <span title={`最近一轮 ${r.lastProcessed ?? 0}`}>
                  {r.processedToday}
                  {(r.itemsFailedToday ?? 0) > 0 && <Tag color="orange" style={{ marginLeft: 4 }}>失败 {r.itemsFailedToday}</Tag>}
                </span>
              ),
          },
          {
            title: "最大超期",
            dataIndex: "maxOverdueSeconds",
            render: (s?: number | null) =>
              s == null ? <Typography.Text type="secondary" title="没有截止字段">—</Typography.Text> : s === 0 ? "无积压" : <Tag color={s > 3600 ? "red" : "orange"}>{overdueText(s)}</Tag>,
          },
          {
            title: "操作",
            render: (_, r) =>
              r.manualAllowed ? (
                <Button size="small" onClick={() => setRunning(r)} aria-label={`手动执行 ${r.job}`}>
                  手动执行
                </Button>
              ) : (
                <Typography.Text type="secondary" title="不可逆或运维类任务，只按日历执行">
                  不可手动
                </Typography.Text>
              ),
          },
        ]}
      />
      <Modal title={`手动执行 ${running?.job ?? ""}`} open={!!running} onCancel={() => setRunning(undefined)} footer={null} destroyOnHidden>
        <Alert
          type="info"
          showIcon
          style={{ marginBottom: 16 }}
          message="与定时调度用同一把锁、同一入口；任务正在运行时记为“跳过”。操作记审计。"
        />
        <Form layout="vertical" onFinish={run}>
          <Form.Item label="原因" name="reason" rules={[{ required: true, message: "请填写原因" }]}>
            <Input.TextArea rows={2} maxLength={255} />
          </Form.Item>
          <Button type="primary" htmlType="submit">
            确认执行
          </Button>
        </Form>
      </Modal>
    </>
  );
}

function RunsTab() {
  const [page, setPage] = useState(1);
  const [job, setJob] = useState<string>();
  const runs = useQuery({ queryKey: ["system-job-runs", job, page], queryFn: () => jobApi.runs(job, page), refetchInterval: 10_000 });
  return (
    <>
      <Input.Search
        placeholder="按任务名筛选"
        allowClear
        aria-label="按任务名筛选"
        style={{ width: 320, marginBottom: 12 }}
        onSearch={(v) => {
          setPage(1);
          setJob(v || undefined);
        }}
      />
      <Table<JobRunItem>
        rowKey="id"
        size="small"
        loading={runs.isPending}
        dataSource={runs.data?.items}
        pagination={{ current: page, pageSize: 20, total: runs.data?.total, onChange: setPage }}
        columns={[
          { title: "时间", dataIndex: "requestedAt", render: time },
          { title: "任务", dataIndex: "job", render: (j: string) => <code>{j}</code> },
          { title: "来源", dataIndex: "triggerType", render: (t: string) => (t === "MANUAL" ? "手动" : "调度失败") },
          {
            title: "状态",
            dataIndex: "status",
            render: (s: string) => <Tag color={RUN_STATUS[s]?.color}>{RUN_STATUS[s]?.label ?? s}</Tag>,
          },
          { title: "操作人", dataIndex: "requestedBy" },
          { title: "原因", dataIndex: "reason" },
          { title: "耗时", dataIndex: "durationMs", render: duration },
          { title: "错误", dataIndex: "error" },
        ]}
      />
    </>
  );
}

const REPLAY_NO: Record<string, string> = {
  "trade.pay-timeout-close": "父单号",
  "trade.auto-complete": "子单号",
  "aftersale.timeout": "售后单号",
  "fulfillment.ship-overdue": "发货单号",
  "fulfillment.delay-consent": "发货单号",
};
const OUTCOME: Record<string, string> = {
  EXECUTED: "已执行",
  NOT_DUE: "未到期或暂停中，没有动作",
  ALREADY_DONE: "已处理过",
  NOT_FOUND: "单号不存在",
};

/** 按单号重放超时处理（变更 iteration-5 #533）：与任务同一逐单方法、读时判定，未到期不会提前执行；理由必填，记审计。 */
function ReplayTab() {
  const { message } = App.useApp();
  const [form] = Form.useForm<{ job: string; bizNo: string; reason: string }>();
  const list = useQuery({ queryKey: ["system-jobs"], queryFn: jobApi.list });
  const replayable = (list.data ?? []).filter((j) => j.replayable);
  const job = Form.useWatch("job", form);
  const replay = async (v: { job: string; bizNo: string; reason: string }) => {
    try {
      const r = await jobApi.replay(v.job, v.bizNo.trim(), v.reason.trim());
      const outcome = r.outcome ?? "";
      if (outcome === "EXECUTED") message.success(OUTCOME[outcome]);
      else message.info(OUTCOME[outcome] ?? outcome);
    } catch (e) {
      message.error(errorMessage(e, "重放失败"));
    }
  };
  return (
    <Form form={form} layout="vertical" onFinish={replay} style={{ maxWidth: 520 }}>
      <Form.Item label="任务" name="job" rules={[{ required: true, message: "请选择任务" }]}>
        <Select
          aria-label="重放任务"
          options={replayable.map((j) => ({ value: j.job!, label: `${j.job}（${REPLAY_NO[j.job!] ?? "单号"}）` }))}
        />
      </Form.Item>
      <Form.Item label={REPLAY_NO[job] ?? "单号"} name="bizNo" rules={[{ required: true, message: "请填写单号" }]}>
        <Input maxLength={64} />
      </Form.Item>
      <Form.Item label="原因" name="reason" rules={[{ required: true, message: "请填写原因" }]}>
        <Input.TextArea rows={2} maxLength={255} />
      </Form.Item>
      <Button type="primary" htmlType="submit">
        重放超时处理
      </Button>
      <Typography.Paragraph type="secondary" style={{ marginTop: 12 }}>
        幂等：重复提交不会重复执行。售后单详情页的“重放超时”是强制重放，这里不是。
      </Typography.Paragraph>
    </Form>
  );
}

/** 系统设置 / 定时任务（管理后台 #16，变更 iteration-5 #240–#242）：大盘、手动执行、运行记录、按单号重放。 */
export function JobsPage() {
  return (
    <Card title="定时任务">
      <Tabs
        items={[
          { key: "jobs", label: "任务大盘", children: <JobsTab /> },
          { key: "runs", label: "运行记录", children: <RunsTab /> },
          { key: "replay", label: "按单号重放", children: <ReplayTab /> },
        ]}
      />
    </Card>
  );
}
