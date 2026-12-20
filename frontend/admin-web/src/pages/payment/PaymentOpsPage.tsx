import { useQuery, useQueryClient } from "@tanstack/react-query";
import { errorMessage } from "@yuanyuan/api-client";
import { Alert, App, Badge, Card, Descriptions, Drawer, Form, Input, Modal, Select, Space, Table, Tabs, Tag, Typography } from "antd";
import { Button } from "../../ui/async";
import { useState } from "react";
import { useSearchParams } from "react-router";
import { useStaffSession } from "../../session";
import { codeText, label } from "../../dict";
import { AFS_REASON } from "../aftersale/aftersaleApi";
import { CardChecksTags, type CardChecks } from "./CardChecksTags";
import {
  ATTEMPT_STATUS,
  failCodeText,
  FLOW_TYPE,
  PAY_FAIL_REASON,
  TXN_STATUS,
  money,
  OFFLINE_CHANNELS,
  PAY_STATUS,
  paymentOpsApi,
  REFUND_BIZ_TYPE,
  REFUND_STATUS,
  refundReasonText,
  time,
  type PayOrderRow,
  type PayRefundRow,
} from "./paymentOpsApi";
import { t as tr } from "../../i18n";

/** 状态码 → Tag 颜色（成功 green、处理中 blue、警告 orange、失败 red、已结束 default）。 */
const STATUS_COLOR: Record<string, string> = {
  AVAILABLE: "green", VALID: "green", ACTIVE: "green", OPEN: "green", SUCCEEDED: "green",
  ALLOCATED: "blue", PENDING_REVIEW: "blue", PENDING: "blue", PROCESSING: "processing", CREATED: "blue",
  EXPIRING: "orange", ON_LEAVE: "orange", SUSPENDED: "orange",
  EXPIRED: "red", REJECTED: "red", FAILED: "red",
  VOIDED: "default", LEFT: "default", CLOSED: "default", CANCELED: "default",
};

/**
 * 支付与退款（管理后台 #12，切片 P A17）：退款单（含每次渠道尝试、失败重试、线下退款登记与双人复核）与支付单（支付尝试、资金流水、退款）。
 * 查看需 payment:read；重试与线下退款需 payment:refund:manage，复核人不能是登记人（后端校验）。
 */
export function PaymentOpsPage() {
  const counts = useQuery({ queryKey: ["payment-ops-counts"], queryFn: paymentOpsApi.counts });
  // 订单详情“查看支付风控”跳转带 ?tab=orders&keyword=父单号，直接打开支付单页签并按父单号查（决定 A1 后续）
  const [params] = useSearchParams();
  return (
    <Card title={tr("支付与退款")}>
      <Tabs
        defaultActiveKey={params.get("tab") === "orders" ? "orders" : "refunds"}
        items={[
          {
            key: "refunds",
            label: (
              <Badge count={(counts.data?.failedRefunds ?? 0) + (counts.data?.offlinePending ?? 0)} size="small" offset={[8, 0]}>
                {tr("退款单")}</Badge>
            ),
            children: <RefundsTab />,
          },
          { key: "orders", label: tr("支付单"), children: <OrdersTab /> },
        ]}
      />
    </Card>
  );
}

