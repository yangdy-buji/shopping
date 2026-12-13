import { DEFAULT_BUSINESS_ZONE, businessDayOf, currencySymbol, useBusinessZone, useBusinessZoneReady, useChinaSite } from "../../site";
import { useQuery } from "@tanstack/react-query";
import { errorMessage } from "@yuanyuan/api-client";
import { Alert, Button, Card, DatePicker, Select, Space, Table, Tag, Typography } from "antd";
import dayjs from "dayjs";
import { useState } from "react";
import { useNavigate } from "react-router";
import { t } from "../../i18n";
import { PLATFORMS, type PerfMetrics, type PerfPost, type PerfVariant, growthApi } from "./growthApi";
import { platformLabel, publishStatusLabel, statusColor, statusLabel, time } from "./labels";

const MODELS = ["LAST_NON_DIRECT", "FIRST", "LINEAR"] as const;
const modelLabel = (m: string) =>
  ({ LAST_NON_DIRECT: t("最后一次非直接访问"), FIRST: t("首次访问"), LINEAR: t("线性") } as Record<string, string>)[m] ?? m;

/** 站点业务日（YYYY-MM-DD；zone 缺省美国站）。 */
export function siteDay(d: Date, zone: string = DEFAULT_BUSINESS_ZONE): string {
  return businessDayOf(d, zone);
}

/** 指标列；sym 为站点币种符号（销售额、毛利是站点币种的金额）。 */
function metricColumns<T extends { metrics: PerfMetrics }>(sym: string) {
  const money = (v?: string | null) => (v == null ? "-" : `${sym}${v}`);
  return [
    { title: t("曝光"), key: "impressions", render: (_: unknown, r: T) => r.metrics.impressions },
    { title: t("互动"), key: "engagements", render: (_: unknown, r: T) => r.metrics.engagements },
    { title: t("短链点击"), key: "linkClicks", render: (_: unknown, r: T) => r.metrics.linkClicks },
    { title: t("访问"), key: "sessions", render: (_: unknown, r: T) => r.metrics.sessions },
    { title: t("订单"), key: "orders", render: (_: unknown, r: T) => r.metrics.orders },
    { title: t("销售额"), key: "revenue", render: (_: unknown, r: T) => money(r.metrics.revenue) },
    { title: t("毛利"), key: "margin", render: (_: unknown, r: T) => money(r.metrics.margin) },
    { title: t("券兑换"), key: "coupon", render: (_: unknown, r: T) => r.metrics.couponRedemptions },
  ];
}

/**
 * 营销与导购 / 社媒帖子 / 帖子效果（平台 SPI 计划 G4；主计划验收「报表能按帖子看到点击、订单、销售额」）：曝光与互动来自平台指标（累计），
 * 点击、访问、订单、销售额、毛利来自流量分析的日汇总（按变体的 utm_content 对应），券兑换来自渠道券码。日期为站点业务日；入口在社媒帖子页头。
 */
