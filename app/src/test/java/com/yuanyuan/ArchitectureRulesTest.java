package com.yuanyuan;

import static org.assertj.core.api.Assertions.assertThat;

import com.tngtech.archunit.core.domain.JavaClasses;
import com.tngtech.archunit.core.importer.ClassFileImporter;
import com.tngtech.archunit.core.importer.ImportOption;
import com.tngtech.archunit.lang.ArchRule;
import java.util.List;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;

class ArchitectureRulesTest {

    @Test
    void productionCodeFollowsRules() {
        JavaClasses classes = new ClassFileImporter()
                .withImportOption(ImportOption.Predefined.DO_NOT_INCLUDE_TESTS)
                .importPackages("com.yuanyuan");
        for (ArchRule rule : ArchitectureRules.forRoot("com.yuanyuan")) {
            rule.allowEmptyShould(true).check(classes);
        }
    }

    @Test
    void rulesCatchViolationsInFixture() {
        JavaClasses fixture = new ClassFileImporter().importPackages("fixture.arch");
        List<String> violated = ArchitectureRules.forRoot("fixture.arch").stream()
                .filter(rule -> rule.allowEmptyShould(true).evaluate(fixture).hasViolation())
                .map(ArchRule::getDescription)
                .collect(Collectors.toList());
        assertThat(violated)
                .anyMatch(d -> d.startsWith("web 模块不得直接访问"))
                .anyMatch(d -> d.startsWith("channel 模块只被"))
                .anyMatch(d -> d.startsWith("channel-payment 只被 payment"))
                .anyMatch(d -> d.startsWith("payment 不得调用 trade"))
                .anyMatch(d -> d.startsWith("金额用 Money"))
                .anyMatch(d -> d.startsWith("channel-tax 只被 trade"))
                .anyMatch(d -> d.startsWith("事件只能由所属的发布模块构造"))
                .anyMatch(d -> d.startsWith("事件契约库只依赖"))
                .anyMatch(d -> d.startsWith("Stripe SDK 只在 channel-payment"))
                .anyMatch(d -> d.startsWith("JavaMail 与 Spring 邮件类不在平台"))
                .anyMatch(d -> d.startsWith("只有报表模块的只读包能创建数据源"))
                .anyMatch(d -> d.startsWith("报表只读数据源与跨模块只读查询只被 report 模块使用"))
                .anyMatch(d -> d.startsWith("扩展点接口必须用 @ExtensionPointSpec"))
                .anyMatch(d -> d.startsWith("扩展实现必须用 @Extension"))
                .anyMatch(d -> d.startsWith("扩展实现只能放在扩展点所属的模块"))
                .anyMatch(d -> d.startsWith("domain 不得依赖 application / infrastructure"))
                .anyMatch(d -> d.startsWith("api 不得依赖 application / infrastructure"));
    }

    /** 平台 SPI 计划 M1：JavaMail / Spring 邮件类与 SMTP 实现类不在平台（夹具 {@code fixture.arch.channel.messaging.SmtpMailClient} 两条都违规）。 */
    @Test
    void smtpClientIsNotOnThePlatform() {
        JavaClasses fixture = new ClassFileImporter().importPackages("fixture.arch");
        List<ArchRule> rules = ArchitectureRules.forRoot("fixture.arch");
        ArchRule mail = rules.stream()
                .filter(r -> r.getDescription().startsWith("JavaMail 与 Spring 邮件类不在平台"))
                .findFirst()
                .orElseThrow();
        assertThat(mail.evaluate(fixture).hasViolation()).isTrue();
        assertThat(mail.evaluate(fixture).getFailureReport().toString())
                .contains("SmtpMailClient")
                .contains("org.springframework.mail.MailException");
        ArchRule impl = rules.stream()
                .filter(r -> r.getDescription().startsWith("SMTP 的渠道实现类不在平台"))
                .findFirst()
                .orElseThrow();
        assertThat(impl.evaluate(fixture).getFailureReport().toString()).contains("SmtpMailClient");
    }

