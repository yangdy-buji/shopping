import { useQuery, useQueryClient } from "@tanstack/react-query";
import { ApiError } from "@yuanyuan/api-client";
import { App, Button, Card, Descriptions, Drawer, Form, Input, Popconfirm, Select, Space, Table, Tag, Typography } from "antd";
import { useState } from "react";
import { useSearchParams } from "react-router";
import {
  DISPUTE_STATUS,
  EVIDENCE_LABELS,
  UNAVAILABLE_LABELS,
  disputeApi,
  type DisputeFilter,
  type DisputeRow,
} from "./disputeApi";

type Money = { amount?: string; currency?: string } | undefined;
const money = (m: Money) => (m?.amount ? `$${m.amount}` : "—");
const time = (v?: string) => (v ? new Date(v).toLocaleString("zh-CN") : "—");
const errorText = (e: unknown, fallback: string) => (e instanceof ApiError ? e.message : fallback);

/**
 * 支付与退款 · 拒付（管理后台 #12；payment:dispute）：按举证截止跟进拒付；详情查看支付侧事实与证据提交记录，编辑证据草稿并提交给渠道
 * （提交后不可再改）；接受拒付须双人复核：一人发起、另一人复核（payment:dispute:accept，后端校验复核人 ≠ 发起人）。
 * 状态只随渠道事件推进（胜诉 / 败诉以 charge.dispute.closed 为准），页面不手工改结果。
 * “生成证据草稿”由后端汇总订单与行、收货信息、物流轨迹与签收证明、客服工单摘要与退款政策（默认只补空字段，可选覆盖），运营核对后再提交。
 */
export function DisputesPage() {
  const [params] = useSearchParams();
  const [filter, setFilter] = useState<DisputeFilter>({ keyword: params.get("keyword") ?? undefined });
  const [page, setPage] = useState(1);
  const [open, setOpen] = useState<string>();
  const list = useQuery({ queryKey: ["disputes", filter, page], queryFn: () => disputeApi.list(filter, page) });
  return (
    <Card title="拒付">
      <Form
        layout="inline"
        style={{ marginBottom: 16 }}
        initialValues={filter}
        onFinish={(v: DisputeFilter) => {
          setPage(1);
          setFilter({ status: v.status, keyword: v.keyword?.trim() || undefined });
        }}
      >
        <Form.Item name="status" label="状态">
          <Select
            allowClear
            aria-label="状态"
            style={{ width: 150 }}
            options={Object.entries(DISPUTE_STATUS).map(([value, s]) => ({ value, label: s.label }))}
          />
        </Form.Item>
        <Form.Item name="keyword" label="单号">
          <Input allowClear aria-label="单号" placeholder="拒付号 / 支付单号 / 父单号" />
        </Form.Item>
        <Button type="primary" htmlType="submit">
          查询
        </Button>
      </Form>
      <Table<DisputeRow>
        rowKey="disputeNo"
        loading={list.isPending}
        dataSource={list.data?.items}
        pagination={{ current: page, pageSize: 20, total: list.data?.total, onChange: setPage }}
        columns={[
          {
            title: "拒付号",
            dataIndex: "disputeNo",
            render: (v: string) => (
              <Button type="link" onClick={() => setOpen(v)}>
                {v}
              </Button>
            ),
          },
          { title: "父单号", dataIndex: "parentOrderNo" },
          { title: "金额", dataIndex: "amount", render: money },
          { title: "原因", dataIndex: "reason" },
          {
            title: "状态",
            dataIndex: "status",
            render: (v: string, r) => (
              <Space size={4}>
                <Tag color={DISPUTE_STATUS[v]?.color}>{DISPUTE_STATUS[v]?.label ?? v}</Tag>
                {r.acceptPending && <Tag color="purple">接受待复核</Tag>}
              </Space>
            ),
          },
          { title: "举证截止", dataIndex: "evidenceDueBy", render: time },
          { title: "证据", render: (_, r) => (r.evidenceSubmittedAt ? "已提交" : r.evidenceDraftReady ? "草稿" : "—") },
          { title: "开立时间", dataIndex: "openedAt", render: time },
        ]}
      />
      {open && <DisputeDrawer disputeNo={open} onClose={() => setOpen(undefined)} />}
    </Card>
  );
}

