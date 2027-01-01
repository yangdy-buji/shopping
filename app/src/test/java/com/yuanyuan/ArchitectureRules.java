package com.yuanyuan;

import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.classes;
import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.fields;
import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noClasses;

import com.tngtech.archunit.core.domain.AccessTarget;
import com.tngtech.archunit.core.domain.JavaAccess;
import com.tngtech.archunit.core.domain.JavaClass;
import com.tngtech.archunit.core.domain.JavaModifier;
import com.tngtech.archunit.lang.ArchCondition;
import com.tngtech.archunit.lang.ArchRule;
import com.tngtech.archunit.lang.ConditionEvents;
import com.tngtech.archunit.lang.SimpleConditionEvent;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Stream;

/**
 * ArchUnit 补充规则（工程与交付规范 §2；总纲 §3“明确禁止”）。规则按根包参数化，便于用 fixture 做反例测试。
 */
final class ArchitectureRules {

    private static final String EXTENSION_POINT = "com.yuanyuan.spi.ext.ExtensionPoint";
    private static final String EXTENSION_POINT_SPEC = "com.yuanyuan.spi.ext.ExtensionPointSpec";
    private static final String EXTENSION = "com.yuanyuan.spi.ext.Extension";

    private ArchitectureRules() {}

    static List<ArchRule> forRoot(String root) {
        String web = root + ".web..";
        String channel = root + ".channel..";
        return List.of(
                noClasses()
                        .that()
                        .resideInAPackage(web)
                        .should()
                        .dependOnClassesThat()
                        .resideInAnyPackage(
                                root + ".*.domain..", root + ".*.infrastructure..",
                                root + ".channel.*.domain..", root + ".channel.*.infrastructure..")
                        .as("web 模块不得直接访问任何模块的 domain 与 infrastructure"),
                noClasses()
                        .that()
                        .resideInAnyPackage(
                                root + ".web.buyer..",
                                root + ".web.admin..",
                                root + ".web.seller..",
                                root + ".web.open..",
                                root + ".web.b2b..")
                        .should()
                        .dependOnClassesThat()
                        .resideInAPackage(channel)
                        .as("channel 模块只被领域模块与 web-hook 调用"),
                noClasses()
                        .that()
                        .resideOutsideOfPackage(web)
                        .and()
                        .resideInAPackage(root + "..")
                        .should()
                        .dependOnClassesThat()
                        .resideInAPackage(web)
                        .as("任何领域模块不得调用接口模块"),
                channelOnlyFrom(root, "payment", "payment"),
                channelOnlyFrom(root, "logistics", "fulfillment", "user"),
                channelOnlyFrom(root, "tax", "trade", "invoice"), // 中国站 cn-#39：invoice 只用 InvoiceChannelApi（下面另有规则）
                channelOnlyFrom(root, "messaging", "notification", "report"),
                channelOnlyFrom(root, "open", "cs", "user", "b2b"),
                // 变更 ao-#1：AI 模型经 Octopus 的出口只给 agent 的 AI 网关，其他模块用 agent.api.AiCompletionApi
                channelOnlyFrom(root, "ai", "agent"),
                noClasses()
                        .that()
                        .resideInAPackage(root + ".config..")
                        .should()
                        .dependOnClassesThat()
                        .resideInAnyPackage(otherModulePackages(root, "config"))
                        .allowEmptyShould(true)
                        .as("platform-config 是最底层模块，不依赖其他模块"),
                classes()
                        .that()
                        .resideInAPackage(root + ".events..")
                        .should()
                        .onlyDependOnClassesThat()
                        .resideInAnyPackage("java..", root + ".common..", root + ".events..")
                        .allowEmptyShould(true)
                        .as("事件契约库只依赖 JDK 与 shop-common-core，不依赖任何模块"),
                classes()
                        .that()
                        .resideInAPackage(root + ".events.*..")
                        .should(beCreatedOnlyByPublisher(root))
                        .allowEmptyShould(true)
                        .as("事件只能由所属的发布模块构造（events.{模块} ← com.yuanyuan.{模块}）"),
                noClasses()
                        .that()
                        .resideInAPackage(root + "..")
                        .should()
                        .dependOnClassesThat()
                        .resideInAPackage("com.stripe..")
                        .as("Stripe SDK 只在 channel-payment 经运行时调用的接入包 plugins/shop-plugin-payment-stripe 里使用，平台类一律不引用"
                                + "（平台 SPI 计划 MC：旧实现 channel-payment-legacy 已删除）"),
                classes()
                        .that()
                        .resideInAPackage(root + ".channel.payment..")
                        .should()
                        .haveSimpleNameNotStartingWith("Stripe")
                        .andShould()
                        .haveSimpleNameNotStartingWith("PayPal")
                        .allowEmptyShould(true)
                        .as("Stripe / PayPal 的渠道实现类不在平台（平台 SPI 计划 MC：实现只在接入包 payment-stripe、payment-paypal）"),
                noClasses()
                        .that()
                        .resideInAPackage(root + "..")
                        .should()
                        .dependOnClassesThat()
                        .resideInAnyPackage(
                                "jakarta.mail..", "javax.mail..", "org.eclipse.angus..", "org.springframework.mail..")
                        .as("JavaMail 与 Spring 邮件类不在平台（平台 SPI 计划 M1：SMTP 客户端在接入包 plugins/shop-plugin-messaging-smtp，"
                                + "平台只经运行时调用）"),
                noClasses()
                        .that()
                        .resideInAPackage(root + "..")
                        .should()
                        .dependOnClassesThat()
                        .resideInAPackage("com.anthropic..")
                        .as(
                                "Claude SDK 不在平台（平台 SPI 计划 N1：官方 Java SDK 只在接入包 plugins/shop-plugin-ai-claude 的 lib/，平台只经运行时调用）"),
                noClasses()
                        .that()
                        .resideInAPackage(root + "..")
                        .and()
                        .resideOutsideOfPackages(
                                root + ".channel.messaging..",
                                root + ".channel.ai..",
                                "com.yuanyuan.xs..",
                                "com.yuanyuan.mw..",
                                "com.yuanyuan.pandora..")
                        .should()
                        .dependOnClassesThat()
                        .resideInAnyPackage("com.yuanyuan.xs..", "com.yuanyuan.mw..", "com.yuanyuan.pandora..")
                        .as(
                                "RPC 契约与 Pandora 只在 channel-messaging（xs 邮件，变更 b2b-#40）与 channel-ai（Octopus，变更 ao-#1）使用，其他模块只经它们的 api"),
                noClasses()
                        .that()
                        .resideInAPackage(root + ".channel.messaging..")
                        .should()
                        .dependOnClassesThat()
                        .resideInAPackage("com.yuanyuan.mw.llm..")
                        .as("Octopus 的契约只在 channel-ai（变更 ao-#1）"),
                noClasses()
                        .that()
                        .resideInAPackage(root + ".channel.ai..")
                        .should()
                        .dependOnClassesThat()
                        .resideInAPackage("com.yuanyuan.xs..")
                        .as("xs 的契约只在 channel-messaging（变更 b2b-#40）"),
                noClasses()
                        .that()
                        .resideInAPackage(root + "..")
                        .and()
                        .resideOutsideOfPackages(root + ".agent..", root + ".channel.ai..", "com.yuanyuan.spi..")
                        .should()
                        .dependOnClassesThat()
                        .resideInAPackage("com.yuanyuan.spi.ai..")
                        .as("AI 模型只经 agent 模块调用（平台 SPI 计划 N1：其他模块用 agent.api.AiCompletionApi，预算、个人信息守卫与审计都在网关里；"
                                + "channel-ai 只是网关经 Octopus 的出口，复用契约类型，变更 ao-#1）"),
                noClasses()
                        .that()
                        .resideInAPackage(root + "..")
                        .and()
                        .resideOutsideOfPackages(root + ".analytics..", "com.yuanyuan.spi..")
                        .should()
                        .dependOnClassesThat()
                        .resideInAPackage("com.yuanyuan.spi.analytics..")
                        .as("分析服务只经 analytics 模块调用（平台 SPI 计划 K2：其他模块用 analytics.api.ServerEventApi 写发件箱，"
                                + "白名单、个人信息守卫与同意判定都在 analytics 里）"),
                noClasses()
                        .that()
                        .resideInAPackage(root + "..")
                        .and()
                        .resideOutsideOfPackages(root + ".selection..", "com.yuanyuan.spi..")
                        .should()
                        .dependOnClassesThat()
                        .resideInAPackage("com.yuanyuan.spi.trend..")
                        .as("热度来源只经 selection 模块调用（平台 SPI 计划 X1：其他模块用 selection.api，合规调度、配额与落库都在 selection 里）"),
                noClasses()
                        .that()
                        .resideInAPackage(root + "..")
                        .and()
                        .resideOutsideOfPackages(root + ".growth..", "com.yuanyuan.spi..")
                        .should()
                        .dependOnClassesThat()
                        .resideInAPackage("com.yuanyuan.spi.publish..")
                        .as("社媒发布只经 growth 模块调用（平台 SPI 计划 G3：审核、排期、每日上限、主备路由与回写都在 growth 里）"),
                noClasses()
                        .that()
                        .resideInAPackage(root + "..")
                        .and()
                        .resideOutsideOfPackages(root + ".channel.tax..", "com.yuanyuan.spi..")
                        .should()
                        .dependOnClassesThat()
                        .resideInAPackage("com.yuanyuan.spi.invoice..")
                        .as("电子发票契约只经 channel-tax 调用（中国站 C3-4b，cn-#38：业务模块用 channel.tax.api.InvoiceChannelApi）"),
                noClasses()
                        .that()
                        .resideInAPackage(root + "..")
                        .and()
                        .resideOutsideOfPackages(root + ".channel.logistics..", "com.yuanyuan.spi..")
                        .should()
                        .dependOnClassesThat()
                        .resideInAPackage("com.yuanyuan.spi.instant..")
                        .as(
                                "即时配送契约只经 channel-logistics 调用（中国站，cn-#170：业务模块用 channel.logistics.api.InstantDeliveryApi）"),
                noClasses()
                        .that()
                        .resideInAPackage(root + "..")
                        .and()
                        .resideOutsideOfPackages(root + ".channel.logistics..", root + ".fulfillment..")
                        .should()
                        .dependOnClassesThat()
                        .haveFullyQualifiedName(root + ".channel.logistics.api.InstantDeliveryApi")
                        .as("即时配送渠道只给 fulfillment 用（中国站，cn-#170：叫骑手、取消与骑手状态都经履约的配送单）"),
                noClasses()
                        .that()
                        .resideInAPackage(root + "..")
                        .and()
                        .resideOutsideOfPackages(root + ".channel.tax..", root + ".invoice..")
                        .should()
                        .dependOnClassesThat()
                        .haveFullyQualifiedName(root + ".channel.tax.api.InvoiceChannelApi")
                        .as("开票渠道只给 invoice 模块用（中国站 C3-4c，cn-#39：开票、红冲与查询都经 invoice 的申请与记录）"),
                noClasses()
                        .that()
                        .resideInAPackage(root + "..")
                        .and()
                        .resideOutsideOfPackages(root + ".trade..", root + ".invoice..")
                        .should()
                        .dependOnClassesThat()
                        .haveFullyQualifiedName(root + ".trade.api.InvoiceSourceApi")
                        .as("开票取数只给 invoice 模块用（中国站 C3-4c，cn-#39）"),
                classes()
                        .that()
                        .haveFullyQualifiedName(root + ".growth.infrastructure.PublishQueueWriter")
                        .should()
                        .onlyBeAccessed()
                        .byClassesThat(com.tngtech.archunit.base.DescribedPredicate.describe(
                                "审核服务 PostReviewService 或写入器自身",
                                (JavaClass c) -> c.getName().equals(root + ".growth.application.PostReviewService")
                                        || c.getName().equals(root + ".growth.infrastructure.PublishQueueWriter")))
                        .allowEmptyShould(true)
                        .as("发布队列 grw_publish_task 只能由审核通过写入（平台 SPI 计划 G2：PublishQueueWriter 只给 PostReviewService 用）"),
                classes()
                        .that()
                        .resideInAPackage(root + ".channel.messaging..")
                        .should()
                        .haveSimpleNameNotStartingWith("Smtp")
                        .allowEmptyShould(true)
                        .as("SMTP 的渠道实现类不在平台（平台 SPI 计划 M1：在接入包 plugins/shop-plugin-messaging-smtp）"),
                classes()
                        .that()
                        .resideInAPackage(root + ".channel.tax..")
                        .should()
                        .haveSimpleNameNotStartingWith("Stripe")
                        .allowEmptyShould(true)
                        .as(
                                "Stripe Tax 的渠道实现类不在平台（平台 SPI 计划 M4：REST 客户端在接入包 plugins/shop-plugin-tax-stripe，平台只经运行时调用）"),
                classes()
                        .that()
                        .resideInAPackage(root + "..")
                        .should()
                        .haveSimpleNameNotStartingWith("EasyPost")
                        .allowEmptyShould(true)
                        .as(
                                "EasyPost 的渠道实现类不在平台（平台 SPI 计划 M3：REST 客户端、编解码与验签在接入包 plugins/shop-plugin-logistics-easypost，平台只经运行时调用）"),
                classes()
                        .that()
                        .resideInAPackage(root + ".channel.open..")
                        .should()
                        .haveSimpleNameNotStartingWith("Stub")
                        .allowEmptyShould(true)
                        .as("客服工具的桩实现不在平台（平台 SPI 计划 M2：验签与出站调用在接入包 plugins/shop-plugin-support-stub，平台只经运行时调用）"),
                forbid(root, "payment", "trade"),
                forbid(root, "fulfillment", "aftersale"),
                forbid(root, "promotion", "inventory"),
                forbid(root, "inventory", "trade"),
                noClasses()
                        .that()
                        .resideInAPackage(root + ".pricing.core..")
                        .should()
                        .dependOnClassesThat()
                        .resideInAPackage("org.springframework..")
                        .as("shop-pricing-core 是纯函数库，不依赖 Spring"),
                fields().that()
                        .areDeclaredInClassesThat()
                        .resideInAnyPackage(root + ".*.api..", root + ".*.domain..")
                        .should()
                        .notHaveRawType(double.class)
                        .andShould()
                        .notHaveRawType(Double.class)
                        .andShould()
                        .notHaveRawType(float.class)
                        .andShould()
                        .notHaveRawType(Float.class)
                        .allowEmptyShould(true)
                        .as("金额用 Money、数量用 Quantity，api 与 domain 中禁止 double / float"),
                noClasses()
                        .that()
                        .resideInAPackage(root + "..")
                        .and()
                        .resideOutsideOfPackage(root + ".report.infrastructure.readonly..")
                        .should()
                        .dependOnClassesThat()
                        .resideInAnyPackage("com.zaxxer.hikari..")
                        .orShould()
                        .dependOnClassesThat()
                        .haveFullyQualifiedName("org.springframework.boot.jdbc.DataSourceBuilder")
                        .allowEmptyShould(true)
                        .as("只有报表模块的只读包能创建数据源（用户决定 #4：跨模块只读例外只给 report）"),
                classes()
                        .that()
                        .resideInAPackage(root + ".report.infrastructure.readonly..")
                        .should()
                        .onlyHaveDependentClassesThat()
                        .resideInAPackage(root + ".report..")
                        .allowEmptyShould(true)
                        .as("报表只读数据源与跨模块只读查询只被 report 模块使用"),
                // 模块内分层方向（全局 review 2026-12-19 Q-03）：domain 与 api 不得依赖 application / infrastructure。
                // application → infrastructure（用例直接调 Mapper）与 infrastructure → application（实现 application
                // 里定义的端口）是项目惯例，不限制
                noClasses()
                        .that()
                        .resideInAnyPackage(root + ".*.domain..", root + ".channel.*.domain..")
                        .should()
                        .dependOnClassesThat()
                        .resideInAnyPackage(
                                root + ".*.application..",
                                root + ".*.infrastructure..",
                                root + ".channel.*.application..",
                                root + ".channel.*.infrastructure..")
                        .allowEmptyShould(true)
                        .as("domain 不得依赖 application / infrastructure（领域规则不碰用例编排与持久化）"),
                noClasses()
                        .that()
                        .resideInAnyPackage(root + ".*.api..", root + ".channel.*.api..")
                        .should()
                        .dependOnClassesThat()
                        .resideInAnyPackage(
                                root + ".*.application..",
                                root + ".*.infrastructure..",
                                root + ".channel.*.application..",
                                root + ".channel.*.infrastructure..")
                        .allowEmptyShould(true)
                        .as("api 不得依赖 application / infrastructure（对外契约不泄露实现）"),
                classes()
                        .that()
                        .resideInAPackage(root + "..")
                        .and()
                        .haveSimpleNameEndingWith("Mapper")
                        .should()
                        .resideInAPackage("..infrastructure..")
                        .allowEmptyShould(true)
                        .as("持久化（MyBatis Mapper）只放在模块的 infrastructure 包"),
                noClasses()
                        .that()
                        .resideInAPackage(root + "..")
                        .and()
                        .resideOutsideOfPackages(packageNamespaces(root))
                        .should()
                        .dependOnClassesThat()
                        .resideInAnyPackage(packageNamespaces(root))
                        .allowEmptyShould(true)
                        .as("平台模块不得引用任何包里的类（plugin / scene / testplugin 命名空间；SPI 规范“打包与依赖方向”）"),
                classes()
                        .that()
                        .resideInAPackage(root + "..")
                        .and()
                        .areInterfaces()
                        .and()
                        .resideOutsideOfPackage(root + ".common..")
                        .and()
                        .areAssignableTo(EXTENSION_POINT)
                        .and()
                        .doNotHaveFullyQualifiedName(EXTENSION_POINT)
                        .should()
                        .beAnnotatedWith(EXTENSION_POINT_SPEC)
                        .allowEmptyShould(true)
                        .as("扩展点接口必须用 @ExtensionPointSpec 声明策略与降级"),
                classes()
                        .that()
                        .resideInAPackage(root + "..")
                        .and()
                        .areNotInterfaces()
                        .and()
                        .resideOutsideOfPackage(root + ".common..")
                        .and()
                        .areAssignableTo(EXTENSION_POINT)
                        .should()
                        .beAnnotatedWith(EXTENSION)
                        .allowEmptyShould(true)
                        .as("扩展实现必须用 @Extension 声明匹配条件"),
                classes()
                        .that()
                        .resideInAPackage(root + "..")
                        .and()
                        .areNotInterfaces()
                        .and()
                        .resideOutsideOfPackage(root + ".common..")
                        .and()
                        .areAssignableTo(EXTENSION_POINT)
                        .should(implementOnlyPointsOfOwnModule(root))
                        .allowEmptyShould(true)
                        .as("扩展实现只能放在扩展点所属的模块"));
    }

