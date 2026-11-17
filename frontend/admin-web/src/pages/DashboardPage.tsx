import { errorMessage, request } from "@yuanyuan/api-client";
import { Alert, Badge, Card, Col, Empty, Row, Select, Skeleton, Space, Statistic, Table, Typography } from "antd";
import { useCallback, useEffect, useState } from "react";
import { Link } from "react-router";
import { t as tr } from "../i18n";

type DashMoney = { amount?: string; currency?: string };
export type DashTodo = { type?: string; group?: string; title?: string; count?: number | null; link?: string };
type DashPeriod = {
  gmv?: DashMoney;
  paidAmount?: DashMoney;
  paidOrders?: number;
  paidUnits?: string;
  buyers?: number;
  refundAmount?: DashMoney;
  paySuccessRate?: string | null;
  refundRate?: string | null;
};
type DashDay = { businessDay?: string; gmv?: DashMoney; paidOrders?: number; refundAmount?: DashMoney };
type DashCategory = { categoryId?: string; categoryName?: string | null; gmv?: DashMoney; paidOrders?: number; refundAmount?: DashMoney };
export type DashBizIdentity = { code?: string; name?: string };
export type DashboardView = {
  todos?: DashTodo[];
  bizIdentities?: DashBizIdentity[];
  metrics?: {
    businessDay?: string;
    today?: DashPeriod;
    last7Days?: DashPeriod;
    daily?: DashDay[];
    topCategories?: DashCategory[];
  } | null;
};

/** 待办分组：按业务领域，不按角色（一个员工可能看到多个领域的卡片，变更 iteration-5 #773）。 */
export const TODO_GROUPS: [string, string][] = [
  ["OPS", tr("商品与库存")],
  ["WAREHOUSE", tr("履约与仓储")],
  ["CS", tr("客服与售后")],
  ["FINANCE", tr("资金与对账")],
  ["ADMIN", tr("系统与合规")],
];

export const money = (m?: DashMoney) =>
  m?.amount === undefined ? "—" : `$${Number(m.amount).toLocaleString("en-US", { minimumFractionDigits: 2, maximumFractionDigits: 2 })}`;
export const percent = (v?: string | null) => (v === undefined || v === null ? "—" : `${(Number(v) * 100).toFixed(1)}%`);

/**
 * 工作台（管理后台 #1；变更 iteration-4 #386、#387）：待办按员工权限由后端过滤（30 秒缓存，某来源不可用时显示“—”），
 * 核心指标（GMV、订单数、支付成功率、退款率；今日与近 7 日、逐日与类目下钻）只对有 report:dashboard 权限的员工返回（变更 iteration-5 #772）。
 */
export function DashboardPage() {
  const [data, setData] = useState<DashboardView | null>(null);
  const [error, setError] = useState<unknown>(null);
  // 经营指标按业务身份筛选（平台 SPI A7，platform-spi #64）：选中节点含其子身份，为空不筛选
  const [bizCode, setBizCode] = useState<string | undefined>(undefined);
  const load = useCallback(() => {
    const query = bizCode ? `?bizCode=${encodeURIComponent(bizCode)}` : "";
    request<DashboardView>(`/api/admin/v1/dashboard${query}`).then(
      (d) => {
        setData(d);
        setError(null);
      },
      (e) => setError(e),
    );
  }, [bizCode]);
  useEffect(() => {
    load();
    const timer = window.setInterval(load, 60_000);
    return () => window.clearInterval(timer);
  }, [load]);

  return (
    <Space direction="vertical" size="large" style={{ width: "100%" }}>
      <Typography.Title level={4} style={{ margin: 0 }}>
        {tr("工作台")}</Typography.Title>
      {error ? <Alert type="error" showIcon message={errorMessage(error, tr("工作台加载失败"))} /> : null}
      {!data && !error ? <Skeleton active /> : null}
      {data ? <TodoBoard todos={data.todos ?? []} /> : null}
      {data?.metrics ? (
        <BizFilter options={data.bizIdentities ?? []} value={bizCode} onChange={setBizCode} />
      ) : null}
      {data?.metrics ? <Metrics metrics={data.metrics} /> : null}
    </Space>
  );
}

