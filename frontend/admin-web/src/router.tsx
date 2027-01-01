import { Spin } from "antd";
import { lazy, Suspense, type ComponentType } from "react";
import { createBrowserRouter, Outlet, type RouteObject } from "react-router";
import { AdminLayout } from "./layout/AdminLayout";
import { ForbiddenPage, NotFoundPage, RouteErrorPage } from "./pages/ResultPages";
import { LoginPage } from "./pages/LoginPage";
import { t } from "./i18n";

/**
 * 页面按路由懒加载（review 2026-12-19 P-01）：每个页面文件单独成 chunk，进入时才下载；登录页、布局与 403 / 404 / 出错页
 * 仍在主包里。页面都是具名导出，这里按导出名取出来交给 React.lazy；同一文件导出的多个页面共用一个 chunk。
 */
function page<K extends string>(load: () => Promise<Record<K, ComponentType>>, name: K) {
  return lazy(() => load().then((m) => ({ default: m[name] })));
}

const DashboardPage = page(() => import("./pages/DashboardPage"), "DashboardPage");
const ChangePasswordPage = page(() => import("./pages/ChangePasswordPage"), "ChangePasswordPage");
const InventoryPage = page(() => import("./pages/inventory/InventoryPage"), "InventoryPage");
const PricesPage = page(() => import("./pages/price/PricesPage"), "PricesPage");
const CategoriesPage = page(() => import("./pages/product/CategoriesPage"), "CategoriesPage");
const OffersPage = page(() => import("./pages/product/OffersPage"), "OffersPage");
const RecallDetailPage = page(() => import("./pages/product/RecallDetailPage"), "RecallDetailPage");
const RecallsPage = page(() => import("./pages/product/RecallsPage"), "RecallsPage");
const ReviewPage = page(() => import("./pages/product/ReviewPage"), "ReviewPage");
const HomeConfigPage = page(() => import("./pages/cms/HomeConfigPage"), "HomeConfigPage");
const SearchOpsPage = page(() => import("./pages/cms/SearchOpsPage"), "SearchOpsPage");
const AccountsPage = page(() => import("./pages/system/AccountsPage"), "AccountsPage");
const AuditPage = page(() => import("./pages/system/AuditPage"), "AuditPage");
const RolesPage = page(() => import("./pages/system/RolesPage"), "RolesPage");
const ApiKeysPage = page(() => import("./pages/system/ApiKeysPage"), "ApiKeysPage");
const SkillReleasesPage = page(() => import("./pages/system/SkillReleasesPage"), "SkillReleasesPage");
const ConfigPage = page(() => import("./pages/system/ConfigPage"), "ConfigPage");
const BuyersPage = page(() => import("./pages/risk/BuyersPage"), "BuyersPage");
const RiskPage = page(() => import("./pages/risk/RiskPage"), "RiskPage");
const OrdersPage = page(() => import("./pages/trade/OrdersPage"), "OrdersPage");
const InvoicesPage = page(() => import("./pages/trade/InvoicesPage"), "InvoicesPage");
const ShippingUploadsPage = page(() => import("./pages/payment/ShippingUploadsPage"), "ShippingUploadsPage");
const AftersalePage = page(() => import("./pages/aftersale/AftersalePage"), "AftersalePage");
const SubmissionDetailPage = page(() => import("./pages/listing/SubmissionDetailPage"), "SubmissionDetailPage");
const SubmissionsPage = page(() => import("./pages/listing/SubmissionsPage"), "SubmissionsPage");
const SourcingRulesPage = page(() => import("./pages/warehouse/SourcingRulesPage"), "SourcingRulesPage");
const WarehousesPage = page(() => import("./pages/warehouse/WarehousesPage"), "WarehousesPage");
const FreightTemplatesPage = page(() => import("./pages/fulfillment/FreightTemplatesPage"), "FreightTemplatesPage");
const CredentialPoolPage = page(() => import("./pages/fulfillment/CredentialPoolPage"), "CredentialPoolPage");
const ServiceProvidersPage = page(() => import("./pages/fulfillment/ServicePages"), "ServiceProvidersPage");
const TechnicianPage = page(() => import("./pages/fulfillment/ServicePages"), "TechnicianPage");
const WorkOrdersPage = page(() => import("./pages/fulfillment/ServicePages"), "WorkOrdersPage");
const ServiceCatalogPage = page(() => import("./pages/fulfillment/ServiceCatalogPage"), "ServiceCatalogPage");
const StoresPage = page(() => import("./pages/fulfillment/StoresPage"), "StoresPage");
const InstantDeskPage = page(() => import("./pages/fulfillment/InstantDeskPage"), "InstantDeskPage");
const PickupDeskPage = page(() => import("./pages/fulfillment/PickupDeskPage"), "PickupDeskPage");
const VoucherDeskPage = page(() => import("./pages/fulfillment/VoucherDeskPage"), "VoucherDeskPage");
const ShippingCenterPage = page(() => import("./pages/fulfillment/ShippingCenterPage"), "ShippingCenterPage");
const LedgerPage = page(() => import("./pages/settlement/LedgerPage"), "LedgerPage");
const SellersPage = page(() => import("./pages/merchant/SellersPage"), "SellersPage");
const SellerSettlementPage = page(() => import("./pages/settlement/SellerSettlementPage"), "SellerSettlementPage");
const FinanceReportsPage = page(() => import("./pages/settlement/FinanceReportsPage"), "FinanceReportsPage");
const ReconciliationPage = page(() => import("./pages/settlement/ReconciliationPage"), "ReconciliationPage");
const DisputesPage = page(() => import("./pages/payment/DisputesPage"), "DisputesPage");
const PaymentOpsPage = page(() => import("./pages/payment/PaymentOpsPage"), "PaymentOpsPage");
const ReconcilePage = page(() => import("./pages/payment/ReconcilePage"), "ReconcilePage");
const RefundExceptionsPage = page(() => import("./pages/payment/RefundExceptionsPage"), "RefundExceptionsPage");
const PromotionsPage = page(() => import("./pages/promotion/PromotionsPage"), "PromotionsPage");
const CaseDetailPage = page(() => import("./pages/cs/CaseDetailPage"), "CaseDetailPage");
const CasesPage = page(() => import("./pages/cs/CasesPage"), "CasesPage");
const ComplaintsPage = page(() => import("./pages/cs/CasesPage"), "ComplaintsPage");
const CompensationsPage = page(() => import("./pages/cs/CompensationsPage"), "CompensationsPage");
const CustomerReviewsPage = page(() => import("./pages/review/CustomerReviewsPage"), "CustomerReviewsPage");
const ShippingSettingsPage = page(() => import("./pages/fulfillment/ShippingSettingsPage"), "ShippingSettingsPage");
const PrivacyPage = page(() => import("./pages/privacy/PrivacyPage"), "PrivacyPage");
const PrivacyRequestPage = page(() => import("./pages/privacy/PrivacyPage"), "PrivacyRequestPage");
const HelpPagesPage = page(() => import("./pages/cms/HelpPagesPage"), "HelpPagesPage");
const ConsentConfigPage = page(() => import("./pages/system/ConsentConfigPage"), "ConsentConfigPage");
const SendLogPage = page(() => import("./pages/system/SendLogPage"), "SendLogPage");
const InspectionPage = page(() => import("./pages/listing/InspectionPage"), "InspectionPage");
const RulesPage = page(() => import("./pages/listing/RulesPage"), "RulesPage");
const TagsPage = page(() => import("./pages/product/TagsPage"), "TagsPage");
const CsSettingsPage = page(() => import("./pages/cs/CsSettingsPage"), "CsSettingsPage");
const TaxConfigPage = page(() => import("./pages/settlement/TaxConfigPage"), "TaxConfigPage");
const FlowsPage = page(() => import("./pages/system/FlowsPage"), "FlowsPage");
const ExtensionsPage = page(() => import("./pages/platform/ExtensionsPage"), "ExtensionsPage");
const ShortLinksPage = page(() => import("./pages/analytics/ShortLinksPage"), "ShortLinksPage");
const AssetsPage = page(() => import("./pages/agent/AssetsPage"), "AssetsPage");
const GrowthAccountsPage = page(() => import("./pages/growth/AccountsPage"), "AccountsPage");
const GrowthCampaignsPage = page(() => import("./pages/growth/CampaignsPage"), "CampaignsPage");
const GroupSalesPage = page(() => import("./pages/growth/GroupSalesPage"), "GroupSalesPage");
const GroupSaleEditorPage = page(() => import("./pages/growth/GroupSaleEditorPage"), "GroupSaleEditorPage");
const PostEditorPage = page(() => import("./pages/growth/PostEditorPage"), "PostEditorPage");
const PostsPage = page(() => import("./pages/growth/PostsPage"), "PostsPage");
const GrowthBioPage = page(() => import("./pages/growth/BioPage"), "BioPage");
const PostPerformancePage = page(() => import("./pages/growth/PostPerformancePage"), "PostPerformancePage");
const TrafficPage = page(() => import("./pages/analytics/TrafficPage"), "TrafficPage");
const ManualOrdersPage = page(() => import("./pages/supply/ManualOrdersPage"), "ManualOrdersPage");
const BindingsPage = page(() => import("./pages/supply/BindingsPage"), "BindingsPage");
const CarrierMappingsPage = page(() => import("./pages/supply/CarrierMappingsPage"), "CarrierMappingsPage");
const ExceptionsPage = page(() => import("./pages/supply/ExceptionsPage"), "ExceptionsPage");
const HealthPage = page(() => import("./pages/supply/HealthPage"), "HealthPage");
const ClaimsPage = page(() => import("./pages/supply/ClaimsPage"), "ClaimsPage");
const WalletReconPage = page(() => import("./pages/supply/WalletReconPage"), "WalletReconPage");
const PurchaseOrderBoardPage = page(() => import("./pages/supply/PurchaseOrderBoardPage"), "PurchaseOrderBoardPage");
const SourceCatalogPage = page(() => import("./pages/supply/SourceCatalogPage"), "SourceCatalogPage");
const SuppliersPage = page(() => import("./pages/supply/SuppliersPage"), "SuppliersPage");
const AiStatsPage = page(() => import("./pages/selection/AiStatsPage"), "AiStatsPage");
const CandidateDetailPage = page(() => import("./pages/selection/CandidateDetailPage"), "CandidateDetailPage");
const ReviewsPage = page(() => import("./pages/selection/ReviewsPage"), "ReviewsPage");
const TodayPage = page(() => import("./pages/selection/TodayPage"), "TodayPage");
const TrendSourcesPage = page(() => import("./pages/selection/TrendSourcesPage"), "TrendSourcesPage");
const InboxPage = page(() => import("./pages/agent/InboxPage"), "InboxPage");
const PoliciesPage = page(() => import("./pages/agent/PoliciesPage"), "PoliciesPage");
const AiUsagePage = page(() => import("./pages/agent/AiUsagePage"), "AiUsagePage");
const JobsPage = page(() => import("./pages/system/JobsPage"), "JobsPage");
const B2bAssignRulesPage = page(() => import("./pages/b2b/AssignRulesPage"), "AssignRulesPage");
const B2bCategoriesPage = page(() => import("./pages/b2b/CategoriesPage"), "B2bCategoriesPage");
const B2bCompaniesPage = page(() => import("./pages/b2b/CompaniesPage"), "CompaniesPage");
const B2bCompanyDetailPage = page(() => import("./pages/b2b/CompanyDetail"), "CompanyDetailPage");
const B2bKbPage = page(() => import("./pages/b2b/KbPage"), "KbPage");
const B2bListingsPage = page(() => import("./pages/b2b/ListingsPage"), "ListingsPage");
const B2bOpportunitiesPage = page(() => import("./pages/b2b/OpportunitiesPage"), "OpportunitiesPage");
const B2bOpportunityDetailPage = page(() => import("./pages/b2b/OpportunityDetail"), "OpportunityDetailPage");
const B2bPublishPage = page(() => import("./pages/b2b/PublishPage"), "PublishPage");
const B2bRedirectsPage = page(() => import("./pages/b2b/RedirectsPage"), "RedirectsPage");
const B2bReportsPage = page(() => import("./pages/b2b/ReportsPage"), "B2bReportsPage");
const ChatDeskPage = page(() => import("./pages/chat/ChatDeskPage"), "ChatDeskPage");
const ChatSettingsPage = page(() => import("./pages/chat/ChatSettingsPage"), "ChatSettingsPage");
const NotificationTemplatesPage = page(() => import("./pages/system/NotificationTemplatesPage"), "NotificationTemplatesPage");