    /**
     * 包（业务包、接入包、场景包、测试包）的类所在的命名空间（平台 SPI 计划 R5，变更 platform-spi #238）：包的 TCK 要求包的类都在其中之一下，
     * 平台代码只经 shop-spi-runtime 与契约使用包，不得按名字引用这些类。
     */
    static String[] packageNamespaces(String root) {
        return new String[] {root + ".plugin..", root + ".scene..", root + ".testplugin.."};
    }

    /** 扩展点属于模块内部（§9.5 只允许平台代码实现），实现与扩展点同模块。 */
    private static ArchCondition<JavaClass> implementOnlyPointsOfOwnModule(String root) {
        return new ArchCondition<>("implement only extension points of the owning module") {
            @Override
            public void check(JavaClass item, ConditionEvents events) {
                for (JavaClass i : item.getAllRawInterfaces()) {
                    if (!i.isAssignableTo(EXTENSION_POINT) || i.getName().equals(EXTENSION_POINT)) {
                        continue;
                    }
                    if (!moduleOf(root, i.getPackageName()).equals(moduleOf(root, item.getPackageName()))) {
                        events.add(SimpleConditionEvent.violated(
                                item, item.getName() + " implements " + i.getName() + " of another module"));
                    }
                }
            }
        };
    }

    private static String moduleOf(String root, String packageName) {
        String rest = packageName.startsWith(root + ".") ? packageName.substring(root.length() + 1) : packageName;
        int dot = rest.indexOf('.');
        return dot < 0 ? rest : rest.substring(0, dot);
    }

