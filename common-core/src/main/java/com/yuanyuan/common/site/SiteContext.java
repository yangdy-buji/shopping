package com.yuanyuan.common.site;

import com.yuanyuan.common.Money;
import java.time.DateTimeException;
import java.time.ZoneId;
import java.util.Currency;
import java.util.Objects;

/**
 * 本部署的站点参数（中国站设计 §5.1 币种，变更 cn-#1；§5.2 业务日时区，cn-#2；§5.5 站点国家，cn-#24）：只读、启动时定，与 {@link SiteIdentity} 一样是进程级只写一次的值（领域代码在静态
 * 上下文里也要拼金额、算业务日）。由 shop-common 的环境后处理器按 {@code shop.site.currency}（缺省 USD）与
 * {@code shop.site.business-zone}（缺省 America/Los_Angeles）写入；未初始化（不经 Spring 的单元测试）
 * 取美国站的值。同一进程只能初始化成同一个值，换值抛异常。
 *
 * <p>用法：新建金额 {@code Money.of(x, SiteContext.currency())}、{@code Money.zero(SiteContext.currency())}；写库的币种列
 * {@code SiteContext.currencyCode()}。已经带币种的金额（读自单据行、事件）沿用它自己的币种，不要换成站点币种。业务日（日界、
 * 日汇总、每日上限、定时任务的 cron 时区）一律按 {@link #businessZone()}；仓库、门店自己的时区字段为空时也回落到它。
 */
public final class SiteContext {

    /** 美国站；不经 Spring 启动的单元测试用它。 */
    public static final Currency DEFAULT_CURRENCY = Money.USD;

    /** 美国站业务日时区（总纲 §11）；不经 Spring 启动的单元测试用它。 */
    public static final ZoneId DEFAULT_BUSINESS_ZONE = ZoneId.of("America/Los_Angeles");

    /** 美国站国家（ISO 3166-1 两位）；不经 Spring 启动的单元测试用它。 */
    public static final String DEFAULT_COUNTRY = "US";

    /** 本平台支持的站点国家：地址格式、手机号与行政区划的校验按它分支（中国站设计 §5.5，cn-#24）。 */
    public static final java.util.Set<String> SUPPORTED_COUNTRIES = java.util.Set.of("US", "CN");

    private static volatile Currency currency;
    private static volatile ZoneId businessZone;
    private static volatile String country;

    private SiteContext() {}

    /**
     * 写入站点币种；同一进程重复写同一个值无影响，写另一个值抛 {@link IllegalStateException}。
     *
     * @throws IllegalArgumentException 不是 ISO 4217 编码，或 {@link Money} 不支持（非两位小数）
     */
    public static synchronized void initialize(String currencyCode) {
        Objects.requireNonNull(currencyCode, "site currency");
        Currency c;
        try {
            c = Currency.getInstance(currencyCode.strip());
        } catch (IllegalArgumentException e) {
            throw new IllegalArgumentException("shop.site.currency is not an ISO 4217 code: " + currencyCode, e);
        }
        if (!Money.supported(c)) {
            throw new IllegalArgumentException(
                    "shop.site.currency " + c + " is not supported (two decimal places only)");
        }
        if (currency != null && !currency.equals(c)) {
            throw new IllegalStateException(
                    "site currency already initialized as " + currency + " in this process, refusing " + c);
        }
        currency = c;
    }

    /**
     * 写入业务日时区；同一进程重复写同一个值无影响，写另一个值抛 {@link IllegalStateException}。
     *
     * @throws IllegalArgumentException 不是合法的时区 ID（如 Asia/Shanghai）
     */
    public static synchronized void initializeBusinessZone(String zoneId) {
        Objects.requireNonNull(zoneId, "site business zone");
        ZoneId z;
        try {
            z = ZoneId.of(zoneId.strip());
        } catch (DateTimeException e) {
            throw new IllegalArgumentException("shop.site.business-zone is not a valid zone id: " + zoneId, e);
        }
        if (businessZone != null && !businessZone.equals(z)) {
            throw new IllegalStateException(
                    "site business zone already initialized as " + businessZone + " in this process, refusing " + z);
        }
        businessZone = z;
    }

    /**
     * 写入站点国家；同一进程重复写同一个值无影响，写另一个值抛 {@link IllegalStateException}。
     *
     * @throws IllegalArgumentException 不是 {@link #SUPPORTED_COUNTRIES} 之一
     */
    public static synchronized void initializeCountry(String code) {
        Objects.requireNonNull(code, "site country");
        String c = code.strip().toUpperCase(java.util.Locale.ROOT);
        if (!SUPPORTED_COUNTRIES.contains(c)) {
            throw new IllegalArgumentException("shop.site.country must be one of " + SUPPORTED_COUNTRIES + ": " + code);
        }
        if (country != null && !country.equals(c)) {
            throw new IllegalStateException(
                    "site country already initialized as " + country + " in this process, refusing " + c);
        }
        country = c;
    }

    /** 站点国家（ISO 3166-1 两位），如 US、CN：新地址缺省的国家，也决定地址与手机号的校验规则。 */
    public static String country() {
        String c = country;
        return c == null ? DEFAULT_COUNTRY : c;
    }

    /** 是否中国站（地址按省 / 市 / 区与行政区划代码，手机号按大陆 11 位）。 */
    public static boolean chinaSite() {
        return "CN".equals(country());
    }

    /** 币种是否已由配置写入。 */
    public static boolean initialized() {
        return currency != null;
    }

    /** 业务日时区，如 America/Los_Angeles、Asia/Shanghai。 */
    public static ZoneId businessZone() {
        ZoneId z = businessZone;
        return z == null ? DEFAULT_BUSINESS_ZONE : z;
    }

    /** 站点币种，如 USD、CNY。 */
    public static Currency currency() {
        Currency c = currency;
        return c == null ? DEFAULT_CURRENCY : c;
    }

    /** 站点币种编码（写库的 currency 列）。 */
    public static String currencyCode() {
        return currency().getCurrencyCode();
    }

    /** 只给测试用：清掉进程内的值。 */
    static synchronized void resetForTest() {
        currency = null;
        businessZone = null;
        country = null;
    }
}
