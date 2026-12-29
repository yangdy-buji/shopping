import { newIdempotencyKey, request, type AdminComponents } from "@yuanyuan/api-client";

type S = AdminComponents["schemas"];
export type StaffSession = S["StaffSession"];
export type LoginResponse = S["LoginResponse"];
export type StaffAuthConfig = S["StaffAuthConfig"];
export type PassportLogoutResponse = S["PassportLogoutResponse"];
export type AccountItem = S["AccountItem"];
export type RoleItem = S["RoleItem"];
export type AuditItem = S["AuditItem"];
export type PermissionDefinition = S["Definition"];
export type CreatedAccount = S["CreatedAccountResponse"];
export type FloorItem = S["FloorItem"];
export type FloorType = NonNullable<FloorItem["type"]>;
export type SaveFloorRequest = S["SaveFloorRequest"];
export type HomePreview = S["PreviewResponse"];
export type SearchOpsSynonym = S["SearchOpsSynonym"];
export type SearchOpsSynonymRequest = S["SearchOpsSynonymRequest"];
export type SearchOpsTermRule = S["SearchOpsTermRule"];
export type SearchOpsTermRuleRequest = S["SearchOpsTermRuleRequest"];
export type SearchOpsHotTerm = S["SearchOpsHotTerm"];
export type SearchOpsHotTermRequest = S["SearchOpsHotTermRequest"];
export type SearchOpsSuggestTerm = S["SearchOpsSuggestTerm"];
export type SearchOpsSuggestTermRequest = S["SearchOpsSuggestTermRequest"];
export type SearchOpsQueryReport = S["SearchOpsQueryReport"];
export type SearchOpsStatus = S["SearchOpsStatus"];
export type StockItem = S["StockItem"];
export type WarehouseItem = S["WarehouseItem"];
export type AdjustmentRecord = S["AdjustmentRecord"];
export type StockLogItem = S["StockLogItem"];
export type SubmitAdjustmentRequest = S["SubmitAdjustmentRequest"];

export type ListingIssue = S["Issue"];
export type ListingSubmission = S["ListingSubmissionItem"];
export type ListingSubmissionDetail = S["ListingSubmissionDetailView"];
export type ListingValidation = S["ListingValidationView"];
export type ApiKeyItem = S["ApiKeyItem"];
export type SkillRelease = S["SkillReleaseItem"];
export type SkillReleaseOverview = S["SkillReleaseOverview"];
export type LedgerJournal = S["JournalJson"];
export type LedgerBalance = S["BalanceJson"];
export type CreatedApiKey = S["CreatedKeyResponse"];
export type ReportSalesTax = S["ReportSalesTax"];
export type ReportDailyRevenue = S["ReportDailyRevenue"];
export type ReportLedgerBalance = S["ReportLedgerBalance"];
export type ReportPaymentMethods = S["ReportPaymentMethods"];
export type ReportPaymentMethodRow = S["ReportPaymentMethodRow"];
export type ReportReconciliation = S["ReportReconciliation"];
export type ReportCrossCheck = S["ReportCrossCheck"];
export type ReportDaySummary = S["ReportDaySummary"];

export type OrderRow = S["OrderRow"];
export type OrderPage = S["OrderPage"];
export type OrderDetail = S["OrderDetail"];
export type OrderLogItem = S["OrderLogItem"];
export type OrderRemarkItem = S["OrderRemarkItem"];
export type AddressChangePreview = S["AddressChangePreviewJson"];
export type AddressChangeResult = S["AddressChangeResultJson"];
export type ReceiverInput = S["ReceiverRequest"];
export type RevenueRecognition = S["RevenueRecognitionJson"];
export type LimitItem = S["LimitItem"];
export type LimitRequest = S["LimitRequest"];

export interface OrderFilter {
  orderNo?: string;
  parentOrderNo?: string;
  userId?: string;
  status?: string;
  /** 买家邮箱（精确，放请求体，不进 URL；后台验收 2026-12-18 D3） */
  buyerEmail?: string;
  /** 商品：数字为 offerId / productId，否则按标题包含 */
  product?: string;
  /** 只看带某个订单标的（如 plat.test） */
  tag?: string;
  /** 只看某个商家 */
  sellerId?: string;
  /** 下单时间 [createdFrom, createdTo)，ISO 时刻 */
  createdFrom?: string;
  createdTo?: string;
}

