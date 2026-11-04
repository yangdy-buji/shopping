import { useQuery, useQueryClient } from "@tanstack/react-query";
import { errorMessage } from "@yuanyuan/api-client";
import { Alert, App, Button, Card, Form, Input, Modal, Radio, Segmented, Space, Statistic, Table, Tag, Typography } from "antd";
import { useState } from "react";
import { useStaffSession } from "../../session";
import { DIFF_STATUS, DIFF_TYPE, money, paymentOpsApi, time, type ReconcileBatch, type ReconcileDiff } from "./paymentOpsApi";

/** 昨天（UTC 日，渠道报表按 UTC 日切）。 */
export function utcYesterday(now = new Date()): string {
  const d = new Date(Date.UTC(now.getUTCFullYear(), now.getUTCMonth(), now.getUTCDate() - 1));
  return d.toISOString().slice(0, 10);
}

/**
 * 渠道对账（切片 P A18；迭代 5 切片 5E 追加 PayPal Transaction Search，手动对账可选渠道）：每日 UTC 03:00 自动对前一 UTC 日的渠道明细逐笔比对；跨日时点差先“待次日复核”，仍不一致转“待处理”。
 * 查看需 payment:read；手动重跑与差异处置需 payment:reconcile，处置须另一人复核（后端校验复核人 ≠ 发起人）。
 */
export function ReconcilePage() {
  const qc = useQueryClient();
  const { message } = App.useApp();
  const session = useStaffSession();
  const perms = new Set(session.data?.permissions ?? []);
  const canManage = perms.has("*") || perms.has("payment:reconcile");
  const [status, setStatus] = useState<string>("OPEN");
  const [page, setPage] = useState(1);
  const [day, setDay] = useState(utcYesterday());
  const [running, setRunning] = useState(false);
  const [provider, setProvider] = useState<"stripe" | "paypal">("stripe");
  const [resolving, setResolving] = useState<ReconcileDiff>();
  const counts = useQuery({ queryKey: ["reconcile-counts"], queryFn: paymentOpsApi.reconcileCounts });
  const batches = useQuery({ queryKey: ["reconcile-batches"], queryFn: () => paymentOpsApi.batches(1) });
  const diffs = useQuery({
    queryKey: ["reconcile-diffs", status, page],
    queryFn: () => paymentOpsApi.diffs({ status: status === "ALL" ? undefined : status, page }),
  });
  const refresh = async () => {
    await qc.invalidateQueries({ queryKey: ["reconcile-counts"] });
    await qc.invalidateQueries({ queryKey: ["reconcile-batches"] });
    await qc.invalidateQueries({ queryKey: ["reconcile-diffs"] });
  };
  const run = async () => {
    setRunning(true);
    try {
      const b = await paymentOpsApi.run(day, provider);
      message.success(`对账完成：${b.lineCount} 笔，新差异 ${b.diffCount}，自动补单 ${b.autoCount}`);
      await refresh();
    } catch (e) {
      message.error(errorMessage(e, "对账失败"));
    } finally {
      setRunning(false);
    }
  };
  const review = async (d: ReconcileDiff, approved: boolean) => {
    try {
      await paymentOpsApi.reviewDiff(d.id ?? "", approved);
      message.success(approved ? "已复核通过" : "已驳回");
      await refresh();
    } catch (e) {
      message.error(errorMessage(e, "操作失败"));
    }
  };
  return (
    <Space direction="vertical" size="large" style={{ width: "100%" }}>
      <Card title="渠道对账">
        <Space size="large" wrap>
          <Statistic title="待处理" value={counts.data?.open ?? 0} />
          <Statistic title="待复核" value={counts.data?.resolving ?? 0} />
          <Statistic title="待次日复核" value={counts.data?.pendingNextDay ?? 0} />
          {canManage && (
            <Space>
              <Segmented
                aria-label="对账渠道"
                value={provider}
                onChange={(v) => setProvider(v as "stripe" | "paypal")}
                options={[
                  { label: "Stripe", value: "stripe" },
                  { label: "PayPal", value: "paypal" },
                ]}
              />
              <Input type="date" aria-label="对账日（UTC）" value={day} onChange={(e) => e.target.value && setDay(e.target.value)} />
              <Button loading={running} onClick={run}>
                手动对账
              </Button>
            </Space>
          )}
        </Space>
        <Table<ReconcileBatch>
          style={{ marginTop: 16 }}
          size="small"
          rowKey={(b) => `${b.provider}-${b.day}`}
          loading={batches.isPending}
          dataSource={batches.data?.items}
          pagination={false}
          columns={[
            { title: "对账日（UTC）", dataIndex: "day" },
            { title: "渠道", dataIndex: "provider" },
            { title: "状态", dataIndex: "status" },
            { title: "明细", dataIndex: "lineCount" },
            { title: "新差异", dataIndex: "diffCount" },
            { title: "自动补单", dataIndex: "autoCount" },
            { title: "完成时间", dataIndex: "reconciledAt", render: time },
          ]}
        />
      </Card>
      <Card title="差异">
        <Space direction="vertical" style={{ width: "100%" }}>
          <Segmented
            aria-label="差异状态"
            value={status}
            onChange={(v) => {
              setPage(1);
              setStatus(String(v));
            }}
            options={[
              { value: "OPEN", label: "待处理" },
              { value: "RESOLVING", label: "待复核" },
              { value: "PENDING_NEXT_DAY", label: "待次日复核" },
              { value: "ALL", label: "全部" },
            ]}
          />
          {diffs.isError && <Alert type="error" showIcon message={errorMessage(diffs.error, "加载失败")} />}
          <Table<ReconcileDiff>
            rowKey="id"
            loading={diffs.isPending}
            dataSource={diffs.data?.items}
            pagination={{ current: page, pageSize: 20, total: diffs.data?.total, onChange: setPage }}
            columns={[
              { title: "对账日", dataIndex: "day" },
              { title: "差异", dataIndex: "diffType", render: (v: string) => DIFF_TYPE[v] ?? v },
              { title: "流水类型", dataIndex: "flowType" },
              { title: "渠道单号", dataIndex: "channelRef" },
              { title: "渠道金额", dataIndex: "channelAmount", render: money },
              { title: "我方金额", dataIndex: "localAmount", render: money },
              {
                title: "状态",
                dataIndex: "status",
                render: (v: string) => <Tag color={DIFF_STATUS[v]?.color}>{DIFF_STATUS[v]?.label ?? v}</Tag>,
              },
              { title: "处理时限", dataIndex: "dueAt", render: time },
              {
                title: "处置",
                render: (_, d) => {
                  if (!canManage) return d.resolution ?? "";
                  if (d.status === "OPEN") {
                    return (
                      <Button size="small" onClick={() => setResolving(d)}>
                        处置
                      </Button>
                    );
                  }
                  if (d.status === "RESOLVING") {
                    return (
                      <Space size={4} direction="vertical">
                        <Typography.Text type="secondary">
                          {d.proposedStatus === "IGNORED" ? "提议忽略" : "提议已处理"}：{d.resolution}
                        </Typography.Text>
                        <Space size={4}>
                          <Button size="small" type="primary" onClick={() => review(d, true)}>
                            复核通过
                          </Button>
                          <Button size="small" danger onClick={() => review(d, false)}>
                            驳回
                          </Button>
                        </Space>
                      </Space>
                    );
                  }
                  return d.resolution ?? d.note ?? "";
                },
              },
            ]}
          />
        </Space>
      </Card>
      {resolving && (
        <ResolveDiffModal
          diff={resolving}
          onClose={() => setResolving(undefined)}
          onDone={async () => {
            setResolving(undefined);
            await refresh();
          }}
        />
      )}
    </Space>
  );
}

