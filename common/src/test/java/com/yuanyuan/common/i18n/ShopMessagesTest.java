package com.yuanyuan.common.i18n;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.yuanyuan.common.BizException;
import com.yuanyuan.common.CommonError;
import com.yuanyuan.common.web.GlobalExceptionHandler;
import java.util.List;
import java.util.Locale;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.i18n.AcceptHeaderLocaleResolver;

/**
 * 提示文案 I18N（设计变更 iteration-4 #230–#232）：Accept-Language → Locale、key 解析与回退链、错误体文案。
 * 测试资源 i18n/messages_fr.properties 证明加一个语言文件即生效。
 */
class ShopMessagesTest {

    final I18nConfiguration config = new I18nConfiguration();
    final ShopMessages messages = new ShopMessages(config.messageSource());
    MockMvc mvc;

    @RestController
    static class Controllers {
        @GetMapping("/t/by-code")
        String byCode() {
            throw new BizException(CommonError.COMMON_NOT_FOUND);
        }

        @GetMapping("/t/custom")
        String custom() {
            throw new BizException(CommonError.COMMON_NOT_FOUND, "Order 12 was not found.");
        }

        @GetMapping("/t/keyed")
        String keyed() {
            throw new BizException(
                    CommonError.COMMON_CONFLICT, MessageText.of("price.warning.OUT_OF_STOCK.limited", 7));
        }

        @GetMapping("/t/missing-key")
        String missingKey() {
            throw new BizException(CommonError.COMMON_CONFLICT, MessageText.of("no.such.key"));
        }

        @GetMapping("/t/legacy")
        String legacy() {
            throw new BizException("LEGACY_CODE", "Legacy text.");
        }
    }

    @BeforeEach
    void setUp() {
        mvc = MockMvcBuilders.standaloneSetup(new Controllers())
                .setControllerAdvice(new GlobalExceptionHandler(messages))
                .setLocaleResolver(I18nConfiguration.acceptHeaderResolver(List.of("en-US", "fr")))
                .build();
    }

    @Test
    void localeResolverFallsBackToFirstSupportedLocale() {
        AcceptHeaderLocaleResolver onlyEnglish = I18nConfiguration.acceptHeaderResolver(List.of("en-US"));
        assertThat(onlyEnglish.resolveLocale(request("zh-CN,zh;q=0.9"))).isEqualTo(Locale.US);
        assertThat(onlyEnglish.resolveLocale(request(null))).isEqualTo(Locale.US);
        assertThat(onlyEnglish.resolveLocale(request("en-US"))).isEqualTo(Locale.US);
        AcceptHeaderLocaleResolver withFrench = I18nConfiguration.acceptHeaderResolver(List.of("en-US", "fr"));
        assertThat(withFrench.resolveLocale(request("fr-FR,fr;q=0.9"))).isEqualTo(Locale.FRENCH);
        assertThat(I18nConfiguration.acceptHeaderResolver(List.of(" ")).resolveLocale(request("de")))
                .isEqualTo(Locale.US);
    }

    @Test
    void resolvesByLocaleAndFallsBackToEnglishBaseFile() {
        assertThat(messages.find("COMMON_NOT_FOUND", List.of(), Locale.FRENCH))
                .isEqualTo("La ressource demandée est introuvable.");
        // fr 文件里没有的 key 回退英文基础文件（不回退系统 Locale）
        assertThat(messages.find("COMMON_FORBIDDEN", List.of(), Locale.FRENCH))
                .isEqualTo("You don't have permission to do this.");
        // 中文只有错误码文案（管理后台用，变更 iteration-5 #770）；买家侧的价格提示等 key 没有中文，回退英文
        assertThat(messages.find("COMMON_FORBIDDEN", List.of(), Locale.CHINA)).isEqualTo("没有权限执行此操作。");
        assertThat(messages.find("price.warning.OUT_OF_STOCK.limited", List.of("1500"), Locale.CHINA))
                .isEqualTo("Only 1500 left in stock.");
        assertThat(messages.find("price.warning.OUT_OF_STOCK.limited", List.of("1500"), Locale.US))
                .isEqualTo("Only 1500 left in stock.");
        assertThat(messages.find("no.such.key", List.of(), Locale.US)).isNull();
        assertThat(messages.text("no.such.key", List.of(), "Fallback.", Locale.US))
                .isEqualTo("Fallback.");
        assertThat(messages.text("no.such.key", List.of(), null, Locale.US))
                .isEqualTo(CommonError.COMMON_INTERNAL.defaultMessage());
    }

    @Test
    void errorBodyMessageIsUnchangedEnglishByDefault() throws Exception {
        mvc.perform(get("/t/by-code"))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("COMMON_NOT_FOUND"))
                .andExpect(jsonPath("$.message").value(CommonError.COMMON_NOT_FOUND.defaultMessage()));
        mvc.perform(get("/t/by-code").header("Accept-Language", "zh-CN"))
                .andExpect(jsonPath("$.message").value(CommonError.COMMON_NOT_FOUND.defaultMessage()));
        mvc.perform(get("/t/custom").header("Accept-Language", "fr"))
                .andExpect(jsonPath("$.message").value("Order 12 was not found."));
        mvc.perform(get("/t/keyed")).andExpect(jsonPath("$.message").value("Only 7 left in stock."));
        mvc.perform(get("/t/missing-key"))
                .andExpect(jsonPath("$.message").value(CommonError.COMMON_CONFLICT.defaultMessage()));
        mvc.perform(get("/t/legacy"))
                .andExpect(status().is(422))
                .andExpect(jsonPath("$.message").value("Legacy text."));
        mvc.perform(put("/t/by-code"))
                .andExpect(status().isMethodNotAllowed())
                .andExpect(jsonPath("$.message").value("Method not allowed."));
    }

    @Test
    void errorBodyFollowsAcceptLanguageWhenLanguageIsSupported() throws Exception {
        mvc.perform(get("/t/by-code").header("Accept-Language", "fr-FR,fr;q=0.9"))
                .andExpect(jsonPath("$.code").value("COMMON_NOT_FOUND"))
                .andExpect(jsonPath("$.message").value("La ressource demandée est introuvable."));
        mvc.perform(get("/t/keyed").header("Accept-Language", "fr"))
                .andExpect(jsonPath("$.message").value("Plus que 7 en stock."));
        // 自定义英文文案（未迁移的 265 处）不被替换
        mvc.perform(get("/t/custom").header("Accept-Language", "fr"))
                .andExpect(jsonPath("$.message").value("Order 12 was not found."));
    }

    private static MockHttpServletRequest request(String acceptLanguage) {
        MockHttpServletRequest r = new MockHttpServletRequest();
        if (acceptLanguage != null) {
            r.addHeader("Accept-Language", acceptLanguage);
        }
        return r;
    }
}
