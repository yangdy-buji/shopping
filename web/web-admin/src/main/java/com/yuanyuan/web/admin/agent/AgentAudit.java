package com.yuanyuan.web.admin.agent;

import com.yuanyuan.merchant.api.MerchantApi;
import com.yuanyuan.user.api.AuditApi;
import jakarta.servlet.http.HttpServletRequest;
import java.util.Map;
import org.springframework.stereotype.Component;

/**
 * 「待我处理」与「自动化级别」的审计（平台 SPI 计划 N2，设计变更 platform-spi #520–#539）：与业务在同一事务内调用。action 前缀 {@code agent:}
 * 归 7 年留存（AI 动作以后会涉及退款、调价等资金动作；级别决定 AI 能否不经人生效）。
 */
@Component
class AgentAudit {

    static final String INBOX_APPROVE = "agent:inbox:approve";
    static final String INBOX_APPROVE_EDIT = "agent:inbox:approve-edit";
    static final String INBOX_REJECT = "agent:inbox:reject";
    static final String RUN_ROLLBACK = "agent:run:rollback";
    static final String POLICY_SET = "agent:policy:set";
    static final String POLICY_REMOVE = "agent:policy:remove";
    static final String SUGGEST_ONLY_ON = "agent:suggest-only:on";
    static final String SUGGEST_ONLY_OFF = "agent:suggest-only:off";
    static final String ACTION_SUBMIT = "agent:action:submit";
    static final String PATROL_RULE = "agent:patrol:rule";
    static final String PATROL_RUN = "agent:patrol:run";
    static final String PATROL_CONVERT = "agent:patrol:convert";

    private final AuditApi audit;

    AgentAudit(AuditApi audit) {
        this.audit = audit;
    }

    void record(
            HttpServletRequest http,
            long operator,
            String action,
            String targetType,
            String targetId,
            Map<String, Object> detail,
            String reason) {
        audit.record(new AuditApi.AuditRecordCommand(
                null,
                "ADMIN",
                operator,
                MerchantApi.SELF_SELLER_ID,
                action,
                targetType,
                targetId,
                detail,
                reason == null || reason.isBlank() ? null : reason.strip(),
                http.getRemoteAddr()));
    }
}
