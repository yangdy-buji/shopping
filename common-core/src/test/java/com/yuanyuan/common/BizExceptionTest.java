package com.yuanyuan.common;

import static org.assertj.core.api.Assertions.assertThat;

import com.yuanyuan.common.i18n.DefaultMessages;
import com.yuanyuan.common.i18n.MessageText;
import java.util.List;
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

    @Test
    void defaultMessageCarriesImplicitKeyAndCustomTextDoesNot() {
        BizException byCode = new BizException(CommonError.COMMON_NOT_FOUND);
        assertThat(byCode.messageKey()).isEqualTo("COMMON_NOT_FOUND");
        assertThat(byCode.errorCode()).isEqualTo(CommonError.COMMON_NOT_FOUND);
        // 显式文案恰好是默认文案：同样按错误码 key 本地化
        assertThat(new BizException(CommonError.COMMON_CONFLICT, CommonError.COMMON_CONFLICT.defaultMessage(), Map.of())
                        .messageKey())
                .isEqualTo("COMMON_CONFLICT");
        // 自定义文案（现存 265 处）：无 key，接口层原样返回，避免被换成默认文案
        BizException custom = new BizException(CommonError.COMMON_CONFLICT, "Only this text.");
        assertThat(custom.messageKey()).isNull();
        assertThat(custom.getMessage()).isEqualTo("Only this text.");
        assertThat(new BizException("TRADE_X", "Legacy.").messageKey()).isNull();
    }

    @Test
    void messageTextResolvesEnglishFromBaseResource() {
        BizException e = new BizException(
                CommonError.COMMON_INVALID_ARGUMENT,
                MessageText.variant(CommonError.COMMON_INVALID_ARGUMENT, "malformed"));
        assertThat(e.messageKey()).isEqualTo("COMMON_INVALID_ARGUMENT.malformed");
        assertThat(e.getMessage()).isEqualTo("The request is malformed.");
        assertThat(e.category()).isEqualTo(ErrorCategory.INVALID_ARGUMENT);

        // 参数：撇号转义与数字不加千分位
        assertThat(DefaultMessages.find("price.warning.OUT_OF_STOCK.limited", List.of("1500")))
                .contains("Only 1500 left in stock.");
        assertThat(DefaultMessages.find("COMMON_FORBIDDEN", List.of()))
                .contains("You don't have permission to do this.");

        // 缺 key：英文回退错误码默认文案，key 仍保留（接口层再按 Locale 查一次）
        BizException missing = new BizException(CommonError.COMMON_CONFLICT, MessageText.of("no.such.key", 1));
        assertThat(missing.getMessage()).isEqualTo(CommonError.COMMON_CONFLICT.defaultMessage());
        assertThat(missing.messageArgs()).containsExactly("1");
    }

    @Test
    void withDetailsKeepsCodeKeyArgsAndMessage() {
        BizException e = new BizException(
                CommonError.COMMON_INVALID_ARGUMENT,
                MessageText.variant(CommonError.COMMON_INVALID_ARGUMENT, "malformed"),
                Map.of("a", 1));
        BizException copy = e.withDetails(Map.of("b", 2));
        assertThat(copy.code()).isEqualTo(e.code());
        assertThat(copy.category()).isEqualTo(e.category());
        assertThat(copy.getMessage()).isEqualTo(e.getMessage());
        assertThat(copy.messageKey()).isEqualTo(e.messageKey());
        assertThat(copy.errorCode()).isEqualTo(e.errorCode());
        assertThat(copy.details()).containsOnlyKeys("b");
    }
}