/** 订单查询（trade:order:read）与商品编辑页的限购设置（product:offer）。 */
export const tradeAdminApi = {
  orders: (f: OrderFilter, page: number, size = 20) =>
    request<OrderPage>("/api/admin/v1/orders/search", {
      method: "POST",
      body: {
        orderNo: f.orderNo,
        parentOrderNo: f.parentOrderNo,
        userId: f.userId,
        buyerEmail: f.buyerEmail,
        statuses: f.status ? [f.status] : undefined,
        product: f.product,
        tag: f.tag,
        sellerId: f.sellerId,
        createdFrom: f.createdFrom,
        createdTo: f.createdTo,
        page,
        size,
      },
    }),
  order: (orderNo: string) => request<OrderDetail>(`/api/admin/v1/orders/${encodeURIComponent(orderNo)}`),
  logs: (orderNo: string) => request<OrderLogItem[]>(`/api/admin/v1/orders/${encodeURIComponent(orderNo)}/logs`),
  /** 内部备注（仅商家与平台可见；iteration-4 #336）。 */
  remarks: (orderNo: string) => request<OrderRemarkItem[]>(`/api/admin/v1/orders/${encodeURIComponent(orderNo)}/remarks`),
  addRemark: (orderNo: string, content: string) =>
    request<OrderRemarkItem>(`/api/admin/v1/orders/${encodeURIComponent(orderNo)}/remarks`, { method: "POST", body: { content } }),
  /**
   * 订单 CSV 下载地址（筛选同列表；浏览器带会话 Cookie 直接 GET，后端记审计，最多 10000 行）。邮箱不进 URL：按邮箱查询时传列表
   * 返回的 buyerUserId（调用方放进 userId）。
   */
  ordersCsvUrl: (f: OrderFilter) =>
    `/api/admin/v1/orders.csv?${qs({ orderNo: f.orderNo, parentOrderNo: f.parentOrderNo, userId: f.userId, statuses: f.status, product: f.product, tag: f.tag, sellerId: f.sellerId, createdFrom: f.createdFrom, createdTo: f.createdTo })}`,
  limits: (scope: string, scopeId: string) => request<LimitItem[]>(`/api/admin/v1/purchase-limits?${qs({ scope, scopeId })}`),
  saveLimit: (body: LimitRequest) =>
    request<S["LimitIdResponse"]>("/api/admin/v1/purchase-limits", { method: "POST", body, idempotencyKey: newIdempotencyKey() }),
  // 迭代 3 运营操作（trade:order:operate；按钮按详情 actions 展示）
  forceClose: (orderNo: string, reason: string) =>
    request<void>(`/api/admin/v1/orders/${encodeURIComponent(orderNo)}/force-close`, { method: "POST", body: { reason } }),
  cancelByOps: (orderNo: string, reason: string) =>
    request<void>(`/api/admin/v1/orders/${encodeURIComponent(orderNo)}/cancel`, { method: "POST", body: { reason } }),
  complete: (orderNo: string, reason: string) =>
    request<void>(`/api/admin/v1/orders/${encodeURIComponent(orderNo)}/complete`, { method: "POST", body: { reason } }),
  postpone: (orderNo: string, days: number, reason: string) =>
    request<void>(`/api/admin/v1/orders/${encodeURIComponent(orderNo)}/postpone-completion`, { method: "POST", body: { days, reason } }),
  previewAddressChange: (parentOrderNo: string, receiver: ReceiverInput) =>
    request<AddressChangePreview>(`/api/admin/v1/orders/parents/${encodeURIComponent(parentOrderNo)}/address-change/preview`, {
      method: "POST",
      body: { receiver },
    }),
  changeAddress: (parentOrderNo: string, receiver: ReceiverInput, expectedVersion: number, reason: string, idempotencyKey: string) =>
    request<AddressChangeResult>(`/api/admin/v1/orders/parents/${encodeURIComponent(parentOrderNo)}/address-change`, {
      method: "POST",
      body: { receiver, expectedVersion, reason },
      idempotencyKey,
    }),
};

export interface SubmissionFilter {
  submissionNo?: string;
  externalRef?: string;
  status?: string;
  clientType?: string;
  /** 只看已过审核时限的（待办“发品审核已超时”）。 */
  overdue?: boolean;
}

/** 查询串：跳过空值。 */
export function qs(params: Record<string, string | number | boolean | undefined>): string {
  const q = new URLSearchParams();
  for (const [k, v] of Object.entries(params)) if (v !== undefined && v !== "") q.set(k, String(v));
  return q.toString();
}

