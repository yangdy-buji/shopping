import { newIdempotencyKey, prepareImage, request, type SellerComponents } from "@yuanyuan/api-client";
import { t } from "./i18n";

export type S = SellerComponents["schemas"];
export type Money = S["SellerMoneyJson"];
export type Page<T> = { items?: T[]; total?: number };

const base = "/api/seller/v1";

/** 查询串：空值不带。 */
export function qs(params: Record<string, string | number | undefined>): string {
  const p = new URLSearchParams();
  for (const [k, v] of Object.entries(params)) if (v !== undefined && v !== "") p.set(k, String(v));
  const s = p.toString();
  return s ? `?${s}` : "";
}

const get = <T,>(path: string) => request<T>(base + path);
const send = <T,>(method: "POST" | "PUT", path: string, body?: unknown, idempotencyKey: string = newIdempotencyKey()) =>
  request<T>(base + path, { method, body, idempotencyKey });
const enc = encodeURIComponent;

export const sellerApi = {
  sendCode: (email: string) => send<S["SellerCodeResponse"]>("POST", "/auth/code", { email }),
  login: (challengeId: string, email: string, code: string) => send<S["SellerSessionJson"]>("POST", "/auth/login", { challengeId, email, code }),
  logout: () => send<void>("POST", "/auth/logout"),
  session: () => get<S["SellerSessionJson"]>("/auth/session"),
  home: () => get<S["SellerHomeJson"]>("/home"),
  regions: (parent?: string) => get<S["SellerGeoRegionJson"][]>(`/geo/regions${qs({ parent })}`),

  onboarding: () => get<S["OnboardingState"]>("/onboarding"),
  submitOnboarding: (profile: S["SellerProfile"]) => send<S["SellerApplicationJson"]>("POST", "/onboarding", profile),
  confirmProfile: () => send<S["OnboardingState"]>("POST", "/onboarding/confirm"),
  documentUrl: (key: string) => get<S["DocumentUrl"]>(`/onboarding/documents${qs({ key })}`),

  staff: () => get<S["SellerStaffJson"][]>("/staff"),
  inviteStaff: (body: S["InviteStaffRequest"]) => send<S["SellerStaffJson"]>("POST", "/staff", body),
  updateStaff: (id: string, body: S["UpdateStaff"]) => send<S["SellerStaffJson"]>("PUT", `/staff/${enc(id)}`, body),

  shipping: () => get<S["SellerShippingJson"]>("/shipping"),
  saveShipFrom: (body: S["SellerShipFromJson"]) => send<S["SellerShippingJson"]>("PUT", "/shipping/ship-from", body),
  saveFreight: (body: S["SellerFreightJson"]) => send<S["SellerShippingJson"]>("PUT", "/shipping/freight", body),

  categories: () => get<S["SellerCategoryJson"][]>("/products/categories"),
  attributes: (categoryId: string) => get<S["SellerAttrJson"][]>(`/products/categories/${enc(categoryId)}/attributes`),
  brands: (keyword?: string) => get<S["SellerBrandJson"][]>(`/products/brands${qs({ keyword })}`),
  match: (q: { gtin?: string; keyword?: string }) => get<S["SellerProductMatchJson"][]>(`/products/match${qs(q)}`),
  submitProduct: (body: S["SellerProductSubmitRequest"], key: string) => send<S["SellerSubmissionResultJson"]>("POST", "/products/submissions", body, key),
  submissions: (q: { status?: string; page: number }) => get<Page<S["SellerSubmissionJson"]>>(`/products/submissions${qs(q)}`),
  withdraw: (id: string) => send<void>("POST", `/products/submissions/${enc(id)}/withdraw`),
  suggest: (productId: string, body: S["SellerProductEditRequest"]) => send<S["SellerSubmissionResultJson"]>("POST", `/products/${enc(productId)}/suggestions`, body),

  offers: (q: { status?: string; keyword?: string; page: number }) => get<Page<S["SellerOfferRowJson"]>>(`/offers${qs(q)}`),
  offer: (id: string) => get<S["SellerOfferDetailJson"]>(`/offers/${enc(id)}`),
  createOffer: (body: S["SellerOfferCreateRequest"]) => send<S["SellerOfferSaveJson"]>("POST", "/offers", body),
  updateOffer: (id: string, body: S["SellerOfferUpdateRequest"]) => send<S["SellerOfferSaveJson"]>("PUT", `/offers/${enc(id)}`, body),
  setPrice: (id: string, price: Money, confirm: boolean, key: string) => send<S["SellerPriceResultJson"]>("PUT", `/offers/${enc(id)}/price`, { price, confirm }, key),
  setStock: (id: string, onHand: string) => send<S["SellerStockJson"]>("PUT", `/offers/${enc(id)}/stock`, { onHand }),
  offerBatch: (action: "on-shelf" | "off-shelf" | "delete", offerIds: string[]) => send<S["SellerBatchJson"]>("POST", `/offers/${action}`, { offerIds }),

  orders: (q: { status?: string; keyword?: string; page: number }) => get<Page<S["SellerOrderRowJson"]>>(`/orders${qs(q)}`),
  order: (no: string) => get<S["SellerOrderDetailJson"]>(`/orders/${enc(no)}`),
  deliveries: (q: { tab: string; keyword?: string; page: number }) => get<Page<S["SellerDeliveryRowJson"]>>(`/deliveries${qs(q)}`),
  carriers: () => get<S["SellerCarrierJson"][]>("/carriers"),
  ship: (deliveryNo: string, body: S["SellerShipRequest"]) => send<S["SellerShipResultJson"]>("POST", `/deliveries/${enc(deliveryNo)}/ship`, body),
  updateTracking: (packageNo: string, body: S["SellerTrackingRequest"]) => send<void>("PUT", `/packages/${enc(packageNo)}/tracking`, body),

  aftersales: (q: { queue?: string; status?: string; keyword?: string; page: number }) => get<Page<S["SellerAftersaleRowJson"]>>(`/aftersales${qs(q)}`),
  aftersale: (no: string) => get<S["SellerAftersaleDetailJson"]>(`/aftersales/${enc(no)}`),
  previewRefund: (no: string, body: S["SellerRefundPreviewRequest"]) => send<S["SellerRefundPreviewJson"]>("POST", `/aftersales/${enc(no)}/refund-preview`, body),
  approve: (no: string, body: S["SellerApproveRequest"]) => send<S["SellerAftersaleResultJson"]>("POST", `/aftersales/${enc(no)}/approve`, body),
  reject: (no: string, reason: string) => send<S["SellerAftersaleResultJson"]>("POST", `/aftersales/${enc(no)}/reject`, { reason }),
  negotiate: (no: string, body: S["SellerNegotiateRequest"]) => send<S["SellerAftersaleResultJson"]>("POST", `/aftersales/${enc(no)}/negotiate`, body),
  inspect: (no: string, body: S["SellerInspectRequest"]) => send<S["SellerAftersaleResultJson"]>("POST", `/aftersales/${enc(no)}/inspect`, body),
  refund: (body: S["SellerRefundRequest"]) => send<S["SellerAftersaleResultJson"]>("POST", "/aftersales/refunds", body),

  balance: () => get<S["SellerBalanceJson"]>("/settlement/balance"),
  entries: (q: { orderNo?: string; billNo?: string; status?: string; page: number }) => get<Page<S["SellerEntryJson"]>>(`/settlement/entries${qs(q)}`),
  bills: (page: number) => get<Page<S["SellerBillJson"]>>(`/settlement/bills${qs({ page })}`),
  bill: (no: string) => get<S["SellerBillJson"]>(`/settlement/bills/${enc(no)}`),
  holds: () => get<S["SellerHoldJson"][]>("/settlement/holds"),
  invoices: (q: { todo: boolean; orderNo?: string; page: number }) => get<Page<S["SellerInvoiceJson"]>>(`/invoices${qs({ ...q, todo: String(q.todo) })}`),
  issueInvoice: (recordNo: string, body: S["IssueSellerInvoiceRequest"]) => send<S["SellerInvoiceJson"]>("POST", `/invoices/${encodeURIComponent(recordNo)}/issue`, body),
  redInvoice: (recordNo: string, body: S["RedSellerInvoiceRequest"]) => send<S["SellerInvoiceJson"]>("POST", `/invoices/${encodeURIComponent(recordNo)}/red`, body),

  payoutAccount: () => get<S["SellerPayoutAccountJson"]>("/settlement/payout-account"),
  applyment: () => get<S["SellerApplymentJson"]>("/settlement/applyment"),
  submitApplyment: (body: S["SellerApplymentRequest"]) => send<S["SellerApplymentJson"]>("POST", "/settlement/applyment", body),
  payoutOnboarding: () => send<S["SellerPayoutLinkJson"]>("POST", "/settlement/payout-account/onboarding"),
};

