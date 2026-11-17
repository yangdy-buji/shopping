package com.yuanyuan.spi;

import java.util.Optional;

/**
 * 凭证访问器：平台从 Secrets Manager 按连接取出凭证交给业务包；业务包不落盘、不写日志、不放进异常消息。实现由平台提供，{@code toString} 不得输出明文。
 */
public interface CredentialAccessor {

    /**
     * @param name 凭证项名，如 {@code api-key}、{@code client-secret}
     */
    Optional<String> get(String name);

    /** 取必填凭证；缺失时抛 {@link SpiException.Kind#AUTH_FAILED}（消息只含凭证项名）。 */
    default String require(String name) {
        return get(name).orElseThrow(() -> SpiException.authFailed("credential missing: " + name));
    }
}
