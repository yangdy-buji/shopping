package com.yuanyuan;

import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.classes;
import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.fields;
import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noClasses;

import com.tngtech.archunit.lang.ArchRule;
import java.util.List;

/**
 * ArchUnit 补充规则（工程与交付规范 §2；总纲 §3“明确禁止”）。规则按根包参数化，便于用 fixture 做反例测试。
 */
final class ArchitectureRules {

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
                        .resideInAnyPackage(root + ".web.buyer..", root + ".web.admin..", root + ".web.open..")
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
                channelOnlyFrom(root, "logistics", "fulfillment"),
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
                classes()
                        .that()
                        .resideInAPackage(root + "..")
                        .and()
                        .haveSimpleNameEndingWith("Mapper")
                        .should()
                        .resideInAPackage("..infrastructure..")
                        .allowEmptyShould(true)
                        .as("持久化（MyBatis Mapper）只放在模块的 infrastructure 包"));
    }

    /** channel 模块只被对应领域模块与 web-hook 调用（channel-open 等其余渠道的对应关系待渠道清单确定后补充）。 */
    private static ArchRule channelOnlyFrom(String root, String channel, String domain) {
        return classes()
                .that()
                .resideInAPackage(root + ".channel." + channel + "..")
                .should()
                .onlyHaveDependentClassesThat()
                .resideInAnyPackage(
                        root + ".channel." + channel + "..", root + "." + domain + "..", root + ".web.hook..")
                .allowEmptyShould(true)
                .as("channel-" + channel + " 只被 " + domain + " 与 web-hook 调用");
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
