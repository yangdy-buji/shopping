package com.yuanyuan.common.config;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Duration;
import org.junit.jupiter.api.Test;

class DurationParserTest {

    @Test
    void parsesSimpleUnits() {
        assertThat(DurationParser.parse("500ms")).isEqualTo(Duration.ofMillis(500));
        assertThat(DurationParser.parse("30s")).isEqualTo(Duration.ofSeconds(30));
        assertThat(DurationParser.parse(" 15m ")).isEqualTo(Duration.ofMinutes(15));
        assertThat(DurationParser.parse("2H")).isEqualTo(Duration.ofHours(2));
        assertThat(DurationParser.parse("7d")).isEqualTo(Duration.ofDays(7));
        assertThat(DurationParser.parse("250")).isEqualTo(Duration.ofMillis(250));
    }

    @Test
    void parsesIso8601() {
        assertThat(DurationParser.parse("PT15M")).isEqualTo(Duration.ofMinutes(15));
        assertThat(DurationParser.parse("p7d")).isEqualTo(Duration.ofDays(7));
    }

    @Test
    void rejectsGarbage() {
        assertThatThrownBy(() -> DurationParser.parse("15 minutes")).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> DurationParser.parse("")).isInstanceOf(IllegalArgumentException.class);
    }
}
