package com.yuanyuan.spi;

import java.time.Instant;
import java.util.Objects;

/**
 * 健康检查结果（token 是否有效、余额、封禁状态、连通性等）。
 *
 * @param state 状态
 * @param detail 给运维看的说明（不得含凭证与个人信息），UP 时可为空串
 * @param checkedAt 检查时间（取自 {@link CallContext#clock()}）
 */
public record HealthStatus(State state, String detail, Instant checkedAt) {

    public enum State {
        /** 正常。 */
        UP,
        /** 可用但受限（如额度将尽、个别端口不可用）。 */
        DEGRADED,
        /** 不可用（鉴权失败、账号冻结、连不上）。 */
        DOWN
    }

    public HealthStatus {
        Objects.requireNonNull(state, "state");
        Objects.requireNonNull(checkedAt, "checkedAt");
        detail = detail == null ? "" : detail;
    }

    public static HealthStatus up(Instant at) {
        return new HealthStatus(State.UP, "", at);
    }

    public static HealthStatus degraded(String detail, Instant at) {
        return new HealthStatus(State.DEGRADED, detail, at);
    }

    public static HealthStatus down(String detail, Instant at) {
        return new HealthStatus(State.DOWN, detail, at);
    }

    public boolean isUp() {
        return state == State.UP;
    }
}
