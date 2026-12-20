import { useQuery, useQueryClient } from "@tanstack/react-query";
import { errorMessage } from "@yuanyuan/api-client";
import { Alert, App, Button, Card, Form, Input, Modal, Select, Space, Switch, Table, Tabs, Tag, Typography } from "antd";
import { useMemo, useState } from "react";
import { codeText } from "../../dict";
import { EventDeadLettersTab } from "./EventDeadLettersTab";
import { jobApi, type JobRunItem, type JobStatusItem } from "./opsApi";
import { t as tr } from "../../i18n";
import { useStaffNames } from "./useStaffNames";
import { formatSiteTime } from "../../siteTime";

const time = (v?: string | null) => (v ? formatSiteTime(v) : "—");
/** 大盘里的时间只显示月日与时分秒（列更窄，一屏放下全部列），完整时间放悬浮提示。 */
const shortTime = (v?: string | null) => {
  if (!v) return "—";
  const d = new Date(v);
  const pad = (n: number) => String(n).padStart(2, "0");
  return (
    <span title={formatSiteTime(d)} style={{ whiteSpace: "nowrap" }}>
      {`${pad(d.getMonth() + 1)}/${pad(d.getDate())} ${pad(d.getHours())}:${pad(d.getMinutes())}:${pad(d.getSeconds())}`}
    </span>
  );
};
const duration = (ms?: number | null) => (ms == null ? "—" : ms < 1000 ? `${ms} ms` : `${(ms / 1000).toFixed(1)} s`);

function overdueText(s: number) {
  if (s < 60) return tr("{{s}} 秒", { s });
  if (s < 3600) return tr("{{value}} 分钟", { value: Math.floor(s / 60) });
  if (s < 86400) return tr("{{value}} 小时", { value: (s / 3600).toFixed(1) });
  return tr("{{value}} 天", { value: (s / 86400).toFixed(1) });
}

const RUN_STATUS: Record<string, { label: string; color: string }> = {
  PENDING: { label: tr("排队中"), color: "default" },
  RUNNING: { label: tr("执行中"), color: "processing" },
  SUCCEEDED: { label: tr("成功"), color: "green" },
  FAILED: { label: tr("失败"), color: "red" },
  SKIPPED: { label: tr("跳过（任务正在运行）"), color: "orange" },
  EXPIRED: { label: tr("已过期（无 worker 认领）"), color: "orange" },
};

/** 运行记录的错误：原因码（ManualJobRunner、JobRunMapper 写入）显示“说明（原码）”，异常类名原样显示（变更 iteration-5 #758）。 */
export const RUN_ERROR: Record<string, string> = {
  NOT_CLAIMED: tr("无 worker 认领"),
  WORKER_LOST: tr("worker 中断"),
  JOB_NOT_ON_THIS_WORKER: tr("该 worker 上没有这个任务"),
  LOCK_HELD: tr("任务正在别处运行"),
};

/** 需要关注：超期、连续失败或上次失败。大盘默认把这些排在前面。 */
const abnormal = (r: JobStatusItem) => !!r.overdue || (r.consecutiveFailures ?? 0) > 0 || r.lastResult === "FAILED";

/** 表格在一屏内滚动：顶栏、页头、页签、工具栏与分页约占 410px。 */
const TABLE_Y = "calc(100vh - 410px)";
const showTotal = (n: number) => tr("共 {{n}} 条", { n });

