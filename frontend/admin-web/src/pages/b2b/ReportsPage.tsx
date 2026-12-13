import { useQuery } from "@tanstack/react-query";
import { Alert, Card, Col, Empty, Input, Progress, Row, Space, Spin, Statistic, Table, Tag, Typography } from "antd";
import { useState } from "react";
import { label } from "../../dict";
import { t } from "../../i18n";
import { DEFAULT_BUSINESS_ZONE, businessDayOf, useBusinessZone, useBusinessZoneReady } from "../../site";
import { b2bApi, type B2bReport } from "./b2bApi";
import { LoadError } from "./LoadError";
import { OPP_SOURCE, OPP_STATUS } from "./opportunityApi";

const DAY = 86_400_000;
/** 站点业务日 yyyy-MM-dd（zone 缺省美国站）。 */
export const businessDay = (ms: number, zone: string = DEFAULT_BUSINESS_ZONE) => businessDayOf(ms, zone);

export const percent = (part?: number, whole?: number) => (whole ? `${Math.round(((part ?? 0) / whole) * 1000) / 10}%` : "—");

/** 时长：不足 1 小时按分钟，不足 2 天按小时，其余按天。 */
export function duration(seconds?: number | null): string {
  if (seconds === null || seconds === undefined) return "—";
  if (seconds < 3600) return t("{{n}} 分钟", { n: Math.round(seconds / 60) });
  if (seconds < 2 * 86_400) return t("{{n}} 小时", { n: Math.round(seconds / 360) / 10 });
  return t("{{n}} 天", { n: Math.round(seconds / 8640) / 10 });
}

type Stage = NonNullable<NonNullable<B2bReport["opportunities"]>["stages"]>[number];
type Source = NonNullable<NonNullable<B2bReport["opportunities"]>["sources"]>[number];

function Figure({ title, value, hint, half }: { title: string; value: string | number; hint: string; half?: boolean }) {
  return (
    <Col xs={12} md={half ? 12 : 8} xl={half ? 12 : 6}>
      <Statistic title={title} value={value} />
      <Typography.Text type="secondary" style={{ fontSize: 12 }}>
        {hint}
      </Typography.Text>
    </Col>
  );
}

