import { useQuery, useQueryClient } from "@tanstack/react-query";
import { errorMessage } from "@yuanyuan/api-client";
import { Alert, App, Card, Col, Form, Input, Modal, Radio, Row, Segmented, Space, Statistic, Table, Tabs, Tag, Typography } from "antd";
import { Button } from "../../ui/async";
import { useState } from "react";
import { useStaffSession } from "../../session";
import { DIFF_STATUS, DIFF_TYPE, money, paymentOpsApi, time, type ReconcileBatch, type ReconcileDiff } from "./paymentOpsApi";
import { t } from "../../i18n";

/** 对账流水类型（ReconcileService.flowTypeOf） */
const FLOW_TYPE: Record<string, string> = {
  COLLECT: t("收款"),
  REFUND: t("退款"),
  DISPUTE: t("拒付"),
  PAYOUT: t("结算打款"),
  ADJUSTMENT: t("调整"),
};

const PROVIDER: Record<string, string> = { stripe: "Stripe", paypal: "PayPal", STRIPE: "Stripe", PAYPAL: "PayPal" };
/** 对账批次状态（channel_reconcile_batch.status）。 */
const BATCH_STATUS: Record<string, { label: string; color: string }> = {
  FETCHING: { label: t("拉取中"), color: "processing" },
  FETCHED: { label: t("已拉取"), color: "blue" },
  RECONCILED: { label: t("已对账"), color: "green" },
  FAILED: { label: t("失败"), color: "red" },
};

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
  const diffs = useQuery({ meta: { silentError: true },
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
      message.success(t("对账完成：{{lineCount}} 笔，新差异 {{diffCount}}，自动补单 {{autoCount}}", { lineCount: b.lineCount, diffCount: b.diffCount, autoCount: b.autoCount }));
      await refresh();
    } catch (e) {
      message.error(errorMessage(e, t("对账失败")));
    } finally {
      setRunning(false);
    }
  };
  const review = async (d: ReconcileDiff, approved: boolean) => {
    try {
      await paymentOpsApi.reviewDiff(d.id ?? "", approved);
      message.success(approved ? t("已复核通过") : t("已驳回"));
      await refresh();
    } catch (e) {
      message.error(errorMessage(e, t("操作失败")));
    }
  };
  return (
    <Space direction="vertical" size={16} style={{ width: "100%" }}>
      <Card
        title={t("渠道对账")}
        extra={
          canManage && (
            <Space>
              <Segmented
                aria-label={t("对账渠道")}
                value={provider}
                onChange={(v) => setProvider(v as "stripe" | "paypal")}
                options={[
                  { label: "Stripe", value: "stripe" },
                  { label: "PayPal", value: "paypal" },
                ]}
              />
              <Input type="date" aria-label={t("对账日（UTC）")} value={day} onChange={(e) => e.target.value && setDay(e.target.value)} style={{ width: 160 }} />
              <Button type="primary" loading={running} onClick={run}>
                {t("手动对账")}</Button>
            </Space>
          )
        }
      >
        <Row gutter={16}>
          <Col span={6}>
            <Statistic title={t("待处理")} value={counts.data?.open ?? 0} valueStyle={counts.data?.open ? { color: "#cf1322" } : undefined} />
          </Col>
          <Col span={6}>
            <Statistic title={t("待复核")} value={counts.data?.resolving ?? 0} />
          </Col>
          <Col span={6}>
            <Statistic title={t("待次日复核")} value={counts.data?.pendingNextDay ?? 0} />
          </Col>
        </Row>
      </Card>
      <Card size="small">
        <Tabs
          items={[
            {
              key: "diffs",
              label: t("差异"),
              children: (
                <Space direction="vertical" size={16} style={{ width: "100%" }}>
                  <Segmented
                    aria-label={t("差异状态")}
                    value={status}
                    onChange={(v) => {
                      setPage(1);
                      setStatus(String(v));
                    }}
                    options={[
                      { value: "OPEN", label: t("待处理") },
                      { value: "RESOLVING", label: t("待复核") },
                      { value: "PENDING_NEXT_DAY", label: t("待次日复核") },
                      { value: "ALL", label: t("全部") },
                    ]}
                  />
                  {diffs.isError && <Alert type="error" showIcon message={errorMessage(diffs.error, t("加载失败"))} />}
                  <Table<ReconcileDiff>
                    rowKey="id"
                    loading={diffs.isPending}
                    dataSource={diffs.data?.items}
                    size="middle"
                    sticky={{ offsetHeader: 56 }}
                    scroll={{ x: 1400, y: "calc(100vh - 530px)" }}
                    pagination={{ current: page, pageSize: 20, total: diffs.data?.total, onChange: setPage, showTotal: (n) => t("共 {{n}} 条", { n }) }}
                    columns={[
                      { title: t("对账日"), dataIndex: "day" },
                      { title: t("差异"), dataIndex: "diffType", render: (v: string) => DIFF_TYPE[v] ?? v },
                      { title: t("流水类型"), dataIndex: "flowType", width: 110, render: (v: string) => FLOW_TYPE[v] ?? v },
                      { title: t("渠道单号"), dataIndex: "channelRef", width: 220 },
                      { title: t("渠道金额"), dataIndex: "channelAmount", render: money },
                      { title: t("我方金额"), dataIndex: "localAmount", render: money },
                      {
                        title: t("状态"),
                        dataIndex: "status",
                        render: (v: string) => <Tag color={DIFF_STATUS[v]?.color}>{DIFF_STATUS[v]?.label ?? v}</Tag>,
                      },
                      { title: t("处理时限"), dataIndex: "dueAt", width: 180, render: time },
                      {
                        title: t("处置"),
                        fixed: "right",
                        width: 220,
                        render: (_, d) => {
                          if (!canManage) return d.resolution ?? "";
                          if (d.status === "OPEN") {
                            return (
                              <Button type="link" size="small" onClick={() => setResolving(d)}>
                                {t("处置")}</Button>
                            );
                          }
                          if (d.status === "RESOLVING") {
                            return (
                              <Space size={4} direction="vertical">
                                <Typography.Text type="secondary">
                                  {d.proposedStatus === "IGNORED" ? t("提议忽略") : t("提议已处理")}：{d.resolution}
                                </Typography.Text>
                                <Space size={4}>
                                  <Button size="small" type="primary" onClick={() => review(d, true)}>
                                    {t("复核通过")}</Button>
                                  <Button size="small" danger onClick={() => review(d, false)}>
                                    {t("驳回")}</Button>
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
              ),
            },
            {
              key: "batches",
              label: t("对账批次"),
              forceRender: true,
              children: (
                <Table<ReconcileBatch>
                  size="small"
                  rowKey={(b) => `${b.provider}-${b.day}`}
                  loading={batches.isPending}
                  dataSource={batches.data?.items}
                  pagination={false}
                  sticky={{ offsetHeader: 56 }}
                  scroll={{ y: "calc(100vh - 404px)" }}
                  columns={[
                    { title: t("对账日（UTC）"), dataIndex: "day" },
                    { title: t("渠道"), dataIndex: "provider", render: (v?: string) => PROVIDER[v ?? ""] ?? v },
                    { title: t("状态"), dataIndex: "status", render: (v?: string) => <Tag color={BATCH_STATUS[v ?? ""]?.color}>{BATCH_STATUS[v ?? ""]?.label ?? v}</Tag> },
                    { title: t("明细"), dataIndex: "lineCount" },
                    { title: t("新差异"), dataIndex: "diffCount" },
                    { title: t("自动补单"), dataIndex: "autoCount" },
                    { title: t("完成时间"), dataIndex: "reconciledAt", render: time },
                  ]}
                />
              ),
            },
          ]}
        />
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
      message.success(t("已提交，等待另一人复核"));
      await onDone();
    } catch (e) {
      message.error(errorMessage(e, t("提交失败")));
    } finally {
      setSaving(false);
    }
  };
  return (
    <Modal open title={t("处置差异：{{value}}", { value: diff.channelRef ?? diff.flowNo ?? diff.id })} okText={t("提交复核")} confirmLoading={saving} onOk={submit} onCancel={onClose}>
      <Form form={form} layout="vertical" initialValues={{ ignore: false }}>
        <Form.Item name="ignore" label={t("结论")}>
          <Radio.Group
            options={[
              { value: false, label: t("已处理（已在渠道后台或线下核实并处理）") },
              { value: true, label: t("忽略（如渠道侧调整、测试数据）") },
            ]}
          />
        </Form.Item>
        <Form.Item name="resolution" label={t("处置说明")} rules={[{ required: true, whitespace: true, message: t("请填写处置说明") }]}>
          <Input.TextArea aria-label={t("处置说明")} maxLength={1000} rows={3} />
        </Form.Item>
      </Form>
    </Modal>
  );
}