function JobsTab() {
  const { message } = App.useApp();
  const qc = useQueryClient();
  const [running, setRunning] = useState<JobStatusItem>();
  const list = useQuery({ queryKey: ["system-jobs"], queryFn: jobApi.list, refetchInterval: 30_000 });
  const [keyword, setKeyword] = useState("");
  const [onlyAbnormal, setOnlyAbnormal] = useState(false);
  const abnormalCount = (list.data ?? []).filter(abnormal).length;
  const rows = useMemo(() => {
    const k = keyword.trim().toLowerCase();
    return (list.data ?? [])
      .filter((r) => (!k || r.job?.toLowerCase().includes(k)) && (!onlyAbnormal || abnormal(r)))
      .sort((a, b) => Number(abnormal(b)) - Number(abnormal(a)));
  }, [list.data, keyword, onlyAbnormal]);

  const run = async (v: { reason?: string }) => {
    try {
      await jobApi.run(running!.job!, v.reason);
      message.success(tr("已登记，worker 10 秒内开始执行；结果见“运行记录”"));
      setRunning(undefined);
      qc.invalidateQueries({ queryKey: ["system-job-runs"] });
    } catch (e) {
      message.error(errorMessage(e, tr("操作失败")));
    }
  };

  return (
    <>
      <Space wrap size={16} style={{ marginBottom: 12 }}>
        <Input.Search allowClear placeholder={tr("按任务名搜索")} aria-label={tr("按任务名搜索")} style={{ width: 260 }} onChange={(e) => setKeyword(e.target.value)} />
        <Space size={8}>
          <Switch size="small" checked={onlyAbnormal} onChange={setOnlyAbnormal} aria-label={tr("只看异常")} />
          <span>{tr("只看异常")}</span>
        </Space>
        <Typography.Text type="secondary">
          {tr("共 {{total}} 个任务，异常 {{abnormal}} 个（超期或失败的排在前面）", { total: list.data?.length ?? 0, abnormal: abnormalCount })}
        </Typography.Text>
      </Space>
      <Table<JobStatusItem>
        rowKey="job"
        size="middle"
        sticky={{ offsetHeader: 56 }}
        scroll={{ x: 1100, y: TABLE_Y }}
        loading={list.isPending}
        dataSource={rows}
        pagination={{ defaultPageSize: 20, showSizeChanger: true, showTotal }}
        columns={[
          {
            title: tr("任务"),
            dataIndex: "job",
            width: 240,
            fixed: "left",
            render: (job: string, r) => (
              <Space size={4} wrap>
                <code>{job}</code>
                {r.overdue && <Tag color="red">{tr("超期")}</Tag>}
                {(r.consecutiveFailures ?? 0) > 0 && <Tag color="orange">{tr("连续失败")}{" "}{r.consecutiveFailures}</Tag>}
              </Space>
            ),
          },
          {
            title: tr("调度"),
            dataIndex: "schedule",
            width: 110,
            render: (s: string) => (
              <Typography.Text type="secondary" ellipsis={{ tooltip: s }} style={{ maxWidth: 94 }}>
                {s}
              </Typography.Text>
            ),
          },
          { title: tr("上次开始"), dataIndex: "lastStartedAt", width: 130, render: shortTime },
          {
            title: tr("结果 / 耗时"),
            dataIndex: "lastResult",
            width: 120,
            render: (v: string | undefined, r) =>
              v ? (
                <Space size={4} style={{ whiteSpace: "nowrap" }}>
                  <Tag color={v === "FAILED" ? "red" : "green"} title={r.lastError}>{v === "FAILED" ? tr("失败") : tr("成功")}</Tag>
                  <Typography.Text type="secondary">{duration(r.lastDurationMs)}</Typography.Text>
                </Space>
              ) : (
                tr("未运行")
              ),
          },
          { title: tr("最近成功"), dataIndex: "lastSuccessAt", width: 130, render: shortTime },
          {
            // 今日成功 / 失败、处理条数、最长耗时并成一列（UX 第二轮：全部列在 1440 宽一屏放下，不被固定列盖住）
            title: tr("今日"),
            width: 170,
            onHeaderCell: () => ({ title: tr("第一行：成功 / 失败次数；第二行：处理条数与最长耗时") }),
            render: (_, r) => (
              <Space direction="vertical" size={0}>
                <span style={{ whiteSpace: "nowrap" }}>
                  <Typography.Text type="secondary">{tr("成功 / 失败")}{" "}</Typography.Text>
                  <span>{`${r.successToday ?? 0} / ${r.failureToday ?? 0}`}</span>
                </span>
                <span style={{ fontSize: 12, whiteSpace: "nowrap" }}>
                  {r.processedToday == null ? (
                    <Typography.Text type="secondary" title={tr("任务没有上报处理条数")}>{tr("未上报")}</Typography.Text>
                  ) : (
                    <span title={tr("最近一轮 {{value}}", { value: r.lastProcessed ?? 0 })}>
                      {tr("处理 {{n}}", { n: r.processedToday })}
                      {(r.itemsFailedToday ?? 0) > 0 && <Tag color="orange" style={{ marginLeft: 4 }}>{tr("失败")}{" "}{r.itemsFailedToday}</Tag>}
                    </span>
                  )}
                  {r.maxDurationTodayMs != null && (
                    <Typography.Text type="secondary">{" · "}{tr("最长 {{value}}", { value: duration(r.maxDurationTodayMs) })}</Typography.Text>
                  )}
                </span>
              </Space>
            ),
          },
          {
            title: tr("最大超期"),
            dataIndex: "maxOverdueSeconds",
            width: 100,
            render: (s?: number | null) =>
              s == null ? <Typography.Text type="secondary" title={tr("没有截止字段")}>—</Typography.Text> : s === 0 ? tr("无积压") : <Tag color={s > 3600 ? "red" : "orange"}>{overdueText(s)}</Tag>,
          },
          {
            title: tr("操作"),
            width: 100,
            fixed: "right",
            render: (_, r) =>
              r.manualAllowed ? (
                <Button type="link" size="small" onClick={() => setRunning(r)} aria-label={tr("手动执行 {{job}}", { job: r.job })}>
                  {tr("手动执行")}</Button>
              ) : (
                <Typography.Text type="secondary" title={tr("不可逆或运维类任务，只按日历执行")}>
                  {tr("不可手动")}</Typography.Text>
              ),
          },
        ]}
      />
      <Modal title={tr("手动执行 {{value}}", { value: running?.job ?? "" })} open={!!running} onCancel={() => setRunning(undefined)} footer={null} destroyOnHidden>
        <Alert
          type="info"
          showIcon
          style={{ marginBottom: 16 }}
          message={tr("与定时调度用同一把锁、同一入口；任务正在运行时记为“跳过”。操作记审计。")}
        />
        <Form layout="vertical" onFinish={run}>
          <Form.Item label={tr("原因")} name="reason" rules={[{ required: true, message: tr("请填写原因") }]}>
            <Input.TextArea rows={2} maxLength={255} />
          </Form.Item>
          <Button type="primary" htmlType="submit">
            {tr("确认执行")}</Button>
        </Form>
      </Modal>
    </>
  );
}

