import { createBrowserRouter } from "react-router";
import { Guard } from "./Guard";
import { SellerLayout } from "./SellerLayout";
import { AftersaleDetailPage } from "./pages/AftersaleDetailPage";
import { AftersalesPage } from "./pages/AftersalesPage";
import { DeliveriesPage } from "./pages/DeliveriesPage";
import { HomePage } from "./pages/HomePage";
import { InvoicesPage } from "./pages/InvoicesPage";
import { LoginPage } from "./pages/LoginPage";
import { NewProductPage } from "./pages/NewProductPage";
import { OfferPage } from "./pages/OfferPage";
import { OffersPage } from "./pages/OffersPage";
import { OrderPage } from "./pages/OrderPage";
import { OrdersPage } from "./pages/OrdersPage";
import { ProfilePage } from "./pages/ProfilePage";
import { SettlementPage } from "./pages/SettlementPage";
import { ShippingPage } from "./pages/ShippingPage";
import { StaffPage } from "./pages/StaffPage";
import { SubmissionsPage } from "./pages/SubmissionsPage";
import { PERM } from "./session";

export const router = createBrowserRouter([
  { path: "/login", element: <LoginPage /> },
  {
    element: <SellerLayout />,
    children: [
      { path: "/", element: <HomePage /> },
      { path: "/products", element: <Guard need={PERM.PRODUCT}><OffersPage /></Guard> },
      { path: "/products/new", element: <Guard need={PERM.PRODUCT}><NewProductPage /></Guard> },
      { path: "/products/submissions", element: <Guard need={PERM.PRODUCT}><SubmissionsPage /></Guard> },
      { path: "/products/:offerId", element: <Guard need={PERM.PRODUCT}><OfferPage /></Guard> },
      { path: "/orders", element: <Guard need={PERM.ORDER_READ}><OrdersPage /></Guard> },
      { path: "/orders/:orderNo", element: <Guard need={PERM.ORDER_READ}><OrderPage /></Guard> },
      { path: "/deliveries", element: <Guard need={PERM.ORDER_SHIP}><DeliveriesPage /></Guard> },
      { path: "/aftersales", element: <Guard need={PERM.AFTERSALE}><AftersalesPage /></Guard> },
      { path: "/aftersales/:no", element: <Guard need={PERM.AFTERSALE}><AftersaleDetailPage /></Guard> },
      { path: "/invoices", element: <Guard need={PERM.SETTLEMENT}><InvoicesPage /></Guard> },
      { path: "/settlement", element: <Guard need={PERM.SETTLEMENT}><SettlementPage /></Guard> },
      { path: "/shipping", element: <Guard need={PERM.ORDER_SHIP}><ShippingPage /></Guard> },
      { path: "/staff", element: <Guard need={PERM.STAFF}><StaffPage /></Guard> },
      { path: "/profile", element: <Guard need={PERM.PROFILE}><ProfilePage /></Guard> },
      { path: "*", element: <HomePage /> },
    ],
  },
]);
