import { newIdempotencyKey, request, type AdminComponents } from "@yuanyuan/api-client";
import { t } from "../../i18n";

type S = AdminComponents["schemas"];
export type SvcProvider = S["SvcProviderRow"];
export type SvcProviderDetail = S["SvcProviderDetail"];
export type SvcWorkOrder = S["SvcWorkOrderRow"];
export type SvcWorkOrderDetail = S["SvcWorkOrderDetail"];
export type SvcSlot = S["SvcSlotRow"];
export type SvcCapacity = S["SvcCapacityRow"];
export type WorkOrderPage = S["PageResultSvcWorkOrderRow"];

export type SvcProofUpload = S["SvcProofUploadResponse"];

const base = "/api/admin/v1/service";

/** 按签发结果把文件直传对象存储，返回登记用的文件键。 */
async function putProof(ticket: SvcProofUpload, file: File): Promise<string> {
  const res = await fetch(ticket.putUrl ?? "", { method: "PUT", headers: { "Content-Type": ticket.contentType ?? file.type }, body: file });
  if (!res.ok) throw new Error(`upload failed: ${res.status}`);
  return ticket.fileKey ?? "";
}

/** 服务商、产能与工单（管理后台页面 19、36；迭代 6 切片 6A）。 */
export const serviceAdminApi = {
  providers: () => request<SvcProvider[]>(`${base}/providers`),
  provider: (id: string) => request<SvcProviderDetail>(`${base}/providers/${id}`),
  createProvider: (body: Record<string, unknown>) =>
    request<{ id?: string }>(`${base}/providers`, { method: "POST", body }),
  addLicense: (id: string, body: Record<string, unknown>) =>
    request<{ id?: string }>(`${base}/providers/${id}/licenses`, { method: "POST", body }),
  reviewLicense: (licenseId: string, approved: boolean) =>
    request<void>(`${base}/licenses/${licenseId}/review`, { method: "POST", body: { approved } }),
  addTechnician: (id: string, body: Record<string, unknown>) =>
    request<{ id?: string }>(`${base}/providers/${id}/technicians`, { method: "POST", body }),
  saveAreas: (id: string, body: Record<string, unknown>[]) =>
    request<void>(`${base}/providers/${id}/areas`, { method: "PUT", body }),
  saveCapacity: (id: string, body: Record<string, unknown>) =>
    request<{ count?: number }>(`${base}/providers/${id}/capacity`, { method: "PUT", body }),
  capacity: (id: string, from?: string, to?: string) => {
    const q = new URLSearchParams();
    if (from) q.set("from", from);
    if (to) q.set("to", to);
    return request<SvcCapacity[]>(`${base}/providers/${id}/capacity?${q.toString()}`);
  },
  setSlotOpen: (slotId: string, open: boolean) =>
    request<void>(`${base}/slots/${slotId}/open`, { method: "POST", body: { open } }),
  suspend: (id: string, reason: string) =>
    request<{ count?: number }>(`${base}/providers/${id}/suspend`, { method: "POST", body: { reason } }),
  resume: (id: string) => request<void>(`${base}/providers/${id}/resume`, { method: "POST" }),

  workOrders: (params: { queue?: string; status?: string; orderNo?: string; page?: number }) => {
    const q = new URLSearchParams();
    if (params.queue) q.set("queue", params.queue);
    if (params.status) q.set("status", params.status);
    if (params.orderNo) q.set("orderNo", params.orderNo);
    q.set("page", String(params.page ?? 1));
    q.set("size", "20");
    return request<WorkOrderPage>(`${base}/work-orders?${q.toString()}`);
  },
  workOrder: (no: string) => request<SvcWorkOrderDetail>(`${base}/work-orders/${encodeURIComponent(no)}`),
  slots: (no: string) => request<SvcSlot[]>(`${base}/work-orders/${encodeURIComponent(no)}/slots`),
  dispatch: (no: string, providerId: string, technicianId?: string) =>
    request<SvcWorkOrder>(`${base}/work-orders/${encodeURIComponent(no)}/dispatch`, {
      method: "POST",
      body: { providerId, technicianId },
    }),
  schedule: (no: string, slotId: string) =>
    request<SvcWorkOrder>(`${base}/work-orders/${encodeURIComponent(no)}/schedule`, {
      method: "POST",
      body: { slotId, requestId: newIdempotencyKey() },
    }),
  record: (no: string, body: { status: string; fileKeys?: string[]; serialNo?: string; remark?: string }) =>
    request<SvcWorkOrder>(`${base}/work-orders/${encodeURIComponent(no)}/record`, {
      method: "POST",
      body: { ...body, requestId: newIdempotencyKey() },
    }),
  /** 运营代录：上传线下回传的凭证照片。 */
  uploadProof: async (no: string, file: File) =>
    putProof(
      await request<SvcProofUpload>(`${base}/work-orders/${encodeURIComponent(no)}/proof-uploads`, {
        method: "POST",
        body: { contentType: file.type, contentLength: file.size },
      }),
      file,
    ),
  pickup: (deliveryNo: string) =>
    request<void>(`${base}/deliveries/${encodeURIComponent(deliveryNo)}/pickup`, { method: "POST" }),

  myWorkOrders: (date?: string) =>
    request<SvcWorkOrder[]>(`${base}/technician/work-orders${date ? `?date=${date}` : ""}`),
  myWorkOrder: (no: string) => request<SvcWorkOrderDetail>(`${base}/technician/work-orders/${encodeURIComponent(no)}`),
  techStart: (no: string) =>
    request<void>(`${base}/technician/work-orders/${encodeURIComponent(no)}/start`, { method: "POST" }),
  /** 技师端：上传凭证照片。 */
  techUploadProof: async (no: string, file: File) =>
    putProof(
      await request<SvcProofUpload>(`${base}/technician/work-orders/${encodeURIComponent(no)}/proof-uploads`, {
        method: "POST",
        body: { contentType: file.type, contentLength: file.size },
      }),
      file,
    ),
  techProof: (no: string, proofType: string, fileKey?: string, content?: string) =>
    request<void>(`${base}/technician/work-orders/${encodeURIComponent(no)}/proofs`, {
      method: "POST",
      body: { proofType, fileKey, content },
    }),
  techComplete: (no: string, serialNo?: string) =>
    request<void>(`${base}/technician/work-orders/${encodeURIComponent(no)}/complete`, {
      method: "POST",
      body: { serialNo, requestId: newIdempotencyKey() },
    }),
  techException: (no: string, type: string, fileKeys: string[], remark?: string) =>
    request<void>(`${base}/technician/work-orders/${encodeURIComponent(no)}/exception`, {
      method: "POST",
      body: { type, fileKeys, remark, requestId: newIdempotencyKey() },
    }),
};