/** 管理后台接口（同域 /api/admin，员工会话 Cookie + XSRF）。 */
export const adminApi = {
  session: () => request<StaffSession>("/api/admin/v1/session"),
  login: (email: string, password: string, totp?: string) =>
    request<LoginResponse>("/api/admin/v1/auth/login", { method: "POST", body: { email, password, totp } }),
  enroll: (enrollToken: string, totp: string) =>
    request<LoginResponse>("/api/admin/v1/auth/mfa/enroll", { method: "POST", body: { enrollToken, totp } }),
  logout: () => request<void>("/api/admin/v1/auth/logout", { method: "POST" }),
  /** 登录方式（公开接口）：LOCAL / PASSPORT、是否开放应急登录、Passport 控制台地址（变更 5-#785）。 */
  authConfig: () => request<StaffAuthConfig>("/api/admin/v1/auth/config"),
  /** Passport 会话退出：删本地会话，返回 Passport 结束会话地址，由前端整页跳转。 */
  passportLogout: () => request<PassportLogoutResponse>("/api/admin/v1/auth/passport/logout", { method: "POST" }),
  changePassword: (currentPassword: string, newPassword: string) =>
    request<void>("/api/admin/v1/auth/password", { method: "POST", body: { currentPassword, newPassword } }),
  accounts: (page: number, size: number) => request<S["PageResultAccountItem"]>(`/api/admin/v1/system/accounts?page=${page}&size=${size}`),
  /** 应急账号（break_glass = 1）列表：PASSPORT 模式下“员工账号”页的“应急账号”一节（变更 5-#785）。 */
  breakGlassAccounts: () => request<AccountItem[]>("/api/admin/v1/system/accounts/break-glass"),
  createAccount: (loginEmail: string, name: string, roleIds: string[]) =>
    request<CreatedAccount>("/api/admin/v1/system/accounts", { method: "POST", body: { loginEmail, name, roleIds } }),
  assignRoles: (accountId: string, roleIds: string[]) =>
    request<void>(`/api/admin/v1/system/accounts/${accountId}/roles`, { method: "PUT", body: { roleIds } }),
  disable: (accountId: string) => request<void>(`/api/admin/v1/system/accounts/${accountId}/disable`, { method: "POST" }),
  enable: (accountId: string) => request<void>(`/api/admin/v1/system/accounts/${accountId}/enable`, { method: "POST" }),
  reset: (accountId: string) =>
    request<CreatedAccount>(`/api/admin/v1/system/accounts/${accountId}/reset`, { method: "POST" }),
  roles: () => request<RoleItem[]>("/api/admin/v1/system/roles"),
  createRole: (name: string, permissions: string[]) => request<RoleItem>("/api/admin/v1/system/roles", { method: "POST", body: { name, permissions } }),
  updateRole: (roleId: string, name: string, permissions: string[]) =>
    request<void>(`/api/admin/v1/system/roles/${roleId}`, { method: "PUT", body: { name, permissions } }),
  permissions: () => request<PermissionDefinition[]>("/api/admin/v1/system/permissions"),
  auditLogs: (page: number, size: number, action?: string) =>
    request<S["PageResultAuditItem"]>(`/api/admin/v1/system/audit-logs?page=${page}&size=${size}${action ? `&action=${encodeURIComponent(action)}` : ""}`),
  searchOpsStatus: () => request<SearchOpsStatus>("/api/admin/v1/search/ops/status"),
  searchIndexRebuild: () => request<void>("/api/admin/v1/search/index/rebuild", { method: "POST" }),
  searchIndexReindex: (productId: string) =>
    request<void>(`/api/admin/v1/search/index/products/${encodeURIComponent(productId)}/reindex`, { method: "POST" }),
  searchOpsRegenerateSitemap: () => request<void>("/api/admin/v1/search/ops/sitemap/regenerate", { method: "POST" }),
  searchOpsQueryReport: (q: { from: string; to: string; zeroOnly: boolean; page: number; size: number }) =>
    request<SearchOpsQueryReport>(
      `/api/admin/v1/search/ops/query-report?${new URLSearchParams({ from: q.from, to: q.to, zeroOnly: String(q.zeroOnly), page: String(q.page), size: String(q.size) })}`,
    ),
  searchOpsListSynonyms: () => request<SearchOpsSynonym[]>("/api/admin/v1/search/ops/synonyms"),
  searchOpsCreateSynonym: (body: SearchOpsSynonymRequest) =>
    request<SearchOpsSynonym>("/api/admin/v1/search/ops/synonyms", { method: "POST", body }),
  searchOpsUpdateSynonym: (id: string, body: SearchOpsSynonymRequest) =>
    request<SearchOpsSynonym>(`/api/admin/v1/search/ops/synonyms/${id}`, { method: "PUT", body }),
  searchOpsApplySynonyms: () => request<{ index?: string }>("/api/admin/v1/search/ops/synonyms/apply", { method: "POST" }),
  searchOpsListTermRules: () => request<SearchOpsTermRule[]>("/api/admin/v1/search/ops/term-rules"),
  searchOpsCreateTermRule: (body: SearchOpsTermRuleRequest) =>
    request<SearchOpsTermRule>("/api/admin/v1/search/ops/term-rules", { method: "POST", body }),
  searchOpsUpdateTermRule: (id: string, body: SearchOpsTermRuleRequest) =>
    request<SearchOpsTermRule>(`/api/admin/v1/search/ops/term-rules/${id}`, { method: "PUT", body }),
  searchOpsListHotTerms: () => request<SearchOpsHotTerm[]>("/api/admin/v1/search/ops/hot-terms"),
  searchOpsCreateHotTerm: (body: SearchOpsHotTermRequest) =>
    request<SearchOpsHotTerm>("/api/admin/v1/search/ops/hot-terms", { method: "POST", body }),
  searchOpsUpdateHotTerm: (id: string, body: SearchOpsHotTermRequest) =>
    request<SearchOpsHotTerm>(`/api/admin/v1/search/ops/hot-terms/${id}`, { method: "PUT", body }),
  searchOpsListSuggestTerms: () => request<SearchOpsSuggestTerm[]>("/api/admin/v1/search/ops/suggest-terms"),
  searchOpsCreateSuggestTerm: (body: SearchOpsSuggestTermRequest) =>
    request<SearchOpsSuggestTerm>("/api/admin/v1/search/ops/suggest-terms", { method: "POST", body }),
  searchOpsUpdateSuggestTerm: (id: string, body: SearchOpsSuggestTermRequest) =>
    request<SearchOpsSuggestTerm>(`/api/admin/v1/search/ops/suggest-terms/${id}`, { method: "PUT", body }),
  searchOpsSyncSuggestTerms: () => request<void>("/api/admin/v1/search/ops/suggest-terms/sync", { method: "POST" }),
  floors: (page = "HOME") => request<FloorItem[]>(`/api/admin/v1/cms/home/floors?page=${page}`),
  createFloor: (body: SaveFloorRequest) => request<FloorItem>("/api/admin/v1/cms/home/floors", { method: "POST", body }),
  updateFloor: (id: string, body: SaveFloorRequest) => request<FloorItem>(`/api/admin/v1/cms/home/floors/${id}`, { method: "PUT", body }),
  publishFloor: (id: string, version: number) =>
    request<void>(`/api/admin/v1/cms/home/floors/${id}/publish`, { method: "POST", body: { version } }),
  offlineFloor: (id: string, version: number) =>
    request<void>(`/api/admin/v1/cms/home/floors/${id}/offline`, { method: "POST", body: { version } }),
  reorderFloors: (page: string, floorIds: string[]) =>
    request<void>("/api/admin/v1/cms/home/floors/order", { method: "PUT", body: { page, floorIds } }),
  previewHome: (page = "HOME", at?: string) =>
    request<HomePreview>(`/api/admin/v1/cms/home/preview?page=${page}${at ? `&at=${encodeURIComponent(at)}` : ""}`),
  warehouses: () => request<WarehouseItem[]>("/api/admin/v1/inventory/warehouses"),
  stocks: (p: { page: number; size: number; warehouseId?: string; keyword?: string; lowStockOnly?: boolean }) =>
    request<S["PageResultStockItem"]>(`/api/admin/v1/inventory/stocks?${qs(p)}`),
  setSafetyStock: (offerId: string, body: S["SafetyStockRequest"]) =>
    request<void>(`/api/admin/v1/inventory/stocks/${offerId}/safety-stock`, { method: "PUT", body }),
  adjustments: (p: { page: number; size: number; status?: string }) =>
    request<S["PageResultAdjustmentRecord"]>(`/api/admin/v1/inventory/adjustments?${qs(p)}`),
  submitAdjustment: (body: SubmitAdjustmentRequest, idempotencyKey: string) =>
    request<S["SubmitAdjustmentResponse"]>("/api/admin/v1/inventory/adjustments", { method: "POST", body, idempotencyKey }),
  confirmAdjustment: (no: string) => request<void>(`/api/admin/v1/inventory/adjustments/${no}/confirm`, { method: "POST" }),
  cancelAdjustment: (no: string) => request<void>(`/api/admin/v1/inventory/adjustments/${no}/cancel`, { method: "POST" }),
  stockLogs: (p: { page: number; size: number; offerId?: string; bizNo?: string }) =>
    request<S["PageResultStockLogItem"]>(`/api/admin/v1/inventory/logs?${qs(p)}`),
  // 发品提交记录（listing:submission）；驳回与通过需 product:review
  listingSubmissions: (page: number, size: number, f: SubmissionFilter = {}) =>
    request<S["PageResultListingSubmissionItem"]>(`/api/admin/v1/listing/submissions?${qs({ page, size, ...f })}`),
  listingSubmission: (no: string) => request<ListingSubmissionDetail>(`/api/admin/v1/listing/submissions/${encodeURIComponent(no)}`),
  rejectListing: (no: string, issues: ListingIssue[]) =>
    request<ListingSubmission>(`/api/admin/v1/listing/submissions/${encodeURIComponent(no)}/reject`, { method: "POST", body: { issues } }),
  approveListing: (no: string) =>
    request<ListingSubmission>(`/api/admin/v1/listing/submissions/${encodeURIComponent(no)}/approve`, { method: "POST" }),
  /** 与开放接口同一校验器（dryRun）；商品表单生成 Listing Markdown 后调用。 */
  validateListing: (markdown: string) => request<ListingValidation>("/api/admin/v1/listing/validate", { method: "POST", body: { markdown } }),

  // 发品协议 API Key（open:manage）
  apiKeys: () => request<ApiKeyItem[]>("/api/admin/v1/system/open-api-keys"),
  createApiKey: (name: string, scopes: string[], expiresAt?: string) =>
    request<CreatedApiKey>("/api/admin/v1/system/open-api-keys", { method: "POST", body: { name, scopes, expiresAt } }),
  revokeApiKey: (keyId: string) => request<void>(`/api/admin/v1/system/open-api-keys/${keyId}/revoke`, { method: "POST" }),
  rotateApiKey: (keyId: string, overlapHours: number) =>
    request<CreatedApiKey>(`/api/admin/v1/system/open-api-keys/${keyId}/rotate`, { method: "POST", body: { overlapHours } }),

  // 发品技能包发布（listing:skill:release）
  skillOverview: () => request<SkillReleaseOverview>("/api/admin/v1/listing/skill-releases/overview"),
  skillReleases: () => request<SkillRelease[]>("/api/admin/v1/listing/skill-releases"),
  skillReleaseFiles: (version: string) => request<S["SkillReleaseFileItem"][]>(`/api/admin/v1/listing/skill-releases/${version}/files`),
  stageSkillRelease: (baseUrl?: string) => request<SkillRelease>("/api/admin/v1/listing/skill-releases", { method: "POST", body: { baseUrl } }),
  approveSkillRelease: (version: string, archiveSha256: string) =>
    request<SkillRelease>(`/api/admin/v1/listing/skill-releases/${version}/approve`, { method: "POST", body: { archiveSha256 } }),
  rejectSkillRelease: (version: string, note: string) =>
    request<SkillRelease>(`/api/admin/v1/listing/skill-releases/${version}/reject`, { method: "POST", body: { note } }),
  deprecateSkillRelease: (version: string) =>
    request<SkillRelease>(`/api/admin/v1/listing/skill-releases/${version}/deprecate`, { method: "POST" }),

  // 资金与结算 · 账本（settlement:read，只读）
  revenueRecognition: (orderNo: string) =>
    request<RevenueRecognition>(`/api/admin/v1/settlement/ledger/revenue-recognition?${qs({ orderNo })}`),
  ledgerJournals: (bizNo: string, bizType?: string) =>
    request<LedgerJournal[]>(`/api/admin/v1/settlement/ledger/journals?${qs({ bizNo, bizType })}`),
  ledgerBalances: (accountPrefix?: string, asOf?: string) =>
    request<LedgerBalance[]>(`/api/admin/v1/settlement/ledger/balances?${qs({ accountPrefix, asOf })}`),

  // 资金与结算 · 财务报表与每日对账（settlement:read，只读；迭代 4 切片 1）
  salesTaxReport: (from: string, to: string, granularity: "MONTH" | "DAY") =>
    request<ReportSalesTax>(`/api/admin/v1/reports/finance/sales-tax?${qs({ from, to, granularity })}`),
  dailyRevenueReport: (from: string, to: string) =>
    request<ReportDailyRevenue>(`/api/admin/v1/reports/finance/daily-revenue?${qs({ from, to })}`),
  ledgerBalanceReport: (from: string, to: string) =>
    request<ReportLedgerBalance>(`/api/admin/v1/reports/finance/ledger-balances?${qs({ from, to })}`),
  /** 按支付方式拆分（迭代 5 切片 5E）。 */
  paymentMethodReport: (from: string, to: string) =>
    request<ReportPaymentMethods>(`/api/admin/v1/reports/finance/payment-methods?${qs({ from, to })}`),
  /** CSV 下载地址（浏览器带会话 Cookie 直接 GET；后端记审计）。 */
  financeCsvUrl: (
    type: "sales-tax" | "daily-revenue" | "ledger-balances" | "payment-methods",
    from: string,
    to: string,
    granularity?: string,
  ) =>
    `/api/admin/v1/reports/finance/${type}.csv?${qs({ from, to, granularity })}`,
  reconciliation: (businessDay?: string) =>
    request<ReportReconciliation>(`/api/admin/v1/reports/reconciliation?${qs({ businessDay })}`),
};

