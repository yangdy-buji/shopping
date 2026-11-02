package com.yuanyuan.user.domain;

import static org.assertj.core.api.Assertions.assertThat;

import com.yuanyuan.user.domain.ChargebackRiskRules.Event;
import com.yuanyuan.user.domain.ChargebackRiskRules.Weights;
import java.util.List;
import org.junit.jupiter.api.Test;

/** 拒付 / 早期欺诈预警历史计分（变更 iteration-4 #133）。 */
class ChargebackRiskRulesTest {

    static final Weights W = new Weights(60, 35, 65, 75);

    @Test
    void noHistoryAllows() {
        ChargebackRiskRules.Result r = ChargebackRiskRules.score(List.of(), W);
        assertThat(r.score()).isZero();
        assertThat(r.verdict()).isEqualTo("ALLOW");
    }

    @Test
    void singleDisputeRaisesScoreButAllows() {
        ChargebackRiskRules.Result r = ChargebackRiskRules.score(List.of(new Event("DISPUTE", "P1", "DP1")), W);
        assertThat(r.score()).isEqualTo(60);
        assertThat(r.verdict()).isEqualTo("ALLOW");
    }

    @Test
    void sameOrderCountsOnceAtHeaviest() {
        ChargebackRiskRules.Result r =
                ChargebackRiskRules.score(List.of(new Event("EFW", "P1", "w1"), new Event("DISPUTE", "P1", "DP1")), W);
        assertThat(r.score()).isEqualTo(60);
        assertThat(r.events()).isEqualTo(2);
    }

    @Test
    void twoWarningsChallengeAndMixedBlocks() {
        assertThat(ChargebackRiskRules.score(List.of(new Event("EFW", "P1", "w1"), new Event("EFW", "P2", "w2")), W)
                        .verdict())
                .isEqualTo("CHALLENGE");
        ChargebackRiskRules.Result r =
                ChargebackRiskRules.score(List.of(new Event("DISPUTE", "P1", "DP1"), new Event("EFW", "P2", "w2")), W);
        assertThat(r.score()).isEqualTo(95);
        assertThat(r.verdict()).isEqualTo("BLOCK");
        // 封顶 100；无父单号的各自计分；未知类型 0 分
        assertThat(ChargebackRiskRules.score(
                                List.of(
                                        new Event("DISPUTE", null, "DP1"),
                                        new Event("DISPUTE", null, "DP2"),
                                        new Event("OTHER", null, "x")),
                                W)
                        .score())
                .isEqualTo(100);
    }

    @Test
    void zeroWeightsNeverBlock() {
        Weights off = new Weights(0, 0, 0, 0);
        assertThat(ChargebackRiskRules.score(List.of(new Event("DISPUTE", "P1", "DP1")), off)
                        .verdict())
                .isEqualTo("ALLOW");
    }
}
