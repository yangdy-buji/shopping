package com.yuanyuan.cs.api;

import com.yuanyuan.common.Money;
import com.yuanyuan.common.PageQuery;
import com.yuanyuan.common.PageResult;
import java.time.Instant;
import java.util.List;
import java.util.Map;

/**
 * 管理后台客服工作台、投诉与举报、赔付单（客服 §4 OpsCaseApi；调用方 web-admin，写操作与 AuditApi 同一事务）。迭代 3 新增，实现随切片 5
 * （工单分派与时限统计在削减线 4）。查看完整联系方式需填写理由并记审计，由 web-admin 经用户模块完成，本接口只返回脱敏数据。
 */
public interface OpsCaseApi {

    /** 统一队列（含 DISPUTE_LINK 与售后升级），按 SLA 剩余时间排序。 */
    PageResult<CaseSummaryView> queue(CaseQueueQuery query);

    CaseDetailView detail(String caseNo);

    void assign(String caseNo, long assigneeId, long operatorId);

    void transfer(String caseNo, String targetQueue, String reason, long operatorId);

    /** @param visibleTo INTERNAL / REQUESTER / SELLER / ALL */
    void addNote(String caseNo, String content, String visibleTo, long operatorId);

    /** 非法迁移抛 CS_CASE_STATE。 */
    void changeStatus(String caseNo, CaseStatus target, long operatorId);

    void resolve(String caseNo, String resolutionCode, String summary, long operatorId);

    /** 结案 7 天内可重开。 */
    void reopen(String caseNo, String reason, long operatorId);

    /**
     * 关联订单 / 售后单（工单内补录；订单号非空时校验订单属于工单请求方，并带出 sellerId）。迭代 3 切片 5 追加（default，变更 #128）。
     */
    default void linkOrder(String caseNo, String orderNo, String aftersaleNo, long operatorId) {
        throw new UnsupportedOperationException("iteration 3 contract, not implemented yet");
    }

    /** 审批阈值（赔付单页展示）。迭代 3 切片 5 追加（default，变更 #128）。 */
    default List<ApprovalRuleDto> listApprovalRules() {
        throw new UnsupportedOperationException("iteration 3 contract, not implemented yet");
    }

    /** 投诉判定：下架同步调用商品 banOffers，赔付建单后走审批，建议罚款随 ComplaintRuled 发出（二期）。 */
    void ruleComplaint(RuleComplaintCommand cmd);

    /** 举报与侵权通知：完整性判定。 */
    void reviewNotice(String caseNo, boolean complete, String reason, long operatorId);

    void takedown(String caseNo, List<Long> offerIds, long operatorId);

    void recordCounterNotice(String caseNo, CounterNoticeInput input, long operatorId);

    void restoreOrUphold(String caseNo, boolean restore, String reason, long operatorId);

    /** 建赔付单（坐席安抚、投诉附带）；幂等键 sourceType + sourceNo；第 1 级创建即通过并发放。返回赔付单号。 */
    String createCompensation(CreateCompensationCommand cmd);

    /**
     * 审批：第 2 级一人、第 3 级两人依次复核；审批人不得为发起人、两名复核人不得相同（CS_COMPENSATION_APPROVER_INVALID），
     * 超过本人额度抛 CS_COMPENSATION_LEVEL_EXCEEDED。通过后 COUPON 调营销 issueCompensationCoupon，成功即 PAID 并发 CompensationPaid。
     *
     * @param approverMaxLevel 审批人可批的最高级别（web-admin 按角色给出：CS_AGENT 1、CS_LEAD 2、CS_MANAGER / FINANCE 3）
     */
    void approveCompensation(
            String compensationNo, boolean approved, String comment, int approverMaxLevel, long operatorId);

    /** 财务登记人工打款凭证号：APPROVED / PENDING_PAYOUT → PAID 并发 CompensationPaid（改发放方式不重发）。 */
    void registerPayout(String compensationNo, String payoutRef, long operatorId);

    CompensationView getCompensation(String compensationNo);

    PageResult<CompensationView> listCompensations(CompensationQuery query);

    void saveQueue(QueueDto queue, long operatorId);

    void saveSlaPolicy(SlaPolicyDto policy, long operatorId);

    /** 审批阈值修改需双人复核（复核由 web-admin 按双人复核规则完成后调用）。 */
    void saveApprovalRules(List<ApprovalRuleDto> rules, long operatorId);

    /** @param sla BREACHING（即将超时）/ BREACHED / null */
    record CaseQueueQuery(
            String queue,
            List<CaseType> types,
            List<CaseStatus> statuses,
            Long assigneeId,
            String sla,
            String keyword,
            PageQuery page) {}

    record RuleComplaintCommand(
            String requestId,
            String caseNo,
            Ruling ruling,
            String reason,
            List<Long> takedownOfferIds,
            CreateCompensationCommand compensation,
            Money suggestedPenalty,
            long operatorId) {}

    record CompensationQuery(
            CompensationStatus status,
            CompensationSource sourceType,
            CompensationBearer bearer,
            Long userId,
            String orderNo,
            Instant createdFrom,
            Instant createdTo,
            PageQuery page) {}

    /**
     * @param assignMode ROUND_ROBIN / LEAST_LOAD / MANUAL
     * @param businessHours 按渠道的服务时间、时区与节假日表（JSON 结构，api 不引入 Jackson，用 Map）
     */
    record QueueDto(
            String code,
            String name,
            List<String> caseTypes,
            String assignMode,
            Map<String, Object> businessHours,
            boolean enabled) {}

    /** @param channel CHAT / EMAIL / WEB / PHONE / SYSTEM / *（所有渠道） */
    record SlaPolicyDto(
            String code,
            CaseType caseType,
            Priority priority,
            String channel,
            int firstResponseMinutes,
            int resolveMinutes,
            boolean businessHoursOnly,
            List<Map<String, Object>> escalation) {}

    /** @param approverRole CS_AGENT / CS_LEAD / CS_MANAGER+FINANCE */
    record ApprovalRuleDto(CompensationType type, int level, Money maxAmount, String approverRole) {}
}