// ---------- 商品：类目与属性、产品库、商品管理、商品审核 ----------
export type CategoryItem = S["CategoryItem"];
export type AttributeItem = S["AttributeItem"];
export type BrandItem = S["BrandItem"];
export type FrontendCategoryItem = S["FrontendCategoryItem"];
export type TemplateResponse = S["TemplateResponse"];
export type FamilyItem = S["FamilyItem"];
export type ProductItem = S["ProductItem"];
export type ProductDetail = S["ProductDetail"];
export type OfferItem = S["OfferItem"];
export type OfferDetail = S["OfferDetail"];
export type MatchItem = S["MatchItem"];
export type SubmissionItem = S["SubmissionItem"];
export type WarrantyItem = S["WarrantyItem"];
export type BrandAuthItem = S["BrandAuthItem"];
export type BatchResponse = S["BatchResponse"];
export type IdResponse = S["IdResponse"];
export type UploadTicket = S["UploadTicket"];
export type SaveCategoryRequest = S["SaveCategoryRequest"];
export type SaveAttributeRequest = S["SaveAttributeRequest"];
export type SaveFamilyRequest = S["SaveFamilyRequest"];
export type SaveProductRequest = S["SaveProductRequest"];
export type SaveOfferRequest = S["SaveOfferRequest"];
export type SubmitProductRequest = S["SubmitProductRequest"];
export type MatchRequest = S["MatchRequest"];

