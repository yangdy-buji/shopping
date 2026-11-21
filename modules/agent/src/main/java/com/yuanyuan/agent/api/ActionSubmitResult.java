package com.yuanyuan.agent.api;

import java.util.List;
import java.util.Set;

/**
 * 提交结果。
 *
 * @param runId 动作记录 id
 * @param status REJECTED（校验不过）/ SUGGESTED / PENDING / SHADOWED / EXECUTED（以及重复提交时首次记录的当前状态）
 * @param inboxItemId 收件箱条目 id；校验不过时为空
 * @param level 实际按哪个级别处理
 * @param policyLevel 策略配置的级别
 * @param levelSource 策略取自哪个业务身份；空 = 未配置（L0）
 * @param flags KILL_SWITCH / TAINTED / OVER_LIMIT / SHADOW / EXECUTION_FAILED
 * @param errors 校验不过的原因码
 * @param duplicate 是否为重复提交（返回首次结果）
 */
public record ActionSubmitResult(
        long runId,
        String status,
        Long inboxItemId,
        ActionLevel level,
        ActionLevel policyLevel,
        String levelSource,
        Set<String> flags,
        List<String> errors,
        boolean duplicate) {}
