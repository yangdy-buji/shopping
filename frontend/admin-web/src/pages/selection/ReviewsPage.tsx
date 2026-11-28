import { useQuery, useQueryClient } from "@tanstack/react-query";
import { errorMessage } from "@yuanyuan/api-client";
import { Alert, App, Button, Descriptions, Drawer, Input, Modal, Radio, Space, Spin, Table, Tabs, Tag, Typography } from "antd";
import { useState } from "react";
import { Link } from "react-router";
import { t } from "../../i18n";
import { useStaffSession } from "../../session";
import { parseJson, reviewApi, type ReviewMetrics, type ReviewView } from "./reviewApi";
import { LabelTag, pct, Thumb, time } from "./selectionUi";

/*
 * 后端给的是代码（建议、对比结果、护栏原因、下架条件），这里只做展示映射，不做业务判定（判定在 selection 的 ReviewRules）。
 */

export const REVIEW_REC: Record<string, { label: string; color?: string }> = {
  BOOST: { label: t("加推"), color: "green" },
  KEEP: { label: t("维持"), color: "blue" },
  ADJUST: { label: t("调整"), color: "gold" },
  WATCH: { label: t("观察"), color: "default" },
  DELIST: { label: t("建议下架"), color: "red" },
};

export const VERDICT: Record<string, { label: string; color?: string }> = {
  ABOVE: { label: t("超出预期"), color: "green" },
  WITHIN: { label: t("达到预期"), color: "blue" },
  BELOW: { label: t("低于预期下沿"), color: "red" },
  NO_EXPECTATION: { label: t("上架时没有预期"), color: "default" },
};

const GUARD: Record<string, string> = {
  DELIST_CONDITION_UNMET: t("建议下架须满足：连续两个周期低于预期且热度下行、退货率或纠纷率超阈值、货源长期缺货之一；已改为观察。"),
  NO_EXPOSURE: t("还没有曝光，已改为观察。"),
  INSUFFICIENT_DATA: t("数据不足（没有流量数据、点击与订单），已改为观察。"),
};

const CONDITION: Record<string, string> = {
  BELOW_TWICE_TREND_DOWN: t("连续两个周期低于预期下沿且热度下行"),
  RETURN_RATE: t("退货率超过阈值"),
  DISPUTE_RATE: t("纠纷率超过阈值"),
  LONG_OOS: t("货源连续缺货超过阈值"),
};

const TREND: Record<string, string> = { UP: t("上行"), FLAT: t("持平"), DOWN: t("下行") };

const HUMAN: Record<string, { label: string; color?: string }> = {
  ADOPTED: { label: t("已采纳"), color: "green" },
  DECLINED: { label: t("未采纳"), color: "default" },
};

const ACTION_STATUS: Record<string, string> = { DONE: t("已执行"), FAILED: t("执行失败"), RECORDED: t("已记录") };

const UNAVAILABLE: Record<string, string> = {
  trade: t("销量"),
  aftersale: t("售后"),
  supply: t("货源"),
  analytics: t("流量与渠道"),
  review: t("评分"),
  product: t("商品信息"),
};

/** D7 → 第 7 天；Mn → 第 n × 30 天。 */
export function periodLabel(p: string, days?: number): string {
  if (/^D\d+$/.test(p)) return t("第 {{n}} 天", { n: p.slice(1) });
  if (/^M\d+$/.test(p)) return t("第 {{n}} 天", { n: String(days ?? Number(p.slice(1)) * 30) });
  return p;
}

const dash = (v: unknown) => (v === null || v === undefined || v === "" ? "-" : String(v));
const usd = (v?: string | null) => (v === null || v === undefined || v === "" ? "-" : `$${Number(v).toFixed(2)}`);
const ratio = (v?: string | number | null) => (v === null || v === undefined || v === "" ? "-" : pct(Number(v)));

function AiCell({ r }: { r: ReviewView }) {
  if (r.aiStatus === "NOT_GENERATED") return <Tag color="orange">{t("AI 复盘未生成")}</Tag>;
  return <LabelTag map={REVIEW_REC} value={r.aiRecommendation} />;
}

function HandledCell({ r }: { r: ReviewView }) {
  if (r.humanAction) {
    return (
      <Space size={4} wrap>
        <LabelTag map={HUMAN} value={r.humanAction} />
        {r.actionStatus && <span>{ACTION_STATUS[r.actionStatus] ?? r.actionStatus}</span>}
      </Space>
    );
  }
  if (r.actionStatus === "FAILED") return <Tag color="red">{t("执行失败，可再试")}</Tag>;
  return <Typography.Text type="secondary">{t("未处理")}</Typography.Text>;
}

