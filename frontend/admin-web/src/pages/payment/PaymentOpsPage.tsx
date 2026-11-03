import { useQuery, useQueryClient } from "@tanstack/react-query";
import { errorMessage } from "@yuanyuan/api-client";
import {
  Alert,
  App,
  Badge,
  Button,
  Card,
  Descriptions,
  Drawer,
  Form,
  Input,
  Modal,
  Select,
  Space,
  Table,
  Tabs,
  Tag,
  Typography,
} from "antd";
import { useState } from "react";
import { useStaffSession } from "../../session";
import {
  money,
  OFFLINE_CHANNELS,
  PAY_STATUS,
  paymentOpsApi,
  REFUND_STATUS,
  time,
  type PayOrderRow,
  type PayRefundRow,
} from "./paymentOpsApi";

/**
 * 支付与退款（管理后台 #12，切片 P A17）：退款单（含每次渠道尝试、失败重试、线下退款登记与双人复核）与支付单（支付尝试、资金流水、退款）。
 * 查看需 payment:read；重试与线下退款需 payment:refund:manage，复核人不能是登记人（后端校验）。
 */
export function PaymentOpsPage() {
  const counts = useQuery({ queryKey: ["payment-ops-counts"], queryFn: paymentOpsApi.counts });
  return (
    <Card title="支付与退款">
      <Tabs
        items={[
          {
            key: "refunds",
            label: (
              <Badge count={(counts.data?.failedRefunds ?? 0) + (counts.data?.offlinePending ?? 0)} size="small" offset={[8, 0]}>
                退款单
              </Badge>
            ),
            children: <RefundsTab />,
          },
          { key: "orders", label: "支付单", children: <OrdersTab /> },
        ]}
      />
    </Card>
  );
}