function RefundsTab() {
  // 退款失败运营邮件的链接带 ?status=FAILED&keyword=退款单号，直接筛到这张退款单（UAT E24，变更 iteration-5 #753）
  const [params] = useSearchParams();
  const [status, setStatus] = useState<string | undefined>(() => {
    const s = params.get("status");
    return s && REFUND_STATUS[s] ? s : undefined;
  });
  const [keyword, setKeyword] = useState<string | undefined>(() => (params.get("tab") === "orders" ? undefined : params.get("keyword")?.trim() || undefined));
  const [page, setPage] = useState(1);
  const [open, setOpen] = useState<string>();
  const list = useQuery({ meta: { silentError: true },
    queryKey: ["payment-refunds", status, keyword, page],
    queryFn: () => paymentOpsApi.refunds({ status, keyword, page }),
  });
  return (
    <Space direction="vertical" style={{ width: "100%" }}>
      <Space wrap>
        <Select
          aria-label={tr("退款状态")}
          allowClear
          placeholder={tr("全部状态")}
          style={{ width: 200 }}
          value={status}
          onChange={(v) => {
            setPage(1);
            setStatus(v);
          }}
          options={Object.entries(REFUND_STATUS).map(([value, s]) => ({ value, label: s.label }))}
        />
        <Input.Search
          aria-label={tr("退款关键字")}
          placeholder={tr("退款单号 / 支付单号 / 售后单号 / 渠道退款 ID")}
          defaultValue={keyword}
          allowClear
          style={{ width: 360 }}
          onSearch={(v) => {
            setPage(1);
            setKeyword(v || undefined);
          }}
        />
      </Space>
      {list.isError && <Alert type="error" showIcon message={errorMessage(list.error, tr("加载失败"))} />}
      <Table<PayRefundRow>
        rowKey="refundNo"
        loading={list.isPending}
        dataSource={list.data?.items}
        size="middle"
        sticky={{ offsetHeader: 56 }}
        scroll={{ x: 1090, y: "calc(100vh - 400px)" }}
        pagination={{ current: page, pageSize: 20, total: list.data?.total, onChange: setPage, showSizeChanger: false, showTotal: (n) => tr("共 {{n}} 条", { n }) }}
        columns={[
          {
            title: tr("退款单号"),
            dataIndex: "refundNo",
            width: 230,
            ellipsis: true,
            render: (v: string) => (
              <Button type="link" size="small" style={{ padding: 0 }} title={v} onClick={() => setOpen(v)}>
                {v}
              </Button>
            ),
          },
          {
            title: tr("业务"),
            width: 280,
            render: (_, r) => (
              <span style={{ whiteSpace: "nowrap" }}>
                <Tag>{REFUND_BIZ_TYPE[r.bizType ?? ""] ?? r.bizType ?? "—"}</Tag>
                {r.bizNo && <Typography.Text copyable>{r.bizNo}</Typography.Text>}
              </span>
            ),
          },
          { title: tr("金额"), dataIndex: "amount", width: 100, render: money },
          {
            title: tr("状态"),
            dataIndex: "status",
            width: 90,
            render: (v: string) => <Tag color={REFUND_STATUS[v]?.color}>{REFUND_STATUS[v]?.label ?? v}</Tag>,
          },
          { title: tr("失败原因"), dataIndex: "failCode", width: 140, ellipsis: true, render: (v?: string) => failCodeText(v) },
          { title: tr("尝试次数"), dataIndex: "attemptCount", width: 80 },
          { title: tr("创建时间"), dataIndex: "createdAt", width: 170, render: (v?: string) => <span style={{ whiteSpace: "nowrap" }}>{time(v)}</span> },
        ]}
      />
      {open && <RefundDrawer refundNo={open} onClose={() => setOpen(undefined)} />}
    </Space>
  );
}

