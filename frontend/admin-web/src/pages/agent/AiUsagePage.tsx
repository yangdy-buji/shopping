import { useQuery } from "@tanstack/react-query";
import { errorMessage } from "@yuanyuan/api-client";
import { Alert, Card, Progress, Space, Statistic, Table, Tag } from "antd";
import { t as tr } from "../../i18n";
import { agentApi, type AiRoleUsage } from "./agentApi";

/** AI 角色名（与收件箱的角色筛选一致；没登记的显示原名）。 */
const ROLE_LABEL: Record<string, string> = {
  cs: tr("客服"),
  "order-steward": tr("订单管家"),
  pricing: tr("定价员"),
  selector: tr("选品员"),
  editor: tr("商品编辑"),
  marketer: tr("营销员"),
  finance: tr("财务助理"),
  "b2b-chat": tr("B2B 聊天接待"),
};

const usd = (v?: number | null) => `$${(v ?? 0).toFixed(2)}`;

function percent(spent?: number, limit?: number | null): number | undefined {
  if (!limit) return undefined;
  return Math.min(100, Math.round(((spent ?? 0) / limit) * 100));
}

/**
 * 「平台配置 → AI 花费」（变更 5-#795，用户 2026-11-28 决定）：只读显示本业务月 AI 已用、月度总预算（agent.ai.monthly-budget-usd）
 * 与各角色子预算（agent.ai.role-budget.*）的已用与上限。改预算在「参数与功能开关」里改 sys_config。
 */
export function AiUsagePage() {
  const q = useQuery({ meta: { silentError: true }, queryKey: ["agent-ai-usage"], queryFn: agentApi.aiUsage });
  const u = q.data;
  const total = percent(u?.spentUsd, u?.budgetUsd);
  return (
    <Card title={tr("AI 花费")}>
      <Alert
        type="info"
        showIcon
        style={{ marginBottom: 16 }}
        message={tr("按业务月（站点业务日时区）统计每次 AI 调用的实际花费。预算在「参数与功能开关」里改：月度总预算 agent.ai.monthly-budget-usd，角色子预算 agent.ai.role-budget.角色名；用完后该范围的 AI 调用会被拒绝。")}
      />
      {q.isError && <Alert type="error" showIcon style={{ marginBottom: 16 }} message={errorMessage(q.error, tr("加载失败"))} />}
      {u && (
        <>
          {!u.aiEnabled && <Alert type="warning" showIcon style={{ marginBottom: 16 }} message={tr("AI 调用未开启（开关 agent.ai），不会产生新的花费")} />}
          <Space wrap size="large" style={{ marginBottom: 16 }}>
            <Statistic title={tr("本月已用（{{month}}）", { month: u.month ?? "" })} value={u.spentUsd ?? 0} precision={2} prefix="$" />
            <Statistic title={tr("月度总预算")} value={u.budgetUsd ?? 0} precision={2} prefix="$" />
            {total !== undefined && <Progress style={{ width: 220 }} percent={total} status={u.exhausted ? "exception" : "normal"} />}
            {u.exhausted && <Tag color="red">{tr("总预算已用完，AI 调用停用")}</Tag>}
          </Space>
          <Table<AiRoleUsage>
            rowKey="role"
            size="small"
            pagination={false}
            dataSource={u.roles ?? []}
            locale={{ emptyText: tr("本月还没有 AI 花费") }}
            columns={[
              {
                title: tr("角色"),
                dataIndex: "role",
                render: (v: string) => (ROLE_LABEL[v] ? tr("{{name}}（{{code}}）", { name: ROLE_LABEL[v], code: v }) : v),
              },
              { title: tr("已用"), dataIndex: "spentUsd", render: (v?: number) => usd(v) },
              {
                title: tr("子预算"),
                dataIndex: "limitUsd",
                render: (v?: number | null) => (v == null ? tr("未单独设置（只受总预算限制）") : usd(v)),
              },
              {
                title: tr("使用比例"),
                key: "pct",
                render: (_: unknown, r: AiRoleUsage) => {
                  const p = percent(r.spentUsd, r.limitUsd);
                  return p === undefined ? "—" : <Progress style={{ width: 160 }} size="small" percent={p} status={r.exhausted ? "exception" : "normal"} />;
                },
              },
              {
                title: tr("状态"),
                key: "state",
                render: (_: unknown, r: AiRoleUsage) => (r.exhausted ? <Tag color="red">{tr("已用完")}</Tag> : <Tag color="green">{tr("可用")}</Tag>),
              },
            ]}
          />
        </>
      )}
    </Card>
  );
}
