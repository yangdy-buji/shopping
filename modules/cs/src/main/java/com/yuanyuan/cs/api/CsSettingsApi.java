package com.yuanyuan.cs.api;

import java.time.Instant;
import java.util.List;
import java.util.Map;

/**
 * 客服队列与处理时限设置（调用方 web-admin，变更 iteration-5 #362–#365）。保存走 {@link OpsCaseApi#saveQueue} / {@link OpsCaseApi#saveSlaPolicy}，
 * 这里只读与维护队列成员。节假日在 sys_config cs.sla.holidays。
 */
public interface CsSettingsApi {

    List<QueueView> listQueues();

    List<SlaPolicyView> listSlaPolicies();

    List<QueueMemberView> listMembers(String queueCode);

    /** 整体替换队列成员。员工须存在且未停用（调用方校验）。 */
    void saveMembers(String queueCode, List<Long> staffIds, long operatorId);

    record QueueView(
            String code,
            String name,
            List<String> caseTypes,
            String assignMode,
            Map<String, Object> businessHours,
            boolean enabled) {}

    record SlaPolicyView(
            String queueCode,
            Priority priority,
            String channel,
            int firstResponseMinutes,
            int resolveMinutes,
            boolean businessHoursOnly,
            List<Map<String, Object>> escalation) {}

    record QueueMemberView(String queueCode, long staffId, Instant lastAssignedAt, long openCases) {}
}
