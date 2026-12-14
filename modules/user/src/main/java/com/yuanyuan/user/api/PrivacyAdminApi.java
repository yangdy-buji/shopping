package com.yuanyuan.user.api;

import com.yuanyuan.common.PageQuery;
import com.yuanyuan.common.PageResult;
import java.time.Instant;
import java.util.List;

/**
 * 管理后台“隐私与同意”（管理后台 #14；权限 privacy:handle；一期收尾 A1，设计变更 iteration-4 #305–#309）。调用方：web-admin。
 * 写操作在本模块与审计同一事务（action privacy:*）。
 */
public interface PrivacyAdminApi {

    PageResult<PrivacyRequestRow> list(PrivacyRequestQuery query, PageQuery page);

    PrivacyRequestDetail detail(String requestNo);

    /** 延期一次（最多 45 天，原因必填），通知买家；已延期过 PRIVACY_ALREADY_EXTENDED。 */
    PrivacyRequestDetail extend(String requestNo, int days, String reason, long operatorId);

    /** 人工完成（更正请求，或执行器无法自动完成时）：仍有 PENDING / FAILED 任务时拒绝（PRIVACY_TASKS_PENDING）；note 进入完成通知。 */
    PrivacyRequestDetail complete(String requestNo, String note, long operatorId);

    /** 驳回（无法验证身份、重复或超出范围），通知买家。 */
    PrivacyRequestDetail reject(String requestNo, String reason, long operatorId);

    /** 失败任务重新派发（重新发布 PrivacyRequestCreated，只含 PENDING / FAILED 任务的模块）。 */
    PrivacyRequestDetail retry(String requestNo, long operatorId);

    /** 标记任务结果（人工处理的任务，如更正已在后台完成）。 */
    PrivacyRequestDetail markTask(
            String requestNo, String module, String action, String status, String note, long operatorId);

    /**
     * 员工代买家提交删除请求（中国站 cn-#63）：例如监护人反映不满十四周岁的儿童未经同意注册，核实后由员工发起，走与买家注销同一条删除流程
     * （各模块去标识化，法律保留与依法保存的交易、税务记录除外）。原因必填，记审计 {@code privacy:request:create-on-behalf}。
     *
     * @return 新建的请求（同一 requestId 幂等）
     */
    PrivacyRequestDetail submitDeleteOnBehalf(long userId, String requestId, String reason, long operatorId);

    LegalHoldView createHold(String scopeType, String scopeId, String reason, long operatorId);

    LegalHoldView releaseHold(String holdNo, String reason, long operatorId);

    List<LegalHoldView> listHolds(boolean activeOnly);

    /** 同意记录查询：subjectType = USER（买家 id）/ VISITOR（访客 id）；当前状态与最近 100 条证据。 */
    ConsentLookup consents(String subjectType, String subjectId);

    /** 个人数据清单（只读）。 */
    List<DataInventoryItem> inventory();

    /**
     * @param status RECEIVED / IN_PROGRESS / COMPLETED / REJECTED，可空
     * @param dueWithinDays 只看 N 天内到期（含已超期）的进行中请求，可空
     */
    record PrivacyRequestQuery(
            PrivacyRequestStatus status, PrivacyRequestType type, Integer dueWithinDays, String requestNo) {}

    /** @param daysLeft 距生效截止（延期后取延期截止）的天数，超期为负 */
    record PrivacyRequestRow(
            String requestNo,
            PrivacyRequestType type,
            Long userId,
            String channel,
            String jurisdiction,
            String verificationStatus,
            PrivacyRequestStatus status,
            Instant receivedAt,
            Instant dueAt,
            Instant extendedDueAt,
            Instant completedAt,
            long daysLeft) {}

    record PrivacyRequestDetail(
            PrivacyRequestRow summary,
            String extensionReason,
            String rejectReason,
            String completionNote,
            Long handlerId,
            boolean legalHold,
            List<TaskView> tasks) {}

    record TaskView(
            String module,
            String action,
            String status,
            String retainedReason,
            String handlerNote,
            Integer affectedRows,
            int attempts,
            String lastError,
            Instant updatedAt) {}

    record LegalHoldView(
            String holdNo,
            String scopeType,
            String scopeId,
            String reason,
            long createdBy,
            Instant createdAt,
            Long releasedBy,
            Instant releasedAt,
            String releaseReason) {}

    record ConsentLookup(
            String subjectType, String subjectId, List<ConsentStateView> current, List<ConsentRecordView> records) {}

    record ConsentStateView(String purpose, String status, String textVersion, Instant updatedAt) {}

    /** ip 已掩码；channel 为客户端渠道（web / h5 / miniprogram / app，中国站注册同意 cn-#63 起记录，旧记录为空）。 */
    record ConsentRecordView(
            String purpose,
            String status,
            String source,
            String textVersion,
            String ipMasked,
            Instant createdAt,
            String channel) {
        public ConsentRecordView(
                String purpose, String status, String source, String textVersion, String ipMasked, Instant createdAt) {
            this(purpose, status, source, textVersion, ipMasked, createdAt, null);
        }
    }

    record DataInventoryItem(
            String module,
            String tableName,
            String fieldName,
            String category,
            boolean sensitive,
            String retention,
            String deletionMethod,
            boolean legalHoldApplicable,
            String handler,
            String retainedReason) {}
}
