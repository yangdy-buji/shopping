package com.yuanyuan;

import static org.assertj.core.api.Assertions.assertThat;

import com.yuanyuan.common.i18n.DefaultMessages;
import jakarta.validation.ConstraintViolation;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.boot.validation.MessageInterpolatorFactory;
import org.springframework.context.i18n.LocaleContextHolder;
import org.springframework.context.support.ResourceBundleMessageSource;
import org.springframework.context.support.StaticMessageSource;
import org.springframework.validation.beanvalidation.LocalValidatorFactoryBean;

/**
 * Bean Validation 字段消息纳入同一 MessageSource（提示文案 I18N 第二阶段 Y 组，设计变更 iteration-4 #275）。
 *
 * <p>Spring Boot 的 ValidationAutoConfiguration 用 {@code MessageInterpolatorFactory(messageSource)} 构造校验器：注解默认模板
 * {@code {jakarta.validation.constraints.NotBlank.message}} 先从应用的 messageSource（{@code i18n/messages*.properties}）取，
 * Locale 为 LocaleContextHolder（DispatcherServlet 经 localeResolver 按 Accept-Language 解析）；取不到才回落到 Hibernate Validator
 * 自带的 ValidationMessages。这里用同样的组装验证：英文与 HV 逐字一致；加语言文件后按 Locale 切换。
 */
class ValidationMessageI18nTest {

    record Form(
            @NotBlank String name,
            @NotEmpty List<String> items,
            @NotNull Integer score) {}

    @AfterEach
    void reset() {
        LocaleContextHolder.resetLocaleContext();
    }

    @Test
    void englishFieldMessagesComeFromTheResourceFileAndMatchHibernateValidator() {
        // 资源里有 key（守护：注解用到的约束都在 messages.properties 覆盖）
        assertThat(DefaultMessages.find("jakarta.validation.constraints.NotBlank.message", List.of()))
                .hasValue("must not be blank");
        LocaleContextHolder.setLocale(Locale.US);
        assertThat(messages(validator(base())))
                .containsExactly(
                        Map.entry("items", "must not be empty"),
                        Map.entry("name", "must not be blank"),
                        Map.entry("score", "must not be null"));
    }

    @Test
    void anotherLocaleOnlyNeedsAnotherResourceFile() {
        // 模拟 messages_fr.properties：基础文件作父级，法语只覆盖一条，其余回退英文
        StaticMessageSource fr = new StaticMessageSource();
        fr.setAlwaysUseMessageFormat(true);
        fr.addMessage("jakarta.validation.constraints.NotBlank.message", Locale.FRENCH, "ne doit pas être vide");
        fr.setParentMessageSource(base());
        LocaleContextHolder.setLocale(Locale.FRENCH);
        Map<String, String> m = messages(validator(fr));
        assertThat(m.get("name")).isEqualTo("ne doit pas être vide");
        assertThat(m.get("score")).isEqualTo("must not be null");
    }

    private static ResourceBundleMessageSource base() {
        // 与 common I18nConfiguration.messageSource 相同的设置
        ResourceBundleMessageSource source = new ResourceBundleMessageSource();
        source.setBasename(DefaultMessages.BASENAME);
        source.setDefaultEncoding(StandardCharsets.UTF_8.name());
        source.setFallbackToSystemLocale(false);
        source.setAlwaysUseMessageFormat(true);
        source.setUseCodeAsDefaultMessage(false);
        return source;
    }

    private static LocalValidatorFactoryBean validator(org.springframework.context.MessageSource source) {
        LocalValidatorFactoryBean v = new LocalValidatorFactoryBean();
        v.setMessageInterpolator(new MessageInterpolatorFactory(source).getObject());
        v.afterPropertiesSet();
        return v;
    }

    private static Map<String, String> messages(LocalValidatorFactoryBean v) {
        Set<ConstraintViolation<Form>> violations = v.validate(new Form(" ", List.of(), null));
        Map<String, String> out = new TreeMap<>();
        violations.forEach(c -> out.put(c.getPropertyPath().toString(), c.getMessage()));
        return out;
    }
}
