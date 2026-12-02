package com.yuanyuan.cs.application;

import com.yuanyuan.common.BizException;
import com.yuanyuan.common.CommonError;
import com.yuanyuan.common.Money;
import com.yuanyuan.common.i18n.MessageText;
import com.yuanyuan.common.site.SiteContext;
import com.yuanyuan.cs.api.CaseChannel;
import com.yuanyuan.cs.api.CaseEventView;
import com.yuanyuan.cs.api.CaseStatus;
import com.yuanyuan.cs.api.CaseSummaryView;
import com.yuanyuan.cs.api.CaseType;
import com.yuanyuan.cs.api.CompensationBearer;
import com.yuanyuan.cs.api.CompensationSource;
import com.yuanyuan.cs.api.CompensationStatus;
import com.yuanyuan.cs.api.CompensationType;
import com.yuanyuan.cs.api.CompensationView;
import com.yuanyuan.cs.api.PayoutMethod;
import com.yuanyuan.cs.api.Priority;
import com.yuanyuan.cs.infrastructure.CaseEventRow;
import com.yuanyuan.cs.infrastructure.CaseRow;
import com.yuanyuan.cs.infrastructure.CompensationRow;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.Currency;
import java.util.Map;

/** cs 应用层的转换与校验工具。 */
final class CsSupport {

    private CsSupport() {}

    static LocalDateTime ldt(Instant i) {
        return i == null ? null : LocalDateTime.ofInstant(i.truncatedTo(ChronoUnit.MILLIS), ZoneOffset.UTC);
    }

    static Instant instant(LocalDateTime t) {
        return t == null ? null : t.toInstant(ZoneOffset.UTC);
    }

    static String blankToEmpty(String s) {
        return s == null ? "" : s.trim();
    }

    static String emptyToNull(String s) {
        return s == null || s.isBlank() ? null : s;
    }

    static String require(String value, String field, int maxLength) {
        if (value == null || value.isBlank()) {
            throw invalid(field, MessageText.variant(CommonError.COMMON_INVALID_ARGUMENT, "cs.fieldRequired", field));
        }
        String v = value.trim();
        if (v.length() > maxLength) {
            throw invalid(
                    field,
                    MessageText.variant(CommonError.COMMON_INVALID_ARGUMENT, "cs.fieldTooLongMax", field, maxLength));
        }
        return v;
    }

    static String optional(String value, String field, int maxLength) {
        if (value == null || value.isBlank()) {
            return null;
        }
        return require(value, field, maxLength);
    }

    static BizException invalid(String field, MessageText message) {
        return new BizException(CommonError.COMMON_INVALID_ARGUMENT, message, Map.of("field", field));
    }

    static CaseSummaryView summary(CaseRow r) {
        return new CaseSummaryView(
                r.caseNo,
                CaseType.valueOf(r.type),
                r.subType,
                r.subject,
                CaseStatus.valueOf(r.status),
                Priority.valueOf(r.priority),
                CaseChannel.valueOf(r.channel),
                emptyToNull(r.orderNo),
                emptyToNull(r.aftersaleNo),
                r.assigneeId,
                instant(r.slaFirstResponseAt),
                instant(r.slaResolveAt),
                instant(r.createdAt),
                r.escalationLevel == null ? 0 : r.escalationLevel,
                instant(r.firstRespondedAt));
    }

    static CaseEventView event(CaseEventRow e) {
        return new CaseEventView(
                e.eventType,
                e.actorType,
                e.actorId == null || e.actorId == 0 ? null : e.actorId,
                e.content,
                e.conversationRef,
                e.visibleTo,
                instant(e.createdAt));
    }

    static CompensationView compensation(CompensationRow r) {
        return new CompensationView(
                r.compensationNo,
                CompensationSource.valueOf(r.sourceType),
                r.sourceNo,
                CompensationType.valueOf(r.type),
                CompensationBearer.valueOf(r.bearer),
                emptyToNull(r.caseNo),
                emptyToNull(r.aftersaleNo),
                emptyToNull(r.orderNo),
                r.userId,
                money(r.amount, r.currency),
                PayoutMethod.valueOf(r.payoutMethod),
                CompensationStatus.valueOf(r.status),
                r.approvalLevel,
                r.createdBy == null || r.createdBy == 0 ? null : r.createdBy,
                r.approvedBy,
                r.secondApprovedBy,
                r.couponId,
                instant(r.paidAt),
                instant(r.createdAt),
                emptyToNull(r.payoutRef));
    }

    static Money money(BigDecimal amount, String currency) {
        return amount == null
                ? null
                : Money.of(amount, Currency.getInstance(currency == null ? SiteContext.currencyCode() : currency));
    }
}
