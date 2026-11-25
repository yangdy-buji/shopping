package com.yuanyuan.chat.domain;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

class ChatHandoffKeywordsTest {

    @ParameterizedTest
    @CsvSource(
            delimiter = '|',
            value = {
                "Can I talk to a real person?|BUYER_REQUEST",
                "connect me with your sales manager|BUYER_REQUEST",
                "human please|BUYER_REQUEST",
                "转人工|BUYER_REQUEST",
                "我要找真人客服|BUYER_REQUEST",
                "I want a refund|COMMERCIAL_TERMS",
                "Please send the contract and proforma|COMMERCIAL_TERMS",
                "定金多少，合同怎么签|COMMERCIAL_TERMS",
                "I will call my lawyer|KEYWORD",
                "你们是骗子，我要投诉|KEYWORD"
            })
    void found(String text, String reason) {
        assertThat(ChatHandoffKeywords.reason(text).orElseThrow().name()).isEqualTo(reason);
    }

    @ParameterizedTest
    @ValueSource(
            strings = {
                "We talk about pins for our person-centred charity",
                "Can you make human-shaped plush toys?",
                "What is the MOQ?",
                "请问可以定制人物造型吗",
                "Do you have sales items for events?"
            })
    void notFound(String text) {
        assertThat(ChatHandoffKeywords.reason(text)).isEmpty();
    }

    @ParameterizedTest
    @CsvSource({
        "That doesn’t help,true",
        "I still don't understand,true",
        "答非所问,true",
        "没解决我的问题,true",
        "Thanks that helps,false",
        "我想要500个,false"
    })
    void unresolved(String text, boolean expected) {
        assertThat(ChatHandoffKeywords.unresolved(text)).isEqualTo(expected);
    }
}
