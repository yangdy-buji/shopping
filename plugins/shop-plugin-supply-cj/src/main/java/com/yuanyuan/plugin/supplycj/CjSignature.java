package com.yuanyuan.plugin.supplycj;

import com.yuanyuan.pluginkit.PluginDigests;
import java.nio.charset.StandardCharsets;
import java.util.Base64;

/** CJ webhook 签名：请求头 {@code sign} = Base64(HMAC-SHA256(原始请求体, 密钥 = 账号 openId 字符串))，常量时间比较。 */
final class CjSignature {

    private CjSignature() {}

    static String sign(byte[] body, String openId) {
        return Base64.getEncoder()
                .encodeToString(PluginDigests.hmac("HmacSHA256", openId.getBytes(StandardCharsets.UTF_8), body));
    }

    static boolean valid(byte[] body, String openId, String header) {
        if (openId == null || openId.isBlank() || header == null || header.isBlank()) {
            return false;
        }
        return PluginDigests.constantTimeEquals(sign(body, openId), header.trim());
    }
}
