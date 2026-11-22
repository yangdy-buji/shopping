package com.yuanyuan.growth.application;

import com.yuanyuan.agent.api.ActionSubmitResult;
import com.yuanyuan.agent.api.AgentError;
import com.yuanyuan.agent.api.InboxApi.InboxItemView;
import com.yuanyuan.agent.api.RejectReason;
import com.yuanyuan.common.BizException;
import com.yuanyuan.growth.api.GrowthError;
import com.yuanyuan.growth.api.PostAdminApi.ReviewCommand;
import com.yuanyuan.growth.api.PostAdminApi.ScheduleCommand;
import com.yuanyuan.growth.api.PostAdminApi.SubmitCommand;
import com.yuanyuan.growth.api.PostStatus;
import com.yuanyuan.growth.infrastructure.GrowthRepository;
import com.yuanyuan.growth.infrastructure.GrowthRepository.PostRow;
import com.yuanyuan.growth.infrastructure.LinkageRepository;
import java.time.Instant;
import java.util.Optional;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * 帖子审核与重新排期经动作网关（平台 SPI 计划 AGW；G2 #714、G4 #762 的遗留）：
 *
 * <ul>
 *   <li>提交审核：开关 {@code agent.gateway} 关闭时 AGT_GATEWAY_DISABLED（不改帖子）；自动检查通过 → IN_REVIEW → 提交 {@code post.publish}（L1 进「待我处理」）；
 *   <li>审核通过（帖子页按钮）= 批准该帖子待处理的收件箱条目（先记审核意见）；条目丢失（如网关打开前已提交的帖子）时按同一幂等键补交再批准；
 *   <li>驳回（帖子页按钮）同时驳回收件箱条目；
 *   <li>重新排期：恢复可售时由规则提交 {@code post.resume}（来源 ROLE:system，L1）；帖子页「重新排期」= 批准该条目（指定了时间时为修改后批准）。
 * </ul>
 */
@Component
public class PostGatewayFlow {

    private static final Logger log = LoggerFactory.getLogger(PostGatewayFlow.class);

    /** {@code post.publish} 的输入：帖子与这一轮的提交时间（毫秒）。 */
    public record PublishRequest(long postId, long submittedAtMs) {}

    /** {@code post.resume} 的输入：帖子、这一次暂停的时间（毫秒）、可选的统一发布时间。 */
    public record ResumeRequest(long postId, long pausedAtMs, Instant scheduledAt) {}

    /** {@code post.variant.retry} 的输入：发布失败的变体与失败时间（毫秒）。 */
    public record RetryRequest(long postId, long variantId, long failedAtMs) {}

    private final PostReviewService review;
    private final GrowthGateway gateway;
    private final GrowthRepository repo;
    private final LinkageRepository linkage;
    private final TransactionTemplate tx;
    private final TransactionTemplate fresh;
    private final tools.jackson.databind.json.JsonMapper json =
            tools.jackson.databind.json.JsonMapper.builder().build();

    PostGatewayFlow(
            PostReviewService review,
            GrowthGateway gateway,
            GrowthRepository repo,
            LinkageRepository linkage,
            TransactionTemplate tx,
            PlatformTransactionManager txManager) {
        this.review = review;
        this.gateway = gateway;
        this.repo = repo;
        this.linkage = linkage;
        this.tx = tx;
        this.fresh = new TransactionTemplate(txManager);
        this.fresh.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
    }

    public void submit(SubmitCommand cmd) {
        if (!gateway.enabled()) {
            throw new BizException(AgentError.AGT_GATEWAY_DISABLED);
        }
        review.submit(cmd);
        PostRow p = find(cmd.postId());
        try {
            gateway.submit(
                    GrowthGateway.POST_PUBLISH,
                    GrowthGateway.post(p.id()),
                    new PublishRequest(p.id(), PostReviewService.millis(p.submittedAt())),
                    "USER:" + cmd.operatorId());
        } catch (RuntimeException e) {
            // 帖子已在审核中：审核通过时会按同一幂等键补交
            log.warn("帖子 {} 提交到动作网关失败：{}", p.id(), e.toString());
        }
    }