function RefundsTab() {
  const [status, setStatus] = useState<string>();
  const [keyword, setKeyword] = useState<string>();
  const [page, setPage] = useState(1);
  const [open, setOpen] = useState<string>();
  const list = useQuery({
    queryKey: ["payment-refunds", status, keyword, page],
    queryFn: () => paymentOpsApi.refunds({ status, keyword, page }),
  });
  return (
    <Space direction="vertical" style={{ width: "100%" }}>
      <Space wrap>
        <Select
          aria-label="退款状态"
          allowClear
          placeholder="全部状态"
          style={{ width: 180 }}
          value={status}
          onChange={(v) => {
            setPage(1);
            setStatus(v);
          }}
          options={Object.entries(REFUND_STATUS).map(([value, s]) => ({ value, label: s.label }))}
        />
        <Input.Search
          aria-label="退款关键字"
          placeholder="退款单号 / 支付单号 / 售后单号 / 渠道退款 ID"
          allowClear
          style={{ width: 360 }}
          onSearch={(v) => {
            setPage(1);
            setKeyword(v || undefined);
          }}
        />
      </Space>
      {list.isError && <Alert type="error" showIcon message={errorMessage(list.error, "加载失败")} />}
      <Table<PayRefundRow>
        rowKey="refundNo"
        loading={list.isPending}
        dataSource={list.data?.items}
        pagination={{ current: page, pageSize: 20, total: list.data?.total, onChange: setPage }}
        columns={[
          {
            title: "退款单号",
            dataIndex: "refundNo",
            render: (v: string) => (
              <Button type="link" size="small" onClick={() => setOpen(v)}>
                {v}
              </Button>
            ),
          },
          { title: "业务", render: (_, r) => `${r.bizType ?? ""} ${r.bizNo ?? ""}` },
          { title: "金额", dataIndex: "amount", render: money },
          {
            title: "状态",
            dataIndex: "status",
            render: (v: string) => <Tag color={REFUND_STATUS[v]?.color}>{REFUND_STATUS[v]?.label ?? v}</Tag>,
          },
          { title: "失败码", dataIndex: "failCode", render: (v?: string) => v ?? "—" },
          { title: "尝试次数", dataIndex: "attemptCount" },
          { title: "创建时间", dataIndex: "createdAt", render: time },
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
  const detail = useQuery({ queryKey: ["payment-refund", refundNo], queryFn: () => paymentOpsApi.refund(refundNo) });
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
      message.error(errorMessage(e, "操作失败"));
    }
  };
  const actions = d?.allowedActions ?? [];
  return (
    <Drawer open width={720} title={`退款单 ${refundNo}`} onClose={onClose}>
      {detail.isError && <Alert type="error" showIcon message={errorMessage(detail.error, "加载失败")} />}
      {d && (
        <Space direction="vertical" style={{ width: "100%" }}>
          <Descriptions column={2} size="small" bordered>
            <Descriptions.Item label="状态">
              <Tag color={REFUND_STATUS[d.refund?.status ?? ""]?.color}>
                {REFUND_STATUS[d.refund?.status ?? ""]?.label ?? d.refund?.status}
              </Tag>
            </Descriptions.Item>
            <Descriptions.Item label="金额">{money(d.refund?.amount)}</Descriptions.Item>
            <Descriptions.Item label="父单号">{d.parentOrderNo ?? "—"}</Descriptions.Item>
            <Descriptions.Item label="支付单号">{d.refund?.payNo}</Descriptions.Item>
            <Descriptions.Item label="业务">{`${d.refund?.bizType ?? ""} ${d.refund?.bizNo ?? ""}`}</Descriptions.Item>
            <Descriptions.Item label="方式">{d.refund?.method === "OFFLINE" ? "线下" : "原路退回"}</Descriptions.Item>
            <Descriptions.Item label="原因" span={2}>
              {d.reason ?? "—"}
            </Descriptions.Item>
          </Descriptions>
          <Typography.Title level={5}>渠道尝试</Typography.Title>
          <Table
            size="small"
            rowKey="attemptNo"
            pagination={false}
            dataSource={d.attempts}
            columns={[
              { title: "序号", dataIndex: "seq" },
              { title: "尝试号", dataIndex: "attemptNo" },
              { title: "状态", dataIndex: "status" },
              { title: "失败码", dataIndex: "failCode", render: (v?: string) => v ?? "—" },
              { title: "永久失败", dataIndex: "permanentFailure", render: (v: boolean) => (v ? "是" : "否") },
              { title: "重发次数", dataIndex: "retryCount" },
              { title: "时间", dataIndex: "createdAt", render: time },
            ]}
          />
          {d.offline && (
            <Descriptions title="线下退款登记" column={2} size="small" bordered>
              <Descriptions.Item label="方式">
                {OFFLINE_CHANNELS.find((c) => c.value === d.offline?.channel)?.label ?? d.offline.channel}
              </Descriptions.Item>
              <Descriptions.Item label="支票号 / 流水号">{d.offline.offlineRef}</Descriptions.Item>
              <Descriptions.Item label="登记人">{d.offline.requestedBy}</Descriptions.Item>
              <Descriptions.Item label="登记时间">{time(d.offline.requestedAt)}</Descriptions.Item>
              <Descriptions.Item label="复核人">{d.offline.approvedBy ?? "—"}</Descriptions.Item>
              <Descriptions.Item label="复核时间">{time(d.offline.reviewedAt)}</Descriptions.Item>
              <Descriptions.Item label="说明" span={2}>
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
                      title: "重新发起渠道退款？",
                      content: "将新建一次渠道尝试，原路退回到买家的支付方式。",
                      onOk: () => act("已重新发起", () => paymentOpsApi.retry(refundNo)),
                    })
                  }
                >
                  重试退款
                </Button>
              )}
              {actions.includes("OFFLINE_REQUEST") && <Button onClick={() => setOffline(true)}>登记线下退款</Button>}
              {actions.includes("OFFLINE_REVIEW") && (
                <>
                  <Button type="primary" onClick={() => act("已复核通过", () => paymentOpsApi.reviewOffline(refundNo, true))}>
                    复核通过
                  </Button>
                  <Button danger onClick={() => act("已驳回", () => paymentOpsApi.reviewOffline(refundNo, false))}>
                    驳回
                  </Button>
                </>
              )}
            </Space>
          )}
          {actions.includes("OFFLINE_REVIEW") && (
            <Typography.Text type="secondary">复核人不能是登记人；复核通过后记为线下已退款并通知售后。</Typography.Text>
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
      message.success("已登记，等待复核");
      await onDone();
    } catch (e) {
      message.error(errorMessage(e, "登记失败"));
    } finally {
      setSaving(false);
    }
  };
  return (
    <Modal open title={`登记线下退款：${refundNo}`} okText="登记" confirmLoading={saving} onOk={submit} onCancel={onClose}>
      <Typography.Paragraph type="secondary">
        完成支票寄出或银行转账后登记；不要填写买家账号、姓名等个人信息。登记后需另一人复核。
      </Typography.Paragraph>
      <Form form={form} layout="vertical">
        <Form.Item name="channel" label="方式" rules={[{ required: true, message: "请选择方式" }]}>
          <Select aria-label="线下方式" options={OFFLINE_CHANNELS} />
        </Form.Item>
        <Form.Item
          name="offlineRef"
          label="支票号 / 转账流水号"
          rules={[{ required: true, whitespace: true, message: "请填写支票号或流水号" }]}
        >
          <Input aria-label="支票号 / 转账流水号" maxLength={128} />
        </Form.Item>
        <Form.Item name="remark" label="说明">
          <Input.TextArea aria-label="说明" maxLength={500} rows={2} />
        </Form.Item>
      </Form>
    </Modal>
  );
}

