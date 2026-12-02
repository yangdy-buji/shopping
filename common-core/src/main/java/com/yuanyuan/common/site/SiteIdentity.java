package com.yuanyuan.common.site;

import java.util.Objects;
import java.util.regex.Pattern;

/**
 * 本部署服务的站点身份（中国站设计 §5.3 第 1 条，变更 cn-#3）：业务身份编码里的「站点.模式」段，美国站 {@code vsmall.2c}、中国站
 * {@code vsshop.2c}。唯一来源是配置 {@code shop.biz.site-identity}，应用启动时由 shop-common 的环境后处理器调用 {@link #initialize}
 * 写入一次；之后整个进程不变（每个部署只服务一个站点，设计 §4）。
 *
 * <p>为什么是进程级而不是 Bean：业务身份在领域代码的静态方法里拼（{@code BizIdentityRules}、{@code BizIdentityApi.forExtensions}），
 * 改成逐层注入代价大且没有收益。约束：同一进程只能初始化成同一个值，换值抛异常（避免同一 JVM 里两个不同站点的测试上下文互相串）。
 * 不经 Spring 的单元测试没有初始化时取美国站 {@link #DEFAULT}；应用里由启动校验确认配置的站点身份已登记且启用。
 */
public final class SiteIdentity {

    /** 美国站；不经 Spring 启动的单元测试用它。 */
    public static final String DEFAULT = "vsmall.2c";

    /** 「站点.模式」两段，如 {@code vsmall.2c}。 */
    private static final Pattern FORMAT = Pattern.compile("[a-z][a-z0-9-]*\\.[a-z0-9]+");

    private static volatile String configured;

    private SiteIdentity() {}

    /**
     * 写入站点身份；同一进程重复写同一个值无影响，写另一个值抛 {@link IllegalStateException}。
     *
     * @throws IllegalArgumentException 格式不是「站点.模式」两段
     */
    public static synchronized void initialize(String code) {
        Objects.requireNonNull(code, "site identity");
        String c = code.strip();
        if (!FORMAT.matcher(c).matches()) {
            throw new IllegalArgumentException("shop.biz.site-identity must be <site>.<mode>, got: " + code);
        }
        if (configured != null && !configured.equals(c)) {
            throw new IllegalStateException(
                    "site identity already initialized as " + configured + " in this process, refusing " + c);
        }
        configured = c;
    }

    /** 是否已由配置写入（应用里总为 true；不经 Spring 的单元测试为 false）。 */
    public static boolean initialized() {
        return configured != null;
    }

    /** 站点身份编码，如 {@code vsmall.2c}。 */
    public static String code() {
        String c = configured;
        return c == null ? DEFAULT : c;
    }

    /** 自营商家在本站点的身份，如 {@code self.vsmall.2c}。 */
    public static String self() {
        return "self." + code();
    }

    /** 自营直发在本站点的身份，如 {@code dropship.self.vsmall.2c}。 */
    public static String dropshipSelf() {
        return "dropship." + self();
    }

    /** 编码是否属于本站点子树（等于站点身份或以 {@code .<站点身份>} 结尾）。 */
    public static boolean inSite(String bizCode) {
        String site = code();
        return bizCode != null && (bizCode.equals(site) || bizCode.endsWith("." + site));
    }

    /** 只给测试用：清掉进程内的值。 */
    static synchronized void resetForTest() {
        configured = null;
    }
}
