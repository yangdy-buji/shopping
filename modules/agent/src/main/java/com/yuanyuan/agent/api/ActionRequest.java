package com.yuanyuan.agent.api;

import com.yuanyuan.spi.BizContext;

/**
 * 提交一个动作（平台 SPI 计划 N2 步骤 3）。
 *
 * @param actionCode 动作编码
 * @param biz 业务身份（级别与限额按它沿身份树查找）
 * @param inputJson 动作输入（JSON 对象）
 * @param source 触发来源：{@code ROLE:<角色>}（AI 角色）或 {@code USER:<员工 id>}（人在后台发起）
 * @param evidence 依据文本（只存 SHA-256 与前 200 字摘要），可空
 * @param aiCallId 产生本动作的 AI 调用（agt_ai_call.id），可空
 * @param idempotencyKey 幂等键（必填，最长 128）：重复提交返回首次结果
 * @param taintedInput 任务读过外部文本（网页、买家留言、供应商返回）：级别不得高于 L1（提示注入护栏）
 */
public record ActionRequest(
        String actionCode,
        BizContext biz,
        String inputJson,
        String source,
        String evidence,
        Long aiCallId,
        String idempotencyKey,
        boolean taintedInput) {}
