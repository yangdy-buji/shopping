import { useQuery, useQueryClient } from "@tanstack/react-query";
import { errorMessage } from "@yuanyuan/api-client";
import {
  Alert,
  App,
  Button,
  Card,
  Checkbox,
  Col,
  Descriptions,
  Form,
  Input,
  InputNumber,
  Modal,
  Radio,
  Result,
  Row,
  Space,
  Spin,
  Table,
  Tabs,
  Tag,
  Tooltip,
  TreeSelect,
  Typography,
} from "antd";
import { useRef, useState } from "react";
import { Link, useParams } from "react-router";
import { catalogApi } from "../../api";
import { t } from "../../i18n";
import { leafTreeData } from "../product/CategoriesPage";
import { useStaffSession } from "../../session";
import {
  selectionApi,
  type CandidateWorkspace,
  type DecideRequest,
  type EvidenceView,
  type FlowStepView,
  type ListingContent,
  type ListingPreview,
  type ListingView,
  type SiblingView,
} from "./selectionApi";
import {
  AI_ACTION,
  DECISION,
  Dimensions,
  ERROR_KIND,
  errorText,
  FILTER,
  https,
  LabelTag,
  METRIC_TYPE,
  ListingStatusTag,
  money,
  NOTE,
  OUTLOOK,
  pct,
  REJECT_REASONS,
  score,
  STEP,
  STEP_STATUS,
  STEPS,
  Thumb,
  time,
  WAITING_FOR,
} from "./selectionUi";

const RISK_TYPE: Record<string, string> = {
  IP: t("知识产权"),
  SAFETY: t("安全"),
  LOGISTICS: t("物流"),
  RETURN: t("退货"),
  SEASONAL: t("季节性"),
  COMPETITION: t("竞争"),
};

const SEVERITY: Record<string, { label: string; color?: string }> = {
  LOW: { label: t("低"), color: "default" },
  MEDIUM: { label: t("中"), color: "orange" },
  HIGH: { label: t("高"), color: "red" },
};

const TREND_STAGE: Record<string, string> = {
  EMERGING: t("萌芽"),
  PEAKING: t("高峰"),
  MATURE: t("成熟"),
  FADING: t("衰退"),
};

const COMPLIANCE_FLAG: Record<string, string> = {
  PROP65: "Prop 65",
  HAZMAT: t("危险品"),
  BATTERIES: t("电池"),
};

const PRICE_DEBOUNCE_MS = 400;

