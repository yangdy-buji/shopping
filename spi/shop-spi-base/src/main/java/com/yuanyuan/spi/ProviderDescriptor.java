package com.yuanyuan.spi;

import java.util.Objects;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * 提供方描述。能力名与契约版本由入口接口上的 {@link SpiContract} 声明，这里是业务包自己实现的版本与声明的能力。
 *
 * @param code 提供方 code（小写字母、数字、连字符，如 {@code cj}、{@code 1688}、{@code stripe}），同一能力内唯一
 * @param name 显示名
 * @param contractVersion 实现所针对的契约版本（{@code 主.次}，如 {@code 1.0}）
 * @param capabilities 声明的能力（各契约自己的能力枚举的名称）；加载时校验声明与端口一致
 */
public record ProviderDescriptor(String code, String name, String contractVersion, Set<String> capabilities) {

    private static final Pattern CODE = Pattern.compile("^[a-z0-9]([a-z0-9-]*[a-z0-9])?$");
    private static final Pattern VERSION = Pattern.compile("^\\d+\\.\\d+$");

    public ProviderDescriptor {
        if (code == null || code.length() > 32 || !CODE.matcher(code).matches()) {
            throw new IllegalArgumentException("invalid provider code: " + code);
        }
        Objects.requireNonNull(name, "name");
        if (contractVersion == null || !VERSION.matcher(contractVersion).matches()) {
            throw new IllegalArgumentException("invalid contract version: " + contractVersion);
        }
        capabilities = capabilities == null ? Set.of() : Set.copyOf(capabilities);
    }

    public boolean declares(String capability) {
        return capabilities.contains(capability);
    }

    /** 契约大版本（主版本号不同即不兼容）。 */
    public int contractMajor() {
        return Integer.parseInt(contractVersion.substring(0, contractVersion.indexOf('.')));
    }
}
