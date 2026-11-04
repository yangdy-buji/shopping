package com.yuanyuan.common.job;

/** 本轮有候选且全部失败（见 {@link JobRound}）。只带任务名与计数，不带个人信息。 */
public class JobItemsFailedException extends RuntimeException {

    public JobItemsFailedException(String job, int failed) {
        super("all items failed: job=" + job + " failed=" + failed);
    }
}
