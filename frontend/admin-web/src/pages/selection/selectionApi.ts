import { newIdempotencyKey, request } from "@yuanyuan/api-client";

/*
 * 按后端记录类手写（TrendSourceAdminController、TrendSourceAdminApi、SignalImportApi），比生成类型多了枚举与可空的精确写法；
 * 字段与 AdminComponents 生成类型一致：SourcesResponse、SourceView、UpdateSourceRequest、CollectRunView、SignalView、
 * ImportRequest、ImportResult、ImportRow。Instant / LocalDate 为字符串，BigDecimal 为数字。
 */

/** 合规等级：官方接口 / 授权数据服务商（须合同）/ 人工导入（不参与定时采集）。 */
export type Compliance = "OFFICIAL_API" | "LICENSED_VENDOR" | "OPERATOR_IMPORT";

export interface SourceView {
  code: string;
  name: string;
  /** 平台默认提供方（selection 内置），否则是接入包 */
  platformDefault: boolean;
  /** 当前已装配（接入包被停用或加载失败时为 false，配置保留） */
  installed: boolean;
  enabled: boolean;
  capabilities: string[];
  metricTypes: string[];
  compliance: Compliance | string;
  /** 当前能否被定时任务调度（启用、合规允许、合同未过期） */
  schedulable: boolean;
  dataRetentionDays: number;
  attributionRequired: boolean;
  weight: number;
  settings: Record<string, string> | null;
  contractNo?: string | null;
  contractExpiresAt?: string | null;
  /** 合同 30 天内到期 */
  contractExpiringSoon: boolean;
  complianceConfirmedBy?: number | null;
  complianceConfirmedAt?: string | null;
  lastRunAt?: string | null;
  lastStatus?: string | null;
  lastError?: string | null;
  version: number;
}

export interface SourcesResponse {
  /** 总开关 selection.enabled；关闭时后台只读 */
  enabled: boolean;
  sources: SourceView[];
}

export interface UpdateSourceRequest {
  version: number;
  enabled: boolean;
  /** 启用时须为 true（已确认合规等级） */
  complianceConfirmed: boolean;
  weight: number;
  /** 为 null 不改 */
  settings?: Record<string, string> | null;
  contractNo?: string | null;
  contractExpiresAt?: string | null;
}

export interface CollectRunView {
  bizDate: string;
  sourceCode: string;
  /** DISCOVER / VERIFY */
  phase: string;
  /** SUCCEEDED / FAILED / SKIPPED */
  status: string;
  signalCount: number;
  errorKind?: string | null;
  attempts: number;
  startedAt?: string | null;
  finishedAt?: string | null;
}

export interface SignalView {
  id: number;
  sourceCode: string;
  bizDate: string;
  kind: string;
  subject: string;
  metricType: string;
  rawValue?: number | null;
  evidenceUrls: string[];
  observedAt?: string | null;
}

export interface ImportRow {
  keyword: string;
  link?: string | null;
  note?: string | null;
}

/** 逐行（rows）或 CSV 文本（csv）二选一；都给时用 rows。 */
export interface ImportRequest {
  rows?: ImportRow[] | null;
  csv?: string | null;
}

export interface ImportResult {
  received: number;
  imported: number;
  duplicates: number;
  rejected: number;
}

const base = "/api/admin/v1/selection";
const qs = (p: Record<string, string | number | undefined>) =>
  new URLSearchParams(Object.entries(p).filter((e): e is [string, string | number] => e[1] !== undefined && e[1] !== "").map(([k, v]) => [k, String(v)])).toString();


/*
 * 今日推荐、候选详情与一键上架（平台 SPI 计划 X3，SelectionAdminController；嵌套记录见 SelectionDecisionApi、SelectionQueryApi）。
 * 雪花 id 一律字符串；Money = {amount, currency}（amount 为字符串）；比例（marginRate、marginFloor）是 0–1 的小数，综合分与各维分 0–100。
 */

export interface Money {
  amount: string;
  currency: string;
}

/** 各维度分（demand / growth / profit / supply / competition / fit）。 */
export interface DimensionView {
  code: string;
  score?: number | null;
  weight?: number | null;
  basisKey?: string | null;
  basisArgs?: string[] | null;
}

export interface FilterHitView {
  code: string;
  messageKey?: string | null;
  detail?: string | null;
}

/** 当天流水线运行。 */
export interface PipelineRunView {
  bizDate: string;
  step: string;
  status: string;
  clusterMode?: string | null;
  scoreVersion?: string | null;
  signalCount: number;
  topicCount: number;
  candidateCount: number;
  filteredCount: number;
  recommendedCount: number;
  reportCount: number;
  attempts: number;
  lastError?: string | null;
  startedAt?: string | null;
  finishedAt?: string | null;
}

/** AI 报告状态：已生成 / 沿用 7 天内 / 未生成（失败或不可用）/ 未请求（不在前列）。 */
export type ReportStatus = "GENERATED" | "REUSED" | "NOT_GENERATED" | "NOT_REQUESTED";

