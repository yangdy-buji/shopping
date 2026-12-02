package com.yuanyuan.fulfillment.application;

import static org.assertj.core.api.Assertions.assertThat;

import com.yuanyuan.common.site.SiteContext;
import java.lang.reflect.Method;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import net.javacrumbs.shedlock.spring.annotation.SchedulerLock;
import org.junit.jupiter.api.Test;
import org.springframework.context.annotation.Profile;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.scheduling.support.CronExpression;

/** 上门服务定时任务的调度声明（变更 iteration-5 #286）：执行路径由 app 的 ServiceAppointmentChainIntegrationTest 经真实 Bean 走到。 */
class ServiceJobsTest {

    static List<Method> jobs() {
        return Arrays.stream(ServiceJobs.class.getDeclaredMethods())
                .filter(m -> m.isAnnotationPresent(Scheduled.class))
                .toList();
    }

    @Test
    void onlyTheWorkerRoleRunsThem() {
        assertThat(ServiceJobs.class.getAnnotation(Profile.class).value()).containsExactly("worker");
    }

    @Test
    void everyEntryHasAValidCronAndItsOwnLock() {
        List<Method> jobs = jobs();
        assertThat(jobs).hasSize(6);
        Set<String> locks = new HashSet<>();
        for (Method m : jobs) {
            assertThat(CronExpression.isValidExpression(
                            m.getAnnotation(Scheduled.class).cron()))
                    .as(m.getName())
                    .isTrue();
            SchedulerLock lock = m.getAnnotation(SchedulerLock.class);
            assertThat(lock).as(m.getName()).isNotNull();
            assertThat(lock.name()).startsWith("fulfillment.");
            assertThat(lock.lockAtMostFor()).isNotBlank();
            locks.add(lock.name());
        }
        assertThat(locks)
                .containsExactlyInAnyOrder(
                        ServiceJobs.HOLD_EXPIRE,
                        ServiceJobs.DISPATCH,
                        ServiceJobs.SCHEDULE,
                        ServiceJobs.VISIT,
                        ServiceJobs.LICENSE,
                        ServiceJobs.PROOF_RETENTION);
    }

    @Test
    void businessDayJobsRunOnLosAngelesTime() {
        for (String name : List.of("schedule", "licenses", "proofRetention")) {
            Method m = jobs().stream()
                    .filter(j -> j.getName().equals(name))
                    .findFirst()
                    .orElseThrow();
            // C0-4（cn-#2）：时区是站点业务日时区占位符，美国站缺省解析为洛杉矶
            String zone = m.getAnnotation(Scheduled.class).zone();
            assertThat(zone).isEqualTo("${shop.site.business-zone}");
            assertThat(zone.replace(
                            "${shop.site.business-zone}",
                            SiteContext.businessZone().getId()))
                    .isEqualTo("America/Los_Angeles");
        }
    }
}