export function PostPerformancePage() {
  const navigate = useNavigate();
  const sym = currencySymbol(useChinaSite());
  const zone = useBusinessZone();
  const zoneReady = useBusinessZoneReady();
  // 缺省日期跟着站点业务日时区算：时区来自会话，首屏时可能还没加载完（先按缺省时区），所以不在 useState 初始化里固定，用户改过才用用户的值
  const today = siteDay(new Date(), zone);
  const [fromPicked, setFrom] = useState<string>();
  const [toPicked, setTo] = useState<string>();
  const from = fromPicked ?? siteDay(new Date(Date.now() - 29 * 86_400_000), zone);
  const to = toPicked ?? today;
  const [model, setModel] = useState<string>("LAST_NON_DIRECT");
  const [platform, setPlatform] = useState<string | undefined>();
  const [campaignId, setCampaignId] = useState<string | undefined>();
  const campaigns = useQuery({ queryKey: ["growth-campaigns"], queryFn: () => growthApi.campaigns() });
  const q = useQuery({ meta: { silentError: true },
    queryKey: ["growth-performance", from, to, model, platform, campaignId],
    queryFn: () => growthApi.performance({ from, to, model, platform, campaignId }),
    enabled: zoneReady,
  });
  const variantColumns = [
    { title: t("平台"), dataIndex: "platform", render: (p: string) => <Tag>{platformLabel(p)}</Tag> },
    { title: t("发布"), dataIndex: "publishStatus", render: (s: string) => publishStatusLabel(s) },
    { title: t("发布时间"), dataIndex: "publishedAt", render: time },
    { title: "utm_content", dataIndex: "utmContent" },
    { title: t("券码"), dataIndex: "couponCode", render: (c?: string | null) => c ?? "-" },
    ...metricColumns<PerfVariant>(sym),
  ];
  return (
    <Card title={t("帖子效果")} extra={<Button onClick={() => navigate("/growth/posts")}>{t("返回社媒帖子")}</Button>}>
      <Space direction="vertical" size={16} style={{ width: "100%" }}>
        <Space wrap size={16}>
          <DatePicker.RangePicker
            placeholder={[t("开始日期"), t("结束日期")]}
            allowClear={false}
            style={{ width: 260 }}
            value={[dayjs(from), dayjs(to)]}
            disabledDate={(d) => d.format("YYYY-MM-DD") > today}
            onChange={(v) => {
              if (v?.[0] && v[1]) {
                setFrom(v[0].format("YYYY-MM-DD"));
                setTo(v[1].format("YYYY-MM-DD"));
              }
            }}
          />
          <Select aria-label={t("归因模型")} style={{ width: 200 }} value={model} onChange={setModel} options={MODELS.map((m) => ({ value: m, label: modelLabel(m) }))} />
          <Select
            aria-label={t("平台")}
            allowClear
            placeholder={t("全部平台")}
            style={{ width: 200 }}
            value={platform}
            onChange={setPlatform}
            options={PLATFORMS.map((p) => ({ value: p, label: platformLabel(p) }))}
          />
          <Select
            aria-label={t("活动")}
            allowClear
            placeholder={t("全部活动")}
            style={{ width: 200 }}
            value={campaignId}
            onChange={setCampaignId}
            options={(campaigns.data ?? []).map((c) => ({ value: c.campaignId, label: `${c.name}（${c.code}）` }))}
          />
        </Space>
        {q.error ? <Alert type="error" showIcon message={errorMessage(q.error, t("加载失败"))} /> : null}
        <Typography.Text type="secondary">
          {t("曝光与互动为平台累计值；点击、访问、订单与销售额按所选归因模型；Pinterest 帖子链接直达商品页，看访问列。")}
        </Typography.Text>
        <Table<PerfPost>
          size="middle"
          sticky={{ offsetHeader: 56 }}
          scroll={{ x: "max-content", y: "calc(100vh - 420px)" }}
          rowKey="postId"
          loading={q.isLoading}
          dataSource={q.data ?? []}
          pagination={{ pageSize: 20, showSizeChanger: true, showTotal: (n) => t("共 {{n}} 条", { n }) }}
          expandable={{
            expandedRowRender: (r) => (
              <Table<PerfVariant> rowKey="variantId" size="small" pagination={false} dataSource={r.variants} columns={variantColumns} />
            ),
          }}
          columns={[
            {
              title: t("帖子"),
              key: "post",
              render: (_, r) => (
                <Button type="link" style={{ padding: 0 }} onClick={() => navigate(`/growth/posts/${r.postId}`)}>
                  {r.title || r.topic}
                </Button>
              ),
            },
            { title: t("状态"), dataIndex: "status", render: (s: string) => <Tag color={statusColor(s)}>{statusLabel(s)}</Tag> },
            { title: t("活动"), dataIndex: "campaignCode", render: (c?: string | null) => c ?? "-" },
            ...metricColumns<PerfPost>(sym),
          ]}
        />
      </Space>
    </Card>
  );
}
