package com.yuanyuan.fulfillment.api;

import com.yuanyuan.common.BizException;
import com.yuanyuan.common.i18n.MessageText;
import com.yuanyuan.common.model.FulfillmentType;
import com.yuanyuan.common.site.SiteContext;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * 虚拟商品的履约配置（offer.fulfillment_config，专题“虚拟商品与租赁”“发品配置”；迭代 5 切片 5A，变更 iteration-5 #1）。
 * 商品保存 / 上架校验、发品协议、交易下单快照与履约发券 / 发凭证共用这一个解析与校验（Fulfillment SPI 的 configSchema 一期以本类代替）。
 *
 * <p>服务券（VOUCHER）：
 * <pre>{"totalUses":12, "validDays":365 | "validTo":"2027-12-31", "storeIds":[1,2] | "allStores":true,
 *  "maxUsesPerRedemption":1, "refundPolicy":"EXPIRE_AUTO_REFUND"}</pre>
 * 数字凭证（CREDENTIAL）：
 * <pre>{"source":"POOL", "delivery":"LINK" | "EMAIL", "lowStockThreshold":10, "autoCompleteDays":3}</pre>
 * 实时开通（PROVISIONED）需要外部系统 CredentialProvider，一期没有接入方，保存时拒绝；随邮件明文发送（delivery = EMAIL）一期也不支持，
 * 邮件只发“查看凭证”链接。
 */
public final class VirtualConfig {

    /** 服务券有效期上限（天）：CARD Act 礼品类凭证不少于 5 年的口径之外，次卡默认 1 年，最长 5 年。 */
    public static final int MAX_VALID_DAYS = 365 * 5;

    public static final int MAX_TOTAL_USES = 1000;

    /** 服务券固定有效期截止日按业务日（America/Los_Angeles）日末。 */
    public static final ZoneId BUSINESS_ZONE = SiteContext.businessZone();

    private VirtualConfig() {}

    /** 服务券退款策略：ANYTIME 未用次数随时可退（到期作废）；EXPIRE_AUTO_REFUND 随时可退且到期自动退（默认）；NON_REFUNDABLE 不可退。 */
    public enum RefundPolicy {
        ANYTIME,
        EXPIRE_AUTO_REFUND,
        NON_REFUNDABLE
    }

    /** 凭证来源：POOL 预先导入的库存池；PROVISIONED 实时开通（二期）。 */
    public enum CredentialSource {
        POOL,
        PROVISIONED
    }

    /** 凭证发放：LINK 只发“查看凭证”链接（默认）；EMAIL 低敏感激活码直接随邮件发送。 */
    public enum CredentialDelivery {
        LINK,
        EMAIL
    }

    public record Voucher(
            int totalUses,
            Integer validDays,
            LocalDate validTo,
            boolean allStores,
            List<Long> storeIds,
            int maxUsesPerRedemption,
            RefundPolicy refundPolicy) {

        /** 有效期止（购买后 N 天，或固定日期的洛杉矶日末）。 */
        public Instant validToFrom(Instant purchasedAt) {
            if (validTo != null) {
                return validTo.plusDays(1)
                        .atStartOfDay(BUSINESS_ZONE)
                        .toInstant()
                        .minusMillis(1);
            }
            return purchasedAt.plus(java.time.Duration.ofDays(validDays));
        }

        public boolean storeEligible(long storeId) {
            return allStores || storeIds.contains(storeId);
        }

        public Map<String, Object> toMap() {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("totalUses", totalUses);
            if (validDays != null) {
                m.put("validDays", validDays);
            }
            if (validTo != null) {
                m.put("validTo", validTo.toString());
            }
            if (allStores) {
                m.put("allStores", true);
            } else {
                m.put("storeIds", storeIds);
            }
            m.put("maxUsesPerRedemption", maxUsesPerRedemption);
            m.put("refundPolicy", refundPolicy.name());
            return m;
        }
    }

    public record Credential(
            CredentialSource source, CredentialDelivery delivery, int lowStockThreshold, int autoCompleteDays) {

        public Map<String, Object> toMap() {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("source", source.name());
            m.put("delivery", delivery.name());
            m.put("lowStockThreshold", lowStockThreshold);
            m.put("autoCompleteDays", autoCompleteDays);
            return m;
        }
    }

