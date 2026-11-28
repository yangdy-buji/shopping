import { useQuery } from "@tanstack/react-query";
import { errorMessage } from "@yuanyuan/api-client";
import { Alert, Button, Card, Descriptions, InputNumber, Select, Space, Table, Tabs, Tag, Typography } from "antd";
import { useMemo, useState } from "react";
import { Link, useNavigate } from "react-router";
import { t } from "../../i18n";
import { selectionApi, type ListingView, type PipelineRunView, type Recommendation } from "./selectionApi";
import { AI_ACTION, Dimensions, errorText, LabelTag, ListingStatusTag, money, OUTLOOK, pct, score, STEP, Thumb, time } from "./selectionUi";

const RUN_STATUS: Record<string, { label: string; color?: string }> = {
  SUCCEEDED: { label: t("成功"), color: "green" },
  FAILED: { label: t("失败"), color: "red" },
  RUNNING: { label: t("进行中"), color: "processing" },
};

/** AI 结论：前景 + 建议；报告未生成时打标记（不在前列的不请求报告）。 */
function AiConclusion({ r }: { r: Recommendation }) {
  if (r.reportStatus === "NOT_GENERATED") return <Tag color="orange">{t("AI 报告未生成")}</Tag>;
  if (r.reportStatus === "NOT_REQUESTED") return <Typography.Text type="secondary">{t("未请求 AI 报告")}</Typography.Text>;
  if (!r.outlook && !r.aiRecommendation) return <>-</>;
  return (
    <Space size={4} wrap>
      {r.outlook && <LabelTag map={OUTLOOK} value={r.outlook} />}
      {r.aiRecommendation && <LabelTag map={AI_ACTION} value={r.aiRecommendation} />}
    </Space>
  );
}

function RunSummary({ run }: { run: PipelineRunView }) {
  return (
    <Descriptions size="small" column={{ xs: 1, sm: 2, md: 4 }}>
      <Descriptions.Item label={t("流水线")}>
        <Space size={4}>
          <span>{run.step}</span>
          <LabelTag map={RUN_STATUS} value={run.status} />
        </Space>
      </Descriptions.Item>
      <Descriptions.Item label={t("信号 / 主题")}>{`${run.signalCount} / ${run.topicCount}`}</Descriptions.Item>
      <Descriptions.Item label={t("候选 / 过滤")}>{`${run.candidateCount} / ${run.filteredCount}`}</Descriptions.Item>
      <Descriptions.Item label={t("推荐 / AI 报告")}>{`${run.recommendedCount} / ${run.reportCount}`}</Descriptions.Item>
      <Descriptions.Item label={t("完成时间")}>{time(run.finishedAt)}</Descriptions.Item>
      {run.lastError && (
        <Descriptions.Item label={t("最近错误")}>
          <Typography.Text type="danger">{run.lastError}</Typography.Text>
        </Descriptions.Item>
      )}
    </Descriptions>
  );
}

function Recommendations() {
  const navigate = useNavigate();
  const today = useQuery({ queryKey: ["selection-today"], queryFn: selectionApi.today });
  const [category, setCategory] = useState<string | undefined>();
  const [minScore, setMinScore] = useState<number | null>(null);
  const [minMargin, setMinMargin] = useState<number | null>(null);
  const items = useMemo(() => [...(today.data?.items ?? [])].sort((a, b) => a.rank - b.rank), [today.data]);
  const categories = useMemo(() => [...new Set(items.map((r) => r.categoryId).filter((c): c is string => !!c))].sort(), [items]);
  const rows = items.filter(
    (r) =>
      (!category || r.categoryId === category) &&
      (minScore === null || (r.total ?? -Infinity) >= minScore) &&
      (minMargin === null || (r.marginRate ?? -Infinity) * 100 >= minMargin),
  );
  const d = today.data;

  return (
    <Space direction="vertical" size="middle" style={{ width: "100%" }}>
      {today.error && <Alert type="error" showIcon message={errorMessage(today.error, t("加载失败"))} />}
      {d && !d.enabled && <Alert type="warning" showIcon message={t("智能选品未开启（开关 selection.enabled），本页只读")} />}
      {d && d.enabled && !d.listingEnabled && <Alert type="info" showIcon message={t("一键上架未开启，只能观察 / 驳回")} />}
      {d && (
        <Card size="small" title={t("{{date}} 流水线", { date: d.bizDate })}>
          {d.run ? <RunSummary run={d.run} /> : <Typography.Text type="secondary">{t("今天的流水线还没有运行")}</Typography.Text>}
        </Card>
      )}
      <Space wrap>
        <Select
          aria-label={t("类目")}
          allowClear
          placeholder={t("全部类目")}
          value={category}
          onChange={(v) => setCategory(v)}
          options={categories.map((c) => ({ value: c, label: c }))}
          style={{ width: 180 }}
        />
        <InputNumber aria-label={t("最低分数")} placeholder={t("最低分数")} min={0} max={100} value={minScore} onChange={(v) => setMinScore(v)} style={{ width: 120 }} />
        <InputNumber
          aria-label={t("最低毛利率 %")}
          placeholder={t("最低毛利率 %")}
          min={-100}
          max={100}
          value={minMargin}
          onChange={(v) => setMinMargin(v)}
          style={{ width: 140 }}
        />
        <Typography.Text type="secondary">{t("共 {{n}} 条", { n: rows.length })}</Typography.Text>
      </Space>
      <Table<Recommendation>
        size="middle"
        sticky={{ offsetHeader: 56 }}
        scroll={{ x: "max-content", y: "calc(100vh - 404px)" }}
        rowKey="candidateId"
        loading={today.isLoading}
        dataSource={rows}
        pagination={{ pageSize: 50, showSizeChanger: true, hideOnSinglePage: true }}
        onRow={(r) => ({ onClick: () => navigate(`/selection/candidates/${r.candidateId}`), style: { cursor: "pointer" } })}
        expandable={{ expandedRowRender: (r) => <Dimensions dims={r.dimensions} />, rowExpandable: (r) => !!r.dimensions?.length }}
        columns={[
          { title: t("名次"), dataIndex: "rank", width: 60 },
          { title: t("货源图"), render: (_, r) => <Thumb url={r.imageUrl} /> },
          { title: t("趋势主题"), render: (_, r) => r.topicName ?? "-" },
          { title: t("类目"), render: (_, r) => r.categoryId ?? "-" },
          { title: t("标题"), render: (_, r) => <Typography.Text style={{ maxWidth: 280 }} ellipsis={{ tooltip: r.title }}>{r.title ?? "-"}</Typography.Text> },
          { title: t("到手成本"), render: (_, r) => money(r.landedCost), align: "right" as const },
          { title: t("建议价"), render: (_, r) => money(r.suggestedPrice), align: "right" as const },
          { title: t("毛利率"), render: (_, r) => pct(r.marginRate), align: "right" as const },
          { title: t("综合分"), render: (_, r) => score(r.total), align: "right" as const },
          { title: t("AI 结论"), render: (_, r) => <AiConclusion r={r} /> },
        ]}
      />
    </Space>
  );
}

