import type { ComponentType } from "react";
import { createBrowserRouter, type RouteObject } from "react-router";
import { AdminLayout } from "./layout/AdminLayout";
import { DashboardPage } from "./pages/DashboardPage";
import { ForbiddenPage, NotFoundPage, RouteErrorPage } from "./pages/ResultPages";
import { LoginPage } from "./pages/LoginPage";


/**
 * 按需加载页面（全局 review 2026-12-13 M5，变更 iteration-5 #1006）：每个页面打成单独的块，进入路由时才下载。
 * 登录、首页与出错页保持同步引入；模块加载失败（发版后旧块已不存在等）由外层 errorElement 的出错页接住。
 */
function page<M extends Record<string, unknown>>(load: () => Promise<M>, name: keyof M & string): RouteObject["lazy"] {
  return async () => {
    const mod = await load();
    return { Component: mod[name] as ComponentType };
  };
}

/** 布局内的全部页面。 */
export const PAGES: RouteObject[] = [
  { index: true, element: <DashboardPage /> },
  { path: "account/password", lazy: page(() => import("./pages/ChangePasswordPage"), "ChangePasswordPage") },
  { path: "inventory", lazy: page(() => import("./pages/inventory/InventoryPage"), "InventoryPage") },
  { path: "warehouses", lazy: page(() => import("./pages/warehouse/WarehousesPage"), "WarehousesPage") },
  { path: "supply/manual-orders", lazy: page(() => import("./pages/supply/ManualOrdersPage"), "ManualOrdersPage") },
  { path: "supply/purchase-orders", lazy: page(() => import("./pages/supply/PurchaseOrderBoardPage"), "PurchaseOrderBoardPage") },
  { path: "supply/exceptions", lazy: page(() => import("./pages/supply/ExceptionsPage"), "ExceptionsPage") },
  { path: "supply/catalog", lazy: page(() => import("./pages/supply/SourceCatalogPage"), "SourceCatalogPage") },
  { path: "supply/bindings", lazy: page(() => import("./pages/supply/BindingsPage"), "BindingsPage") },
  { path: "supply/suppliers", lazy: page(() => import("./pages/supply/SuppliersPage"), "SuppliersPage") },
  { path: "supply/carrier-mappings", lazy: page(() => import("./pages/supply/CarrierMappingsPage"), "CarrierMappingsPage") },
  { path: "supply/health", lazy: page(() => import("./pages/supply/HealthPage"), "HealthPage") },
  { path: "supply/claims", lazy: page(() => import("./pages/supply/ClaimsPage"), "ClaimsPage") },
  { path: "supply/wallet-recon", lazy: page(() => import("./pages/supply/WalletReconPage"), "WalletReconPage") },
  { path: "selection/today", lazy: page(() => import("./pages/selection/TodayPage"), "TodayPage") },
  { path: "selection/candidates/:candidateId", lazy: page(() => import("./pages/selection/CandidateDetailPage"), "CandidateDetailPage") },
  { path: "selection/sources", lazy: page(() => import("./pages/selection/TrendSourcesPage"), "TrendSourcesPage") },
  { path: "selection/reviews", lazy: page(() => import("./pages/selection/ReviewsPage"), "ReviewsPage") },
  { path: "selection/ai-stats", lazy: page(() => import("./pages/selection/AiStatsPage"), "AiStatsPage") },
  { path: "sourcing-rules", lazy: page(() => import("./pages/warehouse/SourcingRulesPage"), "SourcingRulesPage") },
  { path: "fulfillment/freight-templates", lazy: page(() => import("./pages/fulfillment/FreightTemplatesPage"), "FreightTemplatesPage") },
  { path: "fulfillment/vouchers", lazy: page(() => import("./pages/fulfillment/VoucherDeskPage"), "VoucherDeskPage") },
  { path: "fulfillment/service-providers", lazy: page(() => import("./pages/fulfillment/ServicePages"), "ServiceProvidersPage") },
  { path: "fulfillment/service-catalog", lazy: page(() => import("./pages/fulfillment/ServiceCatalogPage"), "ServiceCatalogPage") },
  { path: "fulfillment/work-orders", lazy: page(() => import("./pages/fulfillment/ServicePages"), "WorkOrdersPage") },
  { path: "fulfillment/technician", lazy: page(() => import("./pages/fulfillment/ServicePages"), "TechnicianPage") },
  { path: "fulfillment/credentials", lazy: page(() => import("./pages/fulfillment/CredentialPoolPage"), "CredentialPoolPage") },
  { path: "merchant/stores", lazy: page(() => import("./pages/fulfillment/StoresPage"), "StoresPage") },
  { path: "fulfillment/shipping", lazy: page(() => import("./pages/fulfillment/ShippingCenterPage"), "ShippingCenterPage") },
  { path: "prices", lazy: page(() => import("./pages/price/PricesPage"), "PricesPage") },
  { path: "categories", lazy: page(() => import("./pages/product/CategoriesPage"), "CategoriesPage") },
  { path: "offers", lazy: page(() => import("./pages/product/OffersPage"), "OffersPage") },
  { path: "product-reviews", lazy: page(() => import("./pages/product/ReviewPage"), "ReviewPage") },
  { path: "recalls", lazy: page(() => import("./pages/product/RecallsPage"), "RecallsPage") },
  { path: "recalls/:recallNo", lazy: page(() => import("./pages/product/RecallDetailPage"), "RecallDetailPage") },
  { path: "cms/home", lazy: page(() => import("./pages/cms/HomeConfigPage"), "HomeConfigPage") },
  { path: "search-ops", lazy: page(() => import("./pages/cms/SearchOpsPage"), "SearchOpsPage") },
  { path: "promotion", lazy: page(() => import("./pages/promotion/PromotionsPage"), "PromotionsPage") },
  { path: "system/accounts", lazy: page(() => import("./pages/system/AccountsPage"), "AccountsPage") },
  { path: "system/roles", lazy: page(() => import("./pages/system/RolesPage"), "RolesPage") },
  { path: "system/audit", lazy: page(() => import("./pages/system/AuditPage"), "AuditPage") },
  { path: "system/config", lazy: page(() => import("./pages/system/ConfigPage"), "ConfigPage") },
  { path: "system/jobs", lazy: page(() => import("./pages/system/JobsPage"), "JobsPage") },
  { path: "system/flows", lazy: page(() => import("./pages/system/FlowsPage"), "FlowsPage") },
  { path: "platform/extensions", lazy: page(() => import("./pages/platform/ExtensionsPage"), "ExtensionsPage") },
  { path: "analytics/traffic", lazy: page(() => import("./pages/analytics/TrafficPage"), "TrafficPage") },
  { path: "analytics/short-links", lazy: page(() => import("./pages/analytics/ShortLinksPage"), "ShortLinksPage") },
  { path: "agent/assets", lazy: page(() => import("./pages/agent/AssetsPage"), "AssetsPage") },
  { path: "growth/posts", lazy: page(() => import("./pages/growth/PostsPage"), "PostsPage") },
  { path: "growth/posts/:postId", lazy: page(() => import("./pages/growth/PostEditorPage"), "PostEditorPage") },
  { path: "growth/accounts", lazy: page(() => import("./pages/growth/AccountsPage"), "AccountsPage") },
  // 平台 SPI 计划 G4：帖子效果（左侧菜单与社媒帖子页头进入，#763）、主页链接（社媒账号页进入，按账号不进菜单）；继承前缀的 growth:read
  { path: "growth/posts/performance", lazy: page(() => import("./pages/growth/PostPerformancePage"), "PostPerformancePage") },
  { path: "growth/accounts/:accountId/bio", lazy: page(() => import("./pages/growth/BioPage"), "BioPage") },
  { path: "growth/campaigns", lazy: page(() => import("./pages/growth/CampaignsPage"), "CampaignsPage") },
  { path: "platform/automation", lazy: page(() => import("./pages/agent/PoliciesPage"), "PoliciesPage") },
  { path: "platform/ai-usage", lazy: page(() => import("./pages/agent/AiUsagePage"), "AiUsagePage") },
  { path: "agent/inbox", lazy: page(() => import("./pages/agent/InboxPage"), "InboxPage") },
  { path: "cms/help", lazy: page(() => import("./pages/cms/HelpPagesPage"), "HelpPagesPage") },
  { path: "notification/templates", lazy: page(() => import("./pages/system/NotificationTemplatesPage"), "NotificationTemplatesPage") },
  { path: "notification/send-log", lazy: page(() => import("./pages/system/SendLogPage"), "SendLogPage") },
  { path: "privacy/consent-config", lazy: page(() => import("./pages/system/ConsentConfigPage"), "ConsentConfigPage") },
  { path: "settlement/tax", lazy: page(() => import("./pages/settlement/TaxConfigPage"), "TaxConfigPage") },
  { path: "listing/inspection", lazy: page(() => import("./pages/listing/InspectionPage"), "InspectionPage") },
  { path: "listing/rules", lazy: page(() => import("./pages/listing/RulesPage"), "RulesPage") },
  { path: "tags", lazy: page(() => import("./pages/product/TagsPage"), "TagsPage") },
  { path: "cs/settings", lazy: page(() => import("./pages/cs/CsSettingsPage"), "CsSettingsPage") },
  { path: "system/open-api-keys", lazy: page(() => import("./pages/system/ApiKeysPage"), "ApiKeysPage") },
  { path: "system/skill-releases", lazy: page(() => import("./pages/system/SkillReleasesPage"), "SkillReleasesPage") },
  { path: "risk", lazy: page(() => import("./pages/risk/RiskPage"), "RiskPage") },
  { path: "buyers", lazy: page(() => import("./pages/risk/BuyersPage"), "BuyersPage") },
  { path: "privacy", lazy: page(() => import("./pages/privacy/PrivacyPage"), "PrivacyPage") },
  { path: "privacy/requests/:requestNo", lazy: page(() => import("./pages/privacy/PrivacyPage"), "PrivacyRequestPage") },
  { path: "orders", lazy: page(() => import("./pages/trade/OrdersPage"), "OrdersPage") },
  { path: "trade/invoices", lazy: page(() => import("./pages/trade/InvoicesPage"), "InvoicesPage") },
  { path: "cs/cases", lazy: page(() => import("./pages/cs/CasesPage"), "CasesPage") },
  { path: "cs/cases/:caseNo", lazy: page(() => import("./pages/cs/CaseDetailPage"), "CaseDetailPage") },
  { path: "cs/compensations", lazy: page(() => import("./pages/cs/CompensationsPage"), "CompensationsPage") },
  { path: "customer-reviews", lazy: page(() => import("./pages/review/CustomerReviewsPage"), "CustomerReviewsPage") },
  { path: "cs/complaints", lazy: page(() => import("./pages/cs/CasesPage"), "ComplaintsPage") },
  { path: "aftersales", lazy: page(() => import("./pages/aftersale/AftersalePage"), "AftersalePage") },
  { path: "listing/submissions", lazy: page(() => import("./pages/listing/SubmissionsPage"), "SubmissionsPage") },
  { path: "listing/submissions/:submissionNo", lazy: page(() => import("./pages/listing/SubmissionDetailPage"), "SubmissionDetailPage") },
  { path: "settlement/ledger", lazy: page(() => import("./pages/settlement/LedgerPage"), "LedgerPage") },
  { path: "settlement/reports", lazy: page(() => import("./pages/settlement/FinanceReportsPage"), "FinanceReportsPage") },
  { path: "settlement/reconciliation", lazy: page(() => import("./pages/settlement/ReconciliationPage"), "ReconciliationPage") },
  { path: "payment/disputes", lazy: page(() => import("./pages/payment/DisputesPage"), "DisputesPage") },
  { path: "payment/refund-exceptions", lazy: page(() => import("./pages/payment/RefundExceptionsPage"), "RefundExceptionsPage") },
  { path: "payment/shipping-uploads", lazy: page(() => import("./pages/payment/ShippingUploadsPage"), "ShippingUploadsPage") },
  { path: "payment/ops", lazy: page(() => import("./pages/payment/PaymentOpsPage"), "PaymentOpsPage") },
  { path: "payment/reconcile", lazy: page(() => import("./pages/payment/ReconcilePage"), "ReconcilePage") },
  { path: "fulfillment/settings", lazy: page(() => import("./pages/fulfillment/ShippingSettingsPage"), "ShippingSettingsPage") },
  { path: "b2b/opportunities", lazy: page(() => import("./pages/b2b/OpportunitiesPage"), "OpportunitiesPage") },
  { path: "b2b/opportunities/:no", lazy: page(() => import("./pages/b2b/OpportunityDetail"), "OpportunityDetailPage") },
  { path: "b2b/companies", lazy: page(() => import("./pages/b2b/CompaniesPage"), "CompaniesPage") },
  { path: "b2b/companies/:id", lazy: page(() => import("./pages/b2b/CompanyDetail"), "CompanyDetailPage") },
  { path: "b2b/reports", lazy: page(() => import("./pages/b2b/ReportsPage"), "B2bReportsPage") },
  { path: "b2b/assign-rules", lazy: page(() => import("./pages/b2b/AssignRulesPage"), "AssignRulesPage") },
  { path: "b2b/listings", lazy: page(() => import("./pages/b2b/ListingsPage"), "ListingsPage") },
  { path: "b2b/categories", lazy: page(() => import("./pages/b2b/CategoriesPage"), "B2bCategoriesPage") },
  { path: "b2b/kb", lazy: page(() => import("./pages/b2b/KbPage"), "KbPage") },
  { path: "b2b/publish", lazy: page(() => import("./pages/b2b/PublishPage"), "PublishPage") },
  { path: "b2b/publish/redirects", lazy: page(() => import("./pages/b2b/RedirectsPage"), "RedirectsPage") },
  { path: "chat/desk", lazy: page(() => import("./pages/chat/ChatDeskPage"), "ChatDeskPage") },
  { path: "chat/settings", lazy: page(() => import("./pages/chat/ChatSettingsPage"), "ChatSettingsPage") },
  { path: "403", element: <ForbiddenPage /> },
  { path: "*", element: <NotFoundPage /> },
];

export const router = createBrowserRouter([
  { path: "/login", element: <LoginPage />, errorElement: <RouteErrorPage /> },
  {
    path: "/",
    element: <AdminLayout />,
    // 布局自身出错（极少）整页显示出错页；页面出错由下面无路径的一层接住，菜单与顶栏保留（变更 iteration-5 #838）
    errorElement: <RouteErrorPage />,
    children: [
      {
        errorElement: <RouteErrorPage />,
        children: PAGES,
      },
    ],
  },
]);