function Metrics({ m }: { m: ReviewMetrics }) {
  const s = m.sales ?? {};
  const a = m.aftersale ?? {};
  const sup = m.supply ?? {};
  const e = m.expectation ?? {};
  return (
    <Space direction="vertical" style={{ width: "100%" }}>
      {!!m.unavailable?.length && <Alert type="warning" showIcon message={t("部分数据没取到：{{list}}", { list: m.unavailable.map((u) => UNAVAILABLE[u] ?? u).join("、") })} />}
      <Descriptions size="small" bordered column={{ xs: 1, sm: 2 }} title={t("销量与毛利")}>
        <Descriptions.Item label={t("订单")}>{dash(s.orders)}</Descriptions.Item>
        <Descriptions.Item label={t("件数")}>{dash(s.units)}</Descriptions.Item>
        <Descriptions.Item label={t("销售额")}>{usd(s.revenue)}</Descriptions.Item>
        <Descriptions.Item label={t("优惠分摊")}>{usd(s.discount)}</Descriptions.Item>
        <Descriptions.Item label={t("实际毛利")}>{usd(m.margin?.amount)}</Descriptions.Item>
        <Descriptions.Item label={t("毛利率")}>{ratio(m.margin?.rate)}</Descriptions.Item>
      </Descriptions>
      <Descriptions size="small" bordered column={{ xs: 1, sm: 2 }} title={t("预期对比")}>
        <Descriptions.Item label={t("30 天预期销量")}>{e.sales30dLow !== undefined ? `${e.sales30dLow} – ${e.sales30dHigh}` : "-"}</Descriptions.Item>
        <Descriptions.Item label={t("本期预期")}>{e.windowLow !== undefined ? `${e.windowLow} – ${e.windowHigh}` : "-"}</Descriptions.Item>
        <Descriptions.Item label={t("结果")}>
          <LabelTag map={VERDICT} value={e.verdict} />
        </Descriptions.Item>
        <Descriptions.Item label={t("同类对照（销量中位数）")}>
          {m.peers?.medianUnits ? t("{{v}}（{{n}} 个）", { v: m.peers.medianUnits, n: String(m.peers.count ?? 0) }) : "-"}
        </Descriptions.Item>
      </Descriptions>
      <Descriptions size="small" bordered column={{ xs: 1, sm: 2 }} title={t("流量")}>
        <Descriptions.Item label={t("商品短链点击")}>{dash(m.traffic?.clicks)}</Descriptions.Item>
        <Descriptions.Item label={t("热度走势")}>{m.trend?.direction ? (TREND[m.trend.direction] ?? m.trend.direction) : "-"}</Descriptions.Item>
      </Descriptions>
      {m.traffic && !m.traffic.funnelAvailable && <Typography.Text type="secondary">{t("按商品的曝光、详情页访问与加购暂不可得（分析漏斗只到全站）。")}</Typography.Text>}
      <Table
        size="small"
        rowKey={(c) => `${c.source}|${c.medium}|${c.campaign}|${c.content}`}
        dataSource={m.channels ?? []}
        pagination={false}
        locale={{ emptyText: t("没有归因订单") }}
        columns={[
          {
            title: t("渠道"),
            render: (_, c) => (
              <Space size={4}>
                <span>{c.source}</span>
                {c.postVariant && <Tag color="purple">{t("帖子")}</Tag>}
              </Space>
            ),
          },
          { title: t("活动"), render: (_, c) => dash(c.campaign) },
          { title: t("订单"), render: (_, c) => dash(c.orders), align: "right" as const },
          { title: t("归因收入"), render: (_, c) => usd(c.revenue), align: "right" as const },
        ]}
      />
      <Descriptions size="small" bordered column={{ xs: 1, sm: 2 }} title={t("售后与评分")}>
        <Descriptions.Item label={t("退货")}>{dash(a.returns)}</Descriptions.Item>
        <Descriptions.Item label={t("未收到货")}>{dash(a.notReceived)}</Descriptions.Item>
        <Descriptions.Item label={t("纠纷")}>{dash(a.disputes)}</Descriptions.Item>
        <Descriptions.Item label={t("退货率 / 纠纷率")}>{`${ratio(a.returnRate)} / ${ratio(a.disputeRate)}`}</Descriptions.Item>
        <Descriptions.Item label={t("评分")}>
          {m.rating?.average ? t("{{v}}（{{n}} 条，按款汇总）", { v: m.rating.average, n: String(m.rating.count ?? 0) }) : t("暂无（按款汇总）")}
        </Descriptions.Item>
      </Descriptions>
      <Descriptions size="small" bordered column={{ xs: 1, sm: 2 }} title={t("货源")}>
        <Descriptions.Item label={t("可售数")}>{sup.stockKnown === false ? t("未报库存") : dash(sup.available)}</Descriptions.Item>
        <Descriptions.Item label={t("连续缺货天数")}>{dash(sup.oosDays)}</Descriptions.Item>
        <Descriptions.Item label={t("缺货拒单")}>{dash(sup.stockouts)}</Descriptions.Item>
        <Descriptions.Item label={t("成本变化")}>{ratio(sup.costChangeRatio)}</Descriptions.Item>
        <Descriptions.Item label={t("索赔")}>{dash(sup.claims)}</Descriptions.Item>
        <Descriptions.Item label={t("采购实付")}>{usd(sup.purchasePaid)}</Descriptions.Item>
      </Descriptions>
    </Space>
  );
}