export interface Recommendation {
  candidateId: string;
  rank: number;
  bizDate: string;
  topicId: string;
  topicName?: string | null;
  categoryId?: string | null;
  title?: string | null;
  imageUrl?: string | null;
  supplierId: string;
  extProductId?: string | null;
  extVariantId?: string | null;
  sourceCost?: Money | null;
  shippingCost?: Money | null;
  landedCost?: Money | null;
  floorPrice?: Money | null;
  suggestedPrice?: Money | null;
  marginAmount?: Money | null;
  marginRate?: number | null;
  total?: number | null;
  confidence?: number | null;
  sourceCount: number;
  scoreVersion?: string | null;
  dimensions?: DimensionView[] | null;
  reportStatus?: ReportStatus | string | null;
  reportStatusKey?: string | null;
  /** STRONG / PROMISING / UNCERTAIN / WEAK */
  outlook?: string | null;
  /** LIST / WATCH / SKIP（只是建议） */
  aiRecommendation?: string | null;
  notes?: string[] | null;
}

export interface TodayResponse {
  /** 总开关 selection.enabled */
  enabled: boolean;
  /** 一键上架可用（selection.enabled 与 selection.listing 都打开） */
  listingEnabled: boolean;
  bizDate: string;
  run?: PipelineRunView | null;
  items: Recommendation[];
}

export interface CandidateDetail {
  candidateId: string;
  topicId: string;
  topicName?: string | null;
  /** PASSED / FILTERED / UNPRICED / DROPPED 等 */
  status: string;
  lastBizDate?: string | null;
  filterHits?: FilterHitView[] | null;
  notes?: string[] | null;
  /** 成本拆分、库存、物流方式、参数快照（JSON） */
  costDetailJson?: string | null;
  latest?: Recommendation | null;
  /** AI 分析报告（JSON；没有为空） */
  reportJson?: string | null;
  verificationJson?: string | null;
}

export interface ListingContent {
  title: string;
  features: string[];
  description: string;
  imageUrls: string[];
  /** 平台叶子类目 id（字符串） */
  categoryId?: string | null;
  brand?: string | null;
  attributes?: Record<string, string> | null;
  /** 类目要求合规申报（预览 complianceFlags 非空）时须为 true：确认无需 Prop 65 警示、非危险品、不含电池 */
  complianceConfirmed: boolean;
}

export interface ListingPreview {
  content: ListingContent;
  draftSource?: string | null;
  draftOutcome?: string | null;
  /** 当前类目要求申报的合规项（PROP65 / HAZMAT / BATTERIES）；非空时「通过并上架」须勾选确认 */
  complianceFlags?: string[] | null;
  /** 类目名称路径（显示在类目 id 旁） */
  categoryPath?: string | null;
  sourceImages: string[];
  price?: Money | null;
  stockCap: number;
  maxStockCap: number;
  deliveryMinDays?: number | null;
  deliveryMaxDays?: number | null;
}

export interface EvidenceView {
  sourceCode: string;
  bizDate: string;
  subject: string;
  metricType: string;
  strength?: number | null;
  evidenceUrls: string[];
}

export interface SiblingView {
  candidateId: string;
  title?: string | null;
  imageUrl?: string | null;
  supplierId: string;
  extProductId?: string | null;
  status: string;
  sourceCost?: Money | null;
  shippingCost?: Money | null;
  suggestedPrice?: Money | null;
  marginRate?: number | null;
  total?: number | null;
  rank?: number | null;
}

export type DecisionKind = "LIST" | "WATCH" | "REJECT";
export type RejectReason = "LOW_MARGIN" | "HIGH_RISK" | "OFF_POSITIONING" | "SOURCE_QUALITY" | "OTHER";

export interface DecisionView {
  decisionId: string;
  candidateId: string;
  decision: DecisionKind | string;
  reasonCode?: string | null;
  reasonKey?: string | null;
  note?: string | null;
  aiRecommendation?: string | null;
  watchUntil?: string | null;
  decidedBy: string;
  decidedAt: string;
}

/** 七步：SOURCE_APPROVE / ASSET_REGISTER / LISTING_SUBMIT / REVIEW / BIND / PRICE / ON_SHELF。 */
export interface FlowStepView {
  step: string;
  seq: number;
  /** PENDING / SUCCEEDED / WAITING / FAILED */
  status: string;
  attempt: number;
  /** RETRYABLE（自动重试）/ BUSINESS（等人处理） */
  errorKind?: string | null;
  lastError?: string | null;
  /** REVIEW / PRICE_APPROVAL / STOCK */
  waitingFor?: string | null;
  updatedAt?: string | null;
}

