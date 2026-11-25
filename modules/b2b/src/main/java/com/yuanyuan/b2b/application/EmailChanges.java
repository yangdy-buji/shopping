package com.yuanyuan.b2b.application;

import com.yuanyuan.b2b.infrastructure.EmailChangeRepository;
import com.yuanyuan.common.job.JobRound;
import java.time.Clock;
import java.time.Duration;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import org.springframework.stereotype.Component;

/** 更正邮箱记录的期限与次数。 */
@Component("b2bEmailChanges")
class EmailChanges {

    /** 同一联系人每个 UTC 日最多更正几次：每次都会给新旧两个地址发信。 */
    static final int PER_DAY = 3;

    static final Duration RETENTION = Duration.ofDays(30);
    private static final int BATCH = 500;

    private final EmailChangeRepository repo;
    private final Clock clock;

    EmailChanges(EmailChangeRepository repo, Clock clock) {
        this.repo = repo;
        this.clock = clock;
    }

    /** 每天：删过期的记录。 */
    int purge() {
        LocalDateTime cutoff =
                LocalDateTime.ofInstant(clock.instant(), ZoneOffset.UTC).minus(RETENTION);
        int total = 0;
        while (true) {
            int n = repo.deleteBefore(cutoff, BATCH);
            JobRound.add(n);
            total += n;
            if (n < BATCH) {
                return total;
            }
        }
    }
}
