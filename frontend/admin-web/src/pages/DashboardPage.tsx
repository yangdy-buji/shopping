import { errorMessage, request } from "@yuanyuan/api-client";
import { Alert, Badge, Card, Col, Empty, Row, Select, Skeleton, Space, Statistic, Switch, Table, Typography } from "antd";
import { useCallback, useEffect, useState } from "react";
import { Link } from "react-router";
import i18n, { t as tr } from "../i18n";
import { currencyPrefix } from "../site";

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
/** 待办卡：每张卡最多露出整 10 行，行高 22、行距 6。 */
const TODO_ROWS = 10;
const TODO_ROW_HEIGHT = 22;
const TODO_ROW_GAP = 6;
const TODO_FADE = "linear-gradient(to bottom, #000 calc(100% - 28px), rgba(0, 0, 0, 0.35))";
const ELLIPSIS = { flex: 1, minWidth: 0, overflow: "hidden", textOverflow: "ellipsis", whiteSpace: "nowrap" } as const;

export const TODO_GROUPS: [string, string][] = [
  ["OPS", tr("商品与库存")],
  ["WAREHOUSE", tr("履约与仓储")],
  ["CS", tr("客服与售后")],
  ["FINANCE", tr("资金与对账")],
  ["ADMIN", tr("系统与合规")],
];

export const money = (m?: DashMoney) =>
  m?.amount === undefined
    ? "—"
    : `${m.currency ? currencyPrefix(m.currency) : ""}${Number(m.amount).toLocaleString(i18n.language, { minimumFractionDigits: 2, maximumFractionDigits: 2 })}`;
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
  // 测试单（plat.test）缺省不计入，变更 iteration-5 #1056
  const [includeTest, setIncludeTest] = useState(false);
  const load = useCallback(() => {
    const params = new URLSearchParams();
    if (bizCode) params.set("bizCode", bizCode);
    if (includeTest) params.set("includeTest", "true");
    const query = params.size ? `?${params}` : "";
    request<DashboardView>(`/api/admin/v1/dashboard${query}`).then(
      (d) => {
        setData(d);
        setError(null);
      },
      (e) => setError(e),
    );
  }, [bizCode, includeTest]);
  useEffect(() => {
    load();
    const timer = window.setInterval(load, 60_000);
    return () => window.clearInterval(timer);
  }, [load]);

  return (
    <Space direction="vertical" size={16} style={{ width: "100%" }}>
      <Typography.Title level={4} style={{ margin: 0 }}>
        {tr("工作台")}</Typography.Title>
      {error ? <Alert type="error" showIcon message={errorMessage(error, tr("工作台加载失败"))} /> : null}
      {!data && !error ? <Skeleton active /> : null}
      {data ? <TodoBoard todos={data.todos ?? []} /> : null}
      {data?.metrics ? (
        <Space style={{ width: "100%", justifyContent: "space-between" }} wrap>
          <Typography.Title level={5} style={{ margin: 0 }}>
            {tr("经营指标")}
          </Typography.Title>
          <Space>
            <Switch size="small" aria-label={tr("包含测试单")} checked={includeTest} onChange={setIncludeTest} />
            <Typography.Text type="secondary">{tr("包含测试单")}</Typography.Text>
            <BizFilter options={data.bizIdentities ?? []} value={bizCode} onChange={setBizCode} />
          </Space>
        </Space>
      ) : null}
      {data?.metrics ? <Metrics metrics={data.metrics} /> : null}
    </Space>
  );
}

/** 工作台“显示全部待办（含 0 条）”的选择记在本浏览器（后台验收 2026-12-18 D6）。 */
export const TODO_SHOW_ALL_KEY = "admin.dashboard.todoShowAll";

function readShowAll(): boolean {
  try {
    return localStorage.getItem(TODO_SHOW_ALL_KEY) === "1";
  } catch {
    return false;
  }
}

function TodoBoard({ todos }: { todos: DashTodo[] }) {
  // 默认只显示有待处理（或暂时无法统计）的事项，0 条的收起；“显示全部”可看到全部入口（后台验收 2026-12-18 D6）
  const [showAll, setShowAll] = useState(readShowAll);
  const toggle = () => {
    const next = !showAll;
    setShowAll(next);
    try {
      localStorage.setItem(TODO_SHOW_ALL_KEY, next ? "1" : "0");
    } catch {
      // 隐私模式等写不进本地存储时只在本页生效
    }
  };
  if (todos.length === 0) {
    return (
      <Card title={tr("待办")}>
        <Empty description={tr("暂无与你的权限相关的待办")} />
      </Card>
    );
  }
  const visible = showAll ? todos : todos.filter((t) => t.count !== 0);
  const hidden = todos.length - visible.length;
  const toggleLink = (
    <Typography.Link onClick={toggle}>
      {showAll ? tr("只看待处理") : tr("显示全部（另有 {{n}} 项为 0）", { n: hidden })}
    </Typography.Link>
  );
  if (visible.length === 0) {
    return (
      <Card title={tr("待办")} extra={toggleLink}>
        <Empty image={Empty.PRESENTED_IMAGE_SIMPLE} description={tr("当前没有待处理的事项")} />
      </Card>
    );
  }
  return (
    <Space direction="vertical" size={8} style={{ width: "100%" }}>
      {showAll || hidden > 0 ? <div style={{ textAlign: "right" }}>{toggleLink}</div> : null}
      <TodoGroups todos={visible} />
    </Space>
  );
}

