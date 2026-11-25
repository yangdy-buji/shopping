package com.yuanyuan.chat.domain;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

class ChatLanguagesTest {

    @ParameterizedTest
    @CsvSource({
        "hello there,en",
        "你好,zh",
        "VS-GC-101 这款可以定制吗,zh",
        "I want 500 of the 珐琅 pins for our shop in Chicago next spring please,en",
        "カスタマイズできますか,ja",
        "맞춤 제작 가능한가요,ko",
        "Можно сделать логотип,ru",
        "هل يمكن التخصيص,ar",
        "¿Pueden personalizar esto?,en",
        "500,xx",
        "👍,xx"
    })
    void detects(String text, String code) {
        assertThat(ChatLanguages.detect(text, "xx")).isEqualTo(code);
    }

    @Test
    void englishIsToldFromOtherLatinLanguages() {
        assertThat(ChatLanguages.looksEnglish("We can print your logo on the tote bag."))
                .isTrue();
        assertThat(ChatLanguages.looksEnglish("Yes.")).isTrue();
        assertThat(ChatLanguages.looksEnglish("Podemos imprimir su logo en la bolsa de tela para usted."))
                .isFalse();
        assertThat(ChatLanguages.looksEnglish("Nous pouvons imprimer votre logo sur le sac."))
                .isFalse();
        assertThat(ChatLanguages.looksEnglish("Wir können Ihr Logo auf die Tasche drucken und für Sie anpassen."))
                .isFalse();
        assertThat(ChatLanguages.looksEnglish("Hola, gracias.")).isFalse();
        assertThat(ChatLanguages.looksEnglish("你好")).isFalse();
    }

    @Test
    void codesAndNames() {
        assertThat(ChatLanguages.primary("zh-CN", "en")).isEqualTo("zh");
        assertThat(ChatLanguages.primary(" PT_br ", "en")).isEqualTo("pt");
        assertThat(ChatLanguages.primary("Spanish language", "en")).isEqualTo("en");
        assertThat(ChatLanguages.primary(null, "en")).isEqualTo("en");
        assertThat(ChatLanguages.name("es")).isEqualTo("Spanish");
        assertThat(ChatLanguages.name("zh")).isEqualTo("Simplified Chinese");
    }
}