export interface ListingView {
  decisionId: string;
  candidateId: string;
  title?: string | null;
  price?: Money | null;
  stockCap: number;
  /** RUNNING / WAITING / FAILED / LISTED / ABORTED */
  status: string;
  /** 下一个要做的步骤；完成后 DONE */
  currentStep: string;
  lastError?: string | null;
  nextRetryAt?: string | null;
  sourceProductId?: string | null;
  submissionNo?: string | null;
  productId?: string | null;
  offerId?: string | null;
  bindingId?: string | null;
  listedAt?: string | null;
  createdBy: string;
  createdAt: string;
  steps?: FlowStepView[] | null;
}

export interface CandidateWorkspace {
  detail: CandidateDetail;
  evidence: EvidenceView[];
  siblings: SiblingView[];
  preview: ListingPreview;
  lastDecision?: DecisionView | null;
  listing?: ListingView | null;
  /** 当前能否决策（没有进行中的决定等） */
  decidable: boolean;
  listingEnabled: boolean;
  /** 动作网关开关 agent.gateway：关闭时「通过并上架」置灰（不绕过网关） */
  gatewayEnabled: boolean;
  /** 已提交「通过并上架」、在「待我处理」等批准的条目 */
  pendingInboxItemId?: string | null;
}

/** 改价试算（服务端按货源价、运费与当前成本参数重算，不落库）。 */
export interface PriceCheck {
  price: Money;
  sourceCost?: Money | null;
  shipping?: Money | null;
  paymentFee?: Money | null;
  returnReserve?: Money | null;
  cac?: Money | null;
  landedCost?: Money | null;
  marginAmount?: Money | null;
  marginRate?: number | null;
  marginFloor?: number | null;
  meetsFloor: boolean;
}

export interface DecideRequest {
  decision: DecisionKind;
  /** REJECT 必填（OTHER 须写 note） */
  reasonCode?: RejectReason | null;
  note?: string | null;
  /** LIST 必填 */
  content?: ListingContent | null;
  price?: Money | null;
  stockCap?: number | null;
}

export interface DecisionResult {
  /** 「通过并上架」进了「待我处理」时为空（批准后才生效） */
  decision?: DecisionView | null;
  listing?: ListingView | null;
  /** 经动作网关的提交结果（status：PENDING / EXECUTED 等） */
  submission?: { status: string; inboxItemId?: string | null; errors?: string[] } | null;
}

export interface RetryRequest {
  /** 可空：改上架内容后重进（只在发品提交被接受之前） */
  content?: ListingContent | null;
}

/**
 * 智能选品 · 热度来源（平台 SPI 计划 X1，变更 platform-spi #614）：查看 selection:read，改来源与人工导入 selection:manage。
 * 写操作要求总开关 selection.enabled 打开（关闭时后端 SEL_DISABLED）。
 * 今日推荐与一键上架（平台 SPI 计划 X3）：查看与改价试算 selection:read，生成草稿、决策与重试 selection:manage（决策与重试带 Idempotency-Key）。
 */
export const selectionApi = {
  sources: () => request<SourcesResponse>(`${base}/sources`),
  updateSource: (code: string, body: UpdateSourceRequest) =>
    request<SourceView>(`${base}/sources/${encodeURIComponent(code)}`, { method: "PUT", body, idempotencyKey: newIdempotencyKey() }),
  runs: (limit?: number) => {
    const q = qs({ limit });
    return request<CollectRunView[]>(`${base}/runs${q ? `?${q}` : ""}`);
  },
  signals: (source?: string, limit?: number) => {
    const q = qs({ source, limit });
    return request<SignalView[]>(`${base}/signals${q ? `?${q}` : ""}`);
  },
  importSignals: (body: ImportRequest) =>
    request<ImportResult>(`${base}/signals/import`, { method: "POST", body, idempotencyKey: newIdempotencyKey() }),
  today: () => request<TodayResponse>(`${base}/today`),
  candidate: (id: string) => request<CandidateWorkspace>(`${base}/candidates/${encodeURIComponent(id)}`),
  priceCheck: (id: string, price: Money) =>
    request<PriceCheck>(`${base}/candidates/${encodeURIComponent(id)}/price-check`, { method: "POST", body: { price } }),
  generateDraft: (id: string) => request<ListingPreview>(`${base}/candidates/${encodeURIComponent(id)}/draft`, { method: "POST" }),
  decide: (id: string, body: DecideRequest, idempotencyKey: string = newIdempotencyKey()) =>
    request<DecisionResult>(`${base}/candidates/${encodeURIComponent(id)}/decision`, { method: "POST", body, idempotencyKey }),
  listings: (status?: string, limit?: number) => {
    const q = qs({ status, limit });
    return request<ListingView[]>(`${base}/listings${q ? `?${q}` : ""}`);
  },
  flow: (decisionId: string) => request<ListingView>(`${base}/listings/${encodeURIComponent(decisionId)}/flow`),
  retry: (decisionId: string, body: RetryRequest, idempotencyKey: string = newIdempotencyKey()) =>
    request<ListingView>(`${base}/listings/${encodeURIComponent(decisionId)}/retry`, { method: "POST", body, idempotencyKey }),
};
