import { useQuery } from "@tanstack/react-query";
import { errorMessage } from "@yuanyuan/api-client";
import {
  Alert,
  Button,
  Card,
  Descriptions,
  Form,
  Input,
  Modal,
  Radio,
  Space,
  Spin,
  Table,
  Tag,
  TreeSelect,
  Typography,
} from "antd";
import { useState } from "react";
import { catalogApi } from "../../api";
import { t } from "../../i18n";
import { leafTreeData } from "../product/CategoriesPage";
import {
  selectionApi,
  type CandidateWorkspace,
  type FlowStepView,
  type ListingContent,
  type ListingPreview,
  type ListingView,
} from "./selectionApi";
import {
  AI_ACTION,
  ERROR_KIND,
  errorText,
  https,
  LabelTag,
  ListingStatusTag,
  money,
  OUTLOOK,
  pct,
  REJECT_REASONS,
  STEP,
  STEP_STATUS,
  STEPS,
  time,
  WAITING_FOR,
} from "./selectionUi";

/** 候选详情页的部件、常量与工具（从 CandidateDetailPage 拆出，iteration-5 #903）。 */
export const RISK_TYPE: Record<string, string> = {
  IP: t("知识产权"),
  SAFETY: t("安全"),
  LOGISTICS: t("物流"),
  RETURN: t("退货"),
  SEASONAL: t("季节性"),
  COMPETITION: t("竞争"),
};

export const SEVERITY: Record<string, { label: string; color?: string }> = {
  LOW: { label: t("低"), color: "default" },
  MEDIUM: { label: t("中"), color: "orange" },
  HIGH: { label: t("高"), color: "red" },
};

export const TREND_STAGE: Record<string, string> = {
  EMERGING: t("萌芽"),
  PEAKING: t("高峰"),
  MATURE: t("成熟"),
  FADING: t("衰退"),
};

export const COMPLIANCE_FLAG: Record<string, string> = {
  PROP65: "Prop 65",
  HAZMAT: t("危险品"),
  BATTERIES: t("电池"),
};

export const PRICE_DEBOUNCE_MS = 400;

export interface PreviewForm {
  title: string;
  features: string[];
  description: string;
  imageUrls: string[];
  categoryId?: string;
  brand?: string;
  price?: number | null;
  stockCap: number;
  complianceConfirmed?: boolean;
}

export function toForm(p: ListingPreview): PreviewForm {
  const c = p.content;
  return {
    title: c.title ?? "",
    features: c.features?.length ? [...c.features] : [""],
    description: c.description ?? "",
    imageUrls: c.imageUrls ?? [],
    categoryId: c.categoryId ?? undefined,
    brand: c.brand ?? "Generic",
    price: p.price?.amount ? Number(p.price.amount) : null,
    stockCap: p.stockCap,
    complianceConfirmed: c.complianceConfirmed ?? false,
  };
}

/** 预览表单 → 上架内容（图片按货源图顺序，第一张为主图；品牌缺省 Generic；类目要求合规申报时带上确认）。 */
export function toContent(v: PreviewForm, p: ListingPreview): ListingContent {
  const chosen = new Set(v.imageUrls ?? []);
  const ordered = (p.sourceImages ?? []).filter((u) => chosen.has(u));
  return {
    title: (v.title ?? "").trim(),
    features: (v.features ?? []).map((f) => (f ?? "").trim()).filter(Boolean),
    description: (v.description ?? "").trim(),
    imageUrls: ordered.length ? ordered : [...chosen],
    categoryId: v.categoryId?.trim() || null,
    brand: v.brand?.trim() || "Generic",
    attributes: p.content.attributes ?? null,
    complianceConfirmed: (p.complianceFlags?.length ?? 0) > 0 ? !!v.complianceConfirmed : false,
  };
}

/**
 * 类目：能读到后台类目树时用树选择（只能选叶子类目，可搜索）；没有商品类目查看权限或加载失败时退回输入类目 id。
 */
