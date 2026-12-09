import { useQuery, useQueryClient } from "@tanstack/react-query";
import { App, Card, Form, Input, Select, Space, Table, Tag } from "antd";
import { Button, Modal } from "../../ui/async";
import { useState } from "react";
import { useStaffSession } from "../../session";
import { COMP_STATUS, csApi, errorText, money, NOTIFY_ROLE, time, type CompensationFilter, type CompensationItem } from "./csApi";
import { t } from "../../i18n";

const SOURCE: Record<string, string> = {
  GOODWILL: t("安抚"),
  AFTERSALE_ARBITRATION: t("售后裁决"),
  COMPLAINT_RULING: t("投诉判定"),
  PROMISE_BREACH: t("服务承诺"),
};

/** 最高一级的上限是占位大数（如 9999999999999999.99），显示为“不限”。 */
function limitText(m?: { amount?: string }) {
  const n = Number(m?.amount);
  if (!m?.amount || !Number.isFinite(n) || n >= 1e12) return t("不限");
  return `≤ ${money(m)}`;
}

/** 审批角色码（compensation_approval_rule.approver_role：CS_AGENT / CS_LEAD / CS_MANAGER+FINANCE）显示为中文，多个角色用“+”连接。 */
function roleText(code?: string) {
  if (!code) return "—";
  return code
    .split("+")
    .map((c) => NOTIFY_ROLE[c.trim()] ?? c.trim())
    .join(" + ");
}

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
      message.success(approved ? t("已审批") : t("已驳回"));
      await refresh();
    } catch (e) {
      message.error(errorText(e, t("操作失败")));
    }
  };
  return (
    <Card title={t("赔付单")}>
      <Form
        layout="inline"
        style={{ marginBottom: 16, rowGap: 8 }}
        initialValues={filter}
        onFinish={(v: CompensationFilter) => {
          setPage(1);
          setFilter({ ...v });
        }}
      >
        <Form.Item name="status" label={t("状态")}>
          <Select
            allowClear
            aria-label={t("状态")}
            style={{ width: 200 }}
            options={Object.entries(COMP_STATUS).map(([value, s]) => ({ value, label: s.label }))}
          />
        </Form.Item>
        <Form.Item name="sourceType" label={t("来源")}>
          <Select
            allowClear
            aria-label={t("来源")}
            style={{ width: 200 }}
            options={Object.entries(SOURCE).map(([value, label]) => ({ value, label }))}
          />
        </Form.Item>
        <Form.Item name="orderNo" label={t("订单号")}>
          <Input allowClear aria-label={t("订单号")} style={{ width: 200 }} />
        </Form.Item>
        <Button type="primary" htmlType="submit">
          {t("查询")}</Button>
      </Form>
      <Table<CompensationItem>
        rowKey="compensationNo"
        loading={list.isPending}
        dataSource={list.data?.items}
        size="middle"
        sticky={{ offsetHeader: 56 }}
        scroll={{ y: "calc(100vh - 344px)" }}
        pagination={{ current: page, pageSize: 20, total: list.data?.total, onChange: setPage, showSizeChanger: false, showTotal: (n) => t("共 {{n}} 条", { n }) }}
        columns={[
          { title: t("赔付单"), dataIndex: "compensationNo" },
          { title: t("来源"), dataIndex: "sourceType", render: (v: string) => SOURCE[v] ?? v },
          { title: t("工单"), dataIndex: "caseNo" },
          { title: t("买家"), dataIndex: "userId" },
          { title: t("金额"), dataIndex: "amount", render: money },
          { title: t("方式"), dataIndex: "payoutMethod", render: (v: string) => (v === "COUPON" ? t("赔付券") : t("人工打款")) },
          { title: t("级别"), dataIndex: "approvalLevel" },
          {
            title: t("审批"),
            key: "approvers",
            render: (_: unknown, r: CompensationItem) =>
              [r.createdBy && t("发起 {{createdBy}}", { createdBy: r.createdBy }), r.approvedBy && t("审批 {{approvedBy}}", { approvedBy: r.approvedBy }), r.secondApprovedBy && t("复核 {{secondApprovedBy}}", { secondApprovedBy: r.secondApprovedBy })]
                .filter(Boolean)
                .join(" / "),
          },
          {
            title: t("状态"),
            dataIndex: "status",
            render: (v: string) => <Tag color={COMP_STATUS[v]?.color}>{COMP_STATUS[v]?.label ?? v}</Tag>,
          },
          // 人工打款登记的凭证号（财务登记后有值；走查 FC-6，变更 5-#795）
          { title: t("打款凭证"), dataIndex: "payoutRef", render: (v?: string | null) => v || "—" },
          { title: t("创建时间"), dataIndex: "createdAt", render: time },
          {
            title: t("操作"),
            key: "ops",
            render: (_: unknown, r: CompensationItem) => (
              <Space>
                {r.status === "PENDING_APPROVAL" && canApprove && (
                  <>
                    <Button size="small" type="primary" onClick={() => approve(r.compensationNo ?? "", true)}>
                      {t("通过")}</Button>
                    <Button size="small" danger onClick={() => approve(r.compensationNo ?? "", false)}>
                      {t("驳回")}</Button>
                  </>
                )}
                {canPayout && (r.status === "PENDING_PAYOUT" || (r.status === "APPROVED" && r.payoutMethod === "MANUAL_PAYOUT")) && (
                  <Button size="small" onClick={() => setPayout(r)}>
                    {t("登记打款")}</Button>
                )}
              </Space>
            ),
          },
        ]}
      />
      <h4>{t("审批阈值")}</h4>
      <ul>
        {(rules.data ?? []).map((r) => (
          <li key={`${r.type}-${r.level}`}>
            {t("{{source}} 第 {{level}} 级：{{limit}}（{{roles}}）", {
              source: SOURCE[r.type ?? ""] ?? r.type,
              level: r.level,
              limit: limitText(r.maxAmount),
              roles: roleText(r.approverRole),
            })}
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
      title={t("登记打款：{{compensationNo}}", { compensationNo: item.compensationNo })}
      onCancel={onClose}
      onOk={async () => {
        const v = await form.validateFields();
        try {
          await csApi.payout(item.compensationNo ?? "", v.payoutRef);
          message.success(t("已登记"));
          onDone();
          onClose();
        } catch (e) {
          message.error(errorText(e, t("登记失败")));
        }
      }}
    >
      <Form form={form} layout="vertical">
        <Form.Item name="payoutRef" label={t("打款凭证号")} rules={[{ required: true, message: t("请输入凭证号") }]}>
          <Input aria-label={t("打款凭证号")} />
        </Form.Item>
      </Form>
    </Modal>
  );
}
