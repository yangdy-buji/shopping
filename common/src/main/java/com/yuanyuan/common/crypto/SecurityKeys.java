package com.yuanyuan.common.crypto;

import java.util.Base64;

/**
 * 应用密钥（环境变量注入，AWS 阶段来自 Secrets Manager）：
 * <ul>
 *   <li>{@code shop.security.data-key}：AES-256 数据密钥，Base64，32 字节</li>
 *   <li>{@code shop.security.hmac-key}：HMAC 密钥（验证码、API Key 哈希），Base64，≥ 32 字节</li>
 * </ul>
 * 缺失时启动失败；本地与测试环境在 application.yml 的 local / test 配置中给出开发用密钥。
 */
public record SecurityKeys(byte[] dataKey, byte[] hmacKey) {

    public static SecurityKeys fromBase64(String dataKey, String hmacKey) {
        if (dataKey == null || dataKey.isBlank() || hmacKey == null || hmacKey.isBlank()) {
            throw new IllegalStateException("shop.security.data-key and shop.security.hmac-key must be set");
        }
        byte[] d = Base64.getDecoder().decode(dataKey.trim());
        byte[] h = Base64.getDecoder().decode(hmacKey.trim());
        if (h.length < 32) {
            throw new IllegalStateException("shop.security.hmac-key must be at least 32 bytes");
        }
        return new SecurityKeys(d, h);
    }
}