function RefundDrawer({ refundNo, onClose }: { refundNo: string; onClose: () => void }) {
  const qc = useQueryClient();
  const { message, modal } = App.useApp();
  const session = useStaffSession();
  const perms = new Set(session.data?.permissions ?? []);
  const canManage = perms.has("*") || perms.has("payment:refund:manage");
  const [offline, setOffline] = useState(false);
  const detail = useQuery({ meta: { silentError: true }, queryKey: ["payment-refund", refundNo], queryFn: () => paymentOpsApi.refund(refundNo) });
  const d = detail.data;
  const refresh = async () => {
    await qc.invalidateQueries({ queryKey: ["payment-refund", refundNo] });
    await qc.invalidateQueries({ queryKey: ["payment-refunds"] });
    await qc.invalidateQueries({ queryKey: ["payment-ops-counts"] });
  };
  const act = async (label: string, fn: () => Promise<unknown>) => {
    try {
      await fn();
      message.success(label);
      await refresh();
    } catch (e) {
      message.error(errorMessage(e, tr("操作失败")));
    }
  };
  // 线下退款复核先确认并写明后果（外部 review 2026-12-19）：通过即记为已退款（退款流水 + 通知售后），驳回则释放预留、退款单回到失败
  const confirmReview = (approved: boolean) => {
    modal.confirm({
      title: approved ? tr("复核通过这笔线下退款？") : tr("驳回这笔线下退款登记？"),
      content: approved
        ? tr("通过后退款单记为线下已退款并记入退款流水，同时通知售后；请确认款项已按登记的方式退给买家。")
        : tr("驳回后释放预留的可退金额，退款单回到“失败”状态，可以重试退款或重新登记线下退款。"),
      okText: approved ? tr("确认通过") : tr("确认驳回"),
      okButtonProps: { danger: !approved },
      onOk: () => act(approved ? tr("已复核通过") : tr("已驳回"), () => paymentOpsApi.reviewOffline(refundNo, approved)),
    });
  };
  const actions = d?.allowedActions ?? [];
  return (
    <Drawer open width={720} title={tr("退款单 {{refundNo}}", { refundNo })} onClose={onClose}>
      {detail.isError && <Alert type="error" showIcon message={errorMessage(detail.error, tr("加载失败"))} />}
      {d && (
        <Space direction="vertical" style={{ width: "100%" }}>
          <Descriptions column={2} size="small" bordered>
            <Descriptions.Item label={tr("状态")}>
              <Tag color={REFUND_STATUS[d.refund?.status ?? ""]?.color}>
                {REFUND_STATUS[d.refund?.status ?? ""]?.label ?? d.refund?.status}
              </Tag>
            </Descriptions.Item>
            <Descriptions.Item label={tr("金额")}>{money(d.refund?.amount)}</Descriptions.Item>
            <Descriptions.Item label={tr("父单号")}>{d.parentOrderNo ?? "—"}</Descriptions.Item>
            <Descriptions.Item label={tr("支付单号")}>{d.refund?.payNo}</Descriptions.Item>
            <Descriptions.Item label={tr("业务")}>
              {`${REFUND_BIZ_TYPE[d.refund?.bizType ?? ""] ?? d.refund?.bizType ?? ""} ${d.refund?.bizNo ?? ""}`}
            </Descriptions.Item>
            <Descriptions.Item label={tr("方式")}>{d.refund?.method === "OFFLINE" ? tr("线下") : tr("原路退回")}</Descriptions.Item>
            <Descriptions.Item label={tr("原因")} span={2}>
              {refundReasonText(d.reason, AFS_REASON)}
            </Descriptions.Item>
          </Descriptions>
          <Typography.Title level={5}>{tr("渠道尝试")}</Typography.Title>
          <Table
            size="small"
            rowKey="attemptNo"
            pagination={false}
            dataSource={d.attempts}
            columns={[
              { title: tr("序号"), dataIndex: "seq" },
              { title: tr("尝试号"), dataIndex: "attemptNo" },
              { title: tr("状态"), dataIndex: "status", render: (v?: string) => (v ? <Tag color={STATUS_COLOR[v]}>{ATTEMPT_STATUS[v] ?? v}</Tag> : "—") },
              { title: tr("失败原因"), dataIndex: "failCode", render: (v?: string) => failCodeText(v) },
              { title: tr("永久失败"), dataIndex: "permanentFailure", render: (v: boolean) => (v ? tr("是") : tr("否")) },
              { title: tr("重发次数"), dataIndex: "retryCount" },
              { title: tr("时间"), dataIndex: "createdAt", render: time },
            ]}
          />
          {d.offline && (
            <Descriptions title={tr("线下退款登记")} column={2} size="small" bordered>
              <Descriptions.Item label={tr("方式")}>
                {OFFLINE_CHANNELS.find((c) => c.value === d.offline?.channel)?.label ?? d.offline.channel}
              </Descriptions.Item>
              <Descriptions.Item label={tr("支票号 / 流水号")}>{d.offline.offlineRef}</Descriptions.Item>
              <Descriptions.Item label={tr("登记人")}>{d.offline.requestedBy}</Descriptions.Item>
              <Descriptions.Item label={tr("登记时间")}>{time(d.offline.requestedAt)}</Descriptions.Item>
              <Descriptions.Item label={tr("复核人")}>{d.offline.approvedBy ?? "—"}</Descriptions.Item>
              <Descriptions.Item label={tr("复核时间")}>{time(d.offline.reviewedAt)}</Descriptions.Item>
              <Descriptions.Item label={tr("说明")} span={2}>
                {d.offline.remark ?? "—"}
              </Descriptions.Item>
            </Descriptions>
          )}
          {canManage && actions.length > 0 && (
            <Space>
              {actions.includes("RETRY") && (
                <Button
                  onClick={() =>
                    modal.confirm({
                      title: tr("重新发起渠道退款？"),
                      content: tr("将新建一次渠道尝试，原路退回到买家的支付方式。"),
                      onOk: () => act(tr("已重新发起"), () => paymentOpsApi.retry(refundNo)),
                    })
                  }
                >
                  {tr("重试退款")}</Button>
              )}
              {actions.includes("OFFLINE_REQUEST") && <Button onClick={() => setOffline(true)}>{tr("登记线下退款")}</Button>}
              {actions.includes("OFFLINE_REVIEW") && (
                <>
                  <Button type="primary" onClick={() => confirmReview(true)}>
                    {tr("复核通过")}</Button>
                  <Button danger onClick={() => confirmReview(false)}>
                    {tr("驳回")}</Button>
                </>
              )}
            </Space>
          )}
          {actions.includes("OFFLINE_REVIEW") && (
            <Typography.Text type="secondary">{tr("复核人不能是登记人；复核通过后记为线下已退款并通知售后。")}</Typography.Text>
          )}
        </Space>
      )}
      {offline && (
        <OfflineModal
          refundNo={refundNo}
          onClose={() => setOffline(false)}
          onDone={async () => {
            setOffline(false);
            await refresh();
          }}
        />
      )}
    </Drawer>
  );
}

