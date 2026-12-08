package com.yuanyuan.user.domain;

import static org.assertj.core.api.Assertions.assertThat;

import com.yuanyuan.user.domain.BuyerProfileRules.NicknameProblem;
import org.junit.jupiter.api.Test;

/** 昵称规则与买家状态迁移（变更 iteration-5 #703、#705）。 */
class BuyerProfileAndStatusRulesTest {

    @Test
    void nicknameIsTrimmedAndInnerWhitespaceCollapsed() {
        assertThat(BuyerProfileRules.normalizeNickname("  Ann \t  Lee  ")).isEqualTo("Ann Lee");
        assertThat(BuyerProfileRules.normalizeNickname(null)).isEmpty();
        assertThat(BuyerProfileRules.check("Ann Lee")).isEmpty();
        assertThat(BuyerProfileRules.check("李 安 🙂")).isEmpty();
    }

    @Test
    void emptyTooLongAndInvisibleCharactersAreRejected() {
        assertThat(BuyerProfileRules.check(BuyerProfileRules.normalizeNickname("   ")))
                .contains(NicknameProblem.EMPTY);
        assertThat(BuyerProfileRules.check(null)).contains(NicknameProblem.EMPTY);
        assertThat(BuyerProfileRules.check("a".repeat(50))).isEmpty();
        assertThat(BuyerProfileRules.check("a".repeat(51))).contains(NicknameProblem.TOO_LONG);
        // 50 个表情（每个 2 个 UTF-16 单元）按码点计仍合规
        assertThat(BuyerProfileRules.check("🙂".repeat(50))).isEmpty();
        assertThat(BuyerProfileRules.check("Ann​Lee")).contains(NicknameProblem.INVISIBLE_CHARS);
        assertThat(BuyerProfileRules.check("Ann‮Lee")).contains(NicknameProblem.INVISIBLE_CHARS);
        assertThat(BuyerProfileRules.check("Ann\u0007")).contains(NicknameProblem.INVISIBLE_CHARS);
        assertThat(BuyerProfileRules.check("Ann")).contains(NicknameProblem.INVISIBLE_CHARS);
        assertThat(NicknameProblem.TOO_LONG.variant()).isEqualTo("nicknameTooLong");
    }

    @Test
    void onlyNormalAndFrozenCanSignInOrBeBanned() {
        assertThat(BuyerStatus.canSignIn("NORMAL")).isTrue();
        assertThat(BuyerStatus.canSignIn("FROZEN")).isTrue();
        assertThat(BuyerStatus.canSignIn("BANNED")).isFalse();
        assertThat(BuyerStatus.canSignIn("CLOSED")).isFalse();
        assertThat(BuyerStatus.canSignIn(null)).isFalse();
        assertThat(BuyerStatus.canSignIn("WHATEVER")).isFalse();

        assertThat(BuyerStatus.NORMAL.canBeBanned()).isTrue();
        assertThat(BuyerStatus.FROZEN.canBeBanned()).isTrue();
        assertThat(BuyerStatus.BANNED.canBeBanned()).isFalse();
        assertThat(BuyerStatus.CLOSED.canBeBanned()).isFalse();
        assertThat(BuyerStatus.BANNED.canBeUnbanned()).isTrue();
        assertThat(BuyerStatus.CLOSED.canBeUnbanned()).isFalse();
        assertThat(BuyerStatus.of("BANNED")).isEqualTo(BuyerStatus.BANNED);
        assertThat(BuyerStatus.of(null)).isNull();
    }

    @Test
    void profilePhoneIsMaskedAndNeverReturnedInClear() {
        assertThat(BuyerProfileRules.maskPhone("+8613812345678")).isEqualTo("138****5678");
        assertThat(BuyerProfileRules.maskPhone("13812345678")).isEqualTo("138****5678");
        assertThat(BuyerProfileRules.maskPhone("+14155550123")).isEqualTo("***23");
        assertThat(BuyerProfileRules.maskPhone(null)).isNull();
        assertThat(BuyerProfileRules.maskPhone(" ")).isNull();
        assertThat(BuyerProfileRules.maskPhone("123")).isNull();
    }
}
