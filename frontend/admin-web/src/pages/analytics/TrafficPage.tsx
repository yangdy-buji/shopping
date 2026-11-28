import { useQuery } from "@tanstack/react-query";
import { errorMessage } from "@yuanyuan/api-client";
import { Alert, Card, Empty, Input, Radio, Space, Table, Tabs, Tag, Tooltip, Typography } from "antd";
import { useMemo, useState } from "react";
import { t } from "../../i18n";
import { laToday, shiftDay } from "../settlement/FinanceReportsPage";
import { analyticsApi, type ChannelRow, type DailyPoint, type Level, type Model, type SelfReportedRow } from "./analyticsApi";

const MODELS: { value: Model; label: string }[] = [
  { value: "LAST_NON_DIRECT", label: t("最后一次非直接访问") },
  { value: "FIRST", label: t("首次触点") },
  { value: "LINEAR", label: t("线性") },
];

const LEVELS: { value: Level; label: string }[] = [
  { value: "SOURCE", label: t("渠道") },
  { value: "CAMPAIGN", label: t("活动") },
  { value: "CONTENT", label: t("帖子") },
];

const ANSWER_LABEL: Record<string, string> = {
  PINTEREST: "Pinterest",
  INSTAGRAM: "Instagram",
  FACEBOOK: "Facebook",
  TIKTOK: "TikTok",
  GOOGLE: "Google",
  FRIEND: t("朋友推荐"),
  OTHER: t("其他"),
  SKIPPED: t("跳过"),
};

/** 线性模型的订单数是权重和：去掉多余的 0。 */
const num = (v?: string) => (v ? String(Number(v)) : "0");
const dash = (v?: string) => (v ? v : "-");

/** 每日销售额折线（内联 SVG，不引图表库）；每个点带标题，读屏与悬停可读。 */
export function RevenueLine({ points }: { points: DailyPoint[] }) {
  const w = 640;
  const h = 160;
  const pad = 24;
  const values = points.map((p) => Number(p.revenue ?? 0));
  const max = Math.max(1, ...values);
  const x = (i: number) => pad + (points.length <= 1 ? 0 : (i * (w - 2 * pad)) / (points.length - 1));
  const y = (v: number) => h - pad - (v / max) * (h - 2 * pad);
  const path = values.map((v, i) => `${i === 0 ? "M" : "L"}${x(i).toFixed(1)},${y(v).toFixed(1)}`).join(" ");
  return (
    <svg viewBox={`0 0 ${w} ${h}`} width="100%" role="img" aria-label={t("每日销售额")} style={{ maxWidth: w }}>
      <line x1={pad} y1={h - pad} x2={w - pad} y2={h - pad} stroke="currentColor" strokeOpacity={0.2} />
      <path d={path} fill="none" stroke="#1677ff" strokeWidth={2} />
      {points.map((p, i) => (
        <circle key={p.date} cx={x(i)} cy={y(values[i])} r={3} fill="#1677ff">
          <title>{`${p.date} · $${p.revenue ?? "0"} · ${t("订单")} ${num(p.orders)}`}</title>
        </circle>
      ))}
      {points.length > 0 && (
        <>
          <text x={pad} y={h - 6} fontSize={11} fill="currentColor" fillOpacity={0.6}>
            {points[0].date}
          </text>
          <text x={w - pad} y={h - 6} fontSize={11} textAnchor="end" fill="currentColor" fillOpacity={0.6}>
            {points[points.length - 1].date}
          </text>
        </>
      )}
    </svg>
  );
}

function MarginCell({ row }: { row: ChannelRow }) {
  if (!row.margin) return <Typography.Text type="secondary">-</Typography.Text>;
  const partial = Number(row.marginOrders ?? 0) < Number(row.orders ?? 0);
  return partial ? (
    <Tooltip title={t("只含已发货订单（{{shipped}} / {{orders}}）", { shipped: num(row.marginOrders), orders: num(row.orders) })}>
      <span>
        {row.margin} <Tag>{t("部分")}</Tag>
      </span>
    </Tooltip>
  ) : (
    <span>{row.margin}</span>
  );
}

/** 自报来源（支付后问卷）与自动归因并排：每个答案一行，右侧列出同一批订单的自动归因来源。 */
function SelfReported({ rows }: { rows: SelfReportedRow[] }) {
  const grouped = useMemo(() => {
    const m = new Map<string, { answer: string; orders: number; revenue: number; auto: SelfReportedRow[] }>();
    for (const r of rows) {
      const key = r.answer ?? "";
      const g = m.get(key) ?? { answer: key, orders: 0, revenue: 0, auto: [] };
      g.orders += r.orders ?? 0;
      g.revenue += Number(r.revenue ?? 0);
      g.auto.push(r);
      m.set(key, g);
    }
    return [...m.values()].sort((a, b) => b.orders - a.orders);
  }, [rows]);
  return (
    <Table
      size="small"
      rowKey="answer"
      pagination={false}
      dataSource={grouped}
      locale={{ emptyText: <Empty description={t("所选日期内没有问卷回答")} /> }}
      columns={[
        { title: t("自报来源"), render: (_, g) => ANSWER_LABEL[g.answer] ?? g.answer },
        { title: t("订单数"), dataIndex: "orders" },
        { title: t("销售额"), render: (_, g) => g.revenue.toFixed(2) },
        {
          title: t("自动归因（最后一次非直接访问）"),
          render: (_, g) => (
            <Space size={[4, 4]} wrap>
              {g.auto.map((a) => (
                <Tag key={a.autoSource || "-"}>{`${a.autoSource || t("未归因")} ${a.orders}`}</Tag>
              ))}
            </Space>
          ),
        },
      ]}
    />
  );
}