/** 执行失败原因（后端记的是错误码）：常见的显示中文说明，其余带错误码。 */
const FAIL_REASON: Record<string, string> = {
  UNAVAILABLE: t("服务暂时不可用，可稍后再试"),
  PRODUCT_NOT_FOUND: t("商品不存在或已删除"),
};

/** 回滚方式：重新上架，或恢复原标题 / 主图（调整建议被采纳时记录的原值）。 */
function RollbackText({ rollback }: { rollback: unknown }) {
  if (rollback === "onShelf") return <>{t("重新上架")}</>;
  if (typeof rollback === "string") return <>{rollback}</>;
  const o = rollback && typeof rollback === "object" ? (rollback as Record<string, unknown>) : {};
  return (
    <Space size={8} wrap>
      <span>{t("恢复原标题：{{title}}", { title: typeof o.title === "string" && o.title ? o.title : "-" })}</span>
      {typeof o.mainImage === "string" && o.mainImage ? (
        <Space size={4}>
          <span>{t("原主图")}</span>
          <Thumb url={o.mainImage} size={32} />
        </Space>
      ) : null}
    </Space>
  );
}

function ActionResult({ r }: { r: ReviewView }) {
  const res = parseJson<Record<string, unknown>>(r.actionResultJson);
  if (!res) return null;
  const rollback = res.rollback;
  return (
    <Descriptions size="small" column={1} title={t("执行结果")}>
      {typeof res.postId === "string" && (
        <Descriptions.Item label={t("帖子草稿")}>
          <Link to={`/growth/posts/${res.postId}`}>{t("打开帖子 {{id}}", { id: res.postId })}</Link>
        </Descriptions.Item>
      )}
      {typeof res.submissionId === "string" && <Descriptions.Item label={t("修改建议")}>{res.submissionId}</Descriptions.Item>}
      {rollback !== undefined && (
        <Descriptions.Item label={t("回滚")}>
          <RollbackText rollback={rollback} />
        </Descriptions.Item>
      )}
      {typeof res.reasonKey === "string" && (
        <Descriptions.Item label={t("失败原因")}>
          <Typography.Text type="danger">{FAIL_REASON[res.reasonKey] ?? t("执行失败（错误码 {{code}}），可稍后再试或联系技术支持", { code: res.reasonKey })}</Typography.Text>
        </Descriptions.Item>
      )}
      {r.actionNote && <Descriptions.Item label={t("备注")}>{r.actionNote}</Descriptions.Item>}
      {r.actedAt && <Descriptions.Item label={t("处理时间")}>{time(r.actedAt)}</Descriptions.Item>}
    </Descriptions>
  );
}

