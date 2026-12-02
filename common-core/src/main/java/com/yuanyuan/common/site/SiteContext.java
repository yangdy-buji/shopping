package com.yuanyuan.common.site;

import com.yuanyuan.common.Money;
import java.util.Currency;
import java.util.Objects;

/**
 * 本部署的站点参数（中国站设计 §5.1，变更 cn-#1）：只读、启动时定，与 {@link SiteIdentity} 一样是进程级只写一次的值（领域代码在静态
 * 上下文里也要拼金额）。由 shop-common 的环境后处理器按 {@code shop.site.currency}（缺省 USD）写入；未初始化（不经 Spring 的单元测试）
 * 取美国站的值。同一进程只能初始化成同一个值，换值抛异常。
 *
 * <p>用法：新建金额 {@code Money.of(x, SiteContext.currency())}、{@code Money.zero(SiteContext.currency())}；写库的币种列
 * {@code SiteContext.currencyCode()}。已经带币种的金额（读自单据行、事件）沿用它自己的币种，不要换成站点币种。
 */
public final class SiteContext {

    /** 美国站；不经 Spring 启动的单元测试用它。 */
    public static final Currency DEFAULT_CURRENCY = Money.USD;

    private static volatile Currency currency;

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

    /** 是否已由配置写入。 */
    public static boolean initialized() {
        return currency != null;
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
    }
}
