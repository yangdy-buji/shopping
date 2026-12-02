package com.yuanyuan.web.admin.b2b;

import com.yuanyuan.agent.api.AiUsageApi;
import com.yuanyuan.agent.api.AiUsageApi.MonthUsage;
import com.yuanyuan.b2b.api.InquirySource;
import com.yuanyuan.b2b.api.OpportunityReportApi;
import com.yuanyuan.b2b.api.OpportunityReportApi.OpportunityStats;
import com.yuanyuan.b2b.api.OpportunityStatus;
import com.yuanyuan.chat.api.ChatReportApi;
import com.yuanyuan.chat.api.ChatReportApi.ChatStats;
import com.yuanyuan.common.BizException;
import com.yuanyuan.common.CommonError;
import com.yuanyuan.common.site.SiteContext;
import com.yuanyuan.common.web.auth.RequirePermission;
import com.yuanyuan.user.api.Permissions;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.tags.Tag;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.temporal.ChronoUnit;
import java.util.List;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** B2B 报表（页面「B2B → B2B 报表」，设计 22-B2B 贸易站 §8 埋点）：各模块各出各的统计，这里拼在一起。口径见 docs/runbook/b2b-chat.md。 */
@Tag(name = "admin-b2b-report")
@RestController
@RequestMapping("/api/admin/v1/b2b/reports")
class B2bReportController {

    private static final ZoneId ZONE = SiteContext.businessZone();
    private static final int DEFAULT_DAYS = 30;
    private static final int MAX_DAYS = 366;

    /** 聊天 AI 的角色（agent 的预算与花费按它归集）。 */
    private static final String AI_ROLE = "b2b-chat";

    private final OpportunityReportApi opportunities;
    private final ChatReportApi chats;
    private final AiUsageApi usage;
    private final Clock clock;

    B2bReportController(OpportunityReportApi opportunities, ChatReportApi chats, AiUsageApi usage, Clock clock) {
        this.opportunities = opportunities;
        this.chats = chats;
        this.usage = usage;
        this.clock = clock;
    }

    record B2bReportStage(OpportunityStatus status, long current, long reached) {}

    record B2bReportSource(InquirySource source, long total, long won) {}

    record B2bReportFirstResponse(
            long responded,
            long waiting,
            @Schema(nullable = true) Long medianSeconds,
            @Schema(nullable = true) Long p90Seconds) {}

    record B2bReportOpportunities(
            long total,
            long other,
            List<B2bReportStage> stages,
            long lost,
            long invalid,
            List<B2bReportSource> sources,
            B2bReportFirstResponse firstResponse) {

        static B2bReportOpportunities of(OpportunityStats s) {
            return new B2bReportOpportunities(
                    s.total(),
                    s.other(),
                    s.stages().stream()
                            .map(x -> new B2bReportStage(x.status(), x.current(), x.reached()))
                            .toList(),
                    s.lost(),
                    s.invalid(),
                    s.sources().stream()
                            .map(x -> new B2bReportSource(x.source(), x.total(), x.won()))
                            .toList(),
                    new B2bReportFirstResponse(
                            s.firstResponse().responded(),
                            s.firstResponse().waiting(),
                            s.firstResponse().medianSeconds(),
                            s.firstResponse().p90Seconds()));
        }
    }

    /** AI 解决率 = aiResolved / aiAnswered；转人工率 = handedOff / aiSessions。 */
    record B2bReportChats(
            long sessions,
            long aiSessions,
            long aiAnswered,
            long aiResolved,
            long handedOff,
            long messagesLeft,
            long reviewFlagged,
            long reviewNoVerdict,
            long fixedReplies) {

        static B2bReportChats of(ChatStats s) {
            return new B2bReportChats(
                    s.sessions(),
                    s.aiSessions(),
                    s.aiAnswered(),
                    s.aiResolved(),
                    s.handedOff(),
                    s.messagesLeft(),
                    s.reviewFlagged(),
                    s.reviewNoVerdict(),
                    s.fixedReplies());
        }
    }

    /** 当月（业务月）的花费，与所选时间范围无关。 */
    record B2bReportAiUsage(
            String month,
            BigDecimal spentUsd,
            @Schema(nullable = true) BigDecimal limitUsd,
            boolean exhausted) {

        static B2bReportAiUsage of(MonthUsage u) {
            return new B2bReportAiUsage(u.month(), u.spentUsd(), u.limitUsd(), u.exhausted());
        }
    }

    record B2bReport(
            LocalDate from,
            LocalDate to,
            B2bReportOpportunities opportunities,
            B2bReportChats chats,
            B2bReportAiUsage ai) {}

    @Operation(
            operationId = "b2bReports",
            summary = "B2B 报表：from / to 为业务日（America/Los_Angeles，含两端，最多 366 天），缺省最近 30 天；商机与会话按建立时间归入")
    @GetMapping
    @RequirePermission(Permissions.B2B_OPPORTUNITY_LEAD)
    B2bReport report(
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to) {
        LocalDate last = to == null ? LocalDate.now(clock.withZone(ZONE)) : to;
        LocalDate first = from == null ? last.minusDays(DEFAULT_DAYS - 1L) : from;
        long days = ChronoUnit.DAYS.between(first, last) + 1;
        if (days < 1 || days > MAX_DAYS) {
            throw new BizException(CommonError.COMMON_INVALID_ARGUMENT);
        }
        Instant start = first.atStartOfDay(ZONE).toInstant();
        Instant end = last.plusDays(1).atStartOfDay(ZONE).toInstant();
        return new B2bReport(
                first,
                last,
                B2bReportOpportunities.of(opportunities.stats(start, end)),
                B2bReportChats.of(chats.stats(start, end)),
                B2bReportAiUsage.of(usage.month(AI_ROLE)));
    }
}
