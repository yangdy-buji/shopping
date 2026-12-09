import { useQuery } from "@tanstack/react-query";
import { errorMessage } from "@yuanyuan/api-client";
import { Alert, Card, Segmented, Space, Table } from "antd";
import { useState } from "react";
import { Link } from "react-router";
import { t } from "../../i18n";
import { reviewApi, type MonthStats, type SourceReliability } from "./reviewApi";
import { REVIEW_REC } from "./ReviewsPage";
import { AI_ACTION, pct } from "./selectionUi";

const REC_LABEL = (r: string): string => {
  if (r === "ALL") return t("合计");
  return AI_ACTION[r]?.label ?? REVIEW_REC[r]?.label ?? r;
};

const rate = (v?: number | null) => (v === null || v === undefined ? "-" : pct(v));

function StatsTable({ rows }: { rows: MonthStats[] }) {
  return (
    <Table<MonthStats>
      size="small"
      rowKey={(r) => `${r.month}|${r.recommendation}`}
      dataSource={rows}
      pagination={false}
      scroll={{ x: true }}
      locale={{ emptyText: t("暂无数据") }}
      columns={[
        { title: t("月份"), dataIndex: "month" },
        { title: t("AI 建议"), render: (_, r) => REC_LABEL(r.recommendation) },
        { title: t("数量"), dataIndex: "total", align: "right" as const },
        { title: t("已处理"), dataIndex: "acted", align: "right" as const },
        { title: t("采纳"), dataIndex: "adopted", align: "right" as const },
        { title: t("采纳率"), render: (_, r) => rate(r.adoptionRate), align: "right" as const },
        { title: t("AI 可评估"), dataIndex: "aiEvaluated", align: "right" as const },
        { title: t("AI 命中"), dataIndex: "aiHits", align: "right" as const },
        { title: t("AI 命中率"), render: (_, r) => rate(r.aiHitRate), align: "right" as const },
        { title: t("人工可评估"), dataIndex: "humanEvaluated", align: "right" as const },
        { title: t("人工命中"), dataIndex: "humanHits", align: "right" as const },
        { title: t("人工命中率"), render: (_, r) => rate(r.humanHitRate), align: "right" as const },
      ]}
    />
  );
}

/**
 * 智能选品 / AI 采纳率与命中率（平台 SPI 计划 X4 步骤 4；选品页「上架后复盘」两个放权指标）：按月、按决策类型（上架决策、复盘建议）与 AI 建议，
 * AI 与人工命中率并排；下方各热度来源的可信度。数据由任务 selection.hit-rate 每天重算。查看 selection:read。
 */
export function AiStatsPage() {
  const [months, setMonths] = useState(6);
  const q = useQuery({ meta: { silentError: true }, queryKey: ["selection-ai-stats", months], queryFn: () => reviewApi.aiStats(months) });
  const rows = q.data?.months ?? [];
  return (
    <Card
      title={t("AI 采纳率与命中率")}
      extra={
        <Space size={16}>
          <Segmented
            value={months}
            onChange={(v) => setMonths(Number(v))}
            options={[
              { label: t("近 3 个月"), value: 3 },
              { label: t("近 6 个月"), value: 6 },
              { label: t("近 12 个月"), value: 12 },
            ]}
          />
          <Link to="/selection/reviews">{t("上架复盘")}</Link>
        </Space>
      }
    >
      <Space direction="vertical" size={16} style={{ width: "100%" }}>
        <Alert
          type="info"
          showIcon
          message={t("口径")}
          description={t("命中 = 30 天后销量达到预期下沿（AI 建议上架且达到、建议观察或跳过且未达到为命中；复盘建议下架且未达到、其余建议且达到为命中）。观察 / 驳回的商品没有实际结果，不计入；采纳下架后的不评估。")}
        />
        {q.data && !q.data.enabled && <Alert type="info" showIcon message={t("上架后复盘未开启")} />}
        {q.error && <Alert type="error" message={errorMessage(q.error, t("加载失败"))} />}
        <Card size="small" title={t("上架决策")}>
          <StatsTable rows={rows.filter((r) => r.kind === "LISTING")} />
        </Card>
        <Card size="small" title={t("复盘建议")}>
          <StatsTable rows={rows.filter((r) => r.kind === "REVIEW")} />
        </Card>
        <Card size="small" title={t("来源可信度（近 6 个月由该来源支撑上架的商品 30 天达到预期的比例）")}>
          <Table<SourceReliability>
            size="small"
            rowKey="sourceCode"
            dataSource={q.data?.sources ?? []}
            pagination={false}
            locale={{ emptyText: t("暂无数据") }}
            columns={[
              { title: t("来源"), dataIndex: "sourceCode" },
              { title: t("可评估"), dataIndex: "evaluated", align: "right" as const },
              { title: t("达到预期"), dataIndex: "met", align: "right" as const },
              { title: t("可信度"), render: (_, s) => rate(s.reliability), align: "right" as const },
            ]}
          />
        </Card>
      </Space>
    </Card>
  );
}