/**
 * 营销 / 流量分析（平台 SPI 计划 K3；引流页「来源归因」报表、「交易漏斗分析」看板）：按渠道、活动、帖子看点击、访问、订单、销售额、
 * 毛利（只含已发货订单）与新客；归因模型可切换；每日销售额折线；自报来源与自动归因并排；漏斗在接入 PostHog（K2）前显示“未接入”。
 */
export function TrafficPage() {
  const today = laToday();
  const [from, setFrom] = useState(shiftDay(today, -29));
  const [to, setTo] = useState(today);
  const [model, setModel] = useState<Model>("LAST_NON_DIRECT");
  const [level, setLevel] = useState<Level>("SOURCE");
  const channels = useQuery({ queryKey: ["analytics-channels", from, to, model, level], queryFn: () => analyticsApi.channels(from, to, model, level) });
  const daily = useQuery({ queryKey: ["analytics-daily", from, to, model], queryFn: () => analyticsApi.daily(from, to, model) });
  const selfReported = useQuery({ queryKey: ["analytics-self", from, to], queryFn: () => analyticsApi.selfReported(from, to) });
  const funnel = useQuery({ queryKey: ["analytics-funnel", from, to], queryFn: () => analyticsApi.funnel(from, to) });
  const error = channels.error ?? daily.error ?? selfReported.error;

  return (
    <Space direction="vertical" size={16} style={{ width: "100%" }}>
      <Typography.Title level={4} style={{ margin: 0 }}>
        {t("流量分析")}
      </Typography.Title>
      <Space wrap align="center">
        <Input type="date" aria-label={t("开始日期")} value={from} onChange={(e) => e.target.value && setFrom(e.target.value)} style={{ width: 170 }} />
        <span>~</span>
        <Input type="date" aria-label={t("结束日期")} value={to} onChange={(e) => e.target.value && setTo(e.target.value)} style={{ width: 170 }} />
        <Radio.Group aria-label={t("归因模型")} value={model} onChange={(e) => setModel(e.target.value)} optionType="button" options={MODELS} />
        <Radio.Group aria-label={t("层级")} value={level} onChange={(e) => setLevel(e.target.value)} optionType="button" options={LEVELS} />
      </Space>
      <Typography.Text type="secondary">{t("日期按洛杉矶业务日；数据每小时汇总一次。销售额为商品金额减优惠（不含运费与税）。")}</Typography.Text>
      {error && <Alert type="error" showIcon message={errorMessage(error, t("加载失败"))} />}
      <Card size="small" title={t("每日销售额")}>
        {daily.data?.length ? <RevenueLine points={daily.data} /> : <Empty />}
      </Card>
      <Card size="small">
        <Tabs
          size="small"
          items={[
            {
              key: "channels",
              label: t("渠道明细"),
              forceRender: true,
              children: (
                <Table<ChannelRow>
                  size="middle"
                  sticky={{ offsetHeader: 56 }}
                  loading={channels.isLoading}
                  rowKey={(r) => `${r.source}|${r.medium}|${r.campaign}|${r.content}`}
                  dataSource={channels.data ?? []}
                  pagination={{ pageSize: 50, showSizeChanger: true, showTotal: (n) => t("共 {{n}} 条", { n }) }}
                  scroll={{ x: "max-content", y: "calc(100vh - 344px)" }}
                  columns={[
                    { title: t("来源"), dataIndex: "source" },
                    { title: t("媒介"), render: (_, r) => dash(r.medium) },
                    ...(level !== "SOURCE" ? [{ title: t("活动"), render: (_: unknown, r: ChannelRow) => dash(r.campaign) }] : []),
                    ...(level === "CONTENT" ? [{ title: t("帖子"), render: (_: unknown, r: ChannelRow) => dash(r.content) }] : []),
                    { title: t("点击"), dataIndex: "clicks", align: "right" as const },
                    { title: t("访问"), dataIndex: "sessions", align: "right" as const },
                    { title: t("订单"), render: (_, r) => num(r.orders), align: "right" as const },
                    { title: t("销售额"), dataIndex: "revenue", align: "right" as const },
                    { title: t("毛利"), render: (_, r) => <MarginCell row={r} />, align: "right" as const },
                    { title: t("新客"), dataIndex: "newCustomers", align: "right" as const },
                  ]}
                />
              ),
            },
            {
              key: "self",
              label: t("自报来源与自动归因"),
              forceRender: true,
              children: (
                <>
                  <SelfReported rows={selfReported.data ?? []} />
                </>
              ),
            },
            {
              key: "funnel",
              label: t("交易漏斗"),
              forceRender: true,
              children: (
                <>
                  {funnel.data?.connected ? (
                    <Table
                      size="small"
                      rowKey="step"
                      pagination={false}
                      dataSource={funnel.data.steps ?? []}
                      columns={[
                        { title: t("步骤"), dataIndex: "step" },
                        { title: t("人数"), dataIndex: "count", align: "right" as const },
                      ]}
                    />
                  ) : (
                    <Alert type="info" showIcon message={t("未接入")} description={t("漏斗数据来自 PostHog，接入并打开开关后每天更新。")} />
                  )}
                </>
              ),
            },
          ]}
        />
      </Card>
    </Space>
  );
}
