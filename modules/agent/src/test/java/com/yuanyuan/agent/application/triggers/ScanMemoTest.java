package com.yuanyuan.agent.application.triggers;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.LocalDateTime;
import org.junit.jupiter.api.Test;

/** 扫描记录的跳过规则与每轮预算（全局 review H13，变更 iteration-5 #819）。 */
class ScanMemoTest {

    static final LocalDateTime NOW = LocalDateTime.of(2026, 12, 7, 12, 0);

    @Test
    void aNoActionVerdictIsNeverAskedAgain() {
        assertThat(ScanMemo.settled("NO_ACTION", 1, NOW.minusDays(90), NOW)).isTrue();
    }

    @Test
    void errorsAreRetriedUntilTheLimitThenRestForADay() {
        assertThat(ScanMemo.settled("ERROR", 1, NOW.minusMinutes(15), NOW)).isFalse();
        assertThat(ScanMemo.settled("ERROR", 2, NOW.minusMinutes(15), NOW)).isFalse();
        assertThat(ScanMemo.settled("ERROR", 3, NOW.minusMinutes(15), NOW)).isTrue();
        assertThat(ScanMemo.settled("ERROR", 3, NOW.minusHours(23), NOW)).isTrue();
        // 冷却期过后再试一次；再失败则再冷却一天
        assertThat(ScanMemo.settled("ERROR", 3, NOW.minusHours(25), NOW)).isFalse();
        assertThat(ScanMemo.settled("ERROR", 4, NOW.minusMinutes(1), NOW)).isTrue();
    }

    @Test
    void aRoundStopsWhenItsCallBudgetIsSpent() {
        ScanMemo.Round round = new ScanMemo.Round(2);
        assertThat(round.take()).isTrue();
        assertThat(round.take()).isTrue();
        assertThat(round.take()).isFalse();
        assertThat(round.take()).isFalse();
    }
}
