package com.yuanyuan.spi;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.regex.Pattern;

/**
 * 业务身份：域名式编码，点分段，最具体的在最左、根在最右，各段含义 {@code [业务形态.]商家.站点.模式}（如 {@code dropship.self.vsmall.2c}）。
 * 父身份是去掉最左一段；找 SPI 实现或配置时从自身沿 {@link #chain()} 找到根。
 *
 * @param code 小写字母、数字、连字符，点分段，每段首尾不能是连字符，总长不超过 {@value #MAX_LENGTH}
 */
public record BizIdentity(String code) {

    public static final int MAX_LENGTH = 64;

    private static final Pattern CODE =
            Pattern.compile("^[a-z0-9]([a-z0-9-]*[a-z0-9])?(\\.[a-z0-9]([a-z0-9-]*[a-z0-9])?)*$");

    public BizIdentity {
        if (!isValid(code)) {
            throw new IllegalArgumentException("invalid biz identity code: " + abbreviate(code));
        }
    }

    public static BizIdentity of(String code) {
        return new BizIdentity(code);
    }

    /** 编码是否合法（不抛异常）。 */
    public static boolean isValid(String code) {
        return code != null
                && !code.isEmpty()
                && code.length() <= MAX_LENGTH
                && CODE.matcher(code).matches();
    }

    /** 父身份（去掉最左一段）；根没有父身份。 */
    public Optional<BizIdentity> parent() {
        int dot = code.indexOf('.');
        return dot < 0 ? Optional.empty() : Optional.of(new BizIdentity(code.substring(dot + 1)));
    }

    /** 从自身到根的继承链，如 {@code dropship.self.vsmall.2c → self.vsmall.2c → vsmall.2c → 2c}。 */
    public List<BizIdentity> chain() {
        List<BizIdentity> chain = new ArrayList<>();
        Optional<BizIdentity> current = Optional.of(this);
        while (current.isPresent()) {
            chain.add(current.get());
            current = current.get().parent();
        }
        return List.copyOf(chain);
    }

    public boolean isRoot() {
        return code.indexOf('.') < 0;
    }

    /** 从左到右的各段。 */
    public List<String> segments() {
        return List.of(code.split("\\."));
    }

    /** 自身是否为 {@code ancestor} 或其后代（配置与实现的继承查找用）。 */
    public boolean isSameOrDescendantOf(BizIdentity ancestor) {
        Objects.requireNonNull(ancestor, "ancestor");
        return code.equals(ancestor.code) || code.endsWith("." + ancestor.code);
    }

    @Override
    public String toString() {
        return code;
    }

    private static String abbreviate(String code) {
        if (code == null) {
            return "null";
        }
        return code.length() <= MAX_LENGTH
                ? "'" + code + "'"
                : "'" + code.substring(0, MAX_LENGTH) + "…' (" + code.length() + " chars)";
    }
}
