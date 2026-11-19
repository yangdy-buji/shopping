import { Table, Tag } from "antd";
import type { ListingIssue } from "../../api";
import { t } from "../../i18n";

/** 提交状态的中文标签与颜色（设计“提交状态”状态图）。 */
export const STATUS: Record<string, { label: string; color: string }> = {
  SUBMITTED: { label: t("已提交"), color: "default" },
  VALIDATION_FAILED: { label: t("校验未通过"), color: "red" },
  IN_REVIEW: { label: t("审核中"), color: "blue" },
  REJECTED: { label: t("已驳回"), color: "volcano" },
  APPROVED: { label: t("已通过"), color: "green" },
  PUBLISHED: { label: t("已上架"), color: "cyan" },
  WITHDRAWN: { label: t("已撤回"), color: "default" },
  SUPERSEDED: { label: t("已被新版本取代"), color: "default" },
};

export const CLIENT: Record<string, string> = {
  API: t("开放接口"),
  MCP: "MCP",
  AGENT_INTERNAL: t("站内发品助手"),
  WORKBENCH: t("工作台导入"),
  SELECTION: t("智能选品"),
};

export function StatusTag({ status }: { status?: string }) {
  const s = STATUS[status ?? ""] ?? { label: status ?? "-", color: "default" };
  return <Tag color={s.color}>{s.label}</Tag>;
}

/** 问题的位置：头部字段路径或章节，加行号。 */
export function locationText(issue: ListingIssue): string {
  const loc = issue.location;
  if (!loc) return "-";
  const where = loc.kind === "SECTION" ? `## ${loc.section ?? t("（全文）")}` : (loc.path ?? t("（头部）"));
  return loc.line ? t("{{where}} · 第 {{line}} 行", { where, line: loc.line }) : where;
}

/** 行号 → 该行最严重的问题级别（用于原文高亮）。 */
export function lineSeverity(issues: ListingIssue[]): Map<number, "ERROR" | "WARNING"> {
  const m = new Map<number, "ERROR" | "WARNING">();
  for (const i of issues) {
    const line = i.location?.line;
    if (!line) continue;
    if (i.severity === "ERROR" || !m.has(line)) m.set(line, i.severity === "ERROR" ? "ERROR" : "WARNING");
  }
  return m;
}

/** 问题列表（按字段或章节定位）；点击一行回调其行号。 */
export function IssueTable({ issues, onSelect }: { issues: ListingIssue[]; onSelect?: (line?: number) => void }) {
  return (
    <Table<ListingIssue>
      size="small"
      rowKey={(i) => `${i.code}-${i.location?.path ?? i.location?.section}-${i.location?.line}-${i.message}`}
      dataSource={issues}
      pagination={false}
      locale={{ emptyText: t("没有问题") }}
      onRow={(i) => ({ onClick: () => onSelect?.(i.location?.line), style: { cursor: onSelect ? "pointer" : undefined } })}
      columns={[
        {
          title: t("级别"),
          dataIndex: "severity",
          width: 80,
          render: (s: string) => (s === "ERROR" ? <Tag color="red">{t("错误")}</Tag> : <Tag color="gold">{t("提示")}</Tag>),
        },
        { title: t("代码"), dataIndex: "code", width: 220, render: (c: string) => <code>{c}</code> },
        { title: t("位置"), render: (_, i) => locationText(i) },
        { title: t("说明"), dataIndex: "message" },
        { title: t("期望"), dataIndex: "expected", render: (e?: string) => e ?? "" },
      ]}
    />
  );
}

/** Markdown 原文（带行号），有问题的行高亮，选中的行加框。 */
export function MarkdownSource({ markdown, issues, selected }: { markdown: string; issues: ListingIssue[]; selected?: number }) {
  const marks = lineSeverity(issues);
  return (
    <pre aria-label={t("Markdown 原文")} style={{ fontSize: 12, lineHeight: 1.6, background: "#fafafa", padding: 8, overflow: "auto", maxHeight: 640 }}>
      {markdown.split("\n").map((text, idx) => {
        const n = idx + 1;
        const sev = marks.get(n);
        return (
          <div
            key={n}
            id={`md-line-${n}`}
            data-severity={sev}
            data-selected={selected === n ? "true" : undefined}
            style={{
              background: sev === "ERROR" ? "#fff1f0" : sev === "WARNING" ? "#fffbe6" : undefined,
              outline: selected === n ? "2px solid #1677ff" : undefined,
            }}
          >
            <span style={{ display: "inline-block", width: 40, color: "#999", userSelect: "none" }}>{n}</span>
            {text}
          </div>
        );
      })}
    </pre>
  );
}
