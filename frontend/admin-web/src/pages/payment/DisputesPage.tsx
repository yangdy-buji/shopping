import { moneyText } from "../../site";
import { useQuery, useQueryClient } from "@tanstack/react-query";
import { errorMessage } from "@yuanyuan/api-client";
import { App, Card, Col, Descriptions, Drawer, Form, Input, Popconfirm, Row, Select, Space, Table, Tabs, Tag, Typography } from "antd";
import { Button } from "../../ui/async";
import { useState } from "react";
import { useSearchParams } from "react-router";
import { codeText, label } from "../../dict";
import {
  DISPUTE_REASON,
  DISPUTE_STATUS,
  SUBMISSION_STATUS,
  EVIDENCE_LABELS,
  UNAVAILABLE_LABELS,
  disputeApi,
  type DisputeFilter,
  type DisputeRow,
} from "./disputeApi";
import { t } from "../../i18n";
import { CARD_CHECK_FACT_KEYS, CardChecksTags, checksFromFacts } from "./CardChecksTags";
import { formatSiteTime } from "../../siteTime";

type Money = { amount?: string; currency?: string } | undefined;
const money = (m: Money) => moneyText(m);
const time = (v?: string) => (v ? formatSiteTime(v) : "—");
const errorText = errorMessage;

/** 支付侧举证事实（后端 paymentFacts 的键）的中文名；未登记的原样显示。 */
const FACT_LABELS: Record<string, string> = {
  parentOrderNo: t("父单号"),
  channelChargeId: t("渠道扣款号"),
  method: t("支付方式"),
  cardBrand: t("卡品牌"),
  cardLast4: t("卡尾号"),
  paidAt: t("付款时间"),
  paidAmount: t("付款金额"),
  refundedAmount: t("已退金额"),
  riskLevel: t("渠道风险等级"),
  riskScore: t("渠道风险分"),
};
const factValue = (k: string, v?: string | null) => (!v ? "—" : k === "paidAt" ? time(v) : v);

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
    <Card title={t("拒付")}>
      <Form
        layout="inline"
        style={{ marginBottom: 16 }}
        initialValues={filter}
        onFinish={(v: DisputeFilter) => {
          setPage(1);
          setFilter({ status: v.status, keyword: v.keyword?.trim() || undefined });
        }}
      >
        <Form.Item name="status" label={t("状态")}>
          <Select
            allowClear
            aria-label={t("状态")}
            style={{ width: 200 }}
            options={Object.entries(DISPUTE_STATUS).map(([value, s]) => ({ value, label: s.label }))}
          />
        </Form.Item>
        <Form.Item name="keyword" label={t("单号")}>
          <Input allowClear aria-label={t("单号")} placeholder={t("拒付号 / 支付单号 / 父单号")} style={{ width: 240 }} />
        </Form.Item>
        <Button type="primary" htmlType="submit">
          {t("查询")}</Button>
      </Form>
      <Table<DisputeRow>
        rowKey="disputeNo"
        loading={list.isPending}
        dataSource={list.data?.items}
        size="middle"
        sticky={{ offsetHeader: 56 }}
        scroll={{ x: 1100, y: "calc(100vh - 324px)" }}
        pagination={{ current: page, pageSize: 20, total: list.data?.total, onChange: setPage, showSizeChanger: false, showTotal: (n) => t("共 {{n}} 条", { n }) }}
        columns={[
          {
            title: t("拒付号"),
            dataIndex: "disputeNo",
            render: (v: string) => (
              <Button type="link" size="small" style={{ padding: 0 }} onClick={() => setOpen(v)}>
                {v}
              </Button>
            ),
          },
          { title: t("父单号"), dataIndex: "parentOrderNo" },
          { title: t("金额"), dataIndex: "amount", render: money },
          { title: t("原因"), dataIndex: "reason", render: (v?: string) => codeText(DISPUTE_REASON, v) },
          {
            title: t("状态"),
            dataIndex: "status",
            render: (v: string, r) => (
              <Space size={4}>
                <Tag color={DISPUTE_STATUS[v]?.color}>{DISPUTE_STATUS[v]?.label ?? v}</Tag>
                {r.acceptPending && <Tag color="purple">{t("接受待复核")}</Tag>}
              </Space>
            ),
          },
          { title: t("举证截止"), dataIndex: "evidenceDueBy", render: time },
          {
            title: t("证据"),
            render: (_, r) =>
              r.evidenceSubmittedAt ? <Tag color="green">{t("已提交")}</Tag> : r.evidenceDraftReady ? <Tag color="blue">{t("草稿")}</Tag> : <Tag>{t("未准备")}</Tag>,
          },
          { title: t("开立时间"), dataIndex: "openedAt", render: time },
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
      message.error(errorText(e, t("操作失败")));
    }
  };
  const assemble = async (overwrite: boolean) => {
    try {
      const r = await disputeApi.assembleEvidence(disputeNo, overwrite);
      const filled = (r.filledFields ?? []).map((f) => EVIDENCE_LABELS[f] ?? f);
      const missing = (r.unavailable ?? []).map((u) => UNAVAILABLE_LABELS[u] ?? u);
      message.success(
        t("已填入 {{length}} 项{{value}}{{value2}}", { length: filled.length, value: filled.length ? `：${filled.join("、")}` : "", value2: missing.length ? t("；需人工补充：{{value}}", { value: missing.join("、") }) : "" }),
      );
      await refresh();
    } catch (e) {
      message.error(errorText(e, t("生成失败")));
    }
  };
  const draft = () =>
    Object.fromEntries(Object.entries(form.getFieldsValue()).filter(([, v]) => typeof v === "string" && v.trim() !== ""));
  return (
    <Drawer
      open
      width={880}
      title={t("拒付 {{disputeNo}}", { disputeNo })}
      onClose={onClose}
      extra={
        d ? (
          d.acceptPending ? (
            <Space>
              <Typography.Text type="secondary">{t("发起人")}{" "}{detail.data?.acceptedBy}{t("，待另一人复核")}</Typography.Text>
              <Button type="primary" danger onClick={() => run(() => disputeApi.reviewAccept(disputeNo, true), t("已复核接受"))}>
                {t("复核通过")}</Button>
              <Button onClick={() => run(() => disputeApi.reviewAccept(disputeNo, false), t("已撤回"))}>{t("驳回")}</Button>
            </Space>
          ) : (
            <Popconfirm
              title={t("接受拒付即放弃抗辩，须另一人复核。确认发起？")}
              disabled={locked}
              onConfirm={() => run(() => disputeApi.requestAccept(disputeNo), t("已发起，等待复核"))}
            >
              <Button danger disabled={locked}>
                {t("发起接受")}</Button>
            </Popconfirm>
          )
        ) : null
      }
    >
      {d && (
        <Space direction="vertical" size={16} style={{ width: "100%" }}>
          <Descriptions column={3} size="small" bordered>
            <Descriptions.Item label={t("状态")}>
              <Tag color={DISPUTE_STATUS[d.status ?? ""]?.color}>{DISPUTE_STATUS[d.status ?? ""]?.label ?? d.status}</Tag>
            </Descriptions.Item>
            <Descriptions.Item label={t("渠道状态")}>{d.channelStatus ?? "—"}</Descriptions.Item>
            <Descriptions.Item label={t("金额")}>{money(d.amount)}</Descriptions.Item>
            <Descriptions.Item label={t("原因")}>{codeText(DISPUTE_REASON, d.reason)}</Descriptions.Item>
            <Descriptions.Item label={t("举证截止")}>{time(d.evidenceDueBy)}</Descriptions.Item>
            <Descriptions.Item label={t("证据提交")}>{time(d.evidenceSubmittedAt)}</Descriptions.Item>
            {Object.entries(detail.data?.paymentFacts ?? {})
              .filter(([k]) => !CARD_CHECK_FACT_KEYS.includes(k))
              .map(([k, v]) => (
                <Descriptions.Item key={k} label={FACT_LABELS[k] ?? k}>
                  {factValue(k, v)}
                </Descriptions.Item>
              ))}
            {/* 卡校验（变更 iteration-5 #805）：地址 / 邮编 / 安全码 / 3DS（责任转移），原始码在提示里 */}
            <Descriptions.Item label={t("卡校验")} span={2}>
              <CardChecksTags checks={checksFromFacts(detail.data?.paymentFacts ?? {})} />
            </Descriptions.Item>
          </Descriptions>

          <Tabs
            items={[
              {
                key: "evidence",
                label: t("证据草稿"),
                children: (
                  <Card
                    size="small"
                    title={
                      <Space wrap>
                        <Button disabled={locked} onClick={() => assemble(false)}>
                          {t("生成证据草稿")}</Button>
                        <Popconfirm title={t("用汇总结果覆盖已填写的同名字段？")} disabled={locked} onConfirm={() => assemble(true)}>
                          <Button disabled={locked}>{t("重新生成（覆盖）")}</Button>
                        </Popconfirm>
                        <Button disabled={locked} onClick={() => run(() => disputeApi.saveEvidence(disputeNo, draft()), t("草稿已保存"))}>
                          {t("保存草稿")}</Button>
                        <Popconfirm
                          title={t("提交后不可修改，确认提交给发卡行？")}
                          disabled={locked || !d.evidenceDraftReady}
                          onConfirm={() => run(() => disputeApi.submitEvidence(disputeNo), t("证据已提交"))}
                        >
                          <Button type="primary" disabled={locked || !d.evidenceDraftReady}>
                            {t("提交证据")}</Button>
                        </Popconfirm>
                      </Space>
                    }
                    extra={locked ? <Tag>{t("已锁定")}</Tag> : null}
                  >
                    <Form
                      form={form}
                      layout="vertical"
                      disabled={locked}
                      key={JSON.stringify(detail.data?.evidenceDraft ?? {})}
                      initialValues={detail.data?.evidenceDraft ?? {}}
                    >
                      <Row gutter={16}>
                        {(fields.data ?? []).map((f) => (
                          <Col key={f} xs={24} md={12}>
                            <Form.Item name={f} label={EVIDENCE_LABELS[f] ?? f}>
                              <Input.TextArea aria-label={EVIDENCE_LABELS[f] ?? f} autoSize={{ minRows: 1, maxRows: 6 }} />
                            </Form.Item>
                          </Col>
                        ))}
                      </Row>
                    </Form>
                  </Card>
                ),
              },
              {
                key: "submissions",
                label: t("证据提交记录（{{n}}）", { n: detail.data?.submissions?.length ?? 0 }),
                forceRender: true,
                children: (
                  <Table
                    size="small"
                    rowKey="submissionNo"
                    pagination={false}
                    dataSource={detail.data?.submissions}
                    columns={[
                      { title: t("提交号"), dataIndex: "submissionNo" },
                      { title: t("结果"), dataIndex: "status", render: (v: string) => <Tag color={v === "SENT" ? "green" : "red"}>{label(SUBMISSION_STATUS, v)}</Tag> },
                      { title: t("字段"), dataIndex: "fieldNames", render: (v: string[]) => (v ?? []).map((f) => EVIDENCE_LABELS[f] ?? f).join("、") },
                      { title: t("操作人"), dataIndex: "operatorId" },
                      { title: t("时间"), dataIndex: "createdAt", render: time },
                    ]}
                  />
                ),
              },
            ]}
          />
        </Space>
      )}
    </Drawer>
  );
}