    /**
     * 校验配置，返回问题列表（字段路径 + 文案 key 的变体名，空表示通过）。实物不需要配置，返回空。
     * 问题变体对应资源 key {@code FUL_CONFIG_INVALID.<variant>}。
     */
    public static List<Issue> validate(FulfillmentType type, Map<String, Object> config) {
        List<Issue> out = new ArrayList<>();
        if (type == null || type == FulfillmentType.PHYSICAL || type == FulfillmentType.SERVICE_APPOINTMENT) {
            return out;
        }
        if (config == null || config.isEmpty()) {
            out.add(new Issue("fulfillmentConfig", "missing"));
            return out;
        }
        if (type == FulfillmentType.VOUCHER) {
            Integer total = intOf(config.get("totalUses"));
            if (total == null || total < 1 || total > MAX_TOTAL_USES) {
                out.add(new Issue("fulfillmentConfig.totalUses", "totalUses"));
            }
            Integer days = intOf(config.get("validDays"));
            LocalDate to = dateOf(config.get("validTo"));
            boolean hasDays = config.get("validDays") != null;
            boolean hasTo = config.get("validTo") != null;
            if (hasDays == hasTo) {
                out.add(new Issue("fulfillmentConfig.validDays", "validity"));
            } else if (hasDays && (days == null || days < 1 || days > MAX_VALID_DAYS)) {
                out.add(new Issue("fulfillmentConfig.validDays", "validDays"));
            } else if (hasTo && to == null) {
                out.add(new Issue("fulfillmentConfig.validTo", "validTo"));
            }
            boolean all = Boolean.TRUE.equals(config.get("allStores"));
            List<Long> stores = longsOf(config.get("storeIds"));
            if (!all && (stores == null || stores.isEmpty())) {
                out.add(new Issue("fulfillmentConfig.storeIds", "stores"));
            }
            Integer per = config.get("maxUsesPerRedemption") == null ? 1 : intOf(config.get("maxUsesPerRedemption"));
            if (per == null || per < 1 || (total != null && per > total)) {
                out.add(new Issue("fulfillmentConfig.maxUsesPerRedemption", "maxUsesPerRedemption"));
            }
            Object policy = config.get("refundPolicy");
            if (policy != null && enumOf(RefundPolicy.class, policy) == null) {
                out.add(new Issue("fulfillmentConfig.refundPolicy", "refundPolicy"));
            }
        } else if (type == FulfillmentType.CREDENTIAL) {
            CredentialSource source = enumOf(CredentialSource.class, config.getOrDefault("source", "POOL"));
            if (source == null) {
                out.add(new Issue("fulfillmentConfig.source", "source"));
            } else if (source == CredentialSource.PROVISIONED) {
                out.add(new Issue("fulfillmentConfig.source", "provisioned"));
            }
            Object delivery = config.get("delivery");
            CredentialDelivery d =
                    delivery == null ? CredentialDelivery.LINK : enumOf(CredentialDelivery.class, delivery);
            if (d == null) {
                out.add(new Issue("fulfillmentConfig.delivery", "delivery"));
            } else if (d == CredentialDelivery.EMAIL) {
                // 一期邮件只发“查看凭证”链接：凭证明文不进事件，通知模块拿不到明文（变更 iteration-5 #12）
                out.add(new Issue("fulfillmentConfig.delivery", "emailDelivery"));
            }
            Object low = config.get("lowStockThreshold");
            if (low != null && (intOf(low) == null || intOf(low) < 0)) {
                out.add(new Issue("fulfillmentConfig.lowStockThreshold", "lowStockThreshold"));
            }
            Object days = config.get("autoCompleteDays");
            if (days != null && (intOf(days) == null || intOf(days) < 1 || intOf(days) > 30)) {
                out.add(new Issue("fulfillmentConfig.autoCompleteDays", "autoCompleteDays"));
            }
        }
        return out;
    }

