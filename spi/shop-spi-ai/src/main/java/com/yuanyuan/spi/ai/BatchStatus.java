package com.yuanyuan.spi.ai;

import java.util.Objects;

/**
 * 批次状态。
 *
 * @param batchId 提供方批次 id
 * @param state 处理状态
 * @param processing 处理中的条数
 * @param succeeded 成功条数
 * @param errored 失败条数
 * @param canceled 取消条数
 * @param expired 过期条数（24 小时内未处理完）
 */
public record BatchStatus(
        String batchId, State state, long processing, long succeeded, long errored, long canceled, long expired) {

    public enum State {
        IN_PROGRESS,
        CANCELING,
        /** 已结束，可以取结果。 */
        ENDED
    }

    public BatchStatus {
        Objects.requireNonNull(batchId, "batchId");
        Objects.requireNonNull(state, "state");
    }

    public boolean ended() {
        return state == State.ENDED;
    }
}