/** 候选状态（选品流水线 selection_candidate.status）。 */
export const CANDIDATE_STATUS: Record<string, { label: string; color?: string }> = {
  PASSED: { label: t("已通过筛选"), color: "green" },
  FILTERED: { label: t("被硬过滤"), color: "red" },
  UNPRICED: { label: t("测算未完成"), color: "orange" },
  DROPPED: { label: t("已掉出前列") },
};

export function CategoryPicker({ value, onChange, disabled }: { value?: string; onChange?: (v?: string) => void; disabled?: boolean }) {
  const cats = useQuery({ queryKey: ["catalog-categories"], queryFn: catalogApi.categories, retry: false, staleTime: 5 * 60_000 });
  if (!cats.data?.length) return <Input aria-label={t("类目 id")} placeholder={t("类目 id")} value={value} disabled={disabled} onChange={(e) => onChange?.(e.target.value)} />;
  return (
    <TreeSelect
      aria-label={t("类目")}
      showSearch
      allowClear
      treeNodeFilterProp="title"
      placeholder={t("选择叶子类目")}
      value={value || undefined}
      disabled={disabled}
      onChange={(v) => onChange?.(v ?? undefined)}
      treeData={leafTreeData(cats.data)}
      style={{ width: "100%" }}
    />
  );
}

export function parse(json?: string | null): Record<string, unknown> | null | "invalid" {
  if (!json) return null;
  try {
    const v = JSON.parse(json);
    return v && typeof v === "object" ? (v as Record<string, unknown>) : "invalid";
  } catch {
    return "invalid";
  }
}

export const str = (v: unknown) => (v === null || v === undefined || v === "" ? "-" : String(v));
export const usd = (v: unknown) => (v === null || v === undefined || v === "" ? "-" : money({ amount: String(v), currency: "USD" }));

export function Links({ urls }: { urls: string[] }) {
  const safe = urls.filter(https);
  if (!safe.length) return <>-</>;
  return (
    <Space direction="vertical" size={0}>
      {safe.map((u) => (
        <Typography.Link key={u} href={u} target="_blank" rel="noopener noreferrer" ellipsis style={{ maxWidth: 320 }}>
          {u}
        </Typography.Link>
      ))}
    </Space>
  );
}

/** 改价试算：按防抖后的售价请求服务端（不在前端复制成本公式）。 */
export function PriceCheckPanel({ candidateId, amount, currency }: { candidateId: string; amount: string | null; currency: string }) {
  const q = useQuery({ meta: { silentError: true },
    queryKey: ["selection-price-check", candidateId, amount, currency],
    queryFn: () => selectionApi.priceCheck(candidateId, { amount: amount!, currency }),
    enabled: !!amount,
  });
  if (!amount) return <Typography.Text type="secondary">{t("填写售价后试算毛利")}</Typography.Text>;
  if (q.error) return <Typography.Text type="danger">{errorMessage(q.error, t("试算失败"))}</Typography.Text>;
  const c = q.data;
  if (!c) return <Spin size="small" />;
  return (
    <Descriptions size="small" column={{ xs: 1, sm: 2, md: 4 }} bordered>
      <Descriptions.Item label={t("到手成本")}>{money(c.landedCost)}</Descriptions.Item>
      <Descriptions.Item label={t("毛利额")}>{money(c.marginAmount)}</Descriptions.Item>
      <Descriptions.Item label={t("毛利率")}>
        <span data-testid="price-check-margin-rate">{pct(c.marginRate)}</span>
      </Descriptions.Item>
      <Descriptions.Item label={t("底线")}>
        <Space size={4}>
          <span>{pct(c.marginFloor)}</span>
          {c.meetsFloor ? <Tag color="green">{t("达到底线")}</Tag> : <Tag color="red">{t("低于底线")}</Tag>}
        </Space>
      </Descriptions.Item>
    </Descriptions>
  );
}