const C = "/api/admin/v1/catalog";
const L = "/api/admin/v1/product-library";
const O = "/api/admin/v1/offers";
const R = "/api/admin/v1/product-reviews";

export const catalogApi = {
  categories: () => request<CategoryItem[]>(`${C}/categories`),
  createCategory: (body: SaveCategoryRequest) => request<IdResponse>(`${C}/categories`, { method: "POST", body }),
  updateCategory: (id: string, body: SaveCategoryRequest) => request<void>(`${C}/categories/${id}`, { method: "PUT", body }),
  disableCategory: (id: string) => request<void>(`${C}/categories/${id}/disable`, { method: "POST" }),
  deleteCategory: (id: string) => request<void>(`${C}/categories/${id}`, { method: "DELETE" }),
  deleteFrontend: (id: string) => request<void>(`${C}/frontend-categories/${id}`, { method: "DELETE" }),
  template: (categoryId: string) => request<TemplateResponse>(`${C}/categories/${categoryId}/template`),
  saveTemplate: (categoryId: string, items: S["TemplateItemRequest"][]) =>
    request<void>(`${C}/categories/${categoryId}/template`, { method: "PUT", body: { items } }),
  attributes: () => request<AttributeItem[]>(`${C}/attributes`),
  createAttribute: (body: SaveAttributeRequest) => request<IdResponse>(`${C}/attributes`, { method: "POST", body }),
  updateAttribute: (id: string, body: SaveAttributeRequest) => request<void>(`${C}/attributes/${id}`, { method: "PUT", body }),
  brands: () => request<BrandItem[]>(`${C}/brands`),
  createBrand: (body: S["SaveBrandRequest"]) => request<IdResponse>(`${C}/brands`, { method: "POST", body }),
  updateBrand: (id: string, body: S["SaveBrandRequest"]) => request<void>(`${C}/brands/${id}`, { method: "PUT", body }),
  frontendCategories: () => request<FrontendCategoryItem[]>(`${C}/frontend-categories`),
  createFrontend: (body: S["SaveFrontendCategoryRequest"]) => request<IdResponse>(`${C}/frontend-categories`, { method: "POST", body }),
  updateFrontend: (id: string, body: S["SaveFrontendCategoryRequest"]) =>
    request<void>(`${C}/frontend-categories/${id}`, { method: "PUT", body }),
  bindFrontend: (id: string, categoryIds: string[]) =>
    request<void>(`${C}/frontend-categories/${id}/bindings`, { method: "PUT", body: { categoryIds } }),
};

