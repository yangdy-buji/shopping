package com.yuanyuan.config.domain;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.yuanyuan.common.BizException;
import com.yuanyuan.common.model.FulfillmentType;
import com.yuanyuan.config.api.ConfigError;
import com.yuanyuan.config.api.ShipNodeType;
import java.util.HashMap;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

class BizIdentityRulesTest {

    /** 迁移预置的 6 个身份，全部 ACTIVE。 */
    static final Map<String, Boolean> SEEDED = Map.of(
            "2c", true,
            "vsmall.2c", true,
            "self.vsmall.2c", true,
            "voucher.self.vsmall.2c", true,
            "credential.self.vsmall.2c", true,
            "dropship.self.vsmall.2c", true);

    @ParameterizedTest(name = "seller={0} type={1} node={2} → candidate {3}, resolved {4}")
    @CsvSource(
            nullValues = "-",
            value = {
                // 商家段：seller_id = 1 → self
                "1,    PHYSICAL,            -,             self.vsmall.2c,               self.vsmall.2c",
                "1,    -,                   -,             self.vsmall.2c,               self.vsmall.2c",
                "1,    PHYSICAL,            SELF_OPERATED, self.vsmall.2c,               self.vsmall.2c",
                "1,    PHYSICAL,            THIRD_PARTY,   self.vsmall.2c,               self.vsmall.2c",
                "1,    PHYSICAL,            SELLER_SITE,   self.vsmall.2c,               self.vsmall.2c",
                // 业务形态段
                "1,    VOUCHER,             -,             voucher.self.vsmall.2c,       voucher.self.vsmall.2c",
                "1,    CREDENTIAL,          -,             credential.self.vsmall.2c,    credential.self.vsmall.2c",
                "1,    PHYSICAL,            SUPPLIER,      dropship.self.vsmall.2c,      dropship.self.vsmall.2c",
                // 券与凭证不发货，优先于发货节点
                "1,    VOUCHER,             SUPPLIER,      voucher.self.vsmall.2c,       voucher.self.vsmall.2c",
                "1,    CREDENTIAL,          SUPPLIER,      credential.self.vsmall.2c,    credential.self.vsmall.2c",
                // 上门服务不是拆单维度，不加段
                "1,    SERVICE_APPOINTMENT, -,             self.vsmall.2c,               self.vsmall.2c",
                // 其余商家 → s<id>；未登记时逐级回落
                "1024, PHYSICAL,            -,             s1024.vsmall.2c,              vsmall.2c",
                "1024, VOUCHER,             -,             voucher.s1024.vsmall.2c,      vsmall.2c",
                "1024, PHYSICAL,            SUPPLIER,      dropship.s1024.vsmall.2c,     vsmall.2c",
                "2,    CREDENTIAL,          -,             credential.s2.vsmall.2c,      vsmall.2c",
            })
    void resolvesBySellerFormAndFallsBackToRegisteredAncestor(
            long sellerId, FulfillmentType type, ShipNodeType node, String candidate, String resolved) {
        assertThat(BizIdentityRules.candidate(sellerId, type, node).code()).isEqualTo(candidate);
        assertThat(BizIdentityRules.resolve(sellerId, type, node, SEEDED).code())
                .isEqualTo(resolved);
    }

    @Test
    void registeredSellerIsUsedOnceAdded() {
        Map<String, Boolean> registry = new HashMap<>(SEEDED);
        registry.put("s1024.vsmall.2c", true);
        assertThat(BizIdentityRules.resolve(1024, FulfillmentType.VOUCHER, null, registry)
                        .code())
                .isEqualTo("s1024.vsmall.2c");
    }

    @Test
    void disabledIdentityRejectsInsteadOfFallingBack() {
        Map<String, Boolean> registry = new HashMap<>(SEEDED);
        registry.put("dropship.self.vsmall.2c", false);
        assertThatThrownBy(() -> BizIdentityRules.resolve(1, FulfillmentType.PHYSICAL, ShipNodeType.SUPPLIER, registry))
                .isInstanceOfSatisfying(
                        BizException.class,
                        e -> assertThat(e.errorCode()).isEqualTo(ConfigError.CONFIG_BIZ_IDENTITY_DISABLED));
        // 其他身份不受影响
        assertThat(BizIdentityRules.resolve(1, FulfillmentType.PHYSICAL, null, registry)
                        .code())
                .isEqualTo("self.vsmall.2c");
    }

