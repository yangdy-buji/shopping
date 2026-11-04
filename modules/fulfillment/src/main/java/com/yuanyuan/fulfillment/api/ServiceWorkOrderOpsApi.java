package com.yuanyuan.fulfillment.api;

import com.yuanyuan.common.PageResult;
import com.yuanyuan.fulfillment.api.ServiceAppointmentApi.SlotView;
import com.yuanyuan.fulfillment.api.ServiceAppointmentApi.WorkOrderView;
import java.math.BigDecimal;
import java.time.DayOfWeek;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.util.List;
import java.util.Set;

/**
 * 上门服务的买家端、技师端与运营后台接口（迭代 6 切片 6A）。设计的 BuyerServiceApi、TechnicianApi、ServiceProviderAdminApi 三组方法收在本接口的嵌套接口里，
 * DTO 共用一处，由 web-buyer / web-admin 调用。
 */
public final class ServiceWorkOrderOpsApi {

    private ServiceWorkOrderOpsApi() {}

    /** 买家端（校验 buyerId 归属）。 */
    public interface BuyerServiceApi {

        WorkOrderDetailView get(long buyerId, String workOrderNo);

        /** 工单可约时段（按工单的服务地址与所需资质），from 为空取今天。 */
        List<SlotView> slots(long buyerId, String workOrderNo, LocalDate from, int days);

        /** 签收后预约（INSTALL / ASSEMBLY）或改约；改约须在原时段开始前 24 小时以上。幂等键 idempotencyKey。 */
        WorkOrderView schedule(long buyerId, String workOrderNo, ScheduleCommand cmd);

        /** 隐私导出：本人全部工单的凭证（序列号除外）。 */
        List<ProofExportView> exportProofs(long buyerId);
    }

    /** 自营技师端（手机网页）；technicianUserId 为登录的管理后台账号，由它解析技师。 */
    public interface TechnicianApi {

        List<WorkOrderView> myWorkOrders(long technicianUserId, LocalDate date);

        WorkOrderDetailView detail(long technicianUserId, String workOrderNo);

        void start(long technicianUserId, String workOrderNo, GeoPoint at);

        /** 签发凭证照片的预签名上传（只限派给本技师的未终结工单）。 */
        ProofUploadView presignProof(long technicianUserId, String workOrderNo, ProofUploadCommand cmd);

        /** 登记凭证：照片先经 {@link #presignProof} 直传对象存储，再登记 fileKey（只接受本工单签发且已上传的键）。 */
        void addProof(long technicianUserId, String workOrderNo, ProofCommand cmd);

        /** 完工：须有完工照片 + 签名。 */
        void complete(long technicianUserId, String workOrderNo, CompleteCommand cmd);

        /** 上报爽约或失败（SITE_NOT_READY 须附现场照片）。 */
        void reportException(long technicianUserId, String workOrderNo, ExceptionCommand cmd);
    }

    /** 服务方、时段与工单管理（运营后台）。 */
    public interface ServiceProviderAdminApi {

        /** 运营代录时上传线下回传的凭证照片（未终结工单）。 */
        ProofUploadView presignProof(String workOrderNo, ProofUploadCommand cmd);

        long createProvider(CreateProviderCommand cmd);

        List<ProviderView> listProviders();

        ProviderDetailView getProvider(long providerId);

        long submitLicense(long providerId, LicenseCommand cmd);

        void reviewLicense(long licenseId, boolean approved, long operatorId);

        long addTechnician(long providerId, TechnicianCommand cmd);

        void saveAreas(long providerId, List<ServiceAreaCommand> areas);

        /** 批量设置产能：日期区间 × 星期 × 时间窗 × 容量；已有时段只调容量（不低于已占用 + 已预订）。 */
        int saveCapacity(long providerId, CapacityCommand cmd);

        List<CapacitySlotView> listCapacity(long providerId, LocalDate from, LocalDate to);

        void setSlotOpen(long slotId, boolean open);

        /** 暂停：停止派单，已派未开工的工单转人工改派。 */
        int suspend(long providerId, String reason);

        /** 恢复或首次启用（基础资质须有效，否则 FUL_LICENSE_INVALID）。 */
        void resume(long providerId);

        PageResult<WorkOrderRowView> listWorkOrders(WorkOrderQuery query);

        WorkOrderDetailView workOrderDetail(String workOrderNo);

        /** 手工派单 / 改派；技师可空。 */
        WorkOrderView dispatch(String workOrderNo, long providerId, Long technicianId, long operatorId);

        /** 运营代约或改约（不受 24 小时限制）。 */
        WorkOrderView scheduleByOps(String workOrderNo, long slotId, long operatorId, String requestId);

        List<SlotView> slotsFor(String workOrderNo, LocalDate from, int days);

        /** 运营代录开工、完工、爽约、失败（第三方与 MANUAL 模式）。 */
        WorkOrderView recordOnBehalf(String workOrderNo, ProviderStatusUpdate update, long operatorId);

        /** 送装一体：运营代录服务方到仓提货（发货单出库）。 */
        void confirmPickup(String deliveryNo, long operatorId);

