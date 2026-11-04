import { useQuery, useQueryClient } from "@tanstack/react-query";
import { App, Button, Card, Form, Input, Modal, Select, Space, Table, Tag } from "antd";
import { useState } from "react";
import { useStaffSession } from "../../session";
import { COMP_STATUS, csApi, errorText, money, time, type CompensationFilter, type CompensationItem } from "./csApi";

const SOURCE: Record<string, string> = {
  GOODWILL: "安抚",
  AFTERSALE_ARBITRATION: "售后裁决",
  COMPLAINT_RULING: "投诉判定",
  PROMISE_BREACH: "服务承诺",
};

/**
 * 赔付单（管理后台 #26）：列表（状态、来源、订单）；待审批的可审批或驳回（审批人不得为发起人，第 3 级须两人依次复核，由后端判定）；
 * 已通过的人工打款与赔付券改人工打款的待登记单可登记打款凭证号（财务）。审批阈值只读展示。
 */
export function CompensationsPage() {
  const qc = useQueryClient();
  const { message } = App.useApp();
  const session = useStaffSession();
  const perms = new Set(session.data?.permissions ?? []);
  const canApprove = perms.has("*") || perms.has("cs:compensation:approve");
  const canPayout = perms.has("*") || perms.has("cs:compensation:payout");
  const [filter, setFilter] = useState<CompensationFilter>({ status: "PENDING_APPROVAL" });
  const [page, setPage] = useState(1);
  const [payout, setPayout] = useState<CompensationItem>();
  const list = useQuery({ queryKey: ["cs-comps", filter, page], queryFn: () => csApi.compensations(filter, page) });
  const rules = useQuery({ queryKey: ["cs-comp-rules"], queryFn: csApi.rules });
  const refresh = () => qc.invalidateQueries({ queryKey: ["cs-comps"] });
  const approve = async (no: string, approved: boolean) => {
    try {
      await csApi.approve(no, approved);
      message.success(approved ? "已审批" : "已驳回");
      await refresh();
    } catch (e) {
      message.error(errorText(e, "操作失败"));
    }
  };
  return (
    <Card title="赔付单">
      <Form
        layout="inline"
        style={{ marginBottom: 16 }}
        initialValues={filter}
        onFinish={(v: CompensationFilter) => {
          setPage(1);
          setFilter({ ...v });
        }}
      >
        <Form.Item name="status" label="状态">
          <Select
            allowClear
            aria-label="状态"
            style={{ width: 140 }}
            options={Object.entries(COMP_STATUS).map(([value, s]) => ({ value, label: s.label }))}
          />
        </Form.Item>
        <Form.Item name="sourceType" label="来源">
          <Select
            allowClear
            aria-label="来源"
            style={{ width: 120 }}
            options={Object.entries(SOURCE).map(([value, label]) => ({ value, label }))}
          />
        </Form.Item>
        <Form.Item name="orderNo" label="订单号">
          <Input allowClear aria-label="订单号" />
        </Form.Item>
        <Button type="primary" htmlType="submit">
          查询
        </Button>
      </Form>
      <Table<CompensationItem>
        rowKey="compensationNo"
        loading={list.isPending}
        dataSource={list.data?.items}
        pagination={{ current: page, pageSize: 20, total: list.data?.total, onChange: setPage }}
        columns={[
          { title: "赔付单", dataIndex: "compensationNo" },
          { title: "来源", dataIndex: "sourceType", render: (v: string) => SOURCE[v] ?? v },
          { title: "工单", dataIndex: "caseNo" },
          { title: "买家", dataIndex: "userId" },
          { title: "金额", dataIndex: "amount", render: money },
          { title: "方式", dataIndex: "payoutMethod", render: (v: string) => (v === "COUPON" ? "赔付券" : "人工打款") },
          { title: "级别", dataIndex: "approvalLevel" },
          {
            title: "审批",
            key: "approvers",
            render: (_: unknown, r: CompensationItem) =>
              [r.createdBy && `发起 ${r.createdBy}`, r.approvedBy && `审批 ${r.approvedBy}`, r.secondApprovedBy && `复核 ${r.secondApprovedBy}`]
                .filter(Boolean)
                .join(" / "),
          },
          {
            title: "状态",
            dataIndex: "status",
            render: (v: string) => <Tag color={COMP_STATUS[v]?.color}>{COMP_STATUS[v]?.label ?? v}</Tag>,
          },
          { title: "创建时间", dataIndex: "createdAt", render: time },
          {
            title: "操作",
            key: "ops",
            render: (_: unknown, r: CompensationItem) => (
              <Space>
                {r.status === "PENDING_APPROVAL" && canApprove && (
                  <>
                    <Button size="small" type="primary" onClick={() => approve(r.compensationNo ?? "", true)}>
                      通过
                    </Button>
                    <Button size="small" danger onClick={() => approve(r.compensationNo ?? "", false)}>
                      驳回
                    </Button>
                  </>
                )}
                {canPayout && (r.status === "PENDING_PAYOUT" || (r.status === "APPROVED" && r.payoutMethod === "MANUAL_PAYOUT")) && (
                  <Button size="small" onClick={() => setPayout(r)}>
                    登记打款
                  </Button>
                )}
              </Space>
            ),
          },
        ]}
      />
      <h4>审批阈值</h4>
      <ul>
        {(rules.data ?? []).map((r) => (
          <li key={`${r.type}-${r.level}`}>
            {SOURCE[r.type ?? ""] ?? r.type} 第 {r.level} 级：≤ {money(r.maxAmount)}（{r.approverRole}）
          </li>
        ))}
      </ul>
      {payout && <PayoutModal item={payout} onClose={() => setPayout(undefined)} onDone={refresh} />}
    </Card>
  );
}

function PayoutModal({ item, onClose, onDone }: { item: CompensationItem; onClose: () => void; onDone: () => void }) {
  const { message } = App.useApp();
  const [form] = Form.useForm<{ payoutRef: string }>();
  return (
    <Modal
      open
      title={`登记打款：${item.compensationNo}`}
      onCancel={onClose}
      onOk={async () => {
        const v = await form.validateFields();
        try {
          await csApi.payout(item.compensationNo ?? "", v.payoutRef);
          message.success("已登记");
          onDone();
          onClose();
        } catch (e) {
          message.error(errorText(e, "登记失败"));
        }
      }}
    >
      <Form form={form} layout="vertical">
        <Form.Item name="payoutRef" label="打款凭证号" rules={[{ required: true, message: "请输入凭证号" }]}>
          <Input aria-label="打款凭证号" />
        </Form.Item>
      </Form>
    </Modal>
  );
}