function TodoBoard({ todos }: { todos: DashTodo[] }) {
  if (todos.length === 0) {
    return (
      <Card title={tr("待办")}>
        <Empty description={tr("暂无与你的权限相关的待办")} />
      </Card>
    );
  }
  return (
    <Row gutter={[16, 16]}>
      {TODO_GROUPS.map(([group, label]) => {
        const items = todos.filter((t) => t.group === group);
        if (items.length === 0) return null;
        return (
          <Col key={group} xs={24} md={12} xl={8}>
            <Card title={tr("待办 · {{label}}", { label })} size="small">
              <Space direction="vertical" style={{ width: "100%" }}>
                {items.map((t) => (
                  <Link key={t.type} to={t.link ?? "/"} aria-label={t.title}>
                    <Space style={{ width: "100%", justifyContent: "space-between" }}>
                      <span>{t.title}</span>
                      {t.count === null || t.count === undefined ? (
                        <Typography.Text type="secondary" title={tr("暂时无法统计")}>
                          —
                        </Typography.Text>
                      ) : (
                        <Badge count={t.count} showZero overflowCount={9999} color={t.count > 0 ? "red" : "#d9d9d9"} />
                      )}
                    </Space>
                  </Link>
                ))}
              </Space>
            </Card>
          </Col>
        );
      })}
    </Row>
  );
}

function BizFilter({
  options,
  value,
  onChange,
}: {
  options: DashBizIdentity[];
  value?: string;
  onChange: (v: string | undefined) => void;
}) {
  return (
    <Space wrap>
      <Select
        aria-label={tr("按业务身份筛选经营指标")}
        allowClear
        placeholder={tr("全部业务身份")}
        style={{ minWidth: 280 }}
        value={value}
        onChange={(v?: string) => onChange(v || undefined)}
        options={options
          .filter((o) => o.code)
          .map((o) => ({ value: o.code as string, label: `${o.name ?? o.code} · ${o.code}` }))}
      />
      <Typography.Text type="secondary">
        {tr("选中某个业务身份时包含其子身份；按业务身份筛选只统计该功能上线后的数据。")}
      </Typography.Text>
    </Space>
  );
}

function PeriodCard({ title, p }: { title: string; p?: DashPeriod }) {
  return (
    <Card title={title} size="small">
      <Row gutter={16}>
        <Col span={6}>
          <Statistic title="GMV" value={money(p?.gmv)} />
        </Col>
        <Col span={6}>
          <Statistic title={tr("订单数")} value={p?.paidOrders ?? 0} />
        </Col>
        <Col span={6}>
          <Statistic title={tr("支付成功率")} value={percent(p?.paySuccessRate)} />
        </Col>
        <Col span={6}>
          <Statistic title={tr("退款率")} value={percent(p?.refundRate)} />
        </Col>
      </Row>
      <Typography.Text type="secondary">
        {tr("实付（不含税）")}{money(p?.paidAmount)} {" "}{tr("· 买家")}{" "}{p?.buyers ?? 0} {" "}{tr("· 退款")}{" "}{money(p?.refundAmount)}
      </Typography.Text>
    </Card>
  );
}

function Metrics({ metrics }: { metrics: NonNullable<DashboardView["metrics"]> }) {
  return (
    <Space direction="vertical" size="middle" style={{ width: "100%" }}>
      <Row gutter={[16, 16]}>
        <Col xs={24} xl={12}>
          <PeriodCard title={tr("今日（{{value}}，洛杉矶业务日）", { value: metrics.businessDay ?? "" })} p={metrics.today} />
        </Col>
        <Col xs={24} xl={12}>
          <PeriodCard title={tr("近 7 日")} p={metrics.last7Days} />
        </Col>
      </Row>
      <Row gutter={[16, 16]}>
        <Col xs={24} xl={12}>
          <Card title={tr("逐日")} size="small">
            <Table
              size="small"
              rowKey="businessDay"
              pagination={false}
              dataSource={metrics.daily ?? []}
              columns={[
                { title: tr("业务日"), dataIndex: "businessDay" },
                { title: "GMV", render: (_, r: DashDay) => money(r.gmv) },
                { title: tr("订单数"), dataIndex: "paidOrders" },
                { title: tr("退款"), render: (_, r: DashDay) => money(r.refundAmount) },
              ]}
            />
          </Card>
        </Col>
        <Col xs={24} xl={12}>
          <Card title={tr("近 7 日类目下钻")} size="small">
            <Table
              size="small"
              rowKey="categoryId"
              pagination={false}
              dataSource={metrics.topCategories ?? []}
              locale={{ emptyText: tr("暂无成交") }}
              columns={[
                { title: tr("类目"), render: (_, r: DashCategory) => r.categoryName ?? tr("未知类目（{{categoryId}}）", { categoryId: r.categoryId }) },
                { title: "GMV", render: (_, r: DashCategory) => money(r.gmv) },
                { title: tr("订单数"), dataIndex: "paidOrders" },
                { title: tr("退款"), render: (_, r: DashCategory) => money(r.refundAmount) },
              ]}
            />
          </Card>
        </Col>
      </Row>
      <Typography.Text type="secondary">{tr("经营指标为运营参考，金额口径以账本与财务报表为准。")}</Typography.Text>
    </Space>
  );
}