interface PreviewForm {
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

function toForm(p: ListingPreview): PreviewForm {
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
function toContent(v: PreviewForm, p: ListingPreview): ListingContent {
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
const CANDIDATE_STATUS: Record<string, { label: string; color?: string }> = {
  PASSED: { label: t("已通过筛选"), color: "green" },
  FILTERED: { label: t("被硬过滤"), color: "red" },
  UNPRICED: { label: t("测算未完成"), color: "orange" },
  DROPPED: { label: t("已掉出前列") },
};

function CategoryPicker({ value, onChange, disabled }: { value?: string; onChange?: (v?: string) => void; disabled?: boolean }) {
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

function parse(json?: string | null): Record<string, unknown> | null | "invalid" {
  if (!json) return null;
  try {
    const v = JSON.parse(json);
    return v && typeof v === "object" ? (v as Record<string, unknown>) : "invalid";
  } catch {
    return "invalid";
  }
}

const str = (v: unknown) => (v === null || v === undefined || v === "" ? "-" : String(v));
const usd = (v: unknown) => (v === null || v === undefined || v === "" ? "-" : money({ amount: String(v), currency: "USD" }));

function Links({ urls }: { urls: string[] }) {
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
function PriceCheckPanel({ candidateId, amount, currency }: { candidateId: string; amount: string | null; currency: string }) {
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

function RejectModal({ open, busy, onClose, onSubmit }: { open: boolean; busy: boolean; onClose: () => void; onSubmit: (reasonCode: string, note?: string) => void }) {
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
function ListingProgress({ listing, canManage, onRetry }: { listing: ListingView; canManage: boolean; onRetry: (decisionId: string, withContent: boolean) => Promise<void> }) {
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

function CostBreakdown({ ws }: { ws: CandidateWorkspace }) {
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

type Obj = Record<string, unknown>;
const obj = (v: unknown): Obj => (v && typeof v === "object" && !Array.isArray(v) ? (v as Obj) : {});
const arr = (v: unknown): Obj[] => (Array.isArray(v) ? v.map(obj) : []);

function AiReport({ json }: { json?: string | null }) {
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

function Workspace({ candidateId, ws, canManage }: { candidateId: string; ws: CandidateWorkspace; canManage: boolean }) {
  const { message } = App.useApp();
  const qc = useQueryClient();
  const [form] = Form.useForm<PreviewForm>();
  const [preview, setPreview] = useState<ListingPreview>(ws.preview);
  const currency = preview.price?.currency ?? "USD";
  const initial = toForm(ws.preview);
  const [checkAmount, setCheckAmount] = useState<string | null>(initial.price ? initial.price.toFixed(2) : null);
  const timer = useRef<ReturnType<typeof setTimeout> | undefined>(undefined);
  const [busy, setBusy] = useState<string | null>(null);
  const [rejecting, setRejecting] = useState(false);
  const confirmed = Form.useWatch("complianceConfirmed", form);
  const images = Form.useWatch("imageUrls", form) as string[] | undefined;
  const flags = preview.complianceFlags ?? [];
  const d = ws.detail;
  const r = d.latest;

  const refresh = () => qc.invalidateQueries({ queryKey: ["selection-candidate", candidateId] });

  const onPrice = (v: number | null) => {
    clearTimeout(timer.current);
    timer.current = setTimeout(() => setCheckAmount(v !== null && v !== undefined && v > 0 ? Number(v).toFixed(2) : null), PRICE_DEBOUNCE_MS);
  };

  const draft = async () => {
    setBusy("draft");
    try {
      const p = await selectionApi.generateDraft(candidateId);
      setPreview(p);
      const v = toForm(p);
      form.setFieldsValue(v);
      setCheckAmount(v.price ? v.price.toFixed(2) : null);
      message.success(t("已生成文案草稿"));
    } catch (e) {
      message.error(errorMessage(e, t("生成失败")));
    } finally {
      setBusy(null);
    }
  };

  const decide = async (body: DecideRequest, key: string) => {
    setBusy(key);
    try {
      const res = await selectionApi.decide(candidateId, body);
      if (res.submission && res.submission.status !== "EXECUTED") {
        message.success(t("已提交到「待我处理」，批准后开始上架"));
      } else {
        message.success(t("已提交：{{decision}}", { decision: DECISION[body.decision] ?? body.decision }));
      }
      setRejecting(false);
      void refresh();
      void qc.invalidateQueries({ queryKey: ["selection-today"] });
      void qc.invalidateQueries({ queryKey: ["selection-listings"] });
    } catch (e) {
      message.error(errorMessage(e, t("提交失败")));
    } finally {
      setBusy(null);
    }
  };

  const list = async () => {
    let v: PreviewForm;
    try {
      v = await form.validateFields();
    } catch {
      return;
    }
    if (v.price === null || v.price === undefined) return;
    await decide({ decision: "LIST", content: toContent(v, preview), price: { amount: Number(v.price).toFixed(2), currency }, stockCap: v.stockCap }, "LIST");
  };

  const retry = async (decisionId: string, withContent: boolean) => {
    try {
      const content = withContent ? toContent(await form.validateFields(), preview) : null;
      await selectionApi.retry(decisionId, { content });
      message.success(t("已重新提交上架流程"));
      void refresh();
      void qc.invalidateQueries({ queryKey: ["selection-listings"] });
    } catch (e) {
      if (e && typeof e === "object" && "errorFields" in e) return;
      message.error(errorMessage(e, t("重试失败")));
    }
  };

  const listBlocked = !ws.listingEnabled
    ? t("一键上架未开启，只能观察 / 驳回")
    : !ws.gatewayEnabled
      ? t("动作网关未开启，「通过并上架」暂不可用")
      : ws.pendingInboxItemId
        ? t("已提交到「待我处理」，等待批准")
        : !ws.decidable
          ? t("该候选已有进行中的决定或不能上架")
          : flags.length && !confirmed
            ? t("请先勾选合规确认")
            : null;
  const decided = !ws.decidable;
  const evidenceTable = (
    <Table<EvidenceView>
      size="small"
      rowKey={(e) => `${e.sourceCode}|${e.bizDate}|${e.subject}|${e.metricType}`}
      dataSource={ws.evidence ?? []}
      pagination={{ pageSize: 10, hideOnSinglePage: true }}
      scroll={{ x: true }}
      columns={[
        { title: t("来源"), dataIndex: "sourceCode" },
        { title: t("业务日"), dataIndex: "bizDate" },
        { title: t("主题"), dataIndex: "subject" },
        { title: t("口径"), render: (_, e) => METRIC_TYPE[e.metricType] ?? e.metricType },
        { title: t("强度"), render: (_, e) => score(e.strength), align: "right" as const },
        { title: t("证据链接"), render: (_, e) => <Links urls={e.evidenceUrls ?? []} /> },
      ]}
    />
  );
  const siblingTable = (
    <Table<SiblingView>
      size="small"
      rowKey="candidateId"
      dataSource={ws.siblings ?? []}
      pagination={false}
      scroll={{ x: true }}
      columns={[
        { title: t("名次"), render: (_, s) => s.rank ?? "-" },
        { title: t("货源图"), render: (_, s) => <Thumb url={s.imageUrl} /> },
        { title: t("标题"), render: (_, s) => s.title ?? "-" },
        { title: t("货源价"), render: (_, s) => money(s.sourceCost), align: "right" as const },
        { title: t("运费"), render: (_, s) => money(s.shippingCost), align: "right" as const },
        { title: t("建议价"), render: (_, s) => money(s.suggestedPrice), align: "right" as const },
        { title: t("毛利率"), render: (_, s) => pct(s.marginRate), align: "right" as const },
        { title: t("综合分"), render: (_, s) => score(s.total), align: "right" as const },
        { title: t("状态"), render: (_, s) => <LabelTag map={CANDIDATE_STATUS} value={s.status} /> },
      ]}
    />
  );

  return (
    <Card
      title={
        <Space wrap>
          {r?.title ?? t("候选详情")}
          {d.topicName && <Tag color="blue">{d.topicName}</Tag>}
          <LabelTag map={CANDIDATE_STATUS} value={d.status} />
          {r && <Typography.Text type="secondary">{t("名次 {{rank}} · 综合分 {{score}}", { rank: r.rank, score: score(r.total) })}</Typography.Text>}
        </Space>
      }
    >
      <Space direction="vertical" size={16} style={{ width: "100%" }}>
        {!ws.listingEnabled && <Alert type="info" showIcon message={t("一键上架未开启，只能观察 / 驳回")} />}
        {ws.pendingInboxItemId && <Alert type="info" showIcon message={t("已提交到「待我处理」，等待批准")} action={<Link to="/agent/inbox">{t("去处理")}</Link>} />}
        {ws.lastDecision && (
          <Alert
            type={ws.lastDecision.decision === "REJECT" ? "warning" : "info"}
            showIcon
            message={t("最近一次决定：{{decision}}（{{time}}）", { decision: DECISION[ws.lastDecision.decision] ?? ws.lastDecision.decision, time: time(ws.lastDecision.decidedAt) })}
            description={
              [
                ws.lastDecision.reasonCode ? (REJECT_REASONS.find((x) => x.value === ws.lastDecision?.reasonCode)?.label ?? ws.lastDecision.reasonCode) : null,
                ws.lastDecision.note,
                ws.lastDecision.watchUntil ? t("观察到 {{date}}", { date: ws.lastDecision.watchUntil }) : null,
              ]
                .filter(Boolean)
                .join(" · ") || undefined
            }
          />
        )}

        <Card
          size="small"
          title={t("上架预览")}
          extra={
            canManage && (
              <Button loading={busy === "draft"} disabled={!!busy || decided} onClick={() => void draft()}>
                {t("生成 AI 文案")}
              </Button>
            )
          }
        >
          <Form<PreviewForm> form={form} layout="vertical" initialValues={initial} disabled={!canManage}>
            <Row gutter={16}>
              <Col xs={24} lg={14}>
                <Form.Item name="title" label={t("标题")} rules={[{ required: true, whitespace: true, message: t("请填写标题") }]}>
                  <Input maxLength={200} showCount />
                </Form.Item>
                <Form.List
                  name="features"
                  rules={[
                    {
                      validator: async (_, v: string[] | undefined) => {
                        const n = (v ?? []).filter((x) => x?.trim()).length;
                        if (n < 3 || n > 7) throw new Error(t("卖点须 3–7 条"));
                      },
                    },
                  ]}
                >
                  {(fields, { add, remove }, { errors }) => (
                    <Form.Item label={t("卖点（3–7 条）")} required>
                      {fields.map((f, i) => (
                        <Space key={f.key} style={{ display: "flex", marginBottom: 8 }} align="start">
                          <Form.Item name={f.name} noStyle>
                            <Input aria-label={t("卖点 {{n}}", { n: i + 1 })} style={{ width: 460, maxWidth: "70vw" }} maxLength={250} />
                          </Form.Item>
                          <Button onClick={() => remove(f.name)} disabled={fields.length <= 1}>
                            {t("删除")}
                          </Button>
                        </Space>
                      ))}
                      <Button type="dashed" onClick={() => add("")} disabled={fields.length >= 7}>
                        {t("添加卖点")}
                      </Button>
                      <Form.ErrorList errors={errors} />
                    </Form.Item>
                  )}
                </Form.List>
                <Form.Item name="description" label={t("描述")} rules={[{ required: true, whitespace: true, message: t("请填写描述") }]}>
                  <Input.TextArea rows={5} />
                </Form.Item>
                <Form.Item name="imageUrls" label={t("图片（勾选顺序按货源图，第一张为主图）")} rules={[{ required: true, type: "array", min: 1, message: t("至少选一张图片") }]}>
                  <Checkbox.Group style={{ display: "flex", flexWrap: "wrap", gap: 8 }}>
                    {(preview.sourceImages ?? []).filter(https).map((u) => (
                      <Checkbox key={u} value={u}>
                        <Space direction="vertical" size={0} align="center">
                          <Thumb url={u} size={72} />
                          {images?.length && preview.sourceImages.filter((x) => images.includes(x))[0] === u ? <Tag color="blue">{t("主图")}</Tag> : null}
                        </Space>
                      </Checkbox>
                    ))}
                  </Checkbox.Group>
                </Form.Item>
              </Col>
              <Col xs={24} lg={10}>
                <Form.Item label={t("类目")} extra={preview.categoryPath ?? undefined}>
                  <Form.Item name="categoryId" noStyle>
                    <CategoryPicker />
                  </Form.Item>
                </Form.Item>
                <Form.Item name="brand" label={t("品牌")} extra={t("没有品牌填 Generic")}>
                  <Input placeholder="Generic" />
                </Form.Item>
                <Form.Item name="price" label={t("售价（{{currency}}）", { currency })} rules={[{ required: true, message: t("请填写售价") }]}>
                  <InputNumber aria-label={t("售价")} min={0.01} step={0.5} precision={2} style={{ width: 160 }} onChange={(v) => onPrice(v as number | null)} />
                </Form.Item>
                <div style={{ marginBottom: 16 }}>
                  <PriceCheckPanel candidateId={candidateId} amount={checkAmount} currency={currency} />
                </div>
                <Form.Item name="stockCap" label={t("库存上限（1–{{max}}）", { max: preview.maxStockCap })} rules={[{ required: true, message: t("请填写库存上限") }]}>
                  <InputNumber aria-label={t("库存上限")} min={1} max={Math.max(1, preview.maxStockCap)} precision={0} style={{ width: 160 }} />
                </Form.Item>
                <Form.Item label={t("预计送达")}>
                  <Typography.Text>
                    {preview.deliveryMinDays !== null && preview.deliveryMinDays !== undefined && preview.deliveryMaxDays !== null && preview.deliveryMaxDays !== undefined
                      ? t("{{min}}–{{max}} 天", { min: preview.deliveryMinDays, max: preview.deliveryMaxDays })
                      : "-"}
                  </Typography.Text>
                </Form.Item>
                {flags.length > 0 && (
                  <Form.Item
                    name="complianceConfirmed"
                    valuePropName="checked"
                    extra={t("本类目要求申报：{{flags}}", { flags: flags.map((f) => COMPLIANCE_FLAG[f] ?? f).join(" / ") })}
                  >
                    <Checkbox>{t("我确认：无需 Prop 65 警示、非危险品、不含电池（带电或危险品请改走供应链后台的发品草稿）")}</Checkbox>
                  </Form.Item>
                )}
              </Col>
            </Row>
          </Form>
          {canManage && (
            <Space wrap>
              <Tooltip title={listBlocked ?? undefined}>
                <Button type="primary" loading={busy === "LIST"} disabled={!!listBlocked || !!busy} onClick={() => void list()}>
                  {t("通过并上架")}
                </Button>
              </Tooltip>
              <Button loading={busy === "WATCH"} disabled={decided || !!busy} onClick={() => void decide({ decision: "WATCH" }, "WATCH")}>
                {t("观察")}
              </Button>
              <Button danger disabled={decided || !!busy} onClick={() => setRejecting(true)}>
                {t("驳回")}
              </Button>
              {listBlocked && <Typography.Text type="secondary">{listBlocked}</Typography.Text>}
            </Space>
          )}
        </Card>

        {ws.listing && <ListingProgress listing={ws.listing} canManage={canManage} onRetry={retry} />}

        <Tabs
          items={[
            {
              key: "ai",
              label: t("AI 报告与硬过滤"),
              forceRender: true,
              children: (
                <Space direction="vertical" size={16} style={{ width: "100%" }}>
                  <AiReport json={d.reportJson} />

                  <Card size="small" title={t("硬过滤与提示")}>
                    <Space direction="vertical" style={{ width: "100%" }}>
                      {(d.filterHits ?? []).length ? (
                        (d.filterHits ?? []).map((h, i) => (
                          <span key={`${h.code}-${i}`}>
                            <Tag color="red">{FILTER[h.code] ?? h.code}</Tag>
                            {h.detail && <Typography.Text type="secondary">{h.detail}</Typography.Text>}
                          </span>
                        ))
                      ) : (
                        <Typography.Text type="secondary">{t("未命中硬过滤")}</Typography.Text>
                      )}
                      {(d.notes ?? []).map((n) => (
                        <Typography.Text key={n} type="warning">
                          {NOTE[n] ?? n}
                        </Typography.Text>
                      ))}
                    </Space>
                  </Card>
                </Space>
              ),
            },
            {
              key: "cost",
              label: t("成本与评分"),
              forceRender: true,
              children: (
                <Space direction="vertical" size={16} style={{ width: "100%" }}>
                  <CostBreakdown ws={ws} />

                  {r?.dimensions?.length ? (
                    <Card size="small" title={t("各维度分")}>
                      <Dimensions dims={r.dimensions} />
                    </Card>
                  ) : null}
                </Space>
              ),
            },
            {
              key: "evidence",
              label: t("信号证据（{{n}}）", { n: ws.evidence?.length ?? 0 }),
              forceRender: true,
              children: evidenceTable,
            },
            {
              key: "siblings",
              label: t("同主题货源（{{n}}）", { n: ws.siblings?.length ?? 0 }),
              forceRender: true,
              children: siblingTable,
            },
          ]}
        />

        <RejectModal
          open={rejecting}
          busy={busy === "REJECT"}
          onClose={() => setRejecting(false)}
          onSubmit={(reasonCode, note) => void decide({ decision: "REJECT", reasonCode: reasonCode as DecideRequest["reasonCode"], note: note ?? null }, "REJECT")}
        />
      </Space>
    </Card>
  );
}

/**
 * 智能选品 / 候选详情（平台 SPI 计划 X3 步骤 2–3；选品页「人工确认与一键上架」）：上方可编辑的上架预览（改价经服务端试算毛利），
 * 决策「通过并上架 / 观察 / 驳回（必选原因）」；下方信号证据、同主题货源对比、成本拆解、AI 报告与硬过滤；有上架流程时显示七步进度与重试。
 * 查看 selection:read，写操作 selection:manage（没有时不显示按钮）。
 */
export function CandidateDetailPage() {
  const { candidateId = "" } = useParams();
  const { data: session } = useStaffSession();
  const perms = new Set(session?.permissions ?? []);
  const canManage = perms.has("*") || perms.has("selection:manage");
  const ws = useQuery({ meta: { silentError: true }, queryKey: ["selection-candidate", candidateId], queryFn: () => selectionApi.candidate(candidateId) });
  if (ws.error) return <Result status="404" title={t("找不到该候选")} subTitle={errorMessage(ws.error, t("加载失败"))} />;
  if (!ws.data) return <Spin />;
  return <Workspace key={candidateId} candidateId={candidateId} ws={ws.data} canManage={canManage} />;
}
