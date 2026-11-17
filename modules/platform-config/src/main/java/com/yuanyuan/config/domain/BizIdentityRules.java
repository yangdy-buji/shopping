package com.yuanyuan.config.domain;

import com.yuanyuan.common.BizException;
import com.yuanyuan.common.model.FulfillmentType;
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

    /** 站点与模式段（目前只有一个站点，不按域名识别）。 */
    public static final String SITE_AND_MODE = "vsmall.2c";

    private BizIdentityRules() {}

    /** 按规则拼出的编码（未看注册表）。 */
    public static BizIdentity candidate(long sellerId, FulfillmentType fulfillmentType, ShipNodeType shipNodeType) {
        if (sellerId <= 0) {
            throw new IllegalArgumentException("sellerId must be positive: " + sellerId);
        }
        String seller = sellerId == SELF_SELLER_ID ? "self" : "s" + sellerId;
        String form = form(FulfillmentType.orPhysical(fulfillmentType), shipNodeType);
        return BizIdentity.of((form == null ? "" : form + ".") + seller + "." + SITE_AND_MODE);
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
        throw new IllegalStateException("biz identity registry has no root for " + SITE_AND_MODE);
    }

    /** 业务形态段：券与凭证不发货，优先于发货节点；供应商虚拟仓发货为 dropship；其余（含上门服务）不加段。 */
    private static String form(FulfillmentType type, ShipNodeType node) {
        return switch (type) {
            case VOUCHER -> "voucher";
            case CREDENTIAL -> "credential";
            case PHYSICAL, SERVICE_APPOINTMENT -> node == ShipNodeType.SUPPLIER ? "dropship" : null;
        };
    }
}