    public void approve(ReviewCommand cmd) {
        PostRow p = find(cmd.postId());
        if (p.version() != cmd.expectedVersion()) {
            throw new BizException(GrowthError.GRW_VERSION_CONFLICT);
        }
        if (PostStatus.valueOf(p.status()) != PostStatus.IN_REVIEW || p.submittedAt() == null) {
            throw new BizException(GrowthError.GRW_POST_STATE);
        }
        long itemId = item(
                GrowthGateway.POST_PUBLISH,
                GrowthGateway.post(p.id()),
                new PublishRequest(p.id(), PostReviewService.millis(p.submittedAt())),
                cmd.operatorId());
        if (itemId == 0L) {
            return;
        }
        tx.executeWithoutResult(s -> {
            review.saveReviewNote(p.id(), cmd.note());
            gateway.inbox().approve(itemId, cmd.operatorId());
        });
    }

    public void reject(ReviewCommand cmd) {
        tx.executeWithoutResult(s -> {
            review.reject(cmd);
            gateway.pending(GrowthGateway.POST_PUBLISH, GrowthGateway.post(cmd.postId()))
                    .ifPresent(i -> gateway.inbox().reject(i.id(), RejectReason.OTHER, cmd.note(), cmd.operatorId()));
        });
    }

    public void resume(ScheduleCommand cmd) {
        PostRow p = find(cmd.postId());
        if (p.version() != cmd.expectedVersion()) {
            throw new BizException(GrowthError.GRW_VERSION_CONFLICT);
        }
        Optional<Long> pausedAt = linkage.pauseInfo(p.id())
                .map(LinkageRepository.PauseInfo::pausedAt)
                .map(PostReviewService::millis);
        if (PostStatus.valueOf(p.status()) != PostStatus.PAUSED || pausedAt.isEmpty()) {
            throw new BizException(GrowthError.GRW_POST_STATE);
        }
        ResumeRequest base = new ResumeRequest(p.id(), pausedAt.get(), null);
        long itemId = item(GrowthGateway.POST_RESUME, GrowthGateway.post(p.id()), base, cmd.operatorId());
        if (itemId == 0L) {
            return;
        }
        if (cmd.scheduledAt() == null) {
            gateway.inbox().approve(itemId, cmd.operatorId());
        } else {
            gateway.inbox()
                    .approveWithEdit(
                            itemId,
                            json.writeValueAsString(new ResumeRequest(p.id(), pausedAt.get(), cmd.scheduledAt())),
                            cmd.operatorId());
        }
    }

    /**
     * 恢复可售的建议（OfferPauseService 记 resume_suggested_at 时调用）：事务提交后另起事务提交 {@code post.resume}（来源 ROLE:system）。开关关闭或提交失败
     * 只记日志（工作台待办 GROWTH_RESUME_SUGGESTED 照常）。
     */
    void suggestResume(long postId) {
        Runnable run = () -> {
            if (!gateway.enabled()) {
                return;
            }
            try {
                fresh.executeWithoutResult(s -> linkage.pauseInfo(postId)
                        .filter(i -> i.pausedAt() != null)
                        .ifPresent(i -> gateway.submit(
                                GrowthGateway.POST_RESUME,
                                GrowthGateway.post(postId),
                                new ResumeRequest(postId, PostReviewService.millis(i.pausedAt()), null),
                                GrowthGateway.SYSTEM)));
            } catch (RuntimeException e) {
                log.warn("帖子 {} 的重新排期建议提交到动作网关失败：{}", postId, e.toString());
            }
        };
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    run.run();
                }
            });
        } else {
            run.run();
        }
    }

    /**
     * 对象上待批准的条目；没有时（网关打开前提交的、提交失败的）按同一幂等键补交（来源为当前员工）。补交后已直接生效（L2 以上）返回 0。
     */
    private long item(String action, String target, Object input, long operatorId) {
        Optional<InboxItemView> pending = gateway.pending(action, target);
        if (pending.isPresent()) {
            return pending.get().id();
        }
        if (!gateway.enabled()) {
            throw new BizException(AgentError.AGT_GATEWAY_DISABLED);
        }
        ActionSubmitResult r = gateway.submit(action, target, input, "USER:" + operatorId);
        if ("EXECUTED".equals(r.status())) {
            return 0L;
        }
        if ("REJECTED".equals(r.status()) || r.inboxItemId() == null) {
            throw new BizException(GrowthError.GRW_POST_STATE);
        }
        return r.inboxItemId();
    }

    private PostRow find(long postId) {
        return repo.findPost(postId).orElseThrow(() -> new BizException(GrowthError.GRW_POST_NOT_FOUND));
    }
}