function Listings() {
  const navigate = useNavigate();
  const [status, setStatus] = useState<string | undefined>();
  const listings = useQuery({ queryKey: ["selection-listings", status], queryFn: () => selectionApi.listings(status, 50) });
  return (
    <Space direction="vertical" size="middle" style={{ width: "100%" }}>
      {listings.error && <Alert type="error" showIcon message={errorMessage(listings.error, t("加载失败"))} />}
      <Space wrap>
        <Select
          aria-label={t("状态")}
          allowClear
          placeholder={t("全部状态")}
          value={status}
          onChange={(v) => setStatus(v)}
          options={[
            { value: "RUNNING", label: t("进行中") },
            { value: "WAITING", label: t("等待中") },
            { value: "FAILED", label: t("失败") },
            { value: "LISTED", label: t("已上架") },
            { value: "ABORTED", label: t("已终止") },
          ]}
          style={{ width: 160 }}
        />
        <Button onClick={() => void listings.refetch()}>{t("刷新")}</Button>
      </Space>
      <Table<ListingView>
        size="small"
        rowKey="decisionId"
        loading={listings.isLoading}
        dataSource={listings.data ?? []}
        pagination={{ pageSize: 20, hideOnSinglePage: true }}
        scroll={{ x: true }}
        onRow={(l) => ({ onClick: () => navigate(`/selection/candidates/${l.candidateId}`), style: { cursor: "pointer" } })}
        columns={[
          { title: t("标题"), render: (_, l) => l.title ?? "-" },
          { title: t("售价"), render: (_, l) => money(l.price), align: "right" as const },
          { title: t("库存上限"), dataIndex: "stockCap", align: "right" as const },
          { title: t("状态"), render: (_, l) => <ListingStatusTag listing={l} /> },
          { title: t("当前步骤"), render: (_, l) => STEP[l.currentStep] ?? l.currentStep },
          { title: t("失败原因"), render: (_, l) => (l.lastError ? <Typography.Text type="danger">{errorText(l.lastError)}</Typography.Text> : "-") },
          { title: t("创建时间"), render: (_, l) => time(l.createdAt) },
        ]}
      />
    </Space>
  );
}

/**
 * 智能选品 / 今日推荐（平台 SPI 计划 X3 步骤 1；选品页「人工确认与一键上架」）：按名次列出今日推荐（已排除上架中、观察期内、已驳回的候选），
 * 前端按类目、最低分数、最低毛利率筛选；点行进入候选详情。第二个页签是一键上架的进度列表。查看 selection:read。
 */
export function TodayPage() {
  return (
    <Space direction="vertical" size="large" style={{ width: "100%" }}>
      <Space style={{ justifyContent: "space-between", width: "100%" }}>
        <Typography.Title level={4} style={{ margin: 0 }}>
          {t("今日推荐")}
        </Typography.Title>
        <Space>
          <Link to="/selection/reviews">{t("上架复盘")}</Link>
          <Link to="/selection/ai-stats">{t("AI 采纳率与命中率")}</Link>
        </Space>
      </Space>
      <Tabs
        items={[
          { key: "today", label: t("推荐列表"), children: <Recommendations /> },
          { key: "listings", label: t("上架进度"), children: <Listings /> },
        ]}
      />
    </Space>
  );
}
