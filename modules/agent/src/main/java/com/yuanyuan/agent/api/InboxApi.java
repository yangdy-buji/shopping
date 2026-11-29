package com.yuanyuan.agent.api;

import com.yuanyuan.common.PageQuery;
import com.yuanyuan.common.PageResult;
import java.time.Instant;
import java.util.List;
import java.util.Set;

/**
 * 收件箱（管理后台「待我处理」，平台 SPI 计划 N2 步骤 4）。批准以条件更新（WHERE status = 'PENDING' AND version）防重复执行；
 * 写审计由调用方（web-admin）与本接口在同一事务内做。
 */
public interface InboxApi {

    PageResult<InboxItemView> list(InboxFilter filter, PageQuery page);

    InboxItemView get(long itemId);

    /**
     * 某个对象上待处理的条目（status = PENDING，新的在前；平台 SPI 计划 AGW）：业务页面显示「已提交、待批准」，或由业务页面的按钮直接批准对应条目。
     *
     * @param target 试运行给出的对象（如 {@code candidate:123}）
     */
    List<InboxItemView> pending(String actionCode, String target);

    /**
     * 批准并执行（只限待批准的 PREPARED 条目；人批准时再校验一次）。
     *
     * @throws com.yuanyuan.common.BizException AGT_INBOX_ITEM_NOT_FOUND、AGT_INBOX_NOT_EXECUTABLE（只建议的条目）、
     *     AGT_INBOX_ALREADY_DECIDED（已处理过）、AGT_ACTION_INVALID_INPUT（再校验不通过）
     */
    InboxItemView approve(long itemId, long operatorId);

    /** 修改后批准：以修改后的输入重新校验、试运行与执行；采纳率统计记为「修改过」。 */
    InboxItemView approveWithEdit(long itemId, String editedInputJson, long operatorId);

    /** 驳回（只建议的条目也用它「忽略」）。 */
    InboxItemView reject(long itemId, RejectReason reason, String note, long operatorId);

    /** 逐条批准，互不影响；失败的条目带错误码。 */
    List<BatchItemResult> batchApprove(List<Long> itemIds, long operatorId);

    /**
     * 撤销已生效的动作（自动执行的或人批准后执行的）。
     *
     * @throws com.yuanyuan.common.BizException AGT_ACTION_RUN_NOT_FOUND、AGT_ROLLBACK_NOT_AVAILABLE（未生效、已撤销或不可回滚）、
     *     AGT_ROLLBACK_CONFLICT（对象在执行后又被改过）
     */
    InboxItemView rollback(long runId, long operatorId);

    /**
     * @param status PENDING / APPROVED / REJECTED / NOTICE，空为全部
     * @param type SUGGESTION / PREPARED / EXECUTED，空为全部
     * @param actionCode 空为全部
     * @param source 触发来源（{@code ROLE:<角色>} 或 {@code USER:<员工 id>}；只给角色如 {@code cs} 时按 {@code ROLE:cs}），空为全部（AI1）
     * @param scope 员工的可见范围（变更 5-#795），空为全部
     */
    record InboxFilter(String status, String type, String actionCode, String source, InboxScope scope) {

        /** N2 的三项筛选（不按来源）。 */
        public InboxFilter(String status, String type, String actionCode) {
            this(status, type, actionCode, null, null);
        }

        public InboxFilter(String status, String type, String actionCode, String source) {
            this(status, type, actionCode, source, null);
        }
    }

    /** 动作记录的动作编码（撤销前按范围判定用，变更 5-#795）；没有该记录为空。 */
    java.util.Optional<String> runActionCode(long runId);

    /**
     * @param errorCode 失败时的错误码，成功为空
     * @param errors 再校验不通过的原因码（AGT_ACTION_INVALID_INPUT 时，如 {@code case.closed}），其余为空（AI1：批量批准逐条带原因）
     */
    record BatchItemResult(long itemId, boolean ok, String errorCode, List<String> errors) {

        public BatchItemResult {
            errors = errors == null ? List.of() : List.copyOf(errors);
        }

        public BatchItemResult(long itemId, boolean ok, String errorCode) {
            this(itemId, ok, errorCode, List.of());
        }
    }

    /**
     * @param type SUGGESTION / PREPARED / EXECUTED
     * @param status PENDING / APPROVED / REJECTED / NOTICE
     * @param runStatus 动作记录状态（EXECUTED / ROLLED_BACK 等）
     * @param flags KILL_SWITCH / TAINTED / OVER_LIMIT / SHADOW / EXECUTION_FAILED
     * @param inputJson 提交的输入
     * @param executedInputJson 修改后批准时实际执行的输入
     * @param impact 预期影响摘要
     * @param impactJson 预期影响明细（JSON 对象）
     * @param rollbackable 现在可以一键撤销
     * @param shadowDecision 影子模式下人的决定与自动执行是否一致：AGREE / DISAGREE
     */
    record InboxItemView(
            long id,
            long runId,
            String actionCode,
            String actionName,
            String bizCode,
            String type,
            String status,
            String runStatus,
            ActionLevel level,
            ActionLevel policyLevel,
            String levelSource,
            Set<String> flags,
            String source,
            String target,
            String summary,
            String impact,
            String impactJson,
            String inputJson,
            String executedInputJson,
            boolean rollbackable,
            String shadowDecision,
            String rejectReason,
            String rejectNote,
            Long decidedBy,
            Instant decidedAt,
            Boolean approvedWithoutEdit,
            Long executedBy,
            Instant executedAt,
            Instant rolledBackAt,
            Instant createdAt,
            int version) {}
}
