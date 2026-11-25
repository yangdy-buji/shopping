package com.yuanyuan.b2b.application;

import com.yuanyuan.b2b.infrastructure.EmailChangeRepository;
import com.yuanyuan.common.job.JobRound;
import java.time.Clock;
import java.time.Duration;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import org.springframework.stereotype.Component;

/** 更正邮箱记录的期限。 */
@Component("b2bEmailChanges")
class EmailChanges {

    /** 主管能撤销的期限。 */
    static final Duration REVERT_WINDOW = Duration.ofDays(7);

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
