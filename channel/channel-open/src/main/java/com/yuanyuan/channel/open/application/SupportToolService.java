package com.yuanyuan.channel.open.application;

import com.yuanyuan.channel.open.api.ChannelOpenError;
import com.yuanyuan.channel.open.api.SupportToolApi;
import com.yuanyuan.channel.open.domain.SupportProvider;
import com.yuanyuan.channel.open.infrastructure.SupportCallLogMapper;
import com.yuanyuan.common.BizException;
import com.yuanyuan.common.id.IdGenerator;
import java.time.Clock;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import tools.jackson.databind.json.JsonMapper;

/**
 * 外部客服工具出站（SupportToolApi，只被 cs 调用）：按 provider 路由到适配器（一期只有 STUB；适配器经运行时调接入包，平台 SPI 计划 M2）；
 * 每次调用记一行 support_tool_call_log（字段只有工单号、订单号、状态等非个人信息）。未知 provider 抛 CHANNEL_OPEN_PROVIDER_UNKNOWN；
 * 工具暂时不可用（CHANNEL_OPEN_UNAVAILABLE）时记 FAILED 后抛出。
 */
@Service
class SupportToolService implements SupportToolApi {

    private static final Logger log = LoggerFactory.getLogger(SupportToolService.class);
    private static final JsonMapper JSON = JsonMapper.builder().build();

    private final Map<String, SupportProvider> providers;
    private final SupportCallLogMapper calls;
    private final IdGenerator ids;
    private final Clock clock;

    SupportToolService(List<SupportProvider> providers, SupportCallLogMapper calls, IdGenerator ids, Clock clock) {
        this.providers = providers.stream().collect(Collectors.toMap(SupportProvider::code, Function.identity()));
        this.calls = calls;
        this.ids = ids;
        this.clock = clock;
    }

    SupportProvider provider(String code) {
        SupportProvider p = code == null ? null : providers.get(code.trim().toUpperCase(Locale.ROOT));
        if (p == null) {
            throw new BizException(ChannelOpenError.CHANNEL_OPEN_PROVIDER_UNKNOWN);
        }
        return p;
    }

    @Override
    public SidebarRequest verifySidebarRequest(String provider, Map<String, String> headers, byte[] body) {
        SupportProvider p = provider(provider);
        try {
            return p.verifySidebar(headers, body);
        } catch (BizException e) {
            record(p.code(), "VERIFY_SIDEBAR", "", null, "REJECTED");
            throw e;
        }
    }

    @Override
    public TicketSnapshot fetchTicket(String provider, String ticketId) {
        SupportProvider p = provider(provider);
        TicketSnapshot s;
        try {
            s = p.fetchTicket(ticketId);
        } catch (BizException e) {
            record(p.code(), "FETCH_TICKET", ticketId, null, "FAILED");
            throw e;
        }
        record(p.code(), "FETCH_TICKET", ticketId, null, s == null ? "STUBBED" : "OK");
        return s;
    }

    @Override
    public void updateTicketFields(String provider, String ticketId, Map<String, String> fields) {
        SupportProvider p = provider(provider);
        try {
            p.updateTicketFields(ticketId, fields);
        } catch (BizException e) {
            record(p.code(), "UPDATE_FIELDS", ticketId, fields, "FAILED");
            throw e;
        }
        record(p.code(), "UPDATE_FIELDS", ticketId, fields, outcome(p));
    }

    @Override
    public void deleteConversation(String provider, String ticketId) {
        SupportProvider p = provider(provider);
        try {
            p.deleteConversation(ticketId);
        } catch (BizException e) {
            record(p.code(), "DELETE_CONVERSATION", ticketId, null, "FAILED");
            throw e;
        }
        record(p.code(), "DELETE_CONVERSATION", ticketId, null, outcome(p));
    }

    private static String outcome(SupportProvider p) {
        return p.callsExternal() ? "OK" : "STUBBED";
    }

    private void record(String provider, String op, String ticketId, Map<String, String> fields, String result) {
        try {
            calls.insert(
                    ids.nextId(),
                    provider,
                    op,
                    ticketId == null ? "" : ticketId,
                    fields == null ? null : JSON.writeValueAsString(fields),
                    result,
                    LocalDateTime.ofInstant(clock.instant().truncatedTo(ChronoUnit.MILLIS), ZoneOffset.UTC));
        } catch (RuntimeException e) {
            log.warn("support tool call log failed: provider={} op={} error={}", provider, op, e.toString());
        }
    }
}
