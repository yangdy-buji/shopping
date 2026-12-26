package com.yuanyuan.channel.logistics.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.CALLS_REAL_METHODS;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.yuanyuan.channel.logistics.api.ChannelLogisticsApi.CreateShipmentCommand;
import com.yuanyuan.channel.logistics.api.ChannelLogisticsApi.CreateShipmentResult;
import com.yuanyuan.channel.logistics.api.ChannelLogisticsApi.ProviderOption;
import com.yuanyuan.channel.logistics.api.ChannelLogisticsApi.ProviderUnavailable;
import com.yuanyuan.channel.logistics.api.LogisticsCapability;
import com.yuanyuan.channel.logistics.api.LogisticsProvider;
import com.yuanyuan.channel.logistics.infrastructure.OutboundCallMapper;
import com.yuanyuan.channel.logistics.infrastructure.OutboundCallRow;
import com.yuanyuan.common.BizException;
import com.yuanyuan.spi.SpiException;
import java.time.Clock;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.SimpleTransactionStatus;
import org.springframework.transaction.support.TransactionTemplate;

/** 切换当前物流提供方（cn-#126）：读配置、可选判定、切换瞬间不重复下单。 */
class ProviderSwitchTest {

    private static final String KEY = "DL1#1";
    private static final CreateShipmentResult LABEL =
            new CreateShipmentResult("ref-1", "SF", "2", "SF100", "kdniao:ref-1", "PDF", null, null);

    private final LogisticsProvider kdniao = provider("kdniao");
    private final LogisticsProvider sf = provider("sf");
    private final Map<String, String> config = new HashMap<>();
    private final Map<String, OutboundCallRow> rows = new HashMap<>();
    private final OutboundCallMapper calls = mock(OutboundCallMapper.class, CALLS_REAL_METHODS);
    private ChannelLogisticsService service;

    @BeforeEach
    void setUp() {
        doAnswer(a -> rows.get(a.getArgument(0) + "|" + a.getArgument(2)))
                .when(calls)
                .find(anyString(), anyString(), anyString());
        doAnswer(a -> {
                    OutboundCallRow r =
                            rows.computeIfAbsent(a.getArgument(1) + "|" + a.getArgument(3), k -> new OutboundCallRow());
                    if (!"SUCCEEDED".equals(r.status)) {
                        r.provider = a.getArgument(1);
                        r.status = a.getArgument(6);
                        r.errorCode = null;
                    }
                    return 1;
                })
                .when(calls)
                .upsert(any(Long.class), any(), any(), any(), any(), any(), any(), any(), any(), any());
        doAnswer(a -> {
                    OutboundCallRow r = rows.get(a.getArgument(0) + "|" + a.getArgument(2));
                    r.status = a.getArgument(4);
                    r.result = a.getArgument(5);
                    r.errorCode = a.getArgument(6);
                    return 1;
                })
                .when(calls)
                .finish(any(), any(), any(), any(), any(), any(), any(), any());
        service = service("kdniao,sf");
    }

    private ChannelLogisticsService service(String enabled) {
        PlatformTransactionManager tm = mock(PlatformTransactionManager.class);
        when(tm.getTransaction(any())).thenReturn(new SimpleTransactionStatus());
        return new ChannelLogisticsService(
                List.of(kdniao, sf),
                calls,
                () -> 1L,
                new TransactionTemplate(tm),
                Clock.systemUTC(),
                k -> Optional.ofNullable(config.get(k)),
                enabled);
    }

    private static LogisticsProvider provider(String code) {
        LogisticsProvider p = mock(LogisticsProvider.class);
        when(p.code()).thenReturn(code);
        when(p.ready()).thenReturn(true);
        capabilities(p, EnumSet.allOf(LogisticsCapability.class));
        return p;
    }

    private static void capabilities(LogisticsProvider p, Set<LogisticsCapability> caps) {
        when(p.capabilities()).thenReturn(new LogisticsProvider.LogisticsCapabilities(caps, Set.of("SF")));
    }

