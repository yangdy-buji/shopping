package com.yuanyuan.spi.runtime.credential;

import java.util.Locale;
import java.util.Optional;
import java.util.function.Function;

/**
 * 凭证引用 {@code credentialRef} 的解析（SPI 规范页「配置」：配置里只写引用，明文在 Secrets Manager；平台 SPI 计划 W5-3）。
 *
 * <ul>
 *   <li>{@code env:<变量>}：读环境变量；{@code env:A|B} 依次取第一个非空的（新旧变量名并存时回落）。
 *   <li>{@code secret:<路径>}：Secrets Manager 的密钥。一期 Docker 部署由部署脚本把密钥注入成环境变量
 *       {@code SHOP_SECRET_<路径大写，非字母数字换成下划线>}，例如 {@code secret:prod/stripe/vsmall} 读 {@code SHOP_SECRET_PROD_STRIPE_VSMALL}。
 * </ul>
 * 其余写法（含明文）在配置加载时就拒绝。
 */
public final class CredentialRefs {

    static final String ENV = "env:";
    static final String SECRET = "secret:";

    private final Function<String, String> lookup;

    /** @param lookup 按变量名取值（生产是环境变量；Spring 里用 {@code Environment::getProperty}，系统环境变量也在其中） */
    public CredentialRefs(Function<String, String> lookup) {
        this.lookup = lookup;
    }

    /** 校验写法（不取值）；不合法抛 {@link IllegalArgumentException}，消息不含引用之外的内容。 */
    public static void validate(String ref) {
        if (ref == null || ref.isBlank()) {
            return;
        }
        String r = ref.trim();
        if (r.startsWith(ENV)) {
            String names = r.substring(ENV.length());
            for (String name : names.split("\\|")) {
                if (!name.trim().matches("[A-Za-z_][A-Za-z0-9_.]*")) {
                    throw new IllegalArgumentException("invalid env credentialRef: " + r);
                }
            }
            return;
        }
        if (r.startsWith(SECRET) && !secretVariable(r).equals("SHOP_SECRET_")) {
            return;
        }
        throw new IllegalArgumentException("credentialRef must be env:<NAME>[|<NAME>] or secret:<path>");
    }

    /** 解析出明文；没有配置或变量为空时为空。 */
    public Optional<String> resolve(String ref) {
        if (ref == null || ref.isBlank()) {
            return Optional.empty();
        }
        validate(ref);
        String r = ref.trim();
        if (r.startsWith(ENV)) {
            for (String name : r.substring(ENV.length()).split("\\|")) {
                Optional<String> value = read(name.trim());
                if (value.isPresent()) {
                    return value;
                }
            }
            return Optional.empty();
        }
        return read(secretVariable(r));
    }

    /** {@code secret:prod/stripe/vsmall} → {@code SHOP_SECRET_PROD_STRIPE_VSMALL}。 */
    static String secretVariable(String ref) {
        String path = ref.trim().substring(SECRET.length());
        return "SHOP_SECRET_"
                + path.replaceAll("[^A-Za-z0-9]+", "_")
                        .replaceAll("^_+|_+$", "")
                        .toUpperCase(Locale.ROOT);
    }

    private Optional<String> read(String name) {
        String value = lookup.apply(name);
        return value == null || value.isBlank() ? Optional.empty() : Optional.of(value);
    }
}