function OfflineModal({ refundNo, onClose, onDone }: { refundNo: string; onClose: () => void; onDone: () => Promise<void> }) {
  const { message } = App.useApp();
  const [form] = Form.useForm<{ channel: string; offlineRef: string; remark?: string }>();
  const [saving, setSaving] = useState(false);
  const submit = async () => {
    let v: { channel: string; offlineRef: string; remark?: string };
    try {
      v = await form.validateFields();
    } catch {
      return;
    }
    setSaving(true);
    try {
      await paymentOpsApi.requestOffline(refundNo, { ...v, offlineRef: v.offlineRef.trim() });
      message.success(tr("已登记，等待复核"));
      await onDone();
    } catch (e) {
      message.error(errorMessage(e, tr("登记失败")));
    } finally {
      setSaving(false);
    }
  };
  return (
    <Modal open title={tr("登记线下退款：{{refundNo}}", { refundNo })} okText={tr("登记")} confirmLoading={saving} onOk={submit} onCancel={onClose}>
      <Typography.Paragraph type="secondary">
        {tr("完成支票寄出或银行转账后登记；不要填写买家账号、姓名等个人信息。登记后需另一人复核。")}</Typography.Paragraph>
      <Form form={form} layout="vertical">
        <Form.Item name="channel" label={tr("方式")} rules={[{ required: true, message: tr("请选择方式") }]}>
          <Select aria-label={tr("线下方式")} options={OFFLINE_CHANNELS} />
        </Form.Item>
        <Form.Item
          name="offlineRef"
          label={tr("支票号 / 转账流水号")}
          rules={[{ required: true, whitespace: true, message: tr("请填写支票号或流水号") }]}
        >
          <Input aria-label={tr("支票号 / 转账流水号")} maxLength={128} />
        </Form.Item>
        <Form.Item name="remark" label={tr("说明")}>
          <Input.TextArea aria-label={tr("说明")} maxLength={500} rows={2} />
        </Form.Item>
      </Form>
    </Modal>
  );
}