/** 商品导出文件（product-transfer/v1，中国站 §5.11 第 1 条）。 */
export type TransferDocument = S["TransferDocument"];

export const libraryApi = {
  suggestEdit: (body: S["SuggestEditRequest"]) => request<IdResponse>(`${L}/edit-suggestions`, { method: "POST", body }),
  families: (params: { keyword?: string; categoryId?: string }) =>
    request<S["PageResultFamilyItem"]>(`${L}/families?${qs({ page: 1, size: 50, ...params })}`),
  createFamily: (body: SaveFamilyRequest) => request<IdResponse>(`${L}/families`, { method: "POST", body }),
  updateFamily: (id: string, body: SaveFamilyRequest) => request<void>(`${L}/families/${id}`, { method: "PUT", body }),
  products: (params: { keyword?: string; familyId?: string }) =>
    request<S["PageResultProductItem"]>(`${L}/products?${qs({ page: 1, size: 50, ...params })}`),
  product: (id: string) => request<ProductDetail>(`${L}/products/${id}`),
  createProduct: (body: SaveProductRequest) => request<S["SaveProductResponse"]>(`${L}/products`, { method: "POST", body }),
  updateProduct: (id: string, body: SaveProductRequest) =>
    request<S["SaveProductResponse"]>(`${L}/products/${id}`, { method: "PUT", body }),
  retire: (id: string, reason: string) => request<void>(`${L}/products/${id}/retire`, { method: "POST", body: { reason } }),
  block: (id: string, reason: string) => request<void>(`${L}/products/${id}/block`, { method: "POST", body: { reason } }),
  deleteProduct: (id: string) => request<void>(`${L}/products/${id}`, { method: "DELETE" }),
  match: (body: MatchRequest) => request<MatchItem[]>(`${L}/match`, { method: "POST", body }),
  submit: (body: SubmitProductRequest) => request<IdResponse>(`${L}/submissions`, { method: "POST", body }),
  exportTransfer: (id: string) => request<TransferDocument>(`${L}/products/${id}/export`),
  suggestTransferCategories: (document: TransferDocument) =>
    request<S["TransferCategorySuggestion"][]>(`${L}/import/category-suggestions`, { method: "POST", body: { document } }),
  importTransfer: (body: S["TransferImportRequest"]) =>
    request<S["TransferImportResponse"]>(`${L}/import`, { method: "POST", body }),
  upload: (file: { name: string; type: string; size: number }) =>
    request<UploadTicket>(`${L}/media/uploads`, {
      method: "POST",
      body: { fileName: file.name, contentType: file.type, sizeBytes: file.size },
    }),
};

