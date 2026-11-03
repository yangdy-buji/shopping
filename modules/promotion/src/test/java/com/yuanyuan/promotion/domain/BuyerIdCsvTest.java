package com.yuanyuan.promotion.domain;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.charset.StandardCharsets;
import org.junit.jupiter.api.Test;

class BuyerIdCsvTest {

    static byte[] b(String s) {
        return s.getBytes(StandardCharsets.UTF_8);
    }

    @Test
    void parsesFirstColumnSkipsHeaderBlankLinesAndDuplicates() {
        assertThat(BuyerIdCsv.parse(b("﻿buyer_id,note\r\n101,vip\n\n\"102\";x\n101\n103\t\n")))
                .containsExactly(101L, 102L, 103L);
        assertThat(BuyerIdCsv.parse(b("2117607808223412226\n"))).containsExactly(2117607808223412226L);
        assertThat(BuyerIdCsv.parse(b(""))).isEmpty();
        assertThat(BuyerIdCsv.parse(b("buyerId\n"))).isEmpty();
    }

    @Test
    void reportsTheFirstBadLine() {
        assertThatThrownBy(() -> BuyerIdCsv.parse(b("id\n1\nfoo@example.com\n")))
                .isInstanceOfSatisfying(
                        BuyerIdCsv.BadLine.class, e -> assertThat(e.line()).isEqualTo(3));
        assertThatThrownBy(() -> BuyerIdCsv.parse(b("1\n0\n")))
                .isInstanceOfSatisfying(
                        BuyerIdCsv.BadLine.class, e -> assertThat(e.line()).isEqualTo(2));
        assertThatThrownBy(() -> BuyerIdCsv.parse(b("1\n99999999999999999999\n")))
                .isInstanceOf(BuyerIdCsv.BadLine.class);
    }
}
