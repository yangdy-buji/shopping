import { createBrowserRouter } from "react-router";
import { AdminLayout } from "./layout/AdminLayout";
import { DashboardPage } from "./pages/DashboardPage";
import { ForbiddenPage, NotFoundPage } from "./pages/ResultPages";
import { ChangePasswordPage } from "./pages/ChangePasswordPage";
import { LoginPage } from "./pages/LoginPage";
import { InventoryPage } from "./pages/inventory/InventoryPage";
import { PricesPage } from "./pages/price/PricesPage";
import { CategoriesPage } from "./pages/product/CategoriesPage";
import { OffersPage } from "./pages/product/OffersPage";
import { RecallDetailPage } from "./pages/product/RecallDetailPage";
import { RecallsPage } from "./pages/product/RecallsPage";
import { ReviewPage } from "./pages/product/ReviewPage";
import { HomeConfigPage } from "./pages/cms/HomeConfigPage";
import { SearchOpsPage } from "./pages/cms/SearchOpsPage";
import { AccountsPage } from "./pages/system/AccountsPage";
import { AuditPage } from "./pages/system/AuditPage";
import { RolesPage } from "./pages/system/RolesPage";
import { ApiKeysPage } from "./pages/system/ApiKeysPage";
import { SkillReleasesPage } from "./pages/system/SkillReleasesPage";
import { ConfigPage } from "./pages/system/ConfigPage";
import { BuyersPage } from "./pages/risk/BuyersPage";
import { RiskPage } from "./pages/risk/RiskPage";
import { OrdersPage } from "./pages/trade/OrdersPage";
import { InvoicesPage } from "./pages/trade/InvoicesPage";
import { ShippingUploadsPage } from "./pages/payment/ShippingUploadsPage";
import { AftersalePage } from "./pages/aftersale/AftersalePage";
import { SubmissionDetailPage } from "./pages/listing/SubmissionDetailPage";
import { SubmissionsPage } from "./pages/listing/SubmissionsPage";
import { SourcingRulesPage } from "./pages/warehouse/SourcingRulesPage";
import { WarehousesPage } from "./pages/warehouse/WarehousesPage";
import { FreightTemplatesPage } from "./pages/fulfillment/FreightTemplatesPage";
import { CredentialPoolPage } from "./pages/fulfillment/CredentialPoolPage";
import { ServiceProvidersPage, TechnicianPage, WorkOrdersPage } from "./pages/fulfillment/ServicePages";
import { ServiceCatalogPage } from "./pages/fulfillment/ServiceCatalogPage";
import { StoresPage } from "./pages/fulfillment/StoresPage";
import { VoucherDeskPage } from "./pages/fulfillment/VoucherDeskPage";
import { ShippingCenterPage } from "./pages/fulfillment/ShippingCenterPage";
import { LedgerPage } from "./pages/settlement/LedgerPage";
import { FinanceReportsPage } from "./pages/settlement/FinanceReportsPage";
import { ReconciliationPage } from "./pages/settlement/ReconciliationPage";
import { DisputesPage } from "./pages/payment/DisputesPage";
import { PaymentOpsPage } from "./pages/payment/PaymentOpsPage";
import { ReconcilePage } from "./pages/payment/ReconcilePage";
import { RefundExceptionsPage } from "./pages/payment/RefundExceptionsPage";
import { PromotionsPage } from "./pages/promotion/PromotionsPage";
import { CaseDetailPage } from "./pages/cs/CaseDetailPage";
import { CasesPage, ComplaintsPage } from "./pages/cs/CasesPage";
import { CompensationsPage } from "./pages/cs/CompensationsPage";
import { CustomerReviewsPage } from "./pages/review/CustomerReviewsPage";
import { ShippingSettingsPage } from "./pages/fulfillment/ShippingSettingsPage";
import { PrivacyPage, PrivacyRequestPage } from "./pages/privacy/PrivacyPage";

