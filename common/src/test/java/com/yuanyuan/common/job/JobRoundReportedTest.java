package com.yuanyuan.common.job;

import static org.assertj.core.api.Assertions.assertThat;

import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

/** 大盘处理量（变更 iteration-5 #531）：心跳清零本轮计数后累计仍在；没上报为空而不是 0。 */
class JobRoundReportedTest {

    @AfterEach
    void close() {
        JobRound.close();
    }

    @Test
    void notOpenedIsEmpty() {
        assertThat(JobRound.reported().processed()).isNull();
        JobRound.add(5); // 没开本轮：空操作
        assertThat(JobRound.reported().processed()).isNull();
    }

    @Test
    void notReportedIsNullNotZero() {
        JobRound.open();
        assertThat(JobRound.reported().processed()).isNull();
    }

    @Test
    void itemsAndAddAccumulateAndSurviveHeartbeat() {
        JobRound.open();
        JobRound.item();
        JobRound.item();
        JobRound.itemFailed();
        new JobHeartbeat(new SimpleMeterRegistry()).success("demo"); // take() 清零本轮计数
        JobRound.add(10);
        JobRound.add(-3); // 负数按 0
        assertThat(JobRound.reported().processed()).isEqualTo(12);
        assertThat(JobRound.reported().failed()).isEqualTo(1);
    }

    @Test
    void zeroCandidatesWithAddZeroIsReportedZero() {
        JobRound.open();
        JobRound.add(0);
        assertThat(JobRound.reported().processed()).isZero();
    }
}
