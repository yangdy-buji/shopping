package com.yuanyuan.app.ops;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import com.yuanyuan.SharedMySql;
import com.yuanyuan.config.api.JobOpsApi;
import java.time.Duration;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.context.annotation.Bean;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.ActiveProfiles;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.mysql.MySQLContainer;

/**
 * worker 角色的真实上下文（变更 iteration-5 #240、#241）：任务清单登记、白名单与实际任务名一致、PENDING 经真实轮询、真实锁与真实任务执行后回写。
 */
@SpringBootTest(
        properties = {
            "spring.flyway.enabled=true",
            "management.server.port=0",
            "shop.ops.manual-job-poll.interval=PT1S",
            "shop.ops.manual-job-poll.initial-delay=PT1S"
        })
@ActiveProfiles({"worker", "test"})
class JobWorkerIntegrationTest {

    @TestConfiguration(proxyBeanMethods = false)
    static class Infra {
        @Bean
        @ServiceConnection
        MySQLContainer mysql() {
            return SharedMySql.database();
        }

        @Bean
        @ServiceConnection(name = "redis")
        GenericContainer<?> redis() {
            return new GenericContainer<>("redis:7.4-alpine")
                    .withCommand("redis-server", "--notify-keyspace-events", "Egx")
                    .withExposedPorts(6379);
        }
    }

    @Autowired
    JobOpsApi jobs;

    @Autowired
    JdbcClient jdbc;

    @Test
    void workerRegistersJobsAndExecutesAManualRun() {
        List<String> registered =
                jobs.listJobs().stream().map(JobOpsApi.JobStatusView::job).toList();
        // 白名单里的每个名字都必须是真实任务（写错名字等于页面上没有按钮）
        assertThat(registered).containsAll(JobCatalog.MANUAL_ALLOWED);
        assertThat(registered).contains("user.privacy-retention", ManualJobRunner.PURGE_JOB);
        JobOpsApi.JobStatusView retention = jobs.listJobs().stream()
                .filter(j -> j.job().equals("user.privacy-retention"))
                .findFirst()
                .orElseThrow();
        assertThat(retention.manualAllowed()).isFalse();

        long runId = jobs.requestRun("promotion.coupon-expiry", 1L, "test");
        String status = await().atMost(Duration.ofSeconds(60))
                .pollInterval(Duration.ofSeconds(1))
                .until(
                        () -> jdbc.sql("SELECT status FROM job_run WHERE id = ?")
                                .param(runId)
                                .query(String.class)
                                .single(),
                        s -> !s.equals("PENDING") && !s.equals("RUNNING"));
        assertThat(status).isEqualTo("SUCCEEDED");
        JobOpsApi.JobStatusView after = jobs.listJobs().stream()
                .filter(j -> j.job().equals("promotion.coupon-expiry"))
                .findFirst()
                .orElseThrow();
        assertThat(after.lastResult()).isEqualTo("SUCCEEDED");
        assertThat(after.successToday()).isGreaterThanOrEqualTo(1);
        assertThat(after.schedule()).contains("America/Los_Angeles");
    }
}
