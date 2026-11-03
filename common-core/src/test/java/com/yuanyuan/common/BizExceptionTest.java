package com.yuanyuan.common;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.Map;
import org.junit.jupiter.api.Test;

class BizExceptionTest {

    @Test
    void designSignatureDefaultsToBusinessRule() {
        BizException e = new BizException("TRADE_PRICE_CHANGED", "Prices have changed.");
        assertThat(e.code()).isEqualTo("TRADE_PRICE_CHANGED");
        assertThat(e.category()).isEqualTo(ErrorCategory.BUSINESS_RULE);
        assertThat(e.category().httpStatus()).isEqualTo(422);
        assertThat(e.details()).isEmpty();
    }

    @Test
    void fromErrorCode() {
        BizException e = new BizException(CommonError.COMMON_CONFLICT, "x", Map.of("version", 3));
        assertThat(e.code()).isEqualTo("COMMON_CONFLICT");
        assertThat(e.category().httpStatus()).isEqualTo(409);
        assertThat(e.details()).containsEntry("version", 3);
        assertThat(new BizException(CommonError.COMMON_NOT_FOUND).getMessage())
                .isEqualTo(CommonError.COMMON_NOT_FOUND.defaultMessage());
    }

    @Test
    void prefixMatchUsesLongestPrefix() {
        assertThat(ErrorCodePrefix.match("CHECKOUT_VERSION_CONFLICT")).contains(ErrorCodePrefix.CHECKOUT);
        assertThat(ErrorCodePrefix.match("TRADE_ORDER_NOT_FOUND")).contains(ErrorCodePrefix.TRADE);
        assertThat(ErrorCodePrefix.match("AUTH_CODE_EXPIRED")).contains(ErrorCodePrefix.AUTH);
        assertThat(ErrorCodePrefix.match("FOO_BAR")).isEmpty();
    }

    @Test
    void commonErrorsAreRegistered() {
        for (CommonError e : CommonError.values()) {
            assertThat(ErrorCodePrefix.match(e.code())).contains(ErrorCodePrefix.COMMON);
        }
    }

    @Test
    void pageQueryValidation() {
        assertThat(new PageQuery(3, 20).offset()).isEqualTo(40);
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> new PageQuery(0, 20))
                .isInstanceOf(BizException.class);
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> new PageQuery(1, 0))
                .isInstanceOf(BizException.class);
        // 超过上限按 100 截断，不报错
        assertThat(new PageQuery(1, 201).size()).isEqualTo(PageQuery.MAX_SIZE).isEqualTo(100);
        assertThat(new PageQuery(2, 500).offset()).isEqualTo(100);
        assertThat(new PageQuery(1, 100).size()).isEqualTo(100);
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> new CursorQuery(null, 51))
                .isInstanceOf(BizException.class);
        assertThat(new CursorQuery(" ", 10).firstPage()).isTrue();
    }

    @Test
    void eventIdsAreUuidV7AndTimeOrdered() throws Exception {
        String a = DomainEvent.newEventId();
        Thread.sleep(2);
        String b = DomainEvent.newEventId();
        assertThat(java.util.UUID.fromString(a).version()).isEqualTo(7);
        assertThat(a).isNotEqualTo(b);
        assertThat(a.compareTo(b)).isNegative();
    }
}
