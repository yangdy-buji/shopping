package com.yuanyuan.b2b.application;

import com.yuanyuan.b2b.api.B2bError;
import com.yuanyuan.b2b.api.PublishFailCode;
import com.yuanyuan.b2b.api.PublishRunStatus;
import com.yuanyuan.b2b.api.PublishTrigger;
import com.yuanyuan.b2b.api.SitePublishApi;
import com.yuanyuan.b2b.domain.SnapshotModel;
import com.yuanyuan.b2b.infrastructure.PublishRequestRepository;
import com.yuanyuan.b2b.infrastructure.PublishRequestRepository.RequestRow;
import com.yuanyuan.b2b.infrastructure.PublishRunRepository;
import com.yuanyuan.b2b.infrastructure.PublishRunRepository.RunRow;
import com.yuanyuan.common.BizException;
import com.yuanyuan.common.CommonError;
import com.yuanyuan.common.PageQuery;
import com.yuanyuan.common.PageResult;
import com.yuanyuan.common.id.IdGenerator;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 发布请求、回滚与查询。只写 b2b_publish_run，真正的构建由 {@link SitePublisher} 在 worker 里做。
 * 建记录前先锁 b2b_publish_request 行，所以同一时刻只会有一条 BUILDING。
 */
@Service
class SitePublishService implements SitePublishApi {

    private final PublishRunRepository runs;
    private final PublishRequestRepository requests;
    private final PublishAvailability availability;
    private final IdGenerator ids;
    private final Clock clock;

    SitePublishService(
            PublishRunRepository runs,
            PublishRequestRepository requests,
            PublishAvailability availability,
            IdGenerator ids,
            Clock clock) {
        this.runs = runs;
        this.requests = requests;
        this.availability = availability;
        this.ids = ids;
        this.clock = clock;
    }

    @Override
    @Transactional
    public long request(long operatorId) {
        requireAvailable();
        lockIdle();
        long id = ids.nextId();
        runs.insert(id, PublishTrigger.MANUAL, operatorId, null, null, null, null, now());
        return id;
    }

    @Override
    @Transactional
    public long rollback(String catalogVersion, long operatorId) {
        String target = catalogVersion == null ? "" : catalogVersion.strip();
        if (!SnapshotModel.VERSION.matcher(target).matches()) {
            throw new BizException(CommonError.COMMON_INVALID_ARGUMENT);
        }
        requireAvailable();
        RequestRow req = lockIdle();
        if (!runs.everLive(target)) {
            throw new BizException(B2bError.B2B_NOT_FOUND);
        }
        long id = ids.nextId();
        runs.insert(
                id,
                PublishTrigger.ROLLBACK,
                operatorId,
                target,
                req.generation(),
                "rollback to " + target,
                null,
                now());
        return id;
    }

    @Override
    @Transactional(readOnly = true)
    public PublishStatusView status() {
        RequestRow req = requests.get();
        RunRow rollback = runs.currentRollback().orElse(null);
        return new PublishStatusView(
                availability.enabled(),
                availability.configured(),
                req.dirty(),
                instant(req.dirtySince()),
                runs.current().map(SitePublishService::view).orElse(null),
                runs.latest().map(SitePublishService::view).orElse(null),
                runs.latestLive().map(RunRow::snapshotVersion).orElse(null),
                req.forced(),
                rollback != null,
                rollback != null && req.dirty() && runs.hashUnknownSince(rollback.id()));
    }

    @Override
    @Transactional(readOnly = true)
    public PageResult<PublishRunView> runs(PageQuery page) {
        long total = runs.count();
        return PageResult.of(
                total == 0
                        ? java.util.List.of()
                        : runs.page(page.size(), page.offset()).stream()
                                .map(SitePublishService::view)
                                .toList(),
                total,
                page);
    }

    private void requireAvailable() {
        if (!availability.available()) {
            throw new BizException(B2bError.B2B_PUBLISH_DISABLED);
        }
    }

    /** 锁住请求行并确认没有排队或构建中的发布。 */
    private RequestRow lockIdle() {
        RequestRow req = requests.lock();
        if (runs.building().isPresent()) {
            throw new BizException(B2bError.B2B_PUBLISH_RUNNING);
        }
        return req;
    }

    private LocalDateTime now() {
        return LocalDateTime.ofInstant(clock.instant(), ZoneOffset.UTC);
    }

    /** 失败原因的分类（“CODE: 说明”的前半段）；旧版本写的未知分类按 INTERNAL_ERROR。 */
    static PublishFailCode failCode(String reason) {
        if (reason == null) {
            return null;
        }
        try {
            return PublishFailCode.valueOf(reason.split(":", 2)[0]);
        } catch (IllegalArgumentException e) {
            return PublishFailCode.INTERNAL_ERROR;
        }
    }

    private static PublishRunView view(RunRow r) {
        String[] parts = r.failReason() == null ? new String[0] : r.failReason().split(": ", 2);
        return new PublishRunView(
                r.id(),
                r.snapshotVersion(),
                r.contentSha256(),
                PublishRunStatus.valueOf(r.status()),
                PublishTrigger.valueOf(r.triggerType()),
                r.triggerBy(),
                instant(r.requestedAt()),
                instant(r.buildingAt()),
                instant(r.liveAt()),
                failCode(r.failReason()),
                parts.length > 1 ? parts[1] : null);
    }

    private static Instant instant(LocalDateTime t) {
        return t == null ? null : t.toInstant(ZoneOffset.UTC);
    }
}