/** 页面 chunk 下载中的占位：只占内容区，菜单与顶栏照常可用。 */
export function PageLoading() {
  return (
    <div role="status" aria-label={t("加载中")} style={{ display: "flex", justifyContent: "center", padding: "96px 0" }}>
      <Spin size="large" />
    </div>
  );
}

/** 布局内容区：页面懒加载期间显示占位。 */
export function PageOutlet() {
  return (
    <Suspense fallback={<PageLoading />}>
      <Outlet />
    </Suspense>
  );
}

/** 布局内的全部页面。 */
export const PAGES: RouteObject[] = [
  { index: true, element: <DashboardPage /> },
  { path: "account/password", element: <ChangePasswordPage /> },
  { path: "inventory", element: <InventoryPage /> },
  { path: "warehouses", element: <WarehousesPage /> },
  { path: "supply/manual-orders", element: <ManualOrdersPage /> },
  { path: "supply/purchase-orders", element: <PurchaseOrderBoardPage /> },
  { path: "supply/exceptions", element: <ExceptionsPage /> },
  { path: "supply/catalog", element: <SourceCatalogPage /> },
  { path: "supply/bindings", element: <BindingsPage /> },
  { path: "supply/suppliers", element: <SuppliersPage /> },
  { path: "supply/carrier-mappings", element: <CarrierMappingsPage /> },
  { path: "supply/health", element: <HealthPage /> },
  { path: "supply/claims", element: <ClaimsPage /> },
  { path: "supply/wallet-recon", element: <WalletReconPage /> },
  { path: "selection/today", element: <TodayPage /> },
  { path: "selection/candidates/:candidateId", element: <CandidateDetailPage /> },
  { path: "selection/sources", element: <TrendSourcesPage /> },
  { path: "selection/reviews", element: <ReviewsPage /> },
  { path: "selection/ai-stats", element: <AiStatsPage /> },
  { path: "sourcing-rules", element: <SourcingRulesPage /> },
  { path: "fulfillment/freight-templates", element: <FreightTemplatesPage /> },
  { path: "fulfillment/pickups", element: <PickupDeskPage /> },
  { path: "fulfillment/instant", element: <InstantDeskPage /> },
  { path: "fulfillment/vouchers", element: <VoucherDeskPage /> },
  { path: "fulfillment/service-providers", element: <ServiceProvidersPage /> },
  { path: "fulfillment/service-catalog", element: <ServiceCatalogPage /> },
  { path: "fulfillment/work-orders", element: <WorkOrdersPage /> },
  { path: "fulfillment/technician", element: <TechnicianPage /> },
  { path: "fulfillment/credentials", element: <CredentialPoolPage /> },
  { path: "merchant/stores", element: <StoresPage /> },
  { path: "fulfillment/shipping", element: <ShippingCenterPage /> },
  { path: "prices", element: <PricesPage /> },
  { path: "categories", element: <CategoriesPage /> },
  { path: "offers", element: <OffersPage /> },
  { path: "product-reviews", element: <ReviewPage /> },
  { path: "recalls", element: <RecallsPage /> },
  { path: "recalls/:recallNo", element: <RecallDetailPage /> },
  { path: "cms/home", element: <HomeConfigPage /> },
  { path: "search-ops", element: <SearchOpsPage /> },
  { path: "promotion", element: <PromotionsPage /> },
  { path: "system/accounts", element: <AccountsPage /> },
  { path: "system/roles", element: <RolesPage /> },
  { path: "system/audit", element: <AuditPage /> },
  { path: "system/config", element: <ConfigPage /> },
  { path: "system/jobs", element: <JobsPage /> },
  { path: "system/flows", element: <FlowsPage /> },
  { path: "platform/extensions", element: <ExtensionsPage /> },
  { path: "analytics/traffic", element: <TrafficPage /> },
  { path: "analytics/short-links", element: <ShortLinksPage /> },
  { path: "agent/assets", element: <AssetsPage /> },
  { path: "growth/posts", element: <PostsPage /> },
  { path: "growth/posts/:postId", element: <PostEditorPage /> },
  { path: "growth/accounts", element: <GrowthAccountsPage /> },
  // 平台 SPI 计划 G4：帖子效果（左侧菜单与社媒帖子页头进入，#763）、主页链接（社媒账号页进入，按账号不进菜单）；继承前缀的 growth:read
  { path: "growth/posts/performance", element: <PostPerformancePage /> },
  { path: "growth/accounts/:accountId/bio", element: <GrowthBioPage /> },
  { path: "growth/campaigns", element: <GrowthCampaignsPage /> },
  { path: "growth/group-sales", element: <GroupSalesPage /> },
  { path: "growth/group-sales/:saleId", element: <GroupSaleEditorPage /> },
  { path: "platform/automation", element: <PoliciesPage /> },
  { path: "platform/ai-usage", element: <AiUsagePage /> },
  { path: "agent/inbox", element: <InboxPage /> },
  { path: "cms/help", element: <HelpPagesPage /> },
  { path: "notification/templates", element: <NotificationTemplatesPage /> },
  { path: "notification/send-log", element: <SendLogPage /> },
  { path: "privacy/consent-config", element: <ConsentConfigPage /> },
  { path: "settlement/tax", element: <TaxConfigPage /> },
  { path: "listing/inspection", element: <InspectionPage /> },
  { path: "listing/rules", element: <RulesPage /> },
  { path: "tags", element: <TagsPage /> },
  { path: "cs/settings", element: <CsSettingsPage /> },
  { path: "system/open-api-keys", element: <ApiKeysPage /> },
  { path: "system/skill-releases", element: <SkillReleasesPage /> },
  { path: "risk", element: <RiskPage /> },
  { path: "buyers", element: <BuyersPage /> },
  { path: "privacy", element: <PrivacyPage /> },
  { path: "privacy/requests/:requestNo", element: <PrivacyRequestPage /> },
  { path: "orders", element: <OrdersPage /> },
  { path: "trade/invoices", element: <InvoicesPage /> },
  { path: "cs/cases", element: <CasesPage /> },
  { path: "cs/cases/:caseNo", element: <CaseDetailPage /> },
  { path: "cs/compensations", element: <CompensationsPage /> },
  { path: "customer-reviews", element: <CustomerReviewsPage /> },
  { path: "cs/complaints", element: <ComplaintsPage /> },
  { path: "aftersales", element: <AftersalePage /> },
  { path: "listing/submissions", element: <SubmissionsPage /> },
  { path: "listing/submissions/:submissionNo", element: <SubmissionDetailPage /> },
  { path: "settlement/ledger", element: <LedgerPage /> },
  { path: "merchant/sellers", element: <SellersPage /> },
  { path: "settlement/sellers", element: <SellerSettlementPage /> },
  { path: "settlement/reports", element: <FinanceReportsPage /> },
  { path: "settlement/reconciliation", element: <ReconciliationPage /> },
  { path: "payment/disputes", element: <DisputesPage /> },
  { path: "payment/refund-exceptions", element: <RefundExceptionsPage /> },
  { path: "payment/shipping-uploads", element: <ShippingUploadsPage /> },
  { path: "payment/ops", element: <PaymentOpsPage /> },
  { path: "payment/reconcile", element: <ReconcilePage /> },
  { path: "fulfillment/settings", element: <ShippingSettingsPage /> },
  { path: "b2b/opportunities", element: <B2bOpportunitiesPage /> },
  { path: "b2b/opportunities/:no", element: <B2bOpportunityDetailPage /> },
  { path: "b2b/companies", element: <B2bCompaniesPage /> },
  { path: "b2b/companies/:id", element: <B2bCompanyDetailPage /> },
  { path: "b2b/reports", element: <B2bReportsPage /> },
  { path: "b2b/assign-rules", element: <B2bAssignRulesPage /> },
  { path: "b2b/listings", element: <B2bListingsPage /> },
  { path: "b2b/categories", element: <B2bCategoriesPage /> },
  { path: "b2b/kb", element: <B2bKbPage /> },
  { path: "b2b/publish", element: <B2bPublishPage /> },
  { path: "b2b/publish/redirects", element: <B2bRedirectsPage /> },
  { path: "chat/desk", element: <ChatDeskPage /> },
  { path: "chat/settings", element: <ChatSettingsPage /> },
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
        // 页面 chunk 下载失败（如发版后旧文件已不在）同样由这层出错页接住，刷新即可
        element: <PageOutlet />,
        errorElement: <RouteErrorPage />,
        children: PAGES,
      },
    ],
  },
]);
