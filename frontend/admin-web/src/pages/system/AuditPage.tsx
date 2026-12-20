import { useQuery } from "@tanstack/react-query";
import { Card, Input, Table, Tooltip, Typography } from "antd";
import { useState } from "react";
import { adminApi, type AuditItem } from "../../api";
import { label } from "../../dict";
import { AUDIT_ACTION, AUDIT_TARGET } from "./auditActions";
import { t } from "../../i18n";
import { useStaffNames } from "./useStaffNames";
import { formatSiteTime } from "../../siteTime";

const isEmptyDetail = (d: unknown) => d == null || (typeof d === "object" && Object.keys(d as object).length === 0);

/** 审计日志：敏感操作只追加记录；可按动作筛选。列表在一屏内滚动，详情单行省略、展开看格式化内容（UX 改造，变更 iteration-5 #800）。 */
export function AuditPage() {
  const [page, setPage] = useState(1);
  const [size, setSize] = useState(20);
  const [action, setAction] = useState<string>();
  const staffName = useStaffNames();
  const logs = useQuery({ queryKey: ["admin-audit", page, size, action], queryFn: () => adminApi.auditLogs(page, size, action) });
  return (
    <Card
      title={t("审计日志")}
      extra={<Input.Search placeholder={t("按动作筛选")} title={t("填动作原码，如 system:account:create；悬停动作列可看到原码")} allowClear onSearch={(v) => { setPage(1); setAction(v || undefined); }} style={{ width: 200 }} aria-label={t("按动作筛选")} />}
    >
      <Table<AuditItem>
        rowKey="id"
        size="middle"
        sticky={{ offsetHeader: 56 }}
        scroll={{ x: 1060, y: "calc(100vh - 330px)" }}
        loading={logs.isPending}
        dataSource={logs.data?.items}
        pagination={{
          current: page,
          pageSize: size,
          total: logs.data?.total,
          showSizeChanger: true,
          pageSizeOptions: [20, 50, 100],
          showTotal: (n) => t("共 {{n}} 条", { n }),
          onChange: (p, s) => {
            setPage(s !== size ? 1 : p);
            setSize(s);
          },
        }}
        expandable={{
          rowExpandable: (r) => !isEmptyDetail(r.detail),
          expandedRowRender: (r) => (
            <pre style={{ margin: 0, maxHeight: 320, overflow: "auto", whiteSpace: "pre-wrap", wordBreak: "break-all", fontSize: 12 }}>
              {JSON.stringify(r.detail, null, 2)}
            </pre>
          ),
        }}
        columns={[
          { title: t("时间"), dataIndex: "createdAt", width: 165, render: (v: string) => <span style={{ whiteSpace: "nowrap" }}>{v ? formatSiteTime(v) : ""}</span> },
          { title: t("操作人"), dataIndex: "accountId", width: 150, ellipsis: true, render: (v?: string) => staffName(v) },
          {
            title: t("动作"),
            dataIndex: "action",
            width: 210,
            ellipsis: true,
            // 中文说明在前，原码放悬浮提示（筛选框按原码筛）；未登记的原码原样显示
            render: (v?: string) =>
              v && AUDIT_ACTION[v] ? (
                <Tooltip title={v}>
                  <span>{AUDIT_ACTION[v]}</span>
                </Tooltip>
              ) : (
                (v ?? "—")
              ),
          },
          { title: t("对象"), width: 220, ellipsis: true, render: (_, r) => `${label(AUDIT_TARGET, r.targetType)} ${r.targetId ?? ""}`.trim() },
          {
            title: t("详情"),
            dataIndex: "detail",
            ellipsis: true,
            minWidth: 220,
            render: (d: unknown) => (isEmptyDetail(d) ? <Typography.Text type="secondary">—</Typography.Text> : <code>{JSON.stringify(d)}</code>),
          },
        ]}
      />
    </Card>
  );
}
