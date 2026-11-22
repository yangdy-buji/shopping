package com.yuanyuan.growth.application;

import com.yuanyuan.growth.infrastructure.GrowthRepository;
import com.yuanyuan.growth.infrastructure.GrowthRepository.PostRow;
import com.yuanyuan.growth.infrastructure.LinkageRepository;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * 商品不可售暂停排期帖、恢复可售后建议重新排期（平台 SPI 计划 G4 步骤 1）。在监听器的事务里执行。
 *
 * <p>暂停：引用该商品、已审核通过（APPROVED / SCHEDULED）的帖子置 PAUSED（记原因），未执行的发布任务（PENDING、MANUAL_DUE）置 CANCELLED，
 * 排队中的变体置 PAUSED；执行中（RUNNING）的任务由执行器核对帖子状态后自行取消（G3 #746），已发出的不动；不改 version。
 * 一个 offer 下架不等于商品不可售（同商品可能还有别的在售 offer）：先按商品重判（{@link ProductFacts}：在售且可售库存 &gt; 0 视为可售），
 * 确实不可售才暂停；供应链的成本暂停与供应商下架（offer 仍在售）直接暂停。恢复：不自动恢复，引用商品全部在售且可售库存不低于
 * {@code growth.stock.min-for-post}（与重新排期时的检查同一门槛）时记 {@code resume_suggested_at}（工作台待办 GROWTH_RESUME_SUGGESTED），并在事务提交后
 * 经动作网关提交 {@code post.resume}（AGW，L1 进「待我处理」）；运营在收件箱批准或在帖子页一键重新排期（{@code PostAdminApi.resume}，即批准该条目）。
 */
@Service
class OfferPauseService {

    private static final Logger log = LoggerFactory.getLogger(OfferPauseService.class);

    static final List<String> PAUSABLE = List.of("APPROVED", "SCHEDULED");

    private final GrowthRepository growth;
    private final LinkageRepository repo;
    private final ProductFacts facts;
    private final GrowthSettings settings;
    private final Clock clock;
    private final PostGatewayFlow gateway;

    OfferPauseService(
            GrowthRepository growth,
            LinkageRepository repo,
            ProductFacts facts,
            GrowthSettings settings,
            Clock clock,
            PostGatewayFlow gateway) {
        this.growth = growth;
        this.repo = repo;
        this.facts = facts;
        this.settings = settings;
        this.clock = clock;
        this.gateway = gateway;
    }

    /** 商品侧不可售（下架、禁售、无货）：按商品重判后暂停。@return 被暂停的帖子数 */
    @Transactional(propagation = Propagation.MANDATORY)
    int unavailable(long productId, String cause) {
        if (sellable(productId)) {
            log.info("商品 {} 收到 {}，但仍有在售可售的 offer，不暂停帖子", productId, cause);
            return 0;
        }
        return paused(productId, cause);
    }

    /** offer 对应的商品 id（去重，不存在的 offer 跳过）。 */
    List<Long> productsOf(List<Long> offerIds) {
        return facts.productsOfOffers(offerIds);
    }

    /** 直接暂停（供应链的成本暂停、供应商下架：offer 仍在售，但不应继续引流）。@return 被暂停的帖子数 */
    @Transactional(propagation = Propagation.MANDATORY)
    int paused(long productId, String cause) {
        LocalDateTime now = now();
        String reason = cause + ":" + productId;
        int n = 0;
        for (Long postId : repo.postsReferencing(productId, PAUSABLE)) {
            PostRow p = growth.findPostForUpdate(postId).orElse(null);
            if (p == null || !PAUSABLE.contains(p.status())) {
                continue;
            }
            if (repo.markPaused(postId, reason, now) == 1) {
                int tasks = repo.cancelUnexecutedTasks(postId, "PAUSED:" + reason, now);
                repo.pauseVariants(postId, now);
                n++;
                log.info("帖子 {} 因商品 {} 不可售（{}）暂停，撤出 {} 个未执行的发布任务", postId, productId, cause, tasks);
            }
        }
        // 已暂停、已建议恢复的帖子：商品又不可售，撤回建议
        for (Long postId : repo.postsReferencing(productId, List.of("PAUSED"))) {
            repo.clearResumeSuggestion(postId, now);
        }
        return n;
    }

    /** @return 记了恢复建议的帖子数 */
    @Transactional(propagation = Propagation.MANDATORY)
    int available(long productId) {
        List<Long> paused = repo.postsReferencing(productId, List.of("PAUSED"));
        if (paused.isEmpty() || !resumable(productId)) {
            return 0;
        }
        LocalDateTime now = now();
        int n = 0;
        for (Long postId : paused) {
            PostRow p = growth.findPost(postId).orElse(null);
            if (p == null) {
                continue;
            }
            List<Long> pids = GrowthJson.longs(p.productIdsJson());
            if (pids.stream().allMatch(this::resumable) && repo.suggestResume(postId, now) == 1) {
                n++;
                gateway.suggestResume(postId);
                log.info("帖子 {} 引用的商品已恢复可售，建议重新排期", postId);
            }
        }
        return n;
    }

    /** 仍可售（不暂停）：在售且可售库存 &gt; 0。 */
    private boolean sellable(long productId) {
        ProductFacts.Fact f = facts.load(List.of(productId)).get(productId);
        return f != null && f.onSale() && f.sellable().compareTo(BigDecimal.ZERO) > 0;
    }

    /** 可以建议重新排期：与重新排期时的自动检查同一门槛（在售且可售库存 ≥ growth.stock.min-for-post），免得建议了也排不上。 */
    private boolean resumable(long productId) {
        ProductFacts.Fact f = facts.load(List.of(productId)).get(productId);
        return f != null && f.onSale() && f.sellable().compareTo(BigDecimal.valueOf(settings.minStockForPost())) >= 0;
    }

    private LocalDateTime now() {
        return LocalDateTime.ofInstant(clock.instant(), ZoneOffset.UTC);
    }
}