    private void switchTo(String code) {
        config.put(ChannelLogisticsService.CURRENT_PROVIDER, code);
    }

    /** 按“选提供方 → 下单”走一遍，返回实际走的提供方；失败时吞掉渠道异常。 */
    private String buy() {
        String p = service.purchaseProvider(KEY);
        try {
            service.createShipment(p, new CreateShipmentCommand(KEY, null, null, "PDF", "DL1"));
        } catch (BizException e) {
            // 由登记判断下一次走哪家
        }
        return p;
    }

    private static void fails(LogisticsProvider p, SpiException e) {
        doThrow(ShippingSpiAdapter.translate(e)).when(p).createShipment(any());
    }

    @Test
    void currentProviderFollowsTheSettingAndFallsBackWhenNotEnabled() {
        assertThat(service.siteProvider()).isEqualTo("kdniao");
        switchTo("sf");
        assertThat(service.siteProvider()).isEqualTo("sf");
        assertThat(service.defaultProvider()).isEqualTo("kdniao");
        assertThat(service("kdniao").siteProvider()).isEqualTo("kdniao");
    }

    @Test
    void currentProviderDoesNotFallBackWhenItIsNotReady() {
        switchTo("sf");
        when(sf.ready()).thenReturn(false);
        assertThat(service.siteProvider()).isEqualTo("sf");
    }

    @Test
    void onlyReadyProvidersThatCanPrintVoidAndTrackAreSelectable() {
        capabilities(sf, EnumSet.of(LogisticsCapability.DELIVERY_TIME, LogisticsCapability.SHIPPING_COST));
        assertThat(service.providerOptions())
                .containsExactly(
                        new ProviderOption("kdniao", true, null),
                        new ProviderOption("sf", false, ProviderUnavailable.MISSING_CAPABILITY));
        when(sf.ready()).thenReturn(false);
        assertThat(service.providerOptions().getLast().unavailable()).isEqualTo(ProviderUnavailable.NOT_READY);
    }

    @Test
    void unknownOutcomeStaysWithTheOriginalProviderAfterSwitching() {
        fails(kdniao, SpiException.unknownOutcome("timeout", null));
        assertThat(buy()).isEqualTo("kdniao");
        switchTo("sf");
        doReturn(LABEL).when(kdniao).createShipment(any());
        assertThat(buy()).isEqualTo("kdniao");
        assertThat(buy()).isEqualTo("kdniao");
        verify(sf, never()).createShipment(any());
        assertThat(service.purchaseProvider("DL2#1")).isEqualTo("sf");
    }

    @Test
    void laterRefusalsAfterAnUnknownOutcomeDoNotReleaseTheKey() {
        fails(kdniao, SpiException.unknownOutcome("timeout", null));
        buy();
        for (SpiException later : List.of(
                SpiException.notSent("breaker open"),
                SpiException.businessRejected("ADDRESS_INVALID", "bad address"))) {
            fails(kdniao, later);
            buy();
            switchTo("sf");
            assertThat(service.purchaseProvider(KEY)).as(later.getMessage()).isEqualTo("kdniao");
        }
    }

    @Test
    void interruptedPurchaseStaysWithTheOriginalProvider() {
        doThrow(new IllegalStateException("process died")).when(kdniao).createShipment(any());
        assertThatThrownBy(this::buy).isInstanceOf(IllegalStateException.class);
        switchTo("sf");
        assertThat(service.purchaseProvider(KEY)).isEqualTo("kdniao");
    }

    @Test
    void refusedOrUnsentPurchaseMovesToTheNewProvider() {
        for (SpiException e : List.of(
                SpiException.notSent("breaker open"),
                SpiException.authFailed("bad key"),
                SpiException.businessRejected("ADDRESS_INVALID", "bad address"))) {
            rows.clear();
            config.clear();
            fails(kdniao, e);
            assertThat(buy()).isEqualTo("kdniao");
            switchTo("sf");
            assertThat(service.purchaseProvider(KEY)).as(e.getMessage()).isEqualTo("sf");
        }
    }
}
