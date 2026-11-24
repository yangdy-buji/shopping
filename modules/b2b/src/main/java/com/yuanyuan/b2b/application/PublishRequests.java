package com.yuanyuan.b2b.application;

import com.yuanyuan.b2b.infrastructure.PublishRequestRepository;
import java.time.Clock;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/** 站点发布去抖标记（b2b_publish_request）：类目、知识库、商品展示内容的写操作在同一事务里标记“有变更待发布”。 */
@Component
public class PublishRequests {

    private final PublishRequestRepository repo;
    private final Clock clock;

    PublishRequests(PublishRequestRepository repo, Clock clock) {
        this.repo = repo;
        this.clock = clock;
    }

    /** 必须在写操作的事务里调用。 */
    @Transactional(propagation = Propagation.MANDATORY)
    public void markDirty(long operatorId) {
        repo.markDirty(operatorId, LocalDateTime.ofInstant(clock.instant(), ZoneOffset.UTC));
    }

    /** 系统触发（产品封禁自动下架，线上没有它）：requested_by 记空。必须在写操作的事务里调用。 */
    @Transactional(propagation = Propagation.MANDATORY)
    public void markDirtyBySystem() {
        repo.markDirty(null, LocalDateTime.ofInstant(clock.instant(), ZoneOffset.UTC));
    }

    /** 产品封禁：强制发布（不等去抖，也不受“站点停在回滚版本”影响），requested_by 记空。必须在事务里调用。 */
    @Transactional(propagation = Propagation.MANDATORY)
    public void markForced(String reason) {
        repo.markForced(reason, LocalDateTime.ofInstant(clock.instant(), ZoneOffset.UTC));
    }
}