    /** 平台 SPI 计划 N1：Claude SDK 不在平台、AI 契约只经 agent 调用（夹具 {@code fixture.arch.notification.DirectAiCaller} 两条都违规）。 */
    @Test
    void claudeSdkAndDirectAiCallsAreNotOnThePlatform() {
        JavaClasses fixture = new ClassFileImporter().importPackages("fixture.arch");
        List<ArchRule> rules = ArchitectureRules.forRoot("fixture.arch");
        ArchRule sdk = rules.stream()
                .filter(r -> r.getDescription().startsWith("Claude SDK 不在平台"))
                .findFirst()
                .orElseThrow();
        assertThat(sdk.evaluate(fixture).getFailureReport().toString())
                .contains("DirectAiCaller")
                .contains("com.anthropic.fixture.SdkClientStandIn");
        ArchRule direct = rules.stream()
                .filter(r -> r.getDescription().startsWith("AI 模型只经 agent 模块调用"))
                .findFirst()
                .orElseThrow();
        assertThat(direct.evaluate(fixture).getFailureReport().toString())
                .contains("DirectAiCaller")
                .contains("com.yuanyuan.spi.ai.AiModelProvider");
    }

    /**
     * 变更 b2b-#40、ao-#1：RPC 契约与 Pandora 只在 channel-messaging（xs）与 channel-ai（Octopus）。夹具 {@code DirectXsMailer}、
     * {@code DirectOctopusCaller} 违规，两个渠道里的不违规；两份契约不串用。
     */
    @Test
    void rpcContractsAndPandoraAreOnlyUsedInTheirChannels() {
        JavaClasses fixture = new ClassFileImporter().importPackages("fixture.arch");
        List<ArchRule> rules = ArchitectureRules.forRoot("fixture.arch");
        ArchRule rule = rules.stream()
                .filter(r -> r.getDescription().startsWith("RPC 契约与 Pandora 只在 channel-messaging"))
                .findFirst()
                .orElseThrow();
        String report = rule.evaluate(fixture).getFailureReport().toString();
        assertThat(report)
                .contains("DirectXsMailer")
                .contains("com.yuanyuan.xs.notification.EmailNotificationPort")
                .contains("DirectOctopusCaller")
                .contains("com.yuanyuan.mw.llm.completion.CompletionPort")
                .doesNotContain("XsMailClientOk")
                .doesNotContain("<fixture.arch.channel.ai.OctopusClientOk.");
        ArchRule octopusOnlyInAi = rules.stream()
                .filter(r -> r.getDescription().startsWith("Octopus 的契约只在 channel-ai"))
                .findFirst()
                .orElseThrow();
        assertThat(octopusOnlyInAi.evaluate(fixture).hasViolation()).isFalse();
        ArchRule aiOnlyFromAgent = rules.stream()
                .filter(r -> r.getDescription().startsWith("channel-ai 只被"))
                .findFirst()
                .orElseThrow();
        assertThat(aiOnlyFromAgent.evaluate(fixture).getFailureReport().toString())
                .contains("DirectOctopusCaller")
                .contains("fixture.arch.channel.ai.OctopusClientOk");
    }

    /** 平台 SPI 计划 K2：分析契约只经 analytics 模块调用（夹具 {@code fixture.arch.notification.DirectAnalyticsCaller} 违规）。 */
    @Test
    void analyticsSinkIsOnlyCalledFromTheAnalyticsModule() {
        JavaClasses fixture = new ClassFileImporter().importPackages("fixture.arch");
        ArchRule rule = ArchitectureRules.forRoot("fixture.arch").stream()
                .filter(r -> r.getDescription().startsWith("分析服务只经 analytics 模块调用"))
                .findFirst()
                .orElseThrow();
        assertThat(rule.evaluate(fixture).getFailureReport().toString())
                .contains("DirectAnalyticsCaller")
                .contains("com.yuanyuan.spi.analytics.AnalyticsSinkProvider");
    }

    /** 平台 SPI 计划 M4：Stripe Tax 适配器不在平台（夹具 {@code fixture.arch.channel.tax.StripeTaxClient} 违规）。 */
    @Test
    void stripeTaxAdapterIsNotOnThePlatform() {
        JavaClasses fixture = new ClassFileImporter().importPackages("fixture.arch");
        ArchRule rule = ArchitectureRules.forRoot("fixture.arch").stream()
                .filter(r -> r.getDescription().startsWith("Stripe Tax 的渠道实现类不在平台"))
                .findFirst()
                .orElseThrow();
        assertThat(rule.evaluate(fixture).getFailureReport().toString()).contains("StripeTaxClient");
    }

    /** 平台 SPI 计划 M3：EasyPost 适配器不在平台（夹具 {@code fixture.arch.channel.logistics.EasyPostLogisticsProvider} 违规）。 */
    @Test
    void easyPostAdapterIsNotOnThePlatform() {
        JavaClasses fixture = new ClassFileImporter().importPackages("fixture.arch");
        ArchRule rule = ArchitectureRules.forRoot("fixture.arch").stream()
                .filter(r -> r.getDescription().startsWith("EasyPost 的渠道实现类不在平台"))
                .findFirst()
                .orElseThrow();
        String report = rule.evaluate(fixture).getFailureReport().toString();
        assertThat(report).contains("EasyPostLogisticsProvider").doesNotContain("ShippingAdapterOk");
    }