function OrdersTab() {
  const [status, setStatus] = useState<string>();
  const [keyword, setKeyword] = useState<string>();
  const [page, setPage] = useState(1);
  const [open, setOpen] = useState<string>();
  const list = useQuery({
    queryKey: ["payment-orders", status, keyword, page],
    queryFn: () => paymentOpsApi.orders({ status, keyword, page }),
  });
  return (
    <Space direction="vertical" style={{ width: "100%" }}>
      <Space wrap>
        <Select
          aria-label="支付状态"
          allowClear
          placeholder="全部状态"
          style={{ width: 160 }}
          value={status}
          onChange={(v) => {
            setPage(1);
            setStatus(v);
          }}
          options={Object.entries(PAY_STATUS).map(([value, s]) => ({ value, label: s.label }))}
        />
        <Input.Search
          aria-label="支付关键字"
          placeholder="支付单号 / 父单号 / 尝试流水号 / PaymentIntent / Charge"
          allowClear
          style={{ width: 360 }}
          onSearch={(v) => {
            setPage(1);
            setKeyword(v || undefined);
          }}
        />
      </Space>
      {list.isError && <Alert type="error" showIcon message={errorMessage(list.error, "加载失败")} />}
      <Table<PayOrderRow>
        rowKey="payNo"
        loading={list.isPending}
        dataSource={list.data?.items}
        pagination={{ current: page, pageSize: 20, total: list.data?.total, onChange: setPage }}
        columns={[
          {
            title: "支付单号",
            dataIndex: "payNo",
            render: (v: string) => (
              <Button type="link" size="small" onClick={() => setOpen(v)}>
                {v}
              </Button>
            ),
          },
          { title: "父单号", dataIndex: "parentOrderNo" },
          {
            title: "状态",
            dataIndex: "status",
            render: (v: string) => <Tag color={PAY_STATUS[v]?.color}>{PAY_STATUS[v]?.label ?? v}</Tag>,
          },
          { title: "应付", dataIndex: "amount", render: money },
          { title: "已退", dataIndex: "refundedAmount", render: money },
          { title: "尝试", dataIndex: "attemptCount" },
          { title: "创建时间", dataIndex: "createdAt", render: time },
        ]}
      />
      {open && <OrderDrawer payNo={open} onClose={() => setOpen(undefined)} />}
    </Space>
  );
}

function OrderDrawer({ payNo, onClose }: { payNo: string; onClose: () => void }) {
  const detail = useQuery({ queryKey: ["payment-order", payNo], queryFn: () => paymentOpsApi.order(payNo) });
  const d = detail.data;
  return (
    <Drawer open width={860} title={`支付单 ${payNo}`} onClose={onClose}>
      {detail.isError && <Alert type="error" showIcon message={errorMessage(detail.error, "加载失败")} />}
      {d && (
        <Space direction="vertical" style={{ width: "100%" }}>
          <Typography.Title level={5}>支付尝试</Typography.Title>
          <Table
            size="small"
            rowKey="txnNo"
            pagination={false}
            dataSource={d.transactions}
            columns={[
              { title: "流水号", dataIndex: "txnNo" },
              { title: "状态", dataIndex: "status" },
              { title: "金额", dataIndex: "amount", render: money },
              { title: "卡", render: (_, t) => (t.cardLast4 ? `${t.cardBrand ?? ""} ••${t.cardLast4}` : "—") },
              { title: "已保存的卡", dataIndex: "savedMethod", render: (v: boolean) => (v ? "是" : "") },
              { title: "已退", dataIndex: "refundedAmount", render: money },
              { title: "失败码", dataIndex: "failCode", render: (v?: string) => v ?? "—" },
              { title: "时间", dataIndex: "createdAt", render: time },
            ]}
          />
          <Typography.Title level={5}>资金流水</Typography.Title>
          <Table
            size="small"
            rowKey="flowNo"
            pagination={false}
            dataSource={d.flows}
            columns={[
              { title: "类型", dataIndex: "type" },
              { title: "方向", dataIndex: "direction", render: (v: number) => (v > 0 ? "流入" : "流出") },
              { title: "金额", dataIndex: "amount", render: money },
              { title: "渠道", dataIndex: "provider" },
              { title: "渠道单号", dataIndex: "channelRef" },
              { title: "已对账", dataIndex: "reconciled", render: (v: boolean) => (v ? "是" : "否") },
              { title: "时间", dataIndex: "occurredAt", render: time },
            ]}
          />
          <Typography.Title level={5}>退款单</Typography.Title>
          <Table
            size="small"
            rowKey="refundNo"
            pagination={false}
            dataSource={d.refunds}
            columns={[
              { title: "退款单号", dataIndex: "refundNo" },
              { title: "业务", render: (_, r) => `${r.bizType ?? ""} ${r.bizNo ?? ""}` },
              { title: "金额", dataIndex: "amount", render: money },
              {
                title: "状态",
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
