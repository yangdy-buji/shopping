package com.yuanyuan.spi;

import java.time.Clock;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;

/**
 * 每次提供方调用的上下文，由平台运行时注入：凭证、令牌缓存、预算、时钟都从这里取，业务包不自取、不落盘。
 *
 * @param biz 业务身份、场景、单据号、链路 id
 * @param connection 账号 + 环境；一个提供方可以有多个连接
 * @param credentials 凭证由平台从 Secrets Manager 取，业务包不落盘
 * @param tokens 平台提供的共享缓存，多副本不重复换 token
 * @param budget 限流与费用预算
 * @param settings 按业务身份合并后的配置
 * @param deadline 本次调用的截止时间
 * @param clock 时钟（测试可替换）
 */
public record CallContext(
        BizContext biz,
        ConnectionRef connection,
        CredentialAccessor credentials,
        TokenCache tokens,
        CallBudget budget,
        Map<String, String> settings,
        Deadline deadline,
        Clock clock) {

    public CallContext {
        Objects.requireNonNull(biz, "biz");
        Objects.requireNonNull(connection, "connection");
        Objects.requireNonNull(credentials, "credentials");
        Objects.requireNonNull(tokens, "tokens");
        Objects.requireNonNull(budget, "budget");
        Objects.requireNonNull(deadline, "deadline");
        Objects.requireNonNull(clock, "clock");
        settings = settings == null ? Map.of() : Map.copyOf(settings);
    }

    public Optional<String> setting(String key) {
        return Optional.ofNullable(settings.get(key));
    }

    /** 截止时间已过时抛 {@link SpiException.Kind#RETRYABLE}（本次放弃，由平台按分类重试）。 */
    public void checkDeadline() {
        if (deadline.isExpired(clock)) {
            throw SpiException.retryable("deadline exceeded at " + deadline.at());
        }
    }
}