function Report({ r }: { r: B2bReport }) {
  const o = r.opportunities ?? {};
  const c = r.chats ?? {};
  const ai = r.ai ?? {};
  const stages = o.stages ?? [];
  const total = o.total ?? 0;
  const first = o.firstResponse ?? {};
  const used = ai.limitUsd ? Math.min(100, Math.round(((ai.spentUsd ?? 0) / ai.limitUsd) * 100)) : undefined;
  return (
    <Space direction="vertical" size={16} style={{ width: "100%" }}>
      <Row gutter={[16, 16]} align="stretch">
        <Col xs={24} xl={14}>
          <Card size="small" title={t("商机漏斗")} style={{ height: "100%" }}>
            {total === 0 && !o.other ? (
              <Empty description={t("这段时间没有商机")} />
            ) : (
              <>
                <Table<Stage>
                  rowKey="status"
                  size="small"
                  pagination={false}
                  scroll={{ x: "max-content" }}
                  dataSource={stages}
                  columns={[
                    { title: t("状态"), render: (_, s) => label(OPP_STATUS, s.status) },
                    { title: t("现在停在"), dataIndex: "current" },
                    { title: t("到过"), dataIndex: "reached" },
                    { title: t("占全部"), render: (_, s) => percent(s.reached, total) },
                    { title: t("比上一段"), render: (_, s, i) => (i === 0 ? "—" : percent(s.reached, stages[i - 1].reached)) },
                  ]}
                />
                <Typography.Paragraph type="secondary" style={{ marginTop: 8, marginBottom: 0 }}>
                  {t("共 {{total}} 条进销售漏斗；现在丢单 {{lost}}、无效 {{invalid}}；另有 {{other}} 条在“供应商与其他”队列，不进漏斗。“到过”按状态记录算，跳级的前面各段也算到过；已成交只算现在成交的。", {
                    total,
                    lost: o.lost ?? 0,
                    invalid: o.invalid ?? 0,
                    other: o.other ?? 0,
                  })}
                </Typography.Paragraph>
              </>
            )}
          </Card>
        </Col>
        <Col xs={24} xl={10}>
          {/* 右栏两张卡片竖排：用 flex 而不是 Space，顶边与左侧卡片对齐、底边与左侧等高 */}
          <div style={{ display: "flex", flexDirection: "column", gap: 16, height: "100%" }}>
            <Card size="small" title={t("来源")}>
              <Table<Source>
                rowKey="source"
                size="small"
                pagination={false}
                dataSource={o.sources ?? []}
                columns={[
                  { title: t("来源"), render: (_, s) => label(OPP_SOURCE, s.source) },
                  { title: t("商机数"), dataIndex: "total" },
                  { title: t("已成交"), dataIndex: "won" },
                  { title: t("成交率"), render: (_, s) => percent(s.won, s.total) },
                ]}
              />
            </Card>
            <Card size="small" title={t("首次响应")} style={{ flex: 1 }}>
              <Row gutter={[16, 16]}>
                <Figure half title={t("中位时长")} value={duration(first.medianSeconds)} hint={t("建立到首次跟进，不含手工建的")} />
                <Figure half title={t("P90 时长")} value={duration(first.p90Seconds)} hint={t("九成在这之内")} />
                <Figure half title={t("已跟进")} value={first.responded ?? 0} hint={t("改状态、备注、定跟进、报价都算")} />
                <Figure half title={t("还没跟进")} value={first.waiting ?? 0} hint={t("未关闭的")} />
              </Row>
            </Card>
          </div>
        </Col>
      </Row>
      <Row gutter={[16, 16]} align="stretch">
        <Col xs={24} xl={14}>
          <Card size="small" title={t("在线聊天")} style={{ height: "100%" }}>
            <Row gutter={[16, 16]}>
              <Figure title={t("会话数")} value={c.sessions ?? 0} hint={t("买家说过话的")} />
              <Figure title={t("AI 接待")} value={c.aiSessions ?? 0} hint={t("其中 AI 有正常回答的 {{n}}", { n: c.aiAnswered ?? 0 })} />
              <Figure
                title={t("AI 解决率")}
                value={percent(c.aiResolved, c.aiAnswered)}
                hint={t("{{a}} / {{b}}：有 AI 回答、已关闭、没转过人工、坐席没说过话、没有待跟进", { a: c.aiResolved ?? 0, b: c.aiAnswered ?? 0 })}
              />
              <Figure
                title={t("转人工率")}
                value={percent(c.handedOff, c.aiSessions)}
                hint={t("{{a}} / {{b}}：AI 接待过而要求或转了人工", { a: c.handedOff ?? 0, b: c.aiSessions ?? 0 })}
              />
              <Figure title={t("留言数")} value={c.messagesLeft ?? 0} hint={t("没人能回，或关闭时还没回完")} />
              <Figure title={t("AI 固定文案")} value={c.fixedReplies ?? 0} hint={t("没过检查、拒答、有个人信息或输出不合格的次数")} />
              <Figure title={t("AI 复核拦下")} value={c.reviewFlagged ?? 0} hint={t("按稿计，同一轮可能两稿；另有 {{n}} 稿没拿到判定", { n: c.reviewNoVerdict ?? 0 })} />
            </Row>
          </Card>
        </Col>
        <Col xs={24} xl={10}>
          <Card size="small" title={t("AI 花费（当月 {{month}}，与所选时间无关）", { month: ai.month ?? "" })} style={{ height: "100%" }}>
            <Space direction="vertical">
              <Statistic value={ai.spentUsd ?? 0} precision={2} prefix="$" suffix={ai.limitUsd ? `/ $${ai.limitUsd}` : undefined} />
              {used !== undefined ? <Progress style={{ width: 200 }} percent={used} status={ai.exhausted ? "exception" : "normal"} /> : null}
              {ai.exhausted ? <Tag color="red">{t("预算已用完，AI 接待与翻译停用")}</Tag> : null}
            </Space>
          </Card>
        </Col>
      </Row>
    </Space>
  );
}

/** B2B 报表（设计 22-B2B 贸易站 §8）：主管可看。时间按站点业务日，商机与会话按建立时间归入、按现在的状态统计。 */
export function B2bReportsPage() {
  const zone = useBusinessZone();
  const zoneReady = useBusinessZoneReady();
  // 缺省日期跟着站点业务日时区算：时区来自会话，首屏时可能还没加载完（先按缺省时区），所以不在 useState 初始化里固定，用户改过才用用户的值
  const [toPicked, setTo] = useState<string>();
  const [fromPicked, setFrom] = useState<string>();
  const to = toPicked ?? businessDay(Date.now(), zone);
  const from = fromPicked ?? businessDay(Date.now() - 29 * DAY, zone);
  const bad = from > to;
  const q = useQuery({ meta: { silentError: true }, queryKey: ["b2b-reports", from, to], queryFn: () => b2bApi.reports(from, to), enabled: !bad && zoneReady });
  return (
    <Card title={t("B2B 报表")}>
      <Space wrap align="center" style={{ marginBottom: 16 }}>
        <Input type="date" aria-label={t("开始日期")} value={from} onChange={(e) => e.target.value && setFrom(e.target.value)} style={{ width: 170 }} />
        <span>—</span>
        <Input type="date" aria-label={t("结束日期")} value={to} onChange={(e) => e.target.value && setTo(e.target.value)} style={{ width: 170 }} />
        <Typography.Text type="secondary">{t("站点业务日，含两端，最多 366 天；按建立时间归入")}</Typography.Text>
      </Space>
      {bad ? <Alert type="warning" showIcon message={t("开始日期不能晚于结束日期")} /> : null}
      {q.error && !bad ? <LoadError error={q.error} onRetry={() => void q.refetch()} /> : null}
      {q.isFetching && !q.data ? <Spin aria-label={t("加载中")} /> : null}
      {q.data && !bad ? <Report r={q.data} /> : null}
    </Card>
  );
}