function Detail({ id, canAct, onDone }: { id: string; canAct: boolean; onDone: () => void }) {
  const { message, modal } = App.useApp();
  const qc = useQueryClient();
  const q = useQuery({ queryKey: ["selection-review", id], queryFn: () => reviewApi.get(id) });
  const [busy, setBusy] = useState(false);
  const [adjustOpen, setAdjustOpen] = useState(false);
  const [declineOpen, setDeclineOpen] = useState(false);
  const [title, setTitle] = useState("");
  const [image, setImage] = useState<string | undefined>();
  const [note, setNote] = useState("");
  if (q.error) return <Alert type="error" message={errorMessage(q.error, t("加载失败"))} />;
  if (!q.data) return <Spin />;
  const r = q.data;
  const m = parseJson<ReviewMetrics>(r.metricsJson) ?? {};

  const pendingText = r.aiRecommendation === "ADJUST" ? t("已提交到「待我处理」，批准后提交修改建议") : t("已提交到「待我处理」，批准后下架");

  const act = async (body: { adopt: boolean; note?: string; title?: string; mainImageUrl?: string }) => {
    setBusy(true);
    try {
      const res = await reviewApi.act(r.reviewId, body);
      message.success(res.pendingInboxItemId ? pendingText : body.adopt ? t("已采纳并执行") : t("已记录不采纳"));
      setAdjustOpen(false);
      setDeclineOpen(false);
      await qc.invalidateQueries({ queryKey: ["selection-review", id] });
      onDone();
    } catch (e) {
      message.error(errorMessage(e, t("提交失败")));
    } finally {
      setBusy(false);
    }
  };

  const adopt = () => {
    if (r.aiRecommendation === "ADJUST") {
      setTitle(r.adjustments?.title ?? r.title ?? "");
      setImage(r.imageUrl ?? undefined);
      setAdjustOpen(true);
    } else if (r.aiRecommendation === "DELIST") {
      modal.confirm({
        title: t("确认下架该商品？"),
        content: t("下架后已付款未发货订单照常履约；已排期的帖子会暂停。"),
        okText: t("确认下架"),
        onOk: () => act({ adopt: true }),
      });
    } else {
      void act({ adopt: true });
    }
  };

  const pending = !r.humanAction;
  return (
    <Space direction="vertical" style={{ width: "100%" }} size="middle">
      <Space align="start">
        <Thumb url={r.imageUrl} size={64} />
        <Space direction="vertical" size={2}>
          <Typography.Text strong>{r.title ?? "-"}</Typography.Text>
          <Space size={4} wrap>
            <Tag>{periodLabel(r.period, r.periodDays)}</Tag>
            <LabelTag map={VERDICT} value={r.verdict} />
            <AiCell r={r} />
            <HandledCell r={r} />
          </Space>
        </Space>
      </Space>
      {r.aiStatus === "NOT_GENERATED" && <Alert type="info" showIcon message={t("AI 复盘未生成，只显示数字。")} />}
      {r.guardCode && <Alert type="warning" showIcon message={GUARD[r.guardCode] ?? r.guardCode} />}
      {!!r.reasons.length && (
        <Descriptions size="small" column={1} title={t("AI 理由")}>
          {r.reasons.map((x, i) => (
            <Descriptions.Item key={i} label={String(i + 1)}>
              {x}
            </Descriptions.Item>
          ))}
        </Descriptions>
      )}
      {!!r.delistConditions.length && (
        <Space size={[4, 4]} wrap>
          <Typography.Text>{t("满足的下架条件：")}</Typography.Text>
          {r.delistConditions.map((c) => (
            <Tag key={c} color="red">
              {CONDITION[c] ?? c}
            </Tag>
          ))}
        </Space>
      )}
      {r.adjustments && (r.adjustments.title || r.adjustments.imageHint || r.adjustments.priceHint) && (
        <Descriptions size="small" column={1} bordered title={t("调整建议")}>
          {r.adjustments.title && <Descriptions.Item label={t("建议标题")}>{r.adjustments.title}</Descriptions.Item>}
          {r.adjustments.imageHint && <Descriptions.Item label={t("主图建议")}>{r.adjustments.imageHint}</Descriptions.Item>}
          {r.adjustments.priceHint && <Descriptions.Item label={t("价格建议")}>{r.adjustments.priceHint}</Descriptions.Item>}
        </Descriptions>
      )}
      {r.pendingInboxItemId && <Alert type="info" showIcon message={pendingText} action={<Link to="/agent/inbox">{t("去处理")}</Link>} />}
      {canAct && pending && (
        <Space>
          <Button type="primary" loading={busy} disabled={!r.aiRecommendation || !!r.pendingInboxItemId} onClick={adopt}>
            {t("采纳")}
          </Button>
          <Button loading={busy} onClick={() => setDeclineOpen(true)}>
            {t("不采纳")}
          </Button>
        </Space>
      )}
      <ActionResult r={r} />
      <Metrics m={m} />
      <Modal
        open={adjustOpen}
        title={t("调整标题与主图")}
        okText={t("提交修改建议")}
        confirmLoading={busy}
        onCancel={() => setAdjustOpen(false)}
        onOk={() => act({ adopt: true, title: title.trim() || undefined, mainImageUrl: image })}
      >
        <Space direction="vertical" style={{ width: "100%" }}>
          <Typography.Text type="secondary">{t("提交为商品修改建议，审核通过后生效。")}</Typography.Text>
          <Input aria-label={t("新标题")} value={title} maxLength={200} onChange={(e) => setTitle(e.target.value)} />
          <Radio.Group value={image} onChange={(e) => setImage(e.target.value)}>
            <Space wrap>
              {r.imageOptions.map((u, i) => (
                <Radio key={u} value={u} aria-label={t("图片 {{n}}", { n: String(i + 1) })}>
                  <Thumb url={u} size={56} />
                </Radio>
              ))}
            </Space>
          </Radio.Group>
        </Space>
      </Modal>
      <Modal
        open={declineOpen}
        title={t("不采纳 AI 建议")}
        okText={t("确认")}
        confirmLoading={busy}
        onCancel={() => setDeclineOpen(false)}
        onOk={() => act({ adopt: false, note: note.trim() || undefined })}
      >
        <Input.TextArea aria-label={t("备注")} rows={3} maxLength={500} value={note} onChange={(e) => setNote(e.target.value)} />
      </Modal>
    </Space>
  );
}