function ResolveDiffModal({ diff, onClose, onDone }: { diff: ReconcileDiff; onClose: () => void; onDone: () => Promise<void> }) {
  const { message } = App.useApp();
  const [form] = Form.useForm<{ ignore: boolean; resolution: string }>();
  const [saving, setSaving] = useState(false);
  const submit = async () => {
    let v: { ignore: boolean; resolution: string };
    try {
      v = await form.validateFields();
    } catch {
      return;
    }
    setSaving(true);
    try {
      await paymentOpsApi.resolveDiff(diff.id ?? "", v.ignore, v.resolution.trim());
      message.success("已提交，等待另一人复核");
      await onDone();
    } catch (e) {
      message.error(errorMessage(e, "提交失败"));
    } finally {
      setSaving(false);
    }
  };
  return (
    <Modal open title={`处置差异：${diff.channelRef ?? diff.flowNo ?? diff.id}`} okText="提交复核" confirmLoading={saving} onOk={submit} onCancel={onClose}>
      <Form form={form} layout="vertical" initialValues={{ ignore: false }}>
        <Form.Item name="ignore" label="结论">
          <Radio.Group
            options={[
              { value: false, label: "已处理（已在渠道后台或线下核实并处理）" },
              { value: true, label: "忽略（如渠道侧调整、测试数据）" },
            ]}
          />
        </Form.Item>
        <Form.Item name="resolution" label="处置说明" rules={[{ required: true, whitespace: true, message: "请填写处置说明" }]}>
          <Input.TextArea aria-label="处置说明" maxLength={1000} rows={3} />
        </Form.Item>
      </Form>
    </Modal>
  );
}