export const offerApi = {
  list: (params: { status?: string; keyword?: string; tag?: string; productId?: string; page?: number }) =>
    request<S["PageResultOfferItem"]>(`${O}?${qs({ page: 1, size: 20, ...params })}`),
  get: (id: string) => request<OfferDetail>(`${O}/${id}`),
  create: (body: SaveOfferRequest) => request<S["SaveOfferResponse"]>(O, { method: "POST", body }),
  update: (id: string, body: SaveOfferRequest) => request<S["SaveOfferResponse"]>(`${O}/${id}`, { method: "PUT", body }),
  onShelf: (offerIds: string[]) => request<BatchResponse>(`${O}/on-shelf`, { method: "POST", body: { offerIds } }),
  offShelf: (offerIds: string[], reason?: string) =>
    request<BatchResponse>(`${O}/off-shelf`, { method: "POST", body: { offerIds, reason } }),
  delete: (offerIds: string[]) => request<BatchResponse>(`${O}/delete`, { method: "POST", body: { offerIds } }),
  updateCapabilities: (id: string, body: S["UpdateCapabilitiesRequest"]) =>
    request<S["UpdateCapabilitiesResponse"]>(`${O}/${id}/capabilities`, { method: "PUT", body }),
  warranties: () => request<WarrantyItem[]>(`${O}/warranty-terms`),
  createWarranty: (body: S["SaveWarrantyRequest"]) => request<IdResponse>(`${O}/warranty-terms`, { method: "POST", body }),
  submitBrandAuth: (body: S["BrandAuthorizationRequest"]) =>
    request<IdResponse>(`${O}/brand-authorizations`, { method: "POST", body }),
};