export function RejectModal({ open, busy, onClose, onSubmit }: { open: boolean; busy: boolean; onClose: () => void; onSubmit: (reasonCode: string, note?: string) => void }) {
  const [form] = Form.useForm<{ reasonCode?: string; note?: string }>();
  const reason = Form.useWatch("reasonCode", form);
  const submit = async () => {
    let v: { reasonCode?: string; note?: string };
    try {
      v = await form.validateFields();
    } catch {
      return;
    }
    if (!v.reasonCode) return;
    onSubmit(v.reasonCode, v.note?.trim() || undefined);
  };
  return (
    <Modal
      open={open}
      title={t("驳回候选")}
      okText={t("驳回")}
      okButtonProps={{ danger: true, loading: busy, disabled: !reason }}
      onOk={() => void submit()}
      onCancel={() => {
        form.resetFields();
        onClose();
      }}
      destroyOnHidden
    >
      <Form form={form} layout="vertical" preserve={false}>
        <Form.Item name="reasonCode" label={t("驳回原因")} rules={[{ required: true, message: t("请选择驳回原因") }]}>
          <Radio.Group options={REJECT_REASONS} />
        </Form.Item>
        <Form.Item
          name="note"
          label={t("说明")}
          dependencies={["reasonCode"]}
          rules={[
            ({ getFieldValue }) => ({
              validator: async (_, v?: string) => {
                if (getFieldValue("reasonCode") === "OTHER" && !v?.trim()) throw new Error(t("选「其他」时须填写说明"));
              },
            }),
          ]}
        >
          <Input.TextArea rows={3} maxLength={500} />
        </Form.Item>
        <Typography.Text type="secondary">{t("同一主题 30 天内不再推荐。")}</Typography.Text>
      </Form>
    </Modal>
  );
}

/** 一键上架七步进度；失败时可重试（可带预览表单里改过的文案），进行中 / 等待中可刷新。 */
export function ListingProgress({ listing, canManage, onRetry }: { listing: ListingView; canManage: boolean; onRetry: (decisionId: string, withContent: boolean) => Promise<void> }) {
  const flow = useQuery({ queryKey: ["selection-flow", listing.decisionId], queryFn: () => selectionApi.flow(listing.decisionId), initialData: listing });
  const l = flow.data ?? listing;
  const [busy, setBusy] = useState<"plain" | "content" | null>(null);
  const byStep = new Map((l.steps ?? []).map((s) => [s.step, s]));
  const rows: FlowStepView[] = STEPS.map(
    (step, i) => byStep.get(step) ?? { step, seq: i + 1, status: "PENDING", attempt: 0, errorKind: null, lastError: null, waitingFor: null, updatedAt: null },
  );
  const retry = async (withContent: boolean) => {
    setBusy(withContent ? "content" : "plain");
    try {
      await onRetry(l.decisionId, withContent);
      void flow.refetch();
    } finally {
      setBusy(null);
    }
  };
  return (
    <Card
      size="small"
      title={t("上架进度")}
      extra={
        <Space wrap>
          <ListingStatusTag listing={l} />
          {(l.status === "RUNNING" || l.status === "WAITING") && (
            <Button size="small" loading={flow.isFetching} onClick={() => void flow.refetch()}>
              {t("刷新")}
            </Button>
          )}
          {canManage && l.status === "FAILED" && (
            <>
              <Button size="small" type="primary" loading={busy === "plain"} disabled={!!busy} onClick={() => void retry(false)}>
                {t("重试")}
              </Button>
              <Button size="small" loading={busy === "content"} disabled={!!busy} onClick={() => void retry(true)}>
                {t("修改文案后重试")}
              </Button>
            </>
          )}
        </Space>
      }
    >
      <Space direction="vertical" style={{ width: "100%" }}>
        <Descriptions size="small" column={{ xs: 1, sm: 2, md: 4 }}>
          <Descriptions.Item label={t("当前步骤")}>{STEP[l.currentStep] ?? l.currentStep}</Descriptions.Item>
          <Descriptions.Item label={t("售价")}>{money(l.price)}</Descriptions.Item>
          <Descriptions.Item label={t("库存上限")}>{l.stockCap}</Descriptions.Item>
          <Descriptions.Item label={t("下次自动重试")}>{time(l.nextRetryAt)}</Descriptions.Item>
          {l.submissionNo && <Descriptions.Item label={t("发品提交")}>{l.submissionNo}</Descriptions.Item>}
          {l.offerId && <Descriptions.Item label="offerId">{l.offerId}</Descriptions.Item>}
          {l.listedAt && <Descriptions.Item label={t("上架时间")}>{time(l.listedAt)}</Descriptions.Item>}
        </Descriptions>
        {l.lastError && <Alert type="error" showIcon message={errorText(l.lastError)} />}
        <Table<FlowStepView>
          size="small"
          rowKey="step"
          pagination={false}
          dataSource={rows}
          scroll={{ x: true }}
          columns={[
            { title: "#", dataIndex: "seq", width: 40 },
            { title: t("步骤"), render: (_, s) => STEP[s.step] ?? s.step },
            { title: t("状态"), render: (_, s) => <LabelTag map={STEP_STATUS} value={s.status} /> },
            { title: t("尝试次数"), dataIndex: "attempt", align: "right" as const },
            {
              title: t("失败原因"),
              render: (_, s) =>
                s.lastError ? (
                  <Space direction="vertical" size={0}>
                    <Typography.Text type="danger">{errorText(s.lastError)}</Typography.Text>
                    {s.errorKind && <Typography.Text type="secondary">{ERROR_KIND[s.errorKind] ?? s.errorKind}</Typography.Text>}
                  </Space>
                ) : (
                  "-"
                ),
            },
            { title: t("等待原因"), render: (_, s) => (s.waitingFor ? (WAITING_FOR[s.waitingFor] ?? s.waitingFor) : "-") },
            { title: t("更新时间"), render: (_, s) => time(s.updatedAt) },
          ]}
        />
      </Space>
    </Card>
  );
}