export const SERVICE_TYPES = [
  { value: "DELIVERY_INSTALL", label: t("送装一体") },
  { value: "INSTALL", label: t("安装") },
  { value: "ASSEMBLY", label: t("组装") },
  { value: "HAUL_AWAY", label: t("旧机回收") },
  { value: "DELIVERY_UPGRADE", label: t("送到指定房间") },
];

/** 服务类型显示名（技能、服务区域、工单列表共用）；未登记原样显示。 */
export const serviceTypeText = (v?: string | null) => (!v ? "—" : (SERVICE_TYPES.find((x) => x.value === v)?.label ?? v));

export const WORK_ORDER_STATUS: Record<string, string> = {
  PENDING_SCHEDULE: t("待预约"),
  SCHEDULED: t("待派单"),
  DISPATCHED: t("已派单"),
  IN_PROGRESS: t("服务中"),
  COMPLETED: t("已完工"),
  FAILED: t("失败"),
  CANCELLED: t("已取消"),
};

/** 工单时间线动作（service_work_order_log.action，含 WorkOrders.log 写入的 REDUCE_QUANTITY）与操作人；服务方、资质、技师、时段状态（变更 iteration-5 #758）。 */
export const WORK_ORDER_ACTION: Record<string, string> = {
  CREATE: t("创建"),
  SCHEDULE: t("预约"),
  RESCHEDULE: t("改约"),
  DISPATCH: t("派单"),
  REASSIGN: t("改派"),
  START: t("开工"),
  COMPLETE: t("完工"),
  NO_SHOW: t("爽约"),
  FAIL: t("服务失败"),
  CANCEL: t("取消"),
  REDUCE_QUANTITY: t("减少数量"),
  HOLD: t("售后暂停"),
  RELEASE_HOLD: t("解除暂停"),
  REDO: t("重做"),
  ADDRESS_CHANGED: t("地址变更"),
};

