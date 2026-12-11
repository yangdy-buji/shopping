package com.yuanyuan.settlement.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.yuanyuan.common.Money;
import com.yuanyuan.settlement.api.InventoryOpeningApi.Outcome;
import com.yuanyuan.settlement.domain.InventoryPostingRules;
import com.yuanyuan.settlement.domain.Journal;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

/** 期初库存估值补记只记一次（固定来源键），0 不出凭证（变更 iteration-5 #726）。 */
class InventoryOpeningServiceTest {

    final LedgerService ledger = mock(LedgerService.class);
    final InventoryOpeningService service =
            new InventoryOpeningService(ledger, Clock.fixed(Instant.parse("2026-11-12T18:00:00Z"), ZoneOffset.UTC));

    @Test
    void postsOnceWithTheFixedSourceKey() {
        when(ledger.postNo(any())).thenReturn("JN1", (String) null);

        assertThat(service.postOpeningValuation(Money.usd("99812.00")).outcome())
                .isEqualTo(Outcome.POSTED);
        assertThat(service.postOpeningValuation(Money.usd("99812.00")).outcome())
                .isEqualTo(Outcome.ALREADY_POSTED);

        ArgumentCaptor<Journal> c = ArgumentCaptor.forClass(Journal.class);
        verify(ledger, org.mockito.Mockito.times(2)).postNo(c.capture());
        assertThat(c.getAllValues()).allSatisfy(j -> {
            assertThat(j.sourceEventId()).isEqualTo(InventoryPostingRules.OPENING_VALUATION_SOURCE);
            assertThat(j.occurredAt()).isEqualTo(Instant.parse("2026-11-12T18:00:00Z"));
        });
    }

    @Test
    void zeroAmountWritesNothing() {
        assertThat(service.postOpeningValuation(Money.usd("0")).outcome()).isEqualTo(Outcome.NOTHING);
        verify(ledger, never()).postNo(any());
    }
}