    /**
     * 购买前展示的条款（商品详情页“使用与退款”：总次数、有效期、门店范围、退款策略；凭证的发放方式与查看后不可无理由退）。
     * 只含展示字段，不含门店 id 以外的内部配置；配置不合法或实物返回空 Map。
     */
    public static Map<String, Object> display(FulfillmentType type, Map<String, Object> config) {
        if (type == null
                || type == FulfillmentType.PHYSICAL
                || !validate(type, config).isEmpty()) {
            return Map.of();
        }
        Map<String, Object> m = new LinkedHashMap<>();
        if (type == FulfillmentType.VOUCHER) {
            Voucher v = voucher(config);
            m.put("totalUses", v.totalUses());
            if (v.validDays() != null) {
                m.put("validDays", v.validDays());
            }
            if (v.validTo() != null) {
                m.put("validTo", v.validTo().toString());
            }
            m.put("allStores", v.allStores());
            m.put("storeCount", v.storeIds().size());
            m.put("maxUsesPerRedemption", v.maxUsesPerRedemption());
            m.put("refundPolicy", v.refundPolicy().name());
        } else {
            Credential c = credential(config);
            m.put("delivery", c.delivery().name());
            m.put("refundableAfterView", false);
            m.put("autoCompleteDays", c.autoCompleteDays());
        }
        return m;
    }

    /** 服务券配置（先 {@link #validate}；不合法抛 FUL_CONFIG_INVALID）。 */
    public static Voucher voucher(Map<String, Object> config) {
        requireValid(FulfillmentType.VOUCHER, config);
        Object per = config.get("maxUsesPerRedemption");
        Object policy = config.get("refundPolicy");
        boolean all = Boolean.TRUE.equals(config.get("allStores"));
        return new Voucher(
                intOf(config.get("totalUses")),
                config.get("validDays") == null ? null : intOf(config.get("validDays")),
                config.get("validTo") == null ? null : dateOf(config.get("validTo")),
                all,
                all ? List.of() : List.copyOf(longsOf(config.get("storeIds"))),
                per == null ? 1 : intOf(per),
                policy == null ? RefundPolicy.EXPIRE_AUTO_REFUND : enumOf(RefundPolicy.class, policy));
    }

    /** 凭证配置（先 {@link #validate}；不合法抛 FUL_CONFIG_INVALID）。 */
    public static Credential credential(Map<String, Object> config) {
        requireValid(FulfillmentType.CREDENTIAL, config);
        Object delivery = config.get("delivery");
        Object low = config.get("lowStockThreshold");
        Object days = config.get("autoCompleteDays");
        return new Credential(
                CredentialSource.POOL,
                delivery == null ? CredentialDelivery.LINK : enumOf(CredentialDelivery.class, delivery),
                low == null ? 10 : intOf(low),
                days == null ? 3 : intOf(days));
    }

    private static void requireValid(FulfillmentType type, Map<String, Object> config) {
        List<Issue> issues = validate(type, config);
        if (!issues.isEmpty()) {
            Issue first = issues.getFirst();
            throw new BizException(
                    FulfillmentError.FUL_CONFIG_INVALID,
                    MessageText.variant(FulfillmentError.FUL_CONFIG_INVALID, first.variant()));
        }
    }

    /** 一条配置问题：field 为字段路径，variant 为文案 key 变体（{@code FUL_CONFIG_INVALID.<variant>}）。 */
    public record Issue(String field, String variant) {
        public MessageText text() {
            return MessageText.variant(FulfillmentError.FUL_CONFIG_INVALID, variant);
        }
    }

    static Integer intOf(Object v) {
        if (v instanceof Number n) {
            double d = n.doubleValue();
            return d == Math.rint(d) && Math.abs(d) <= Integer.MAX_VALUE ? n.intValue() : null;
        }
        if (v instanceof String s) {
            try {
                return Integer.valueOf(s.trim());
            } catch (NumberFormatException e) {
                return null;
            }
        }
        return null;
    }

    static LocalDate dateOf(Object v) {
        if (!(v instanceof String s)) {
            return null;
        }
        try {
            return LocalDate.parse(s.trim());
        } catch (DateTimeParseException e) {
            return null;
        }
    }

    static List<Long> longsOf(Object v) {
        if (!(v instanceof List<?> list)) {
            return null;
        }
        List<Long> out = new ArrayList<>();
        for (Object o : list) {
            if (o instanceof Number n) {
                out.add(n.longValue());
            } else if (o instanceof String s) {
                try {
                    out.add(Long.valueOf(s.trim()));
                } catch (NumberFormatException e) {
                    return null;
                }
            } else {
                return null;
            }
        }
        return out;
    }

    static <E extends Enum<E>> E enumOf(Class<E> type, Object v) {
        if (!(v instanceof String s) || s.isBlank()) {
            return null;
        }
        try {
            return Enum.valueOf(type, s.trim().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException e) {
            return null;
        }
    }
}