export const WORK_ORDER_OPERATOR: Record<string, string> = {
  BUYER: t("买家"),
  TECHNICIAN: t("技师"),
  OPS: t("运营"),
  SYSTEM: t("系统"),
};

export const PROVIDER_STATUS: Record<string, string> = {
  PENDING_REVIEW: t("待审核"),
  ACTIVE: t("合作中"),
  SUSPENDED: t("已暂停"),
  TERMINATED: t("已终止"),
};

export const SUSPEND_REASON: Record<string, string> = {
  LICENSE_EXPIRED: t("资质过期"),
  QUALITY: t("服务质量"),
  MANUAL: t("人工暂停"),
};

export const LICENSE_STATUS: Record<string, string> = {
  PENDING_REVIEW: t("待审核"),
  VALID: t("有效"),
  EXPIRING: t("即将到期"),
  EXPIRED: t("已过期"),
  REJECTED: t("已驳回"),
};

export const TECHNICIAN_STATUS: Record<string, string> = {
  ACTIVE: t("在岗"),
  ON_LEAVE: t("休假"),
  SUSPENDED: t("已暂停"),
  LEFT: t("已离职"),
};

export const SLOT_STATUS: Record<string, string> = { OPEN: t("开放"), CLOSED: t("已关闭") };

export const LICENSE_TYPES = ["GENERAL_LIABILITY", "WORKERS_COMP", "STATE_CONTRACTOR", "EPA_608", "STATE_TRADE", "BACKGROUND_CHECK"];

/** 资质类型中文（service_provider_license.license_type 的取值，同 LICENSE_TYPES）。 */
export const LICENSE_TYPE_LABEL: Record<string, string> = {
  GENERAL_LIABILITY: t("一般责任险"),
  WORKERS_COMP: t("工伤保险"),
  STATE_CONTRACTOR: t("州承包商执照"),
  EPA_608: t("EPA 608 制冷剂证书"),
  STATE_TRADE: t("州行业执照"),
  BACKGROUND_CHECK: t("背景调查"),
};

/** 代录能走的下一步（展示；后端状态机为准）。 */
export function recordOptions(status?: string): { value: string; label: string }[] {
  if (status === "DISPATCHED") {
    return [
      { value: "STARTED", label: t("开工") },
      { value: "BUYER_NO_SHOW", label: t("买家爽约") },
      { value: "TECHNICIAN_NO_SHOW", label: t("技师爽约（改派）") },
      { value: "SITE_NOT_READY", label: t("现场不具备条件") },
    ];
  }
  if (status === "IN_PROGRESS") {
    return [
      { value: "COMPLETED", label: t("完工") },
      { value: "BUYER_NO_SHOW", label: t("买家爽约") },
      { value: "SITE_NOT_READY", label: t("现场不具备条件") },
      { value: "PRODUCT_DAMAGED", label: t("商品损坏") },
    ];
  }
  if (status === "SCHEDULED") {
    return [{ value: "TECHNICIAN_NO_SHOW", label: t("改派") }];
  }
  return [];
}