export function CostBreakdown({ ws }: { ws: CandidateWorkspace }) {
  const r = ws.detail.latest;
  const parsed = parse(ws.detail.costDetailJson);
  const d = parsed && parsed !== "invalid" ? parsed : {};
  const params = (d.params && typeof d.params === "object" ? d.params : {}) as Record<string, unknown>;
  return (
    <Card size="small" title={t("成本拆解")}>
      <Descriptions size="small" column={{ xs: 1, sm: 2, md: 3 }} bordered>
        <Descriptions.Item label={t("货源价")}>{money(r?.sourceCost)}</Descriptions.Item>
        <Descriptions.Item label={t("运费")}>{money(r?.shippingCost)}</Descriptions.Item>
        <Descriptions.Item label={t("支付手续费")}>{usd(d.paymentFee)}</Descriptions.Item>
        <Descriptions.Item label={t("退货预留")}>{usd(d.returnReserve)}</Descriptions.Item>
        <Descriptions.Item label={t("获客成本")}>{usd(d.cac)}</Descriptions.Item>
        <Descriptions.Item label={t("到手成本")}>{money(r?.landedCost)}</Descriptions.Item>
        <Descriptions.Item label={t("底线价")}>{money(r?.floorPrice)}</Descriptions.Item>
        <Descriptions.Item label={t("建议价")}>{money(r?.suggestedPrice)}</Descriptions.Item>
        <Descriptions.Item label={t("价格上限")}>{usd(d.ceiling)}</Descriptions.Item>
        <Descriptions.Item label={t("市场价")}>{usd(d.marketPrice)}</Descriptions.Item>
        <Descriptions.Item label={t("毛利额")}>{money(r?.marginAmount)}</Descriptions.Item>
        <Descriptions.Item label={t("毛利率")}>{pct(r?.marginRate)}</Descriptions.Item>
        <Descriptions.Item label={t("毛利率底线")}>{params.marginFloor !== undefined ? pct(Number(params.marginFloor)) : "-"}</Descriptions.Item>
        <Descriptions.Item label={t("美国仓库存")}>{str(d.stock)}</Descriptions.Item>
        <Descriptions.Item label={t("物流方式")}>{str(d.shippingOption)}</Descriptions.Item>
        <Descriptions.Item label={t("最慢送达（天）")}>{str(d.shippingMaxDays)}</Descriptions.Item>
        <Descriptions.Item label={t("重量（克）")}>{str(d.weightGrams)}</Descriptions.Item>
        <Descriptions.Item label={t("尺寸（毫米）")}>{str(d.dimsMm)}</Descriptions.Item>
        <Descriptions.Item label={t("品牌风险")}>{str(d.brandRisk)}</Descriptions.Item>
      </Descriptions>
    </Card>
  );
}

