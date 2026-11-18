package com.yuanyuan.analytics.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.yuanyuan.analytics.api.SurveyApi.Answer;
import com.yuanyuan.analytics.infrastructure.AnalyticsReportRepository;
import com.yuanyuan.common.BizException;
import com.yuanyuan.common.config.FeatureFlags;
import com.yuanyuan.trade.api.OrderAttributionQueryApi;
import com.yuanyuan.trade.api.OrderAttributionQueryApi.OrderGroup;
import com.yuanyuan.trade.api.OrderAttributionQueryApi.SubOrder;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DuplicateKeyException;

class SurveyServiceTest {

    AnalyticsReportRepository repo = mock(AnalyticsReportRepository.class);
    OrderAttributionQueryApi orders = mock(OrderAttributionQueryApi.class);
    FeatureFlags flags = mock(FeatureFlags.class);
    SurveyService service;

    @BeforeEach
    void setUp() {
        service = new SurveyService(
                repo, orders, flags, Clock.fixed(Instant.parse("2026-11-20T18:00:00Z"), ZoneOffset.UTC));
        when(flags.isOn("analytics.survey")).thenReturn(true);
        when(orders.groupOf("S1")).thenReturn(Optional.of(group(true)));
        when(orders.groupOf("S2")).thenReturn(Optional.of(group(true)));
        when(repo.surveyAnswerOf(any())).thenReturn(Optional.empty());
    }

    static OrderGroup group(boolean paid) {
        return new OrderGroup("P1", 42L, List.of(new SubOrder("S1", paid), new SubOrder("S2", paid)));
    }

    @Test
    void answerWritesEverySubOrderOfTheParent() {
        var s = service.answer("S2", 42L, Answer.FRIEND, null);
        assertThat(s.show()).isFalse();
        assertThat(s.answer()).isEqualTo("FRIEND");
        verify(repo).insertSurvey(eq("S1"), eq("P1"), eq(42L), eq("FRIEND"), eq(null), any());
        verify(repo).insertSurvey(eq("S2"), eq("P1"), eq(42L), eq("FRIEND"), eq(null), any());
    }

    @Test
    void statusShowsOnlyWhenPaidUnansweredAndFlagOn() {
        assertThat(service.status("S1", 42L).show()).isTrue();
        when(flags.isOn("analytics.survey")).thenReturn(false);
        assertThat(service.status("S1", 42L).show()).isFalse();
        when(flags.isOn("analytics.survey")).thenReturn(true);
        when(repo.surveyAnswerOf(List.of("S1", "S2"))).thenReturn(Optional.of("SKIPPED"));
        var s = service.status("S1", 42L);
        assertThat(s.show()).isFalse();
        assertThat(s.answer()).isEqualTo("SKIPPED");
    }

    @Test
    void otherBuyersOrderAndUnknownOrderAreForbidden() {
        when(orders.groupOf("S9")).thenReturn(Optional.empty());
        assertThatThrownBy(() -> service.status("S1", 7L))
                .isInstanceOf(BizException.class)
                .hasFieldOrPropertyWithValue("code", "ANA_SURVEY_FORBIDDEN");
        assertThatThrownBy(() -> service.answer("S9", 42L, Answer.FRIEND, null))
                .hasFieldOrPropertyWithValue("code", "ANA_SURVEY_FORBIDDEN");
    }

    @Test
    void unpaidOrFlagOffIsUnavailable() {
        when(orders.groupOf("S1")).thenReturn(Optional.of(group(false)));
        assertThatThrownBy(() -> service.answer("S1", 42L, Answer.SKIPPED, null))
                .hasFieldOrPropertyWithValue("code", "ANA_SURVEY_UNAVAILABLE");
        when(orders.groupOf("S1")).thenReturn(Optional.of(group(true)));
        when(flags.isOn("analytics.survey")).thenReturn(false);
        assertThatThrownBy(() -> service.answer("S1", 42L, Answer.SKIPPED, null))
                .hasFieldOrPropertyWithValue("code", "ANA_SURVEY_UNAVAILABLE");
        verify(repo, never()).insertSurvey(anyString(), anyString(), anyLong(), anyString(), any(), any());
    }

    @Test
    void secondAnswerAndConcurrentDuplicateAreAnswered() {
        when(repo.surveyAnswerOf(List.of("S1", "S2"))).thenReturn(Optional.of("FRIEND"));
        assertThatThrownBy(() -> service.answer("S1", 42L, Answer.GOOGLE, null))
                .hasFieldOrPropertyWithValue("code", "ANA_SURVEY_ANSWERED");
        when(repo.surveyAnswerOf(List.of("S1", "S2"))).thenReturn(Optional.empty());
        doThrow(new DuplicateKeyException("dup"))
                .when(repo)
                .insertSurvey(eq("S1"), anyString(), anyLong(), anyString(), any(), any());
        assertThatThrownBy(() -> service.answer("S1", 42L, Answer.GOOGLE, null))
                .hasFieldOrPropertyWithValue("code", "ANA_SURVEY_ANSWERED");
    }

    @Test
    void otherTextKeptOnlyForOtherAndWithoutContactDetails() {
        service.answer("S1", 42L, Answer.OTHER, "  A podcast  ");
        verify(repo).insertSurvey(eq("S1"), eq("P1"), eq(42L), eq("OTHER"), eq("A podcast"), any());
        assertThat(SurveyService.cleanOther("mail me at ann@example.com")).isNull();
        assertThat(SurveyService.cleanOther("call 512-555-0100")).isNull();
        assertThat(SurveyService.cleanOther("   ")).isNull();
        assertThat(SurveyService.cleanOther("x".repeat(250))).hasSize(200);
    }
}