function OrdersTab() {
  const [params] = useSearchParams();
  const [status, setStatus] = useState<string>();
  const [keyword, setKeyword] = useState<string | undefined>(() => (params.get("tab") === "orders" ? params.get("keyword")?.trim() || undefined : undefined));
  const [page, setPage] = useState(1);
  const [open, setOpen] = useState<string>();
  const list = useQuery({ meta: { silentError: true },
    queryKey: ["payment-orders", status, keyword, page],
    queryFn: () => paymentOpsApi.orders({ status, keyword, page }),
  });
  return (
    <Space direction="vertical" style={{ width: "100%" }}>
      <Space wrap>
        <Select
          aria-label={tr("支付状态")}
          allowClear
          placeholder={tr("全部状态")}
          style={{ width: 200 }}
          value={status}
          onChange={(v) => {
            setPage(1);
            setStatus(v);
          }}
          options={Object.entries(PAY_STATUS).map(([value, s]) => ({ value, label: s.label }))}
        />
        <Input.Search
          aria-label={tr("支付关键字")}
          placeholder={tr("支付单号 / 父单号 / 尝试流水号 / PaymentIntent / Charge")}
          allowClear
          defaultValue={keyword}
          style={{ width: 360 }}
          onSearch={(v) => {
            setPage(1);
            setKeyword(v || undefined);
          }}
        />
      </Space>
      {list.isError && <Alert type="error" showIcon message={errorMessage(list.error, tr("加载失败"))} />}
      <Table<PayOrderRow>
        rowKey="payNo"
        loading={list.isPending}
        dataSource={list.data?.items}
        size="middle"
        sticky={{ offsetHeader: 56 }}
        scroll={{ y: "calc(100vh - 400px)" }}
        pagination={{ current: page, pageSize: 20, total: list.data?.total, onChange: setPage, showSizeChanger: false, showTotal: (n) => tr("共 {{n}} 条", { n }) }}
        columns={[
          {
            title: tr("支付单号"),
            dataIndex: "payNo",
            width: 240,
            render: (v: string) => (
              <Button type="link" size="small" style={{ padding: 0 }} onClick={() => setOpen(v)}>
                {v}
              </Button>
            ),
          },
          { title: tr("父单号"), dataIndex: "parentOrderNo", width: 230, render: (v?: string) => <Typography.Text copyable={!!v} style={{ whiteSpace: "nowrap" }}>{v}</Typography.Text> },
          {
            title: tr("状态"),
            dataIndex: "status",
            render: (v: string) => <Tag color={PAY_STATUS[v]?.color}>{PAY_STATUS[v]?.label ?? v}</Tag>,
          },
          { title: tr("应付"), dataIndex: "amount", render: money },
          { title: tr("已退"), dataIndex: "refundedAmount", render: money },
          { title: tr("尝试"), dataIndex: "attemptCount" },
          { title: tr("创建时间"), dataIndex: "createdAt", width: 170, render: (v?: string) => <span style={{ whiteSpace: "nowrap" }}>{time(v)}</span> },
        ]}
      />
      {open && <OrderDrawer payNo={open} onClose={() => setOpen(undefined)} />}
    </Space>
  );
}