import { HelpPagesPage } from "./pages/cms/HelpPagesPage";
import { ConsentConfigPage } from "./pages/system/ConsentConfigPage";
import { SendLogPage } from "./pages/system/SendLogPage";
import { InspectionPage } from "./pages/listing/InspectionPage";
import { RulesPage } from "./pages/listing/RulesPage";
import { TagsPage } from "./pages/product/TagsPage";
import { CsSettingsPage } from "./pages/cs/CsSettingsPage";
import { TaxConfigPage } from "./pages/settlement/TaxConfigPage";
import { FlowsPage } from "./pages/system/FlowsPage";
import { ExtensionsPage } from "./pages/platform/ExtensionsPage";
import { ShortLinksPage } from "./pages/analytics/ShortLinksPage";
import { AssetsPage } from "./pages/agent/AssetsPage";
import { AccountsPage as GrowthAccountsPage } from "./pages/growth/AccountsPage";
import { CampaignsPage as GrowthCampaignsPage } from "./pages/growth/CampaignsPage";
import { PostEditorPage } from "./pages/growth/PostEditorPage";
import { PostsPage } from "./pages/growth/PostsPage";
import { BioPage as GrowthBioPage } from "./pages/growth/BioPage";
import { PostPerformancePage } from "./pages/growth/PostPerformancePage";
import { TrafficPage } from "./pages/analytics/TrafficPage";
import { ManualOrdersPage } from "./pages/supply/ManualOrdersPage";
import { BindingsPage } from "./pages/supply/BindingsPage";
import { CarrierMappingsPage } from "./pages/supply/CarrierMappingsPage";
import { ExceptionsPage } from "./pages/supply/ExceptionsPage";
import { HealthPage } from "./pages/supply/HealthPage";
import { ClaimsPage } from "./pages/supply/ClaimsPage";
import { WalletReconPage } from "./pages/supply/WalletReconPage";
import { PurchaseOrderBoardPage } from "./pages/supply/PurchaseOrderBoardPage";
import { SourceCatalogPage } from "./pages/supply/SourceCatalogPage";
import { SuppliersPage } from "./pages/supply/SuppliersPage";
import { AiStatsPage } from "./pages/selection/AiStatsPage";
import { CandidateDetailPage } from "./pages/selection/CandidateDetailPage";
import { ReviewsPage } from "./pages/selection/ReviewsPage";
import { TodayPage } from "./pages/selection/TodayPage";
import { TrendSourcesPage } from "./pages/selection/TrendSourcesPage";
import { InboxPage } from "./pages/agent/InboxPage";
import { PoliciesPage } from "./pages/agent/PoliciesPage";
import { AiUsagePage } from "./pages/agent/AiUsagePage";
import { JobsPage } from "./pages/system/JobsPage";
import { AssignRulesPage as B2bAssignRulesPage } from "./pages/b2b/AssignRulesPage";
import { B2bCategoriesPage } from "./pages/b2b/CategoriesPage";
import { CompaniesPage as B2bCompaniesPage } from "./pages/b2b/CompaniesPage";
import { CompanyDetailPage as B2bCompanyDetailPage } from "./pages/b2b/CompanyDetail";
import { KbPage as B2bKbPage } from "./pages/b2b/KbPage";
import { ListingsPage as B2bListingsPage } from "./pages/b2b/ListingsPage";
import { OpportunitiesPage as B2bOpportunitiesPage } from "./pages/b2b/OpportunitiesPage";
import { OpportunityDetailPage as B2bOpportunityDetailPage } from "./pages/b2b/OpportunityDetail";
import { PublishPage as B2bPublishPage } from "./pages/b2b/PublishPage";
import { RedirectsPage as B2bRedirectsPage } from "./pages/b2b/RedirectsPage";
import { B2bReportsPage } from "./pages/b2b/ReportsPage";
import { ChatDeskPage } from "./pages/chat/ChatDeskPage";
import { ChatSettingsPage } from "./pages/chat/ChatSettingsPage";
import { NotificationTemplatesPage } from "./pages/system/NotificationTemplatesPage";

export const router = createBrowserRouter([
  { path: "/login", element: <LoginPage /> },
  {
    path: "/",
    element: <AdminLayout />,
    children: [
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
    ],
  },
]);
