import { useQuery } from "@tanstack/react-query";
import { type AdminComponents, request } from "@yuanyuan/api-client";
import { Alert, Card, Radio, Space, Table, Tabs, Tag } from "antd";
import { useState } from "react";
import { Link } from "react-router";
import { InspectionCases } from "./InspectionCases";
import { CLIENT } from "./listing";
import { t } from "../../i18n";

type S = AdminComponents["schemas"];
type Metrics = S["ListingMetricsResponse"];
type Channel = S["ListingChannelItem"];
type Issue = S["ListingIssueItem"];

/** 商品巡检（管理后台 #5）：已上架商品巡检案件（下架、驳回、白名单）、发品指标与规则命中。规则在“合规规则库”维护。 */
export function InspectionPage() {
  const [days, setDays] = useState(30);
  const q = useQuery({
    queryKey: ["listing-metrics", days],
    queryFn: () => request<Metrics>(`/api/admin/v1/listing/metrics?days=${days}`),
  });
  const metrics = (
    <Space direction="vertical" size={16} style={{ width: "100%" }}>
      <Radio.Group
        aria-label={t("统计天数")}
        value={days}
        onChange={(e) => setDays(e.target.value)}
        options={[
          { label: t("近 7 天"), value: 7 },
          { label: t("近 30 天"), value: 30 },
          { label: t("近 90 天"), value: 90 },
        ]}
        optionType="button"
      />
      <Card size="small" title={t("发品指标（按渠道）")}>
        <Table<Channel>
          rowKey="clientType"
          size="middle"
          loading={q.isPending}
          pagination={false}
          dataSource={q.data?.channels}
          columns={[
            { title: t("渠道"), dataIndex: "clientType", render: (v: string) => CLIENT[v] ?? v },
            { title: t("提交数"), dataIndex: "total", align: "right" },
            { title: t("校验未通过"), dataIndex: "validationFailed", align: "right" },
            { title: t("审核中"), dataIndex: "inReview", align: "right" },
            { title: t("通过"), dataIndex: "approved", align: "right" },
            { title: t("驳回"), dataIndex: "rejected", align: "right" },
            { title: t("审核通过率"), dataIndex: "passRate", align: "right", render: (v?: number | null) => (v == null ? "—" : `${Math.round(v * 100)}%`) },
            { title: t("平均审核时长"), dataIndex: "avgReviewMinutes", align: "right", render: (v?: number | null) => (v == null ? "—" : t("{{v}} 分钟", { v })) },
          ]}
        />
      </Card>
      <Card size="small" title={t("规则命中排行")}>
        <Table<Issue>
          rowKey={(r) => `${r.code}:${r.severity}`}
          size="middle"
          loading={q.isPending}
          pagination={false}
          dataSource={q.data?.topIssues}
          columns={[
            { title: t("问题代码"), dataIndex: "code", render: (c: string) => <code>{c}</code> },
            {
              title: t("级别"),
              dataIndex: "severity",
              width: 100,
              render: (s: string) => <Tag color={s === "ERROR" ? "red" : "orange"}>{s === "ERROR" ? t("错误") : s === "WARNING" ? t("警告") : s}</Tag>,
            },
            { title: t("命中次数"), dataIndex: "hits", width: 120, align: "right" },
          ]}
        />
      </Card>
    </Space>
  );
  return (
    <Card title={t("商品巡检")}>
      <Space direction="vertical" size={16} style={{ width: "100%" }}>
        <Alert
          type="info"
          showIcon
          message={
            <>
              {t("发品时按")}<Link to="/listing/rules">{t("合规规则库")}</Link>{t("同步拦截，已上架商品每天巡检一轮；需要处理的提交在")}{" "}
              <Link to="/listing/submissions">{t("发品提交记录")}</Link> {" "}{t("与")}{" "}<Link to="/product-reviews">{t("商品审核")}</Link>。
            </>
          }
        />
        {/* 巡检案件与发品指标分 Tab，避免一页竖排三张表（变更 iteration-5 #797） */}
        <Tabs
          items={[
            { key: "cases", label: t("巡检案件"), children: <InspectionCases /> },
            { key: "metrics", label: t("发品指标"), forceRender: true, children: metrics },
          ]}
        />
      </Space>
    </Card>
  );
}
