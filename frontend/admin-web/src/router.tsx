import { createBrowserRouter } from "react-router";
import { AdminLayout } from "./layout/AdminLayout";
import { DashboardPage } from "./pages/DashboardPage";
import { ForbiddenPage, NotFoundPage } from "./pages/ResultPages";
import { ChangePasswordPage } from "./pages/ChangePasswordPage";
import { LoginPage } from "./pages/LoginPage";
import { AccountsPage } from "./pages/system/AccountsPage";
import { AuditPage } from "./pages/system/AuditPage";
import { RolesPage } from "./pages/system/RolesPage";
import { ApiKeysPage } from "./pages/system/ApiKeysPage";
import { SubmissionDetailPage } from "./pages/listing/SubmissionDetailPage";
import { SubmissionsPage } from "./pages/listing/SubmissionsPage";

export const router = createBrowserRouter([
  { path: "/login", element: <LoginPage /> },
  {
    path: "/",
    element: <AdminLayout />,
    children: [
      { index: true, element: <DashboardPage /> },
      { path: "account/password", element: <ChangePasswordPage /> },
      { path: "system/accounts", element: <AccountsPage /> },
      { path: "system/roles", element: <RolesPage /> },
      { path: "system/audit", element: <AuditPage /> },
      { path: "system/open-api-keys", element: <ApiKeysPage /> },
      { path: "listing/submissions", element: <SubmissionsPage /> },
      { path: "listing/submissions/:submissionNo", element: <SubmissionDetailPage /> },
      { path: "403", element: <ForbiddenPage /> },
      { path: "*", element: <NotFoundPage /> },
    ],
  },
]);
