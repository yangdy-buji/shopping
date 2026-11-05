import { useQuery } from "@tanstack/react-query";
import { type AdminComponents, request } from "@yuanyuan/api-client";
import { Alert, Card, Radio, Space, Table, Tag, Typography } from "antd";
import { useState } from "react";
import { Link } from "react-router";
import { InspectionCases } from "./InspectionCases";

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
  return (
    <Card
      title="商品巡检"
      extra={
        <Radio.Group
          aria-label="统计天数"
          value={days}
          onChange={(e) => setDays(e.target.value)}
          options={[
            { label: "7 天", value: 7 },
            { label: "30 天", value: 30 },
            { label: "90 天", value: 90 },
          ]}
          optionType="button"
        />
      }
    >
      <Space direction="vertical" size="large" style={{ width: "100%" }}>
        <Alert
          type="info"
          showIcon
          message={
            <>
              发品时按<Link to="/listing/rules">合规规则库</Link>同步拦截，已上架商品每天巡检一轮；需要处理的提交在{" "}
              <Link to="/listing/submissions">发品提交记录</Link> 与 <Link to="/product-reviews">商品审核</Link>。
            </>
          }
        />
        <InspectionCases />
        <div>
          <Typography.Title level={5}>发品指标（按渠道）</Typography.Title>
          <Table<Channel>
            rowKey="clientType"
            size="small"
            loading={q.isPending}
            pagination={false}
            dataSource={q.data?.channels}
            columns={[
              { title: "渠道", dataIndex: "clientType" },
              { title: "提交数", dataIndex: "total" },
              { title: "校验未通过", dataIndex: "validationFailed" },
              { title: "审核中", dataIndex: "inReview" },
              { title: "通过", dataIndex: "approved" },
              { title: "驳回", dataIndex: "rejected" },
              { title: "审核通过率", dataIndex: "passRate", render: (v?: number | null) => (v == null ? "—" : `${Math.round(v * 100)}%`) },
              { title: "平均审核时长", dataIndex: "avgReviewMinutes", render: (v?: number | null) => (v == null ? "—" : `${v} 分钟`) },
            ]}
          />
        </div>
        <div>
          <Typography.Title level={5}>规则命中排行</Typography.Title>
          <Table<Issue>
            rowKey={(r) => `${r.code}:${r.severity}`}
            size="small"
            loading={q.isPending}
            pagination={false}
            dataSource={q.data?.topIssues}
            columns={[
              { title: "问题代码", dataIndex: "code", render: (c: string) => <code>{c}</code> },
              { title: "级别", dataIndex: "severity", render: (s: string) => <Tag color={s === "ERROR" ? "red" : "orange"}>{s}</Tag> },
              { title: "命中次数", dataIndex: "hits" },
            ]}
          />
        </div>
      </Space>
    </Card>
  );
}
