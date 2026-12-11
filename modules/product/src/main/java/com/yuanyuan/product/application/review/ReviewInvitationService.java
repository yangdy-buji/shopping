package com.yuanyuan.product.application.review;

import com.yuanyuan.common.BizCoded;
import com.yuanyuan.common.DomainEvent;
import com.yuanyuan.common.config.SysConfig;
import com.yuanyuan.events.product.ReviewInvitationDue;
import com.yuanyuan.product.infrastructure.review.ReviewEligibilityStore.EligibilityRow;
import java.time.Duration;
import java.time.LocalDateTime;
import java.util.List;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * 邀评与资格到期（设计“邀评：可评价后 3 天发一封邀请邮件，尊重买家的退订设置”；通知与统计 §2 每单最多 1 封；迭代 5 切片 5B）：
 * <ul>
 *   <li>扫 review_eligibility：OPEN、未邀请、eligible_from ≤ now − review.invite-delay、未过期，按子单分组；</li>
 *   <li>每单一个 ReviewInvitationDue（带可评价行与标题）；同款都已有本人主评时 alreadyReviewed = true（邮件改为“更新评价”）；</li>
 *   <li>整单 invited_at 用条件更新，并发实例只有一方发；买家点过“不再邀请评价”的由通知模块发送前拦截（统一偏好，变更 iteration-5 #157）；</li>
 *   <li>邀请对所有买家一致，不看任何评价倾向（FTC 16 CFR 465 不得选择性邀请）；</li>
 *   <li>到期：OPEN / REVIEWED 且 expires_at ≤ now → EXPIRED（读时也按 expires_at 判定）；过期满 30 天的资格行与处理完满 2 年的举报删除
 *       （data_inventory 留存口径）。</li>
 * </ul>
 * 每单一个短事务（TransactionTemplate），事件与 invited_at 同事务落库。
 */
@Service
class ReviewInvitationService {

    static final int BATCH = 200;

    private final ReviewCore core;
    private final ReviewInvitationTokens tokens;
    private final ApplicationEventPublisher events;
    private final TransactionTemplate tx;

    ReviewInvitationService(
            ReviewCore core, ReviewInvitationTokens tokens, ApplicationEventPublisher events, TransactionTemplate tx) {
        this.core = core;
        this.tokens = tokens;
        this.events = events;
        this.tx = tx;
    }

    /** 返回发出的邀评事件数。 */
    int inviteDue() {
        SysConfig c = core.config();
        if (c != null && !c.getBoolean("review.invite-enabled", true)) {
            return 0;
        }
        Duration delay = c == null ? Duration.ofDays(3) : c.getDuration("review.invite-delay", Duration.ofDays(3));
        LocalDateTime now = core.now();
        int sent = 0;
        for (String orderNo : core.eligibilities.inviteDueOrders(now.minus(delay), now, BATCH)) {
            Boolean ok = tx.execute(st -> inviteOrder(orderNo));
            if (Boolean.TRUE.equals(ok)) {
                sent++;
            }
        }
        return sent;
    }

    boolean inviteOrder(String orderNo) {
        LocalDateTime now = core.now();
        List<EligibilityRow> rows = core.eligibilities.eligibilitiesOfOrder(orderNo).stream()
                .filter(e -> "OPEN".equals(e.status())
                        && e.invitedAt() == null
                        && e.expiresAt().isAfter(now))
                .toList();
        if (rows.isEmpty() || core.eligibilities.markInvited(orderNo, now) == 0) {
            return false;
        }
        long userId = rows.get(0).userId();
        boolean allReviewed = rows.stream()
                .allMatch(e -> core.store
                        .reviewOf(userId, e.familyId(), 0, false)
                        .filter(r -> !ReviewCore.DELETED.equals(r.status()))
                        .isPresent());
        events.publishEvent(new ReviewInvitationDue(
                DomainEvent.newEventId(),
                orderNo,
                core.instant(),
                userId,
                orderNo,
                rows.stream()
                        .map(e -> new ReviewInvitationDue.Item(
                                e.itemId(),
                                e.productId(),
                                core.snapshot(e.offerSnapshot()).title()))
                        .toList(),
                allReviewed,
                tokens.issue(userId),
                BizCoded.NONE));
        return true;
    }

    int expire() {
        int total = 0;
        int n;
        do {
            n = tx.execute(st -> core.eligibilities.expireEligibilities(core.now(), 500));
            total += n;
        } while (n == 500);
        int purged;
        do {
            purged = tx.execute(st -> core.eligibilities.purgeExpired(core.now(), 500));
            total += purged;
        } while (purged >= 500);
        return total;
    }
}
