package com.yuanyuan.product.application.review;

import com.yuanyuan.events.user.PrivacyRequestCreated;
import com.yuanyuan.product.api.CustomerReviewModerationApi;
import com.yuanyuan.product.infrastructure.review.ReviewStore;
import com.yuanyuan.user.api.LegalHoldApi;
import com.yuanyuan.user.api.PrivacyTaskApi;
import com.yuanyuan.user.api.PrivacyTaskApi.PrivacyTaskReport;
import com.yuanyuan.user.api.PrivacyTaskApi.TaskAction;
import com.yuanyuan.user.api.PrivacyTaskApi.TaskStatus;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.modulith.events.ApplicationModuleListener;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * 评价的隐私处理器（设计“评价中的个人信息纳入隐私权利请求：用户要求删除时，评价一并删除或匿名化”；迭代 5 切片 5B，变更 iteration-5 #46；
 * 机制同 payment / cs 处理器）：消费 PrivacyRequestCreated（modules 含 product），执行后经 PrivacyTaskApi.reportTask 回执。
 * <ul>
 *   <li>EXPORT：回执评价条数（内容由 web-buyer 导出时经 CustomerReviewApi.exportForPrivacy 汇总）；</li>
 *   <li>DELETE：法律保留中跳过并注明；否则全部评价匿名化（正文与昵称清空、DELETED、图片删除、历史版本删除）、投票与举报删除、
 *       资格与邀评退出记录删除，评分汇总按款重算并发 ReviewRemoved。</li>
 * </ul>
 */
@Component
class ReviewPrivacyHandler {

    static final String MODULE = "product";
    static final String HELD = "Reviews under a legal hold are kept";

    private static final Logger log = LoggerFactory.getLogger(ReviewPrivacyHandler.class);

    private final CustomerReviewModerationApi moderation;
    private final ReviewStore store;
    private final PrivacyTaskApi tasks;
    private final LegalHoldApi holds;
    private final TransactionTemplate tx;

    ReviewPrivacyHandler(
            CustomerReviewModerationApi moderation,
            ReviewStore store,
            PrivacyTaskApi tasks,
            LegalHoldApi holds,
            TransactionTemplate tx) {
        this.moderation = moderation;
        this.store = store;
        this.tasks = tasks;
        this.holds = holds;
        this.tx = tx;
    }

    @ApplicationModuleListener(propagation = Propagation.NOT_SUPPORTED)
    void on(PrivacyRequestCreated e) {
        if (e.modules() == null || !e.modules().contains(MODULE)) {
            return;
        }
        TaskAction action = TaskAction.valueOf(e.action());
        if (action == TaskAction.CORRECT) {
            return;
        }
        tx.executeWithoutResult(st -> tasks.reportTask(run(e, action)));
    }

    PrivacyTaskReport run(PrivacyRequestCreated e, TaskAction action) {
        long userId = e.userId();
        if (userId <= 0) {
            return report(e, action, TaskStatus.DONE, null, 0);
        }
        if (action == TaskAction.EXPORT) {
            return report(e, action, TaskStatus.DONE, null, (int) store.countReviewsOfUser(userId));
        }
        if (holds.isHeld(LegalHoldApi.SCOPE_USER, String.valueOf(userId))) {
            return report(e, action, TaskStatus.DONE, HELD, 0);
        }
        int n = moderation.deleteForPrivacy(userId);
        log.info("privacy {}: reviews anonymized ({} rows)", e.requestNo(), n);
        return report(e, action, TaskStatus.DONE, null, n);
    }

    private static PrivacyTaskReport report(
            PrivacyRequestCreated e, TaskAction action, TaskStatus status, String retained, int rows) {
        return new PrivacyTaskReport(e.requestNo(), MODULE, action, status, retained, rows, null);
    }
}
