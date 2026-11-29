package com.yuanyuan.common.i18n;

import static org.assertj.core.api.Assertions.assertThat;

import java.text.MessageFormat;
import java.util.List;
import java.util.Locale;
import java.util.ResourceBundle;
import org.junit.jupiter.api.Test;

/** 买家直接看到的售后错误提示是整句、可操作的文案，不是占位短语（staging 走查 B15-1）。 */
class AftersaleBuyerMessagesTest {

    @Test
    void englishTextsAreFullSentences() {
        assertThat(DefaultMessages.find("AFTERSALE_NOT_ELIGIBLE.notShipped", List.of()))
                .contains("This item hasn't shipped yet. You can report a missing package after it ships.");
        assertThat(DefaultMessages.find("AFTERSALE_QUANTITY_EXCEEDED.noItems", List.of()))
                .contains("Please select at least one item.");
    }

    @Test
    void chineseTextsAreFullSentences() {
        ResourceBundle zh = ResourceBundle.getBundle(DefaultMessages.BASENAME, Locale.SIMPLIFIED_CHINESE);
        assertThat(new MessageFormat(zh.getString("AFTERSALE_NOT_ELIGIBLE.notShipped"), Locale.SIMPLIFIED_CHINESE)
                        .format(new Object[0]))
                .isEqualTo("该商品还没有发货，发货后才能申报未收到货。");
        assertThat(zh.getString("AFTERSALE_QUANTITY_EXCEEDED.noItems")).isEqualTo("请至少选择一件商品。");
    }
}
