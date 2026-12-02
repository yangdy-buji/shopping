package com.yuanyuan.config.domain;

import com.yuanyuan.common.BizException;
import com.yuanyuan.common.model.FulfillmentType;
import com.yuanyuan.common.site.SiteIdentity;
import com.yuanyuan.config.api.ConfigError;
import com.yuanyuan.config.api.ShipNodeType;
import com.yuanyuan.spi.BizIdentity;
import java.util.Map;

/**
 * 业务身份解析规则（SPI 规范“编码与继承”“识别”；平台 SPI 计划 A2，变更 platform-spi #4–#7）：分段 {@code [业务形态.]商家.站点.模式}。
 */
public final class BizIdentityRules {

    /** 自营商家（一期唯一卖家）。 */
    public static final long SELF_SELLER_ID = 1L;

    /** 站点与模式段：本部署的站点身份（{@code shop.biz.site-identity}，美国站 {@code vsmall.2c}、中国站 {@code vsshop.2c}；变更 cn-#3）。 */
    public static String siteAndMode() {
        return SiteIdentity.code();
    }

    private BizIdentityRules() {}

    /** 按规则拼出的编码（未看注册表）。 */
    public static BizIdentity candidate(long sellerId, FulfillmentType fulfillmentType, ShipNodeType shipNodeType) {
        if (sellerId <= 0) {
            throw new IllegalArgumentException("sellerId must be positive: " + sellerId);
        }
        String seller = sellerId == SELF_SELLER_ID ? "self" : "s" + sellerId;
        String form = form(FulfillmentType.orPhysical(fulfillmentType), shipNodeType);
        return BizIdentity.of((form == null ? "" : form + ".") + seller + "." + siteAndMode());
    }

    /**
     * 解析：从按规则拼出的编码沿父链找第一个已登记的身份；命中的身份停用时拒绝（停用的身份不能再产生新订单，不越过它取父身份）。
     *
     * @param activeByCode 注册表：编码 → 是否 ACTIVE
     */
    public static BizIdentity resolve(
            long sellerId,
            FulfillmentType fulfillmentType,
            ShipNodeType shipNodeType,
            Map<String, Boolean> activeByCode) {
        for (BizIdentity id : candidate(sellerId, fulfillmentType, shipNodeType).chain()) {
            Boolean active = activeByCode.get(id.code());
            if (active == null) {
                continue;
            }
            if (!active) {
                throw new BizException(ConfigError.CONFIG_BIZ_IDENTITY_DISABLED);
            }
            return id;
        }
        throw new IllegalStateException("biz identity registry has no root for " + siteAndMode());
    }

    /** 业务形态段：券与凭证不发货，优先于发货节点；供应商虚拟仓发货为 dropship；其余（含上门服务）不加段。 */
    /** 名称最长（biz_identity.name 列宽）。 */
    public static final int NAME_MAX_LENGTH = 128;

    /**
     * 新增身份的校验（平台 SPI 计划 R6，变更 platform-spi #276）。
     *
     * @param statusByCode 注册表：编码 → 状态（ACTIVE / DISABLED）
     * @return 不通过时抛出的异常，通过为 null
     */
    public static BizException createViolation(String code, String name, Map<String, String> statusByCode) {
        if (code == null || !BizIdentity.isValid(code.strip())) {
            return invalid("code");
        }
        if (name == null || name.isBlank() || name.strip().length() > NAME_MAX_LENGTH) {
            return invalid("name");
        }
        String c = code.strip();
        if (statusByCode.containsKey(c)) {
            return new BizException(ConfigError.CONFIG_BIZ_IDENTITY_EXISTS);
        }
        String parent = BizIdentity.of(c).parent().map(BizIdentity::code).orElse(null);
        if (parent != null && !statusByCode.containsKey(parent)) {
            return illegal("parentMissing");
        }
        if (parent != null && !"ACTIVE".equals(statusByCode.get(parent))) {
            return illegal("parentDisabled");
        }
        return null;
    }

    /**
     * 改状态的校验：停用时不能有启用中的子身份（否则子身份照样产生新订单）；启用时父身份须启用。
     *
     * @return 不通过时抛出的异常，通过为 null
     */
    public static BizException statusViolation(String code, boolean active, Map<String, String> statusByCode) {
        if (active) {
            String parent = BizIdentity.of(code).parent().map(BizIdentity::code).orElse(null);
            return parent != null && !"ACTIVE".equals(statusByCode.get(parent)) ? illegal("parentDisabled") : null;
        }
        boolean activeChild = statusByCode.entrySet().stream()
                .anyMatch(e -> "ACTIVE".equals(e.getValue())
                        && BizIdentity.of(e.getKey())
                                .parent()
                                .map(BizIdentity::code)
                                .filter(code::equals)
                                .isPresent());
        return activeChild ? illegal("activeChildren") : null;
    }

    private static BizException invalid(String variant) {
        return new BizException(
                ConfigError.CONFIG_BIZ_IDENTITY_INVALID,
                com.yuanyuan.common.i18n.MessageText.variant(ConfigError.CONFIG_BIZ_IDENTITY_INVALID, variant));
    }

    private static BizException illegal(String variant) {
        return new BizException(
                ConfigError.CONFIG_BIZ_IDENTITY_ILLEGAL_STATE,
                com.yuanyuan.common.i18n.MessageText.variant(ConfigError.CONFIG_BIZ_IDENTITY_ILLEGAL_STATE, variant));
    }

    private static String form(FulfillmentType type, ShipNodeType node) {
        return switch (type) {
            case VOUCHER -> "voucher";
            case CREDENTIAL -> "credential";
            case PHYSICAL, SERVICE_APPOINTMENT -> node == ShipNodeType.SUPPLIER ? "dropship" : null;
        };
    }
}
