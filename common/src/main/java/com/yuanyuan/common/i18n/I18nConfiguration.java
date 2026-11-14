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
 *       不支持的语言或没有请求头时为第一个（en-US）；/api/admin/** 改用 {@code shop.i18n.admin-locales}（默认 en-US、zh-CN）</li>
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
        LocaleResolver localeResolver(
                @Value("${shop.i18n.supported-locales:en-US}") List<String> supported,
                @Value("${shop.i18n.admin-locales:en-US,zh-CN}") List<String> admin) {
            return new AdminAwareLocaleResolver(acceptHeaderResolver(supported), acceptHeaderResolver(admin));
        }
    }

    /**
     * 管理后台接口（/api/admin/**）另有支持列表（默认 en-US、zh-CN）：后台员工界面是中文，错误提示按 Accept-Language 出中文；
     * 买家、开放接口与 webhook 仍只按 shop.i18n.supported-locales（一期只有英文），买家浏览器发中文也不会拿到中文（变更 iteration-5 #770）。
     */
    static final class AdminAwareLocaleResolver implements LocaleResolver {
        static final String ADMIN_PREFIX = "/api/admin/";

        private final LocaleResolver site;
        private final LocaleResolver admin;

        AdminAwareLocaleResolver(LocaleResolver site, LocaleResolver admin) {
            this.site = site;
            this.admin = admin;
        }

        @Override
        public Locale resolveLocale(jakarta.servlet.http.HttpServletRequest request) {
            String uri = request.getRequestURI();
            String path = uri == null
                    ? ""
                    : uri.substring(
                            request.getContextPath() == null
                                    ? 0
                                    : request.getContextPath().length());
            return (path.startsWith(ADMIN_PREFIX) ? admin : site).resolveLocale(request);
        }

        @Override
        public void setLocale(
                jakarta.servlet.http.HttpServletRequest request,
                jakarta.servlet.http.HttpServletResponse response,
                Locale locale) {
            throw new UnsupportedOperationException("Locale follows the Accept-Language header");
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
