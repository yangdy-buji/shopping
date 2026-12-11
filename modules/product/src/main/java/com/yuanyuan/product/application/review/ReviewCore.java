package com.yuanyuan.product.application.review;

import com.yuanyuan.common.BizCoded;
import com.yuanyuan.common.DomainEvent;
import com.yuanyuan.common.config.SysConfig;
import com.yuanyuan.events.product.ReviewPublished;
import com.yuanyuan.events.product.ReviewRemoved;
import com.yuanyuan.product.application.ProductSupport;
import com.yuanyuan.product.domain.review.ReviewAutoModerator;
import com.yuanyuan.product.domain.review.ReviewRules;
import com.yuanyuan.product.infrastructure.review.ReviewEligibilityStore;
import com.yuanyuan.product.infrastructure.review.ReviewInteractionStore;
import com.yuanyuan.product.infrastructure.review.ReviewStore;
import com.yuanyuan.product.infrastructure.review.ReviewStore.MediaRow;
import com.yuanyuan.product.infrastructure.review.ReviewStore.ReviewRow;
import com.yuanyuan.product.infrastructure.review.ReviewStore.StatRow;
import java.time.Instant;
import java.time.LocalDateTime;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import tools.jackson.core.type.TypeReference;

/**
 * 评价子域的共用写操作（迭代 5 切片 5B）：自动审核留痕、按款重算汇总并发事件、图片下线、快照读写。
 * 不开事务，由调用方（买家、运营服务）的事务包住。
 */
@Component
class ReviewCore {

    private static final Logger log = LoggerFactory.getLogger(ReviewCore.class);

    static final String PENDING = "PENDING";
    static final String PUBLISHED = "PUBLISHED";
    static final String REJECTED = "REJECTED";
    static final String DELETED = "DELETED";

    private static final TypeReference<List<String>> STRINGS = new TypeReference<>() {};

    /** 订单行快照（标题、规格、图片）。 */
    record Snapshot(String title, String variantText, String image) {}

    final ProductSupport s;
    final ReviewStore store;
    final ReviewEligibilityStore eligibilities;
    final ReviewInteractionStore interactions;
    final ReviewMedia media;
    private final ApplicationEventPublisher events;
    private final ObjectProvider<SysConfig> config;

    ReviewCore(
            ProductSupport s,
            ReviewStore store,
            ReviewEligibilityStore eligibilities,
            ReviewInteractionStore interactions,
            ReviewMedia media,
            ApplicationEventPublisher events,
            ObjectProvider<SysConfig> config) {
        this.s = s;
        this.store = store;
        this.eligibilities = eligibilities;
        this.interactions = interactions;
        this.media = media;
        this.events = events;
        this.config = config;
    }

    LocalDateTime now() {
        return s.now();
    }

    Instant instant() {
        return s.instant();
    }

    Snapshot snapshot(String json) {
        Snapshot v = s.read(json, Snapshot.class);
        return v == null ? new Snapshot(null, null, null) : v;
    }

    List<String> codes(String json) {
        return json == null ? List.of() : s.readList(json, STRINGS);
    }

    int eligibleDays() {
        SysConfig c = config.getIfAvailable();
        return c == null ? 90 : Math.max(1, c.getInt("review.eligible-days", 90));
    }

    SysConfig config() {
        return config.getIfAvailable();
    }

    /** 自动审核（不读星级）并留痕；返回结果。 */
    ReviewAutoModerator.Outcome autoModerate(long reviewId, String content) {
        List<String> extra = List.of();
        SysConfig c = config.getIfAvailable();
        if (c != null) {
            try {
                extra = s.readList(c.getString("review.blocked-words", "[]"), STRINGS);
            } catch (RuntimeException e) {
                extra = List.of();
            }
        }
        ReviewAutoModerator.Outcome o = ReviewAutoModerator.moderate(content, extra);
        interactions.insertModeration(
                s.nextId(),
                reviewId,
                "AUTO",
                o.result().name(),
                s.write(o.ruleCodes()),
                ReviewAutoModerator.RULE_VERSION,
                null,
                null,
                now());
        return o;
    }

    /** 状态变化后：按款重算汇总；新发布发 ReviewPublished，下线发 ReviewRemoved（搜索按款重建评分）。 */
    StatRow afterChange(ReviewRow r, boolean wasPublished, boolean isPublished, String removedReason) {
        StatRow stat = store.recomputeStat(r.familyId(), now());
        if (isPublished && !wasPublished) {
            events.publishEvent(new ReviewPublished(
                    DomainEvent.newEventId(),
                    String.valueOf(r.id()),
                    instant(),
                    r.id(),
                    r.productId(),
                    r.familyId(),
                    r.sellerId(),
                    r.rating(),
                    ReviewRules.average(stat.ratingSum(), stat.reviewCount()),
                    stat.reviewCount(),
                    BizCoded.NONE));
        } else if (wasPublished && !isPublished) {
            events.publishEvent(new ReviewRemoved(
                    DomainEvent.newEventId(),
                    String.valueOf(r.id()),
                    instant(),
                    r.id(),
                    r.productId(),
                    r.familyId(),
                    removedReason,
                    BizCoded.NONE));
        }
        return stat;
    }

    /** 下线全部图片（对象删除；记录标 DELETED）。 */
    int dropMedia(long reviewId) {
        int n = 0;
        for (MediaRow m : store.media(reviewId)) {
            dropOne(m);
            n++;
        }
        store.setHasMedia(reviewId, false, now());
        return n;
    }

    /**
     * 下线一张图：记录标 DELETED；对象存储里的文件在事务提交后再删（变更 iteration-5 #833）。
     * 原来在事务里先删文件：事务随后回滚的话记录还指着已经不存在的图片，买家看到破图；并且慢的对象存储调用占着数据库连接与行锁。
     * 提交后删除失败只记 WARN——记录已是 DELETED、不再展示，剩下的是孤儿文件。没有事务时立即删。
     */
    void dropOne(MediaRow m) {
        store.setMedia(m.id(), DELETED, null, now());
        String objectKey = m.objectKey();
        String publicKey = media.publicKey(m.url());
        Runnable delete = () -> {
            try {
                media.delete(objectKey);
                media.delete(publicKey);
            } catch (RuntimeException e) {
                log.warn(
                        "review media object delete failed: media={} cause={}",
                        m.id(),
                        e.getClass().getSimpleName());
            }
        };
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    delete.run();
                }
            });
        } else {
            delete.run();
        }
    }
}