    /**
     * channel 模块只被对应领域模块与 web-hook 调用（总纲 §3 调用矩阵；cs → channel-open 见设计变更 C2）。
     */
    private static ArchRule channelOnlyFrom(String root, String channel, String... domains) {
        List<String> allowed = new ArrayList<>(List.of(root + ".channel." + channel + "..", root + ".web.hook.."));
        for (String d : domains) {
            allowed.add(root + "." + d + "..");
        }
        return classes()
                .that()
                .resideInAPackage(root + ".channel." + channel + "..")
                .should()
                .onlyHaveDependentClassesThat()
                .resideInAnyPackage(allowed.toArray(String[]::new))
                .allowEmptyShould(true)
                .as("channel-" + channel + " 只被 " + String.join("、", domains) + " 与 web-hook 调用");
    }

    private static final List<String> MODULE_PACKAGES = List.of(
            "config",
            "user",
            "merchant",
            "product",
            "inventory",
            "search",
            "listing",
            "trade",
            "promotion",
            "payment",
            "aftersale",
            "fulfillment",
            "cs",
            "settlement",
            "notification",
            "report",
            "analytics",
            "agent",
            "supply",
            "selection",
            "growth",
            "b2b",
            "chat",
            "invoice",
            "channel",
            "web");

    private static String[] otherModulePackages(String root, String self) {
        return MODULE_PACKAGES.stream()
                .filter(m -> !m.equals(self))
                .map(m -> root + "." + m + "..")
                .toArray(String[]::new);
    }