export const reviewApi = {
  submissions: (status?: string) =>
    request<S["PageResultSubmissionItem"]>(`${R}/submissions?${qs({ status, page: 1, size: 50 })}`),
  reviewSubmission: (id: string, approve: boolean, note?: string, mergeIntoProductId?: string) =>
    request<S["ReviewResponse"]>(`${R}/submissions/${id}/review`, { method: "POST", body: { approve, note, mergeIntoProductId } }),
  offers: (params: { status?: string; contentReviewStatus?: string }) =>
    request<S["PageResultOfferItem"]>(`${R}/offers?${qs({ page: 1, size: 50, ...params })}`),
  reviewContent: (id: string, approve: boolean, note?: string) =>
    request<void>(`${R}/offers/${id}/content-review`, { method: "POST", body: { approve, note } }),
  ban: (offerIds: string[], reason: string) => request<BatchResponse>(`${R}/offers/ban`, { method: "POST", body: { offerIds, reason } }),
  unban: (offerIds: string[]) => request<BatchResponse>(`${R}/offers/unban`, { method: "POST", body: { offerIds } }),
  brandAuths: (status?: string) =>
    request<S["PageResultBrandAuthItem"]>(`${R}/brand-authorizations?${qs({ status, page: 1, size: 50 })}`),
  reviewBrandAuth: (id: string, approve: boolean, note?: string) =>
    request<void>(`${R}/brand-authorizations/${id}/review`, { method: "POST", body: { approve, note } }),
};

// ---------- 用户与风控（risk:manage）：六类黑名单、频率阈值、判定记录 ----------
export type RiskBlockItem = S["RiskBlockItem"];
export type RiskBlockType = NonNullable<RiskBlockItem["type"]>;
export type RiskAddBlockRequest = S["RiskAddBlockRequest"];
export type RiskConfigItem = S["RiskConfigItem"];
export type RiskDecisionItem = S["RiskDecisionItem"];
export type RiskScene = NonNullable<RiskDecisionItem["scene"]>;
export type RiskVerdict = NonNullable<RiskDecisionItem["verdict"]>;

/** 频率规则（risk_config velocity.{scene} 的 rules 元素）。 */
export interface VelocityRule {
  dim: "IP" | "DEVICE" | "ACCOUNT" | "ADDRESS" | "CARD";
  window: "1m" | "10m" | "1h" | "24h";
  challengeAt?: number | null;
  blockAt?: number | null;
}

const RISK = "/api/admin/v1/risk";

export const riskApi = {
  blocks: (p: { page: number; size: number; type?: string }) => request<S["PageResultRiskBlockItem"]>(`${RISK}/blocks?${qs(p)}`),
  addBlock: (body: RiskAddBlockRequest, idempotencyKey: string) =>
    request<S["RiskIdResponse"]>(`${RISK}/blocks`, { method: "POST", body, idempotencyKey }),
  removeBlock: (id: string, reason?: string) => request<void>(`${RISK}/blocks/${id}/remove`, { method: "POST", body: { reason } }),
  configs: () => request<RiskConfigItem[]>(`${RISK}/configs`),
  updateConfig: (key: string, value: Record<string, unknown>) =>
    request<void>(`${RISK}/configs/${encodeURIComponent(key)}`, { method: "PUT", body: { value } }),
  decisions: (p: { page: number; size: number; scene?: string; verdict?: string; actorId?: string }) =>
    request<S["PageResultRiskDecisionItem"]>(`${RISK}/decisions?${qs(p)}`),
};

export type BuyerItem = S["BuyerItem"];
export type BuyerDetail = S["BuyerDetail"];
export type BuyerHistoryItem = S["BuyerHistoryItem"];

const BUYERS = "/api/admin/v1/buyers";

/** 买家账号（管理后台 #13；查询 user:read，封禁 / 解封 user:ban；变更 iteration-5 #700–#709）。邮箱只返回掩码，按邮箱精确匹配。 */
export const buyerAdminApi = {
  /** 条件放请求体：完整邮箱不进 URL（网关访问日志、链路属性）。 */
  search: (body: S["BuyerSearchRequest"]) => request<S["PageResultBuyerItem"]>(`${BUYERS}/search`, { method: "POST", body }),
  detail: (userId: string) => request<BuyerDetail>(`${BUYERS}/${encodeURIComponent(userId)}`),
  ban: (userId: string, reason: string, version: number | undefined, idempotencyKey: string) =>
    request<BuyerItem>(`${BUYERS}/${encodeURIComponent(userId)}/ban`, { method: "POST", body: { reason, version }, idempotencyKey }),
  unban: (userId: string, reason: string, version: number | undefined, idempotencyKey: string) =>
    request<BuyerItem>(`${BUYERS}/${encodeURIComponent(userId)}/unban`, { method: "POST", body: { reason, version }, idempotencyKey }),
};