        long todoUnassigned();
    }

    public record ScheduleCommand(long slotId, String idempotencyKey) {}

    /** @param addressLine 服务地址（买家本人或已派单的服务方、运营可见；派单前对服务方为空） */
    public record WorkOrderDetailView(
            WorkOrderView workOrder,
            String addressLine,
            String technicianMaskedPhone,
            int noShowCount,
            int rescheduleCount,
            int reassignCount,
            List<ProofView> proofs,
            List<WorkOrderLogView> timeline) {
        @Override
        public String toString() {
            return "WorkOrderDetailView[workOrder=" + workOrder + "]";
        }
    }

    /** @param url 文件的短时签名地址（10 分钟）；不是上传接口签发的历史键为空 */
    public record ProofView(String proofType, String fileKey, String url, String content, Instant at) {}

    /** 上传凭证照片的请求：只收 JPEG / PNG / WebP，最大 15 MB。 */
    public record ProofUploadCommand(String contentType, long contentLength) {}

    /** @param fileKey 上传成功后登记时传回；putUrl 预签名 PUT（须带同样的 Content-Type） */
    public record ProofUploadView(String fileKey, String putUrl, String contentType, Instant expiresAt) {}

    /** 隐私导出：本人工单的凭证（url 为短时签名地址）。 */
    public record ProofExportView(String workOrderNo, String orderNo, String proofType, String url, Instant at) {}

    public record WorkOrderLogView(String action, String toStatus, String operatorType, Instant at, String remark) {}

    public record GeoPoint(BigDecimal lat, BigDecimal lng) {}

    public record ProofCommand(String proofType, String fileKey, String content, GeoPoint at) {}

    public record CompleteCommand(String serialNo, String idempotencyKey) {}

    /** @param type BUYER_NO_SHOW / SITE_NOT_READY / PRODUCT_DAMAGED */
    public record ExceptionCommand(String type, List<String> fileKeys, String remark, String idempotencyKey) {}

    public record CreateProviderCommand(
            String providerCode,
            String providerType,
            long sellerId,
            String name,
            String contactPhone,
            String contactEmail,
            String integrationMode,
            Integer priority) {
        @Override
        public String toString() {
            return "CreateProviderCommand[code=" + providerCode + "]";
        }
    }

    public record LicenseCommand(
            Long technicianId,
            String licenseType,
            String licenseNo,
            String issuingState,
            String scope,
            String fileKey,
            LocalDate validFrom,
            LocalDate validTo) {}

    public record TechnicianCommand(
            String name, String phone, Long userId, Set<String> skills, String homeZip, int dailyCapacity) {
        @Override
        public String toString() {
            return "TechnicianCommand[skills=" + skills + "]";
        }
    }

    public record ServiceAreaCommand(String zipPrefix, String serviceType, String timeZone, int leadDays) {}

    public record CapacityCommand(
            LocalDate from, LocalDate to, Set<DayOfWeek> weekdays, List<WindowCapacity> windows) {}

    public record WindowCapacity(String windowCode, LocalTime start, LocalTime end, int capacity) {}

    /**
     * 第三方回传（二期）与运营代录共用。
     *
     * @param status STARTED / COMPLETED / BUYER_NO_SHOW / TECHNICIAN_NO_SHOW / SITE_NOT_READY / PRODUCT_DAMAGED / FAILED
     */
    public record ProviderStatusUpdate(
            String requestId,
            String status,
            Long technicianId,
            List<String> fileKeys,
            String serialNo,
            String remark,
            Instant occurredAt) {}

    public record ProviderView(
            long id,
            String providerCode,
            String providerType,
            String name,
            String integrationMode,
            BigDecimal rating,
            int priority,
            String status,
            String suspendReason) {}

    /** @param contactMasked 掩码后的联系电话与邮箱 */
    public record ProviderDetailView(
            ProviderView provider,
            String contactMasked,
            List<LicenseView> licenses,
            List<TechnicianView> technicians,
            List<ServiceAreaCommand> areas) {}

    public record LicenseView(
            long id,
            Long technicianId,
            String licenseType,
            String licenseNo,
            String issuingState,
            String scope,
            String fileKey,
            LocalDate validFrom,
            LocalDate validTo,
            String status) {}

    public record TechnicianView(
            long id, String name, String phoneMasked, Long userId, Set<String> skills, String homeZip, String status) {}

    public record CapacitySlotView(
            long id,
            LocalDate date,
            String windowCode,
            LocalTime start,
            LocalTime end,
            int capacity,
            int held,
            int booked,
            String status) {}

    /**
     * @param queue 看板：PENDING_DISPATCH 待派 / OVERDUE_SCHEDULE 超时未预约 / EXCEPTION 异常（失败、暂停、改派过）/ TODAY 今日工单；为空不限
     */
    public record WorkOrderQuery(
            String queue, String status, String orderNo, Long providerId, LocalDate date, int page, int size) {}

    public record WorkOrderRowView(WorkOrderView workOrder, Long providerId, Long technicianId, String serviceZip) {}
}
