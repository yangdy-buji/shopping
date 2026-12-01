package com.yuanyuan.payment.domain;

import static org.assertj.core.api.Assertions.assertThat;

import com.yuanyuan.payment.domain.CardCheckRules.Values;
import org.junit.jupiter.api.Test;

/** 卡校验合并（变更 iteration-5 #805）：重复写入不变、不被更不完整的值覆盖、换卡重试以新扣款为准。 */
class CardCheckRulesTest {

    static Values full(String charge) {
        return new Values(
                charge,
                "MATCH",
                "MATCH",
                "MATCH",
                "line1=pass;postal=pass",
                "MATCH",
                "pass",
                "AUTHENTICATED",
                true,
                "2.2.0",
                "result=authenticated",
                "normal",
                20);
    }

    static Values unchecked(String charge) {
        return new Values(
                charge,
                "UNCHECKED",
                "UNCHECKED",
                "UNCHECKED",
                null,
                "UNCHECKED",
                null,
                "NOT_PERFORMED",
                false,
                null,
                null,
                null,
                null);
    }

    @Test
    void firstWriteTakesIncomingAndEmptyIncomingChangesNothing() {
        assertThat(CardCheckRules.merge(null, full("ch_1"))).isEqualTo(full("ch_1"));
        assertThat(CardCheckRules.merge(full("ch_1"), null)).isNull();
        Values empty = new Values("ch_1", null, null, null, null, null, null, null, null, null, null, null, null);
        assertThat(CardCheckRules.merge(full("ch_1"), empty)).isNull();
    }

    @Test
    void repeatedWriteIsANoOp() {
        assertThat(CardCheckRules.merge(full("ch_1"), full("ch_1"))).isNull();
    }

    @Test
    void lessCompleteValuesDoNotOverwrite() {
        assertThat(CardCheckRules.merge(full("ch_1"), unchecked("ch_1"))).isNull();
        // 扣款号缺失的同一结果也不覆盖
        assertThat(CardCheckRules.merge(full("ch_1"), unchecked(null))).isNull();
    }

    @Test
    void moreCompleteValuesUpgradePerGroup() {
        Values merged = CardCheckRules.merge(unchecked("ch_1"), full("ch_1"));
        assertThat(merged).isEqualTo(full("ch_1"));

        // 只有 CVC 更确定：只替换 CVC 组，其余保留
        Values cvcOnly =
                new Values("ch_1", null, null, null, null, "NO_MATCH", "fail", null, null, null, null, null, null);
        Values m2 = CardCheckRules.merge(unchecked("ch_1"), cvcOnly);
        assertThat(m2.cvc()).isEqualTo("NO_MATCH");
        assertThat(m2.cvcRaw()).isEqualTo("fail");
        assertThat(m2.avs()).isEqualTo("UNCHECKED");
        assertThat(m2.threeDs()).isEqualTo("NOT_PERFORMED");
        assertThat(m2.liabilityShift()).isFalse();
    }

    @Test
    void sameRankButMoreFieldsFillsTheGap() {
        Values noVersion =
                new Values("ch_1", null, null, null, null, null, null, "AUTHENTICATED", null, null, null, null, null);
        Values withVersion = new Values(
                "ch_1",
                null,
                null,
                null,
                null,
                null,
                null,
                "AUTHENTICATED",
                true,
                "2.2.0",
                "result=authenticated",
                "normal",
                5);
        Values m = CardCheckRules.merge(noVersion, withVersion);
        assertThat(m.liabilityShift()).isTrue();
        assertThat(m.threeDsVersion()).isEqualTo("2.2.0");
        assertThat(m.riskScore()).isEqualTo(5);
    }

    @Test
    void anotherChargeReplacesWholesale() {
        Values failedCard = new Values(
                "ch_failed",
                "NO_MATCH",
                "NO_MATCH",
                "NO_MATCH",
                "line1=fail;postal=fail",
                "NO_MATCH",
                "fail",
                "FAILED",
                false,
                "2.1.0",
                "result=failed",
                "elevated",
                80);
        assertThat(CardCheckRules.merge(failedCard, unchecked("ch_ok"))).isEqualTo(unchecked("ch_ok"));
    }
}