function TodoGroups({ todos }: { todos: DashTodo[] }) {
  return (
    <Row gutter={[16, 16]}>
      {TODO_GROUPS.map(([group, label]) => {
        // 有待办的排在前面，0 条的置灰排后（同组内保持后端顺序）；卡片等高、内容超出在卡片内滚动（变更 iteration-5 #797）
        const items = todos
          .filter((t) => t.group === group)
          .map((t, i) => ({ t, i, rank: (t.count ?? 0) > 0 ? 0 : t.count === null || t.count === undefined ? 1 : 2 }))
          .sort((a, b) => a.rank - b.rank || a.i - b.i)
          .map((x) => x.t);
        if (items.length === 0) return null;
        const pending = items.filter((t) => (t.count ?? 0) > 0).length;
        return (
          <Col key={group} xs={24} md={12} xl={8} style={{ display: "flex" }}>
            <Card
              title={tr("待办 · {{label}}", { label })}
              size="small"
              style={{ width: "100%" }}
              extra={pending > 0 ? <Typography.Text type="danger">{tr("{{n}} 项待处理", { n: pending })}</Typography.Text> : <Typography.Text type="secondary">{tr("暂无待处理")}</Typography.Text>}
            >
              {/* 待办行定高 22、行距 6：滚动区高度取整行（TODO_ROWS 行），不出现半行字；超出时底部渐隐提示可滚动（UX 第二轮） */}
              <div
                style={{
                  maxHeight: TODO_ROWS * TODO_ROW_HEIGHT + (TODO_ROWS - 1) * TODO_ROW_GAP,
                  overflowY: "auto",
                  ...(items.length > TODO_ROWS ? { maskImage: TODO_FADE, WebkitMaskImage: TODO_FADE } : {}),
                }}
              >
                <Space direction="vertical" size={TODO_ROW_GAP} style={{ width: "100%" }}>
                  {items.map((t) => (
                    <Link
                      key={t.type}
                      to={t.link ?? "/"}
                      aria-label={t.title}
                      style={{ display: "flex", alignItems: "center", justifyContent: "space-between", gap: 8, height: TODO_ROW_HEIGHT, lineHeight: `${TODO_ROW_HEIGHT}px` }}
                    >
                      {(t.count ?? 0) > 0 ? (
                        <span style={ELLIPSIS}>{t.title}</span>
                      ) : (
                        <Typography.Text type="secondary" style={ELLIPSIS}>
                          {t.title}
                        </Typography.Text>
                      )}
                      {t.count === null || t.count === undefined ? (
                        <Typography.Text type="secondary" title={tr("暂时无法统计")}>
                          —
                        </Typography.Text>
                      ) : (
                        <Badge count={t.count} showZero overflowCount={9999} color={t.count > 0 ? "red" : "#d9d9d9"} />
                      )}
                    </Link>
                  ))}
                </Space>
              </div>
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
      <Typography.Text type="secondary">
        {tr("选中某个业务身份时包含其子身份；按业务身份筛选只统计该功能上线后的数据。")}
      </Typography.Text>
      <Select
        aria-label={tr("按业务身份筛选经营指标")}
        allowClear
        placeholder={tr("全部业务身份")}
        style={{ width: 280 }}
        value={value}
        onChange={(v?: string) => onChange(v || undefined)}
        options={options
          .filter((o) => o.code)
          .map((o) => ({ value: o.code as string, label: `${o.name ?? o.code} · ${o.code}` }))}
      />
    </Space>
  );
}

function PeriodCard({ title, p }: { title: string; p?: DashPeriod }) {
  return (
    <Card title={title} size="small" style={{ height: "100%" }}>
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
          <PeriodCard title={tr("今日（{{value}}，站点业务日）", { value: metrics.businessDay ?? "" })} p={metrics.today} />
        </Col>
        <Col xs={24} xl={12}>
          <PeriodCard title={tr("近 7 日")} p={metrics.last7Days} />
        </Col>
      </Row>
      <Row gutter={[16, 16]}>
        <Col xs={24} xl={12}>
          <Card title={tr("逐日")} size="small" style={{ height: "100%" }}>
            <Table
              size="small"
              rowKey="businessDay"
              pagination={false}
              dataSource={metrics.daily ?? []}
              columns={[
                { title: tr("业务日"), dataIndex: "businessDay" },
                { title: "GMV", align: "right", render: (_, r: DashDay) => money(r.gmv) },
                { title: tr("订单数"), dataIndex: "paidOrders", align: "right" },
                { title: tr("退款"), align: "right", render: (_, r: DashDay) => money(r.refundAmount) },
              ]}
            />
          </Card>
        </Col>
        <Col xs={24} xl={12}>
          <Card title={tr("近 7 日类目下钻")} size="small" style={{ height: "100%" }}>
            <Table
              size="small"
              rowKey="categoryId"
              pagination={false}
              dataSource={metrics.topCategories ?? []}
              locale={{ emptyText: tr("暂无成交") }}
              columns={[
                { title: tr("类目"), render: (_, r: DashCategory) => r.categoryName ?? tr("未知类目（{{categoryId}}）", { categoryId: r.categoryId }) },
                { title: "GMV", align: "right", render: (_, r: DashCategory) => money(r.gmv) },
                { title: tr("订单数"), dataIndex: "paidOrders", align: "right" },
                { title: tr("退款"), align: "right", render: (_, r: DashCategory) => money(r.refundAmount) },
              ]}
            />
          </Card>
        </Col>
      </Row>
      <Typography.Text type="secondary">{tr("经营指标为运营参考，金额口径以账本与财务报表为准。")}</Typography.Text>
    </Space>
  );
}
