package com.yuanyuan.app.ops;

import static org.assertj.core.api.Assertions.assertThat;

import com.tngtech.archunit.core.domain.JavaClass;
import com.tngtech.archunit.core.domain.JavaClasses;
import com.tngtech.archunit.core.domain.JavaMethod;
import com.tngtech.archunit.core.domain.JavaMethodCall;
import com.tngtech.archunit.core.importer.ClassFileImporter;
import com.tngtech.archunit.core.importer.ImportOption;
import com.yuanyuan.common.job.JobHeartbeat;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import net.javacrumbs.shedlock.spring.annotation.SchedulerLock;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.scheduling.annotation.Scheduled;

/**
 * 定时任务的守护（验收修复 B，变更 iteration-5 #328、#329）：每个 @Scheduled 方法有唯一 @SchedulerLock、调用心跳（直接或经同类方法），
 * 否则告警收不到；每个任务要么开放手动执行，要么写明不开放的理由，不会再有新任务漏决定。
 */
class ScheduledJobGuardTest {

    /** 轮询手动执行请求：靠条件更新认领，文档写明不加锁、不上报心跳。 */
    private static final Set<String> EXEMPT = Set.of("ManualJobRunner.poll");

    private static final Map<String, JavaMethod> JOBS = new HashMap<>();
    private static final List<String> NO_LOCK = new ArrayList<>();
    private static final List<String> DUPLICATE = new ArrayList<>();

    @BeforeAll
    static void scan() {
        JavaClasses classes = new ClassFileImporter()
                .withImportOption(ImportOption.Predefined.DO_NOT_INCLUDE_TESTS)
                .importPackages("com.yuanyuan");
        for (JavaClass c : classes) {
            for (JavaMethod m : c.getMethods()) {
                if (!m.isAnnotatedWith(Scheduled.class)) {
                    continue;
                }
                String id = c.getSimpleName() + "." + m.getName();
                if (EXEMPT.contains(id)) {
                    continue;
                }
                if (!m.isAnnotatedWith(SchedulerLock.class)) {
                    NO_LOCK.add(id);
                    continue;
                }
                String name = m.getAnnotationOfType(SchedulerLock.class).name();
                if (JOBS.put(name, m) != null) {
                    DUPLICATE.add(name);
                }
            }
        }
    }

    @Test
    void everyScheduledMethodHasAUniqueLock() {
        assertThat(JOBS).isNotEmpty();
        assertThat(NO_LOCK).isEmpty();
        assertThat(DUPLICATE).isEmpty();
    }

    @Test
    void everyJobReportsHeartbeatDirectlyOrThroughItsOwnClass() {
        List<String> missing = new ArrayList<>();
        JOBS.forEach((name, m) -> {
            if (!reachesHeartbeat(m, new HashSet<>())) {
                missing.add(name);
            }
        });
        assertThat(missing).isEmpty();
    }

    private static boolean reachesHeartbeat(JavaMethod m, Set<JavaMethod> seen) {
        if (!seen.add(m)) {
            return false;
        }
        for (JavaMethodCall call : m.getMethodCallsFromSelf()) {
            if (call.getTargetOwner().isEquivalentTo(JobHeartbeat.class)
                    && call.getName().equals("success")) {
                return true;
            }
            if (call.getTargetOwner().equals(m.getOwner())) {
                var target = call.getTarget().resolveMember();
                if (target.isPresent() && reachesHeartbeat(target.get(), seen)) {
                    return true;
                }
            }
        }
        return false;
    }

    @Test
    void everyJobHasAManualRunDecision() {
        Set<String> undecided = new HashSet<>(JOBS.keySet());
        undecided.removeAll(JobCatalog.MANUAL_ALLOWED);
        undecided.removeAll(JobCatalog.MANUAL_DENIED.keySet());
        assertThat(undecided).as("新任务须进 MANUAL_ALLOWED 或 MANUAL_DENIED（写理由）").isEmpty();
        Set<String> both = new HashSet<>(JobCatalog.MANUAL_ALLOWED);
        both.retainAll(JobCatalog.MANUAL_DENIED.keySet());
        assertThat(both).isEmpty();
        Set<String> stale = new HashSet<>(JobCatalog.MANUAL_ALLOWED);
        stale.addAll(JobCatalog.MANUAL_DENIED.keySet());
        stale.removeAll(JOBS.keySet());
        assertThat(stale).as("清单里的任务不存在").isEmpty();
    }
}