function RunsTab() {
  const staffName = useStaffNames();
  const [page, setPage] = useState(1);
  const [job, setJob] = useState<string>();
  const runs = useQuery({ queryKey: ["system-job-runs", job, page], queryFn: () => jobApi.runs(job, page), refetchInterval: 10_000 });
  return (
    <>
      <Input.Search
        placeholder={tr("按任务名筛选")}
        allowClear
        aria-label={tr("按任务名筛选")}
        style={{ width: 320, marginBottom: 12 }}
        onSearch={(v) => {
          setPage(1);
          setJob(v || undefined);
        }}
      />
      <Table<JobRunItem>
        rowKey="id"
        size="middle"
        sticky={{ offsetHeader: 56 }}
        scroll={{ x: 1085, y: TABLE_Y }}
        loading={runs.isPending}
        dataSource={runs.data?.items}
        pagination={{ current: page, pageSize: 20, total: runs.data?.total, onChange: setPage, showSizeChanger: false, showTotal }}
        columns={[
          { title: tr("时间"), dataIndex: "requestedAt", width: 165, render: (v?: string | null) => <span style={{ whiteSpace: "nowrap" }}>{time(v)}</span> },
          { title: tr("任务"), dataIndex: "job", width: 250, ellipsis: true, render: (j: string) => <code>{j}</code> },
          { title: tr("来源"), dataIndex: "triggerType", width: 80, render: (t: string) => (t === "MANUAL" ? tr("手动") : tr("调度失败")) },
          {
            title: tr("状态"),
            dataIndex: "status",
            width: 150,
            render: (s: string) => <Tag color={RUN_STATUS[s]?.color}>{RUN_STATUS[s]?.label ?? s}</Tag>,
          },
          { title: tr("操作人"), dataIndex: "requestedBy", width: 120, ellipsis: true, render: (v?: string) => staffName(v) },
          { title: tr("原因"), dataIndex: "reason", ellipsis: true, minWidth: 120 },
          { title: tr("耗时"), dataIndex: "durationMs", width: 80, render: duration },
          { title: tr("错误"), dataIndex: "error", ellipsis: true, minWidth: 150, render: (v?: string) => codeText(RUN_ERROR, v) },
        ]}
      />
    </>
  );
}

const REPLAY_NO: Record<string, string> = {
  "trade.pay-timeout-close": tr("父单号"),
  "trade.auto-complete": tr("子单号"),
  "aftersale.timeout": tr("售后单号"),
  "fulfillment.ship-overdue": tr("发货单号"),
  "fulfillment.delay-consent": tr("发货单号"),
};
const OUTCOME: Record<string, string> = {
  EXECUTED: tr("已执行"),
  NOT_DUE: tr("未到期或暂停中，没有动作"),
  ALREADY_DONE: tr("已处理过"),
  NOT_FOUND: tr("单号不存在"),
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
      message.error(errorMessage(e, tr("重放失败")));
    }
  };
  return (
    <Form form={form} layout="vertical" onFinish={replay} style={{ maxWidth: 520 }}>
      <Form.Item label={tr("任务")} name="job" rules={[{ required: true, message: tr("请选择任务") }]}>
        <Select
          aria-label={tr("重放任务")}
          options={replayable.map((j) => ({ value: j.job!, label: `${j.job}（${REPLAY_NO[j.job!] ?? tr("单号")}）` }))}
        />
      </Form.Item>
      <Form.Item label={REPLAY_NO[job] ?? tr("单号")} name="bizNo" rules={[{ required: true, message: tr("请填写单号") }]}>
        <Input maxLength={64} />
      </Form.Item>
      <Form.Item label={tr("原因")} name="reason" rules={[{ required: true, message: tr("请填写原因") }]}>
        <Input.TextArea rows={2} maxLength={255} />
      </Form.Item>
      <Button type="primary" htmlType="submit">
        {tr("重放超时处理")}</Button>
      <Typography.Paragraph type="secondary" style={{ marginTop: 12 }}>
        {tr("幂等：重复提交不会重复执行。售后单详情页的“重放超时”是强制重放，这里不是。")}</Typography.Paragraph>
    </Form>
  );
}

/** 系统设置 / 定时任务（管理后台 #16，变更 iteration-5 #240–#242）：大盘、手动执行、运行记录、按单号重放、事件死信（#822）。 */
export function JobsPage() {
  return (
    <Card title={tr("定时任务")}>
      <Tabs
        items={[
          { key: "jobs", label: tr("任务大盘"), children: <JobsTab /> },
          { key: "runs", label: tr("运行记录"), children: <RunsTab /> },
          { key: "replay", label: tr("按单号重放"), children: <ReplayTab /> },
          { key: "dead-letters", label: tr("事件死信"), children: <EventDeadLettersTab /> },
        ]}
      />
    </Card>
  );
}