export type Obj = Record<string, unknown>;
export const obj = (v: unknown): Obj => (v && typeof v === "object" && !Array.isArray(v) ? (v as Obj) : {});
export const arr = (v: unknown): Obj[] => (Array.isArray(v) ? v.map(obj) : []);

export function AiReport({ json }: { json?: string | null }) {
  const r = parse(json);
  if (r === null)
    return (
      <Card size="small" title={t("AI 报告")}>
        <Tag color="orange">{t("AI 报告未生成")}</Tag>
      </Card>
    );
  if (r === "invalid")
    return (
      <Card size="small" title={t("AI 报告")}>
        <Typography.Paragraph type="secondary">{t("报告格式无法解析，显示原文：")}</Typography.Paragraph>
        <pre style={{ whiteSpace: "pre-wrap", wordBreak: "break-all", maxHeight: 320, overflow: "auto" }}>{json}</pre>
      </Card>
    );
  const rec = obj(r.recommendation);
  const price = obj(r.price);
  const trend = obj(r.trend);
  const exp = obj(r.expectation);
  const risks = arr(r.risks);
  const citations = arr(r.citations).filter((c) => https(String(c.url ?? "")));
  return (
    <Card size="small" title={t("AI 报告")}>
      <Space direction="vertical" style={{ width: "100%" }}>
        <Space wrap>
          <LabelTag map={OUTLOOK} value={r.outlook ? String(r.outlook) : null} />
          <LabelTag map={AI_ACTION} value={rec.action ? String(rec.action) : null} />
          {trend.stage ? <Tag>{t("趋势：{{stage}}", { stage: TREND_STAGE[String(trend.stage)] ?? String(trend.stage) })}</Tag> : null}
        </Space>
        {r.outlookSummary ? <Typography.Paragraph style={{ margin: 0 }}>{String(r.outlookSummary)}</Typography.Paragraph> : null}
        {rec.reason ? <Typography.Paragraph style={{ margin: 0 }}>{t("建议理由：{{reason}}", { reason: String(rec.reason) })}</Typography.Paragraph> : null}
        <Descriptions size="small" column={{ xs: 1, sm: 2, md: 3 }}>
          <Descriptions.Item label={t("主流价格区间")}>{`${usd(price.low)} – ${usd(price.high)}`}</Descriptions.Item>
          <Descriptions.Item label={t("AI 建议价")}>{usd(price.recommended)}</Descriptions.Item>
          <Descriptions.Item label={t("30 天销量预估")}>{exp.sales30dLow !== undefined ? `${str(exp.sales30dLow)} – ${str(exp.sales30dHigh)}` : "-"}</Descriptions.Item>
          {trend.seasonality ? <Descriptions.Item label={t("季节性")}>{String(trend.seasonality)}</Descriptions.Item> : null}
          {price.rationale ? <Descriptions.Item label={t("定价依据")}>{String(price.rationale)}</Descriptions.Item> : null}
        </Descriptions>
        <Typography.Text strong>{t("风险")}</Typography.Text>
        {risks.length ? (
          <Space direction="vertical" size={2}>
            {risks.map((k, i) => (
              <span key={i}>
                <LabelTag map={SEVERITY} value={k.severity ? String(k.severity) : null} /> {RISK_TYPE[String(k.type)] ?? str(k.type)}：{str(k.description)}
              </span>
            ))}
          </Space>
        ) : (
          <Typography.Text type="secondary">-</Typography.Text>
        )}
        <Typography.Text strong>{t("引用来源")}</Typography.Text>
        {citations.length ? (
          <Space direction="vertical" size={2}>
            {citations.map((c, i) => (
              <span key={i}>
                <Typography.Link href={String(c.url)} target="_blank" rel="noopener noreferrer">
                  {String(c.url)}
                </Typography.Link>
                {c.excerpt ? <Typography.Text type="secondary"> — {String(c.excerpt)}</Typography.Text> : null}
              </span>
            ))}
          </Space>
        ) : (
          <Typography.Text type="secondary">-</Typography.Text>
        )}
      </Space>
    </Card>
  );
}