    @Test
    void emptyRegistryIsAConfigurationError() {
        assertThatThrownBy(() -> BizIdentityRules.resolve(1, FulfillmentType.PHYSICAL, null, Map.of()))
                .isInstanceOf(IllegalStateException.class);
    }

    @Test
    void sellerIdMustBePositive() {
        assertThatThrownBy(() -> BizIdentityRules.candidate(0, FulfillmentType.PHYSICAL, null))
                .isInstanceOf(IllegalArgumentException.class);
    }

    /** 新增与启停的校验（平台 SPI 计划 R6，变更 platform-spi #276）。 */
    @Test
    void createAndStatusChangesFollowTheTree() {
        Map<String, String> registry = new HashMap<>(Map.of(
                "2c", "ACTIVE",
                "vsmall.2c", "ACTIVE",
                "self.vsmall.2c", "ACTIVE",
                "dropship.self.vsmall.2c", "ACTIVE",
                "old.self.vsmall.2c", "DISABLED"));
        assertThat(BizIdentityRules.createViolation("s1024.vsmall.2c", "商家 1024", registry))
                .isNull();
        assertThat(BizIdentityRules.createViolation("2b", "面向企业", registry)).isNull();
        assertThat(BizIdentityRules.createViolation("Bad..code", "x", registry).errorCode())
                .isEqualTo(ConfigError.CONFIG_BIZ_IDENTITY_INVALID);
        assertThat(BizIdentityRules.createViolation("s1.vsmall.2c", " ", registry)
                        .errorCode())
                .isEqualTo(ConfigError.CONFIG_BIZ_IDENTITY_INVALID);
        assertThat(BizIdentityRules.createViolation("s1.vsmall.2c", "x".repeat(129), registry)
                        .errorCode())
                .isEqualTo(ConfigError.CONFIG_BIZ_IDENTITY_INVALID);
        assertThat(BizIdentityRules.createViolation("self.vsmall.2c", "x", registry)
                        .errorCode())
                .isEqualTo(ConfigError.CONFIG_BIZ_IDENTITY_EXISTS);
        assertThat(BizIdentityRules.createViolation("a.s9.vsmall.2c", "x", registry)
                        .errorCode())
                .isEqualTo(ConfigError.CONFIG_BIZ_IDENTITY_ILLEGAL_STATE);
        assertThat(BizIdentityRules.createViolation("x.old.self.vsmall.2c", "x", registry)
                        .errorCode())
                .isEqualTo(ConfigError.CONFIG_BIZ_IDENTITY_ILLEGAL_STATE);

        // 有启用中的子身份不能停用；子身份都停用后可以
        assertThat(BizIdentityRules.statusViolation("self.vsmall.2c", false, registry)
                        .errorCode())
                .isEqualTo(ConfigError.CONFIG_BIZ_IDENTITY_ILLEGAL_STATE);
        assertThat(BizIdentityRules.statusViolation("dropship.self.vsmall.2c", false, registry))
                .isNull();
        registry.put("dropship.self.vsmall.2c", "DISABLED");
        assertThat(BizIdentityRules.statusViolation("self.vsmall.2c", false, registry))
                .isNull();
        // 父身份停用时不能启用子身份
        registry.put("self.vsmall.2c", "DISABLED");
        assertThat(BizIdentityRules.statusViolation("dropship.self.vsmall.2c", true, registry)
                        .errorCode())
                .isEqualTo(ConfigError.CONFIG_BIZ_IDENTITY_ILLEGAL_STATE);
        assertThat(BizIdentityRules.statusViolation("self.vsmall.2c", true, registry))
                .isNull();
        assertThat(BizIdentityRules.statusViolation("2c", true, registry)).isNull();
    }
}