function OrderDrawer({ payNo, onClose }: { payNo: string; onClose: () => void }) {
  const detail = useQuery({ meta: { silentError: true }, queryKey: ["payment-order", payNo], queryFn: () => paymentOpsApi.order(payNo) });
  const d = detail.data;
  return (
    <Drawer open width={860} title={tr("支付单 {{payNo}}", { payNo })} onClose={onClose}>
      {detail.isError && <Alert type="error" showIcon message={errorMessage(detail.error, tr("加载失败"))} />}
      {d && (
        <Space direction="vertical" style={{ width: "100%" }}>
          <Typography.Title level={5}>{tr("支付尝试")}</Typography.Title>
          <Table
            size="small"
            rowKey="txnNo"
            pagination={false}
            dataSource={d.transactions}
            columns={[
              { title: tr("流水号"), dataIndex: "txnNo" },
              { title: tr("状态"), dataIndex: "status", render: (v?: string) => <Tag color={STATUS_COLOR[v ?? ""]}>{label(TXN_STATUS, v)}</Tag> },
              { title: tr("金额"), dataIndex: "amount", render: money },
              {
                title: tr("卡"),
                // 零元单内部“无需支付”（method = NONE，provider = internal，变更 iteration-5 #781）
                render: (_, t) =>
                  t.method === "NONE" ? tr("无需支付（券抵扣）") : t.cardLast4 ? `${t.cardBrand ?? ""} ••${t.cardLast4}` : "—",
              },
              { title: tr("已保存的卡"), dataIndex: "savedMethod", render: (v: boolean) => (v ? tr("是") : "") },
              // 卡校验（变更 iteration-5 #805）：地址 / 邮编 / 安全码 / 3DS（责任转移），历史尝试与 PayPal 钱包为 “—”
              { title: tr("卡校验"), dataIndex: "cardChecks", render: (v?: CardChecks | null) => <CardChecksTags checks={v} /> },
              { title: tr("已退"), dataIndex: "refundedAmount", render: money },
              { title: tr("失败原因"), dataIndex: "failCode", render: (v?: string) => codeText(PAY_FAIL_REASON, v) },
              { title: tr("时间"), dataIndex: "createdAt", render: time },
            ]}
          />
          <Typography.Title level={5}>{tr("资金流水")}</Typography.Title>
          <Table
            size="small"
            rowKey="flowNo"
            pagination={false}
            dataSource={d.flows}
            columns={[
              { title: tr("类型"), dataIndex: "type", render: (v?: string) => label(FLOW_TYPE, v) },
              { title: tr("方向"), dataIndex: "direction", render: (v: number) => (v > 0 ? tr("流入") : tr("流出")) },
              { title: tr("金额"), dataIndex: "amount", render: money },
              { title: tr("渠道"), dataIndex: "provider" },
              { title: tr("渠道单号"), dataIndex: "channelRef" },
              { title: tr("已对账"), dataIndex: "reconciled", render: (v: boolean) => (v ? tr("是") : tr("否")) },
              { title: tr("时间"), dataIndex: "occurredAt", render: time },
            ]}
          />
          <Typography.Title level={5}>{tr("退款单")}</Typography.Title>
          <Table
            size="small"
            rowKey="refundNo"
            pagination={false}
            dataSource={d.refunds}
            columns={[
              { title: tr("退款单号"), dataIndex: "refundNo" },
              { title: tr("业务"), render: (_, r) => `${REFUND_BIZ_TYPE[r.bizType ?? ""] ?? r.bizType ?? ""} ${r.bizNo ?? ""}` },
              { title: tr("金额"), dataIndex: "amount", render: money },
              {
                title: tr("状态"),
                dataIndex: "status",
                render: (v: string) => <Tag color={REFUND_STATUS[v]?.color}>{REFUND_STATUS[v]?.label ?? v}</Tag>,
              },
            ]}
          />
        </Space>
      )}
    </Drawer>
  );
}