function ReviewTable({ status, canManage }: { status: string; canManage: boolean }) {
  const qc = useQueryClient();
  const q = useQuery({ queryKey: ["selection-reviews", status], queryFn: () => reviewApi.list(status) });
  const [open, setOpen] = useState<string | null>(null);
  const enabled = q.data?.enabled ?? true;
  return (
    <Space direction="vertical" style={{ width: "100%" }}>
      {q.data && !enabled && <Alert type="info" showIcon message={t("上架后复盘未开启")} />}
      {q.error && <Alert type="error" message={errorMessage(q.error, t("加载失败"))} />}
      <Table<ReviewView>
        size="middle"
        sticky={{ offsetHeader: 56 }}
        rowKey="reviewId"
        loading={q.isLoading}
        dataSource={q.data?.items ?? []}
        pagination={{ pageSize: 20, showSizeChanger: true, showTotal: (n) => t("共 {{n}} 条", { n }) }}
        scroll={{ x: "max-content", y: "calc(100vh - 324px)" }}
        onRow={(r) => ({ onClick: () => setOpen(r.reviewId), style: { cursor: "pointer" } })}
        columns={[
          {
            title: t("商品"),
            render: (_, r) => (
              <Space>
                <Thumb url={r.imageUrl} size={40} />
                <span>{r.title ?? "-"}</span>
              </Space>
            ),
          },
          { title: t("周期"), render: (_, r) => periodLabel(r.period, r.periodDays) },
          { title: t("对比预期"), render: (_, r) => <LabelTag map={VERDICT} value={r.verdict} /> },
          { title: t("AI 建议"), render: (_, r) => <AiCell r={r} /> },
          {
            title: t("护栏"),
            render: (_, r) => (r.guardCode ? <Tag color="orange">{GUARD[r.guardCode] ?? r.guardCode}</Tag> : "-"),
          },
          { title: t("处理"), render: (_, r) => <HandledCell r={r} /> },
          { title: t("生成时间"), render: (_, r) => time(r.createdAt) },
        ]}
      />
      <Drawer open={open !== null} width={720} title={t("复盘卡片")} onClose={() => setOpen(null)} destroyOnClose>
        {open && <Detail id={open} canAct={canManage && enabled} onDone={() => void qc.invalidateQueries({ queryKey: ["selection-reviews"] })} />}
      </Drawer>
    </Space>
  );
}

/**
 * 智能选品 / 上架复盘（平台 SPI 计划 X4；选品页「上架后复盘」）：第 7、14、30 天（之后每 30 天）的复盘卡片，实际对比上架时的预期，AI 五类建议
 * （经代码护栏）。运营采纳（加推 → 帖子草稿；调整 → 改标题 / 主图的修改建议；建议下架 → 下架）或不采纳。查看 selection:read，采纳 selection:manage。
 */
export function ReviewsPage() {
  const { data: session } = useStaffSession();
  const perms = new Set(session?.permissions ?? []);
  const canManage = perms.has("*") || perms.has("selection:manage");
  return (
    <Space direction="vertical" size={16} style={{ width: "100%" }}>
      <Space style={{ justifyContent: "space-between", width: "100%" }}>
        <Typography.Title level={4} style={{ margin: 0 }}>
          {t("上架复盘")}
        </Typography.Title>
        <Link to="/selection/ai-stats">{t("AI 采纳率与命中率")}</Link>
      </Space>
      <Tabs
        destroyInactiveTabPane
        items={[
          { key: "PENDING", label: t("待处理"), children: <ReviewTable status="PENDING" canManage={canManage} /> },
          { key: "ACTED", label: t("已处理"), children: <ReviewTable status="ACTED" canManage={canManage} /> },
          { key: "ALL", label: t("全部"), children: <ReviewTable status="ALL" canManage={canManage} /> },
        ]}
      />
    </Space>
  );
}
