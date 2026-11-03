package com.yuanyuan.common.i18n;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Locale;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication;
import org.springframework.context.MessageSource;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.support.ResourceBundleMessageSource;
import org.springframework.web.servlet.DispatcherServlet;
import org.springframework.web.servlet.LocaleResolver;
import org.springframework.web.servlet.i18n.AcceptHeaderLocaleResolver;

/**
 * 提示文案 I18N 装配（设计变更 iteration-4 #230–#239）：
 * <ul>
 *   <li>{@code messageSource}：资源 {@link DefaultMessages#BASENAME}（UTF-8；不回退到系统 Locale，缺 key 回退英文基础文件；
 *       一律按 MessageFormat 处理，撇号写 {@code ''}，与 {@link DefaultMessages} 一致）</li>
 *   <li>{@code localeResolver}：按 Accept-Language 在 {@code shop.i18n.supported-locales}（默认只有 en-US）中选，
 *       不支持的语言或没有请求头时为第一个（en-US）</li>
 * </ul>
 * 加语言：加 {@code i18n/messages_{locale}.properties} 并把 Locale 加进 shop.i18n.supported-locales。
 */
@AutoConfiguration(
        beforeName = {
            "org.springframework.boot.autoconfigure.context.MessageSourceAutoConfiguration",
            "org.springframework.boot.webmvc.autoconfigure.WebMvcAutoConfiguration"
        })
public class I18nConfiguration {

    @Bean(name = "messageSource")
    MessageSource messageSource() {
        ResourceBundleMessageSource source = new ResourceBundleMessageSource();
        source.setBasename(DefaultMessages.BASENAME);
        source.setDefaultEncoding(StandardCharsets.UTF_8.name());
        source.setFallbackToSystemLocale(false);
        source.setAlwaysUseMessageFormat(true);
        source.setUseCodeAsDefaultMessage(false);
        return source;
    }

    @Bean
    ShopMessages shopMessages(MessageSource messageSource) {
        return new ShopMessages(messageSource);
    }

    @Configuration(proxyBeanMethods = false)
    @ConditionalOnWebApplication(type = ConditionalOnWebApplication.Type.SERVLET)
    @ConditionalOnClass(LocaleResolver.class)
    static class WebLocaleConfiguration {

        @Bean(name = DispatcherServlet.LOCALE_RESOLVER_BEAN_NAME)
        LocaleResolver localeResolver(@Value("${shop.i18n.supported-locales:en-US}") List<String> supported) {
            return acceptHeaderResolver(supported);
        }
    }

    /** 支持列表中的第一个为默认 Locale。 */
    static AcceptHeaderLocaleResolver acceptHeaderResolver(List<String> supported) {
        List<Locale> locales = supported.stream()
                .map(String::trim)
                .filter(s -> !s.isEmpty())
                .map(Locale::forLanguageTag)
                .toList();
        if (locales.isEmpty()) {
            locales = List.of(Locale.US);
        }
        AcceptHeaderLocaleResolver resolver = new AcceptHeaderLocaleResolver();
        resolver.setSupportedLocales(locales);
        resolver.setDefaultLocale(locales.getFirst());
        return resolver;
    }
}