function DisputeDrawer({ disputeNo, onClose }: { disputeNo: string; onClose: () => void }) {
  const qc = useQueryClient();
  const { message } = App.useApp();
  const [form] = Form.useForm<Record<string, string>>();
  const detail = useQuery({ queryKey: ["dispute", disputeNo], queryFn: () => disputeApi.detail(disputeNo) });
  const fields = useQuery({ queryKey: ["dispute-fields"], queryFn: disputeApi.fields });
  const d = detail.data?.dispute;
  const closed = !!d && ["WON", "LOST", "ACCEPTED", "INQUIRY_CLOSED"].includes(d.status ?? "");
  const locked = closed || !!d?.evidenceSubmittedAt;
  const refresh = async () => {
    await qc.invalidateQueries({ queryKey: ["dispute", disputeNo] });
    await qc.invalidateQueries({ queryKey: ["disputes"] });
  };
  const run = async (fn: () => Promise<unknown>, ok: string) => {
    try {
      await fn();
      message.success(ok);
      await refresh();
    } catch (e) {
      message.error(errorText(e, "操作失败"));
    }
  };
  const assemble = async (overwrite: boolean) => {
    try {
      const r = await disputeApi.assembleEvidence(disputeNo, overwrite);
      const filled = (r.filledFields ?? []).map((f) => EVIDENCE_LABELS[f] ?? f);
      const missing = (r.unavailable ?? []).map((u) => UNAVAILABLE_LABELS[u] ?? u);
      message.success(
        `已填入 ${filled.length} 项${filled.length ? `：${filled.join("、")}` : ""}${missing.length ? `；需人工补充：${missing.join("、")}` : ""}`,
      );
      await refresh();
    } catch (e) {
      message.error(errorText(e, "生成失败"));
    }
  };
  const draft = () =>
    Object.fromEntries(Object.entries(form.getFieldsValue()).filter(([, v]) => typeof v === "string" && v.trim() !== ""));
  return (
    <Drawer open width={720} title={`拒付 ${disputeNo}`} onClose={onClose}>
      {d && (
        <Space direction="vertical" size="large" style={{ width: "100%" }}>
          <Descriptions column={2} size="small" bordered>
            <Descriptions.Item label="状态">
              <Tag color={DISPUTE_STATUS[d.status ?? ""]?.color}>{DISPUTE_STATUS[d.status ?? ""]?.label ?? d.status}</Tag>
            </Descriptions.Item>
            <Descriptions.Item label="渠道状态">{d.channelStatus ?? "—"}</Descriptions.Item>
            <Descriptions.Item label="金额">{money(d.amount)}</Descriptions.Item>
            <Descriptions.Item label="原因">{d.reason ?? "—"}</Descriptions.Item>
            <Descriptions.Item label="举证截止">{time(d.evidenceDueBy)}</Descriptions.Item>
            <Descriptions.Item label="证据提交">{time(d.evidenceSubmittedAt)}</Descriptions.Item>
            {Object.entries(detail.data?.paymentFacts ?? {}).map(([k, v]) => (
              <Descriptions.Item key={k} label={k}>
                {v ?? "—"}
              </Descriptions.Item>
            ))}
          </Descriptions>

          <Card size="small" title="证据草稿" extra={locked ? <Typography.Text type="secondary">已锁定</Typography.Text> : null}>
            <Form
              form={form}
              layout="vertical"
              disabled={locked}
              key={JSON.stringify(detail.data?.evidenceDraft ?? {})}
              initialValues={detail.data?.evidenceDraft ?? {}}
            >
              {(fields.data ?? []).map((f) => (
                <Form.Item key={f} name={f} label={EVIDENCE_LABELS[f] ?? f}>
                  <Input.TextArea aria-label={EVIDENCE_LABELS[f] ?? f} autoSize={{ minRows: 1, maxRows: 6 }} />
                </Form.Item>
              ))}
            </Form>
            <Space wrap>
              <Button disabled={locked} onClick={() => assemble(false)}>
                生成证据草稿
              </Button>
              <Popconfirm
                title="用汇总结果覆盖已填写的同名字段？"
                disabled={locked}
                onConfirm={() => assemble(true)}
              >
                <Button disabled={locked}>重新生成（覆盖）</Button>
              </Popconfirm>
              <Button disabled={locked} onClick={() => run(() => disputeApi.saveEvidence(disputeNo, draft()), "草稿已保存")}>
                保存草稿
              </Button>
              <Popconfirm
                title="提交后不可修改，确认提交给发卡行？"
                disabled={locked || !d.evidenceDraftReady}
                onConfirm={() => run(() => disputeApi.submitEvidence(disputeNo), "证据已提交")}
              >
                <Button type="primary" disabled={locked || !d.evidenceDraftReady}>
                  提交证据
                </Button>
              </Popconfirm>
            </Space>
          </Card>

          <Card size="small" title="接受拒付（双人复核）">
            {d.acceptPending ? (
              <Space>
                <Typography.Text>发起人 {detail.data?.acceptedBy}，待另一人复核</Typography.Text>
                <Button type="primary" danger onClick={() => run(() => disputeApi.reviewAccept(disputeNo, true), "已复核接受")}>
                  复核通过
                </Button>
                <Button onClick={() => run(() => disputeApi.reviewAccept(disputeNo, false), "已撤回")}>驳回</Button>
              </Space>
            ) : (
              <Popconfirm
                title="接受拒付即放弃抗辩，须另一人复核。确认发起？"
                disabled={locked}
                onConfirm={() => run(() => disputeApi.requestAccept(disputeNo), "已发起，等待复核")}
              >
                <Button danger disabled={locked}>
                  发起接受
                </Button>
              </Popconfirm>
            )}
          </Card>

          <Table
            size="small"
            rowKey="submissionNo"
            title={() => "证据提交记录"}
            pagination={false}
            dataSource={detail.data?.submissions}
            columns={[
              { title: "提交号", dataIndex: "submissionNo" },
              { title: "结果", dataIndex: "status", render: (v: string) => <Tag color={v === "SENT" ? "green" : "red"}>{v}</Tag> },
              { title: "字段", dataIndex: "fieldNames", render: (v: string[]) => (v ?? []).join(", ") },
              { title: "操作人", dataIndex: "operatorId" },
              { title: "时间", dataIndex: "createdAt", render: time },
            ]}
          />
        </Space>
      )}
    </Drawer>
  );
}