async function put(url: string | undefined, contentType: string, body: Blob) {
  const res = await fetch(url ?? "", { method: "PUT", headers: { "Content-Type": contentType }, body });
  if (!res.ok) throw new Error(t("上传失败，请重试"));
}

/** 商品图：过大的先缩小并去掉拍摄位置，再直传；返回公开地址。 */
export async function uploadProductImage(original: File): Promise<string> {
  const { file } = await prepareImage(original, { maxEdge: 3000, maxBytes: 10 * 1024 * 1024 });
  const ticket = await send<S["SellerImageUploadJson"]>("POST", "/products/images", { fileName: file.name, contentType: file.type, sizeBytes: file.size });
  await put(ticket.putUrl, ticket.contentType ?? file.type, file);
  return ticket.publicUrl!;
}

/** 开户证件照：经平台转给微信支付，返回它的图片标识。 */
export async function uploadApplymentImage(original: File): Promise<string> {
  const { file } = await prepareImage(original, { maxEdge: 2400, maxBytes: 2 * 1024 * 1024 });
  const content = await new Promise<string>((resolve, reject) => {
    const reader = new FileReader();
    reader.onload = () => resolve(String(reader.result).split(",")[1] ?? "");
    reader.onerror = () => reject(reader.error);
    reader.readAsDataURL(file);
  });
  const r = await send<S["ApplymentImageJson"]>("POST", "/settlement/applyment/images", { content });
  return r.imageId!;
}

/** 资质材料：私有文件，返回对象键。 */
export async function uploadDocument(file: File): Promise<string> {
  const ticket = await send<S["DocumentUploadTicket"]>("POST", "/onboarding/documents", { contentType: file.type, contentLength: file.size });
  await put(ticket.url, file.type, file);
  return ticket.key!;
}

/** 开好的发票：只收 PDF，返回对象键。 */
export async function uploadInvoice(file: File): Promise<string> {
  const ticket = await send<S["DocumentUploadTicket"]>("POST", "/invoices/files", { contentType: file.type, contentLength: file.size });
  await put(ticket.url, file.type, file);
  return ticket.key!;
}
