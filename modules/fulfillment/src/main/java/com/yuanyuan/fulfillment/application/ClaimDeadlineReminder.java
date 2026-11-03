package com.yuanyuan.fulfillment.application;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.UpdateWrapper;
import com.yuanyuan.fulfillment.api.PackageStatus;
import com.yuanyuan.fulfillment.domain.ClaimStatus;
import com.yuanyuan.fulfillment.infrastructure.PackageRow;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/**
 * 承运商理赔截止提醒（履约“丢件与理赔”：截止前 7 天提醒客服提交；变更 iteration-4 #381）。
 * 理赔尚未提交（claim_status = NONE）、未找回、截止时间在 7 天内（含已过期未提醒的）的包裹：记 ALERT 日志（只含包裹号与截止时间，
 * 经告警规则通知），置 claim_reminded_at，每个包裹只提醒一次；工作台待办 CLAIM_DEADLINE_SOON 按同一口径实时计数。
 */
@Component
class ClaimDeadlineReminder {

    private static final Logger log = LoggerFactory.getLogger(ClaimDeadlineReminder.class);

    /** 截止前多少天开始提醒（设计：7 天）。 */
    static final Duration LEAD = Duration.ofDays(7);

    private final FulfillmentStore s;

    ClaimDeadlineReminder(FulfillmentStore s) {
        this.s = s;
    }

    /** 扫描并提醒，返回本次提醒的包裹数。 */
    int remind(int limit) {
        Instant now = s.now();
        List<PackageRow> due = s.packages.selectList(new QueryWrapper<PackageRow>()
                .eq("claim_status", ClaimStatus.NONE.name())
                .ne("status", PackageStatus.RECOVERED.name())
                .isNotNull("claim_deadline_at")
                .le("claim_deadline_at", FulfillmentStore.ldt(now.plus(LEAD)))
                .isNull("claim_reminded_at")
                .orderByAsc("claim_deadline_at")
                .last("LIMIT %d".formatted(limit)));
        int n = 0;
        for (PackageRow p : due) {
            int u = s.packages.update(
                    null,
                    new UpdateWrapper<PackageRow>()
                            .set("claim_reminded_at", FulfillmentStore.ldt(now))
                            .eq("package_no", p.packageNo)
                            .isNull("claim_reminded_at"));
            if (u == 0) {
                continue;
            }
            n++;
            log.warn(
                    "ALERT carrier claim deadline approaching: package={} delivery={} deadline={}",
                    p.packageNo,
                    p.bizNo,
                    FulfillmentStore.instant(p.claimDeadlineAt));
        }
        return n;
    }

    /** 待办口径：未提交、未找回、截止在 7 天内且未过期。 */
    long countDueSoon() {
        Instant now = s.now();
        return s.packages.selectCount(new QueryWrapper<PackageRow>()
                .eq("claim_status", ClaimStatus.NONE.name())
                .ne("status", PackageStatus.RECOVERED.name())
                .gt("claim_deadline_at", FulfillmentStore.ldt(now))
                .le("claim_deadline_at", FulfillmentStore.ldt(now.plus(LEAD))));
    }
}