    /** 平台 SPI 计划 M2：客服工具的桩实现不在平台（夹具 {@code fixture.arch.channel.open.infrastructure.StubSupportProvider} 违规）。 */
    @Test
    void supportToolStubIsNotOnThePlatform() {
        JavaClasses fixture = new ClassFileImporter().importPackages("fixture.arch");
        ArchRule rule = ArchitectureRules.forRoot("fixture.arch").stream()
                .filter(r -> r.getDescription().startsWith("客服工具的桩实现不在平台"))
                .findFirst()
                .orElseThrow();
        assertThat(rule.evaluate(fixture).getFailureReport().toString()).contains("StubSupportProvider");
    }

    /**
     * 平台 SPI 计划 MC：旧实现删除后 Stripe SDK 与 Stripe / PayPal 渠道实现类都不在平台，原 {@code infrastructure.legacy} 豁免不再有
     * （夹具 {@code fixture.arch.channel.payment.infrastructure.StripePaymentProvider} 两条都违规）。
     */
    @Test
    void stripeSdkAndPaymentChannelImplementationsAreNotOnThePlatform() {
        JavaClasses fixture = new ClassFileImporter().importPackages("fixture.arch");
        List<ArchRule> rules = ArchitectureRules.forRoot("fixture.arch");
        ArchRule sdk = rules.stream()
                .filter(r -> r.getDescription().startsWith("Stripe SDK 只在 channel-payment 经运行时调用的接入包"))
                .findFirst()
                .orElseThrow();
        assertThat(sdk.evaluate(fixture).getFailureReport().toString())
                .contains("fixture.arch.payment.StripeLeak")
                .contains("fixture.arch.channel.payment.application.StripeLeak")
                .contains("fixture.arch.channel.payment.infrastructure.StripePaymentProvider")
                .contains("com.stripe.fixture.SdkClientStandIn");
        ArchRule impl = rules.stream()
                .filter(r -> r.getDescription().startsWith("Stripe / PayPal 的渠道实现类不在平台"))
                .findFirst()
                .orElseThrow();
        assertThat(impl.evaluate(fixture).getFailureReport().toString())
                .contains("fixture.arch.channel.payment.application.PayPalPaymentProvider")
                .contains("fixture.arch.channel.payment.infrastructure.StripePaymentProvider");
    }

    @Test
    void platformMustNotReferencePackageClasses() {
        JavaClasses fixture = new ClassFileImporter().importPackages("fixture.arch");
        ArchRule rule = ArchitectureRules.forRoot("fixture.arch").stream()
                .filter(r -> r.getDescription().startsWith("平台模块不得引用任何包里的类"))
                .findFirst()
                .orElseThrow();
        String report = rule.evaluate(fixture).getFailureReport().toString();
        assertThat(rule.evaluate(fixture).hasViolation()).isTrue();
        assertThat(report).contains("PluginLeak").contains("DemoProvider").doesNotContain("Class <fixture.arch.plugin");
    }

    @Test
    void readOnlyDataSourceRuleFlagsOnlyOtherModules() {
        JavaClasses fixture = new ClassFileImporter().importPackages("fixture.arch");
        ArchRule rule = ArchitectureRules.forRoot("fixture.arch").stream()
                .filter(r -> r.getDescription().startsWith("只有报表模块的只读包能创建数据源"))
                .findFirst()
                .orElseThrow();
        String report = rule.evaluate(fixture).getFailureReport().toString();
        assertThat(report).contains("SneakyReportReader").doesNotContain("readonly.ReadOnlyDb.<init>");
    }

    @Test
    void eventOwnershipRuleFlagsOnlyForeignCreators() {
        JavaClasses fixture = new ClassFileImporter().importPackages("fixture.arch");
        ArchRule rule = ArchitectureRules.forRoot("fixture.arch").stream()
                .filter(r -> r.getDescription().startsWith("事件只能由所属的发布模块构造"))
                .findFirst()
                .orElseThrow();
        String report = rule.evaluate(fixture).getFailureReport().toString();
        assertThat(report).contains("OrderPaidMailer").doesNotContain("OrderPaidPublisher");
        assertThat(rule.evaluate(fixture).getFailureReport().getDetails()).hasSize(2);
    }
}
