package com.yuanyuan.agent.application;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.yuanyuan.agent.infrastructure.AgentRepository;
import com.yuanyuan.agent.infrastructure.AgentRepository.BudgetRow;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Optional;
import org.junit.jupiter.api.Test;

/** 变更 iteration-5 #837：预算累加在并发冲突用完重试后改用原子累加兜底，花费不再丢。 */
class AiBudgetTest {

    final AgentRepository repo = mock(AgentRepository.class);
    final AgentAiSettings settings = mock(AgentAiSettings.class);
    final AiBudget budget =
            new AiBudget(repo, settings, Clock.fixed(Instant.parse("2026-12-07T00:00:00Z"), ZoneOffset.UTC));

    private void arrange() {
        when(settings.month()).thenReturn("2026-12");
        when(settings.monthlyBudget()).thenReturn(new BigDecimal("100"));
        when(settings.roleBudget("cs")).thenReturn(Optional.empty());
        when(repo.budget(anyString(), anyString())).thenReturn(Optional.of(new BudgetRow(BigDecimal.ZERO, 3)));
    }

    @Test
    void versionedUpdateIsUsedWhenThereIsNoContention() {
        arrange();
        when(repo.addSpent(anyString(), anyString(), any(), any(), anyInt(), any()))
                .thenReturn(1);
        budget.add("cs", new BigDecimal("0.25"));
        verify(repo, never()).addSpentAtomic(anyString(), anyString(), any(), any(), any());
    }

    @Test
    void fallsBackToTheAtomicAddWhenEveryVersionedRetryLoses() {
        arrange();
        when(repo.addSpent(anyString(), anyString(), any(), any(), anyInt(), any()))
                .thenReturn(0);
        when(repo.addSpentAtomic(anyString(), anyString(), any(), any(), any())).thenReturn(1);
        budget.add("cs", new BigDecimal("0.25"));
        verify(repo).addSpentAtomic(eq("2026-12"), eq(AiBudget.TOTAL), eq(new BigDecimal("0.25")), any(), any());
        verify(repo).addSpentAtomic(eq("2026-12"), eq("ROLE:cs"), eq(new BigDecimal("0.25")), any(), any());
    }

    @Test
    void aMissingRowIsOnlyLoggedAndTheOtherScopeStillGetsItsCost() {
        arrange();
        when(repo.addSpent(anyString(), anyString(), any(), any(), anyInt(), any()))
                .thenReturn(0);
        when(repo.addSpentAtomic(anyString(), anyString(), any(), any(), any())).thenReturn(0);
        budget.add("cs", new BigDecimal("0.25"));
        verify(repo).addSpentAtomic(eq("2026-12"), eq("ROLE:cs"), eq(new BigDecimal("0.25")), any(), any());
    }

    @Test
    void zeroCostIsNotRecorded() {
        budget.add("cs", BigDecimal.ZERO);
        verify(repo, never()).ensureBudget(anyString(), anyString(), any(), any());
    }
}