    /** events.{x} 中的类只能由 {root}.{x} 包（或契约库自身）调用构造器与静态工厂。 */
    private static ArchCondition<JavaClass> beCreatedOnlyByPublisher(String root) {
        String eventsPrefix = root + ".events.";
        return new ArchCondition<>("be created only by their publisher module") {
            @Override
            public void check(JavaClass event, ConditionEvents events) {
                String publisher = root + "." + event.getPackageName().substring(eventsPrefix.length());
                Stream<JavaAccess<?>> creations = Stream.concat(
                        event.getConstructorCallsToSelf().stream(),
                        event.getMethodCallsToSelf().stream()
                                .filter(call -> call.getTarget()
                                        .resolveMember()
                                        .map(m -> m.getModifiers().contains(JavaModifier.STATIC))
                                        .orElse(false)));
                creations.forEach(access -> {
                    String origin = access.getOriginOwner().getPackageName();
                    boolean ok = origin.equals(publisher)
                            || origin.startsWith(publisher + ".")
                            || origin.startsWith(root + ".events");
                    if (!ok) {
                        AccessTarget target = access.getTarget();
                        events.add(SimpleConditionEvent.violated(
                                access,
                                access.getOriginOwner().getName() + " creates "
                                        + target.getOwner().getName() + " owned by " + publisher + " "
                                        + access.getSourceCodeLocation()));
                    }
                });
            }
        };
    }

    private static ArchRule forbid(String root, String from, String to) {
        return noClasses()
                .that()
                .resideInAPackage(root + "." + from + "..")
                .should()
                .dependOnClassesThat()
                .resideInAPackage(root + "." + to + "..")
                .allowEmptyShould(true)
                .as(from + " 不得调用 " + to + "（总纲 §3 明确禁止）");
    }
}
