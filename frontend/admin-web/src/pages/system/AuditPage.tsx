import { useQuery } from "@tanstack/react-query";
import { Card, Input, Table } from "antd";
import { useState } from "react";
import { adminApi, type AuditItem } from "../../api";
import { codeText, label } from "../../dict";
import { AUDIT_ACTION, AUDIT_TARGET } from "./auditActions";
import { t } from "../../i18n";

/** 审计日志：敏感操作只追加记录；可按动作筛选。 */
export function AuditPage() {
  const [page, setPage] = useState(1);
  const [action, setAction] = useState<string>();
  const logs = useQuery({ queryKey: ["admin-audit", page, action], queryFn: () => adminApi.auditLogs(page, 50, action) });
  return (
    <Card
      title={t("审计日志")}
      extra={<Input.Search placeholder={t("按动作筛选，如 system:account:create")} allowClear onSearch={(v) => { setPage(1); setAction(v || undefined); }} style={{ width: 320 }} aria-label={t("按动作筛选")} />}
    >
      <Table<AuditItem>
        rowKey="id"
        loading={logs.isPending}
        dataSource={logs.data?.items}
        pagination={{ current: page, pageSize: 50, total: logs.data?.total, onChange: setPage }}
        columns={[
          { title: t("时间"), dataIndex: "createdAt", render: (v: string) => (v ? new Date(v).toLocaleString("zh-CN") : "") },
          { title: t("操作人"), dataIndex: "accountId" },
          { title: t("动作"), dataIndex: "action", render: (v?: string) => codeText(AUDIT_ACTION, v) },
          { title: t("对象"), render: (_, r) => `${label(AUDIT_TARGET, r.targetType)} ${r.targetId ?? ""}`.trim() },
          { title: t("详情"), dataIndex: "detail", render: (d: unknown) => <code>{JSON.stringify(d)}</code> },
        ]}
      />
    </Card>
  );
}
