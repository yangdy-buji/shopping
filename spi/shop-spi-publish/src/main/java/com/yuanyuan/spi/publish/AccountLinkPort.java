package com.yuanyuan.spi.publish;

import com.yuanyuan.spi.CallContext;
import com.yuanyuan.spi.SpiOperation;
import java.time.Instant;
import java.util.List;
import java.util.Objects;

/**
 * 账号授权端口（能力 ACCOUNT_LINK）：社媒账号经提供方的连接链接做 OAuth，平台令牌由提供方保管，平台只存提供方的账号引用（不存令牌）。
 */
public interface AccountLinkPort {

    /** 生成连接链接（运营在浏览器里打开、授权后回到 redirectUrl）。 */
    @SpiOperation(timeoutMs = PublishTimeouts.READ_MS)
    ConnectLink connectLink(CallContext ctx, ConnectRequest request);

    /** 提供方上已连接的账号（授权回来后与平台账号按平台 + 账号名对上）。 */
    @SpiOperation(timeoutMs = PublishTimeouts.READ_MS)
    List<LinkedAccount> linkedAccounts(CallContext ctx);

    /**
     * @param platform 要连接的平台
     * @param redirectUrl 授权后回到的地址
     * @param state 平台生成的签名 state（提供方原样带回；可空）
     */
    record ConnectRequest(Platform platform, String redirectUrl, String state) {
        public ConnectRequest {
            Objects.requireNonNull(platform, "platform");
            Objects.requireNonNull(redirectUrl, "redirectUrl");
        }
    }

    /**
     * @param url 连接链接
     * @param expiresAt 失效时间（可空 = 不过期，如提供方后台页面）
     */
    record ConnectLink(String url, Instant expiresAt) {
        public ConnectLink {
            Objects.requireNonNull(url, "url");
        }
    }

    /**
     * @param platform 平台
     * @param accountRef 提供方侧账号引用（发布时作 {@link PublishRequest#accountRef}）
     * @param handle 平台上的账号名（不带 @，可空）
     * @param displayName 显示名（可空）
     * @param reauthRequired 提供方报告需要重新授权
     */
    record LinkedAccount(
            Platform platform, String accountRef, String handle, String displayName, boolean reauthRequired) {
        public LinkedAccount {
            Objects.requireNonNull(platform, "platform");
            Objects.requireNonNull(accountRef, "accountRef");
        }
    }
}
