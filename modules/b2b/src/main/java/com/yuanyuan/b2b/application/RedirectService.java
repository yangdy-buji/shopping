package com.yuanyuan.b2b.application;

import com.yuanyuan.b2b.api.B2bError;
import com.yuanyuan.b2b.api.ListingStatus;
import com.yuanyuan.b2b.api.RedirectAdminApi;
import com.yuanyuan.b2b.domain.RedirectRules;
import com.yuanyuan.b2b.domain.RedirectRules.Problem;
import com.yuanyuan.b2b.infrastructure.CategoryRepository;
import com.yuanyuan.b2b.infrastructure.ListingRepository;
import com.yuanyuan.b2b.infrastructure.RedirectRepository;
import com.yuanyuan.b2b.infrastructure.RedirectRepository.RedirectEntry;
import com.yuanyuan.common.BizException;
import com.yuanyuan.common.id.IdGenerator;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.Collection;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * 站点跳转的写入（设计 22-B2B 贸易站 §4.1，b2b-#42）：后台手工增删，以及商品上下架时的自动维护。
 *
 * <ul>
 *   <li>下架（人工或产品封禁）：两个商品页各写一条 301 到同语言的类目页（目录页锚点）；已有跳转指向这两个页面的改指类目页（不留链）。
 *   <li>重新上架：删掉来源是这两个商品页的跳转（否则快照因“遮住生成的页面”整份失败）。
 * </ul>
 *
 * <p>写之前锁整张跳转表（{@link RedirectRepository#lockAll}），链、环与上限的判断与写入串行。加锁顺序：展示内容行 → 跳转表 → 发布标记。
 */
@Service
class RedirectService implements RedirectAdminApi {

    static final String AUTO = RedirectKind.AUTO.name();
    static final String MANUAL = RedirectKind.MANUAL.name();

    private static final Logger log = LoggerFactory.getLogger(RedirectService.class);

    private final RedirectRepository redirects;
    private final ListingRepository listings;
    private final CategoryRepository categories;
    private final PublishRequests publishRequests;
    private final IdGenerator ids;
    private final Clock clock;

    RedirectService(
            RedirectRepository redirects,
            ListingRepository listings,
            CategoryRepository categories,
            PublishRequests publishRequests,
            IdGenerator ids,
            Clock clock) {
        this.redirects = redirects;
        this.listings = listings;
        this.categories = categories;
        this.publishRequests = publishRequests;
        this.ids = ids;
        this.clock = clock;
    }

    @Override
    @Transactional(readOnly = true)
    public List<B2bRedirectView> list() {
        return redirects.entries().stream().map(RedirectService::view).toList();
    }

    @Override
    @Transactional
    public long create(String fromPath, String toPath, long operatorId) {
        String from = fromPath == null ? null : fromPath.strip();
        String to = toPath == null ? null : toPath.strip();
        // 来源是商品页时先锁住那条展示内容（发布同样先锁它再删跳转），判“已上架”与发布串行
        boolean published = from != null
                && RedirectRules.listingSlug(from)
                        .flatMap(listings::lockBySlug)
                        .map(r -> ListingStatus.PUBLISHED.name().equals(r.status()))
                        .orElse(false);
        List<RedirectEntry> all = redirects.lockAll();
        if (from != null && all.stream().anyMatch(e -> e.fromPath().equals(from))) {
            throw new BizException(B2bError.B2B_REDIRECT_TAKEN);
        }
        Set<String> sources = all.stream().map(RedirectEntry::fromPath).collect(Collectors.toSet());
        Set<String> targets =
                all.stream().map(e -> RedirectRules.target(e.toPath())).collect(Collectors.toSet());
        RedirectRules.check(from, to, sources, targets, published).ifPresent(p -> {
            throw new BizException(error(p));
        });
        if (all.size() >= RedirectRules.MAX_REDIRECTS) {
            throw new BizException(B2bError.B2B_REDIRECT_LIMIT);
        }
        long id = ids.nextId();
        try {
            redirects.insert(id, from, to, MANUAL, operatorId, now());
        } catch (DuplicateKeyException e) {
            throw new BizException(B2bError.B2B_REDIRECT_TAKEN);
        }
        publishRequests.markDirty(operatorId);
        return id;
    }

    @Override
    @Transactional
    public void delete(long id, long operatorId) {
        redirects.lockAll();
        if (redirects.delete(id) == 0) {
            throw new BizException(B2bError.B2B_NOT_FOUND);
        }
        publishRequests.markDirty(operatorId);
    }

    /**
     * 展示内容已下架（同一事务、已锁展示内容行、在标记待发布之前调用）：两个商品页 → 同语言的类目页。
     *
     * @param operatorId 下架人；产品封禁自动下架为 0
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public void unpublished(Collection<ListingRepository.ListingRow> rows, long operatorId) {
        if (rows.isEmpty()) {
            return;
        }
        List<RedirectEntry> all = redirects.lockAll();
        LocalDateTime now = now();
        for (ListingRepository.ListingRow row : rows) {
            String category = categories
                    .find(row.categoryId())
                    .map(CategoryRepository.CategoryRow::slug)
                    .orElse(null);
            for (String page : RedirectRules.productPaths(row.slug())) {
                String to = RedirectRules.categoryPage(page, category);
                // 已有跳转落到这个商品页的，改指类目页：站点不接受链
                for (RedirectEntry e : all) {
                    if (!e.fromPath().equals(page)
                            && RedirectRules.target(e.toPath()).equals(page)) {
                        redirects.retarget(e.id(), to, false, now);
                    }
                }
                RedirectEntry same = all.stream()
                        .filter(e -> e.fromPath().equals(page))
                        .findFirst()
                        .orElse(null);
                if (same == null) {
                    redirects.insert(ids.nextId(), page, to, AUTO, operatorId, now);
                } else {
                    redirects.retarget(same.id(), to, true, now);
                }
            }
            all = redirects.lockAll();
            log.info("B2B 展示内容 {} 下架，商品页跳转到类目页 {}", row.id(), category);
        }
    }

    /** 展示内容已上架（同一事务、已锁展示内容行）：来源是它两个商品页的跳转作废。 */
    @Transactional(propagation = Propagation.MANDATORY)
    public void published(String slug) {
        redirects.lockAll();
        int n = redirects.deleteByFrom(RedirectRules.productPaths(slug));
        if (n > 0) {
            log.info("B2B 商品 {} 重新上架，删除 {} 条以它为来源的跳转", slug, n);
        }
    }

    private static B2bError error(Problem p) {
        return switch (p) {
            case INVALID -> B2bError.B2B_REDIRECT_INVALID;
            case LOOP -> B2bError.B2B_REDIRECT_LOOP;
            case SHADOWS_PAGE -> B2bError.B2B_REDIRECT_SHADOWS_PAGE;
        };
    }

    private static B2bRedirectView view(RedirectEntry e) {
        return new B2bRedirectView(
                e.id(),
                e.fromPath(),
                e.toPath(),
                RedirectKind.valueOf(e.kind()),
                e.createdBy(),
                instant(e.createdAt()),
                instant(e.updatedAt() == null ? e.createdAt() : e.updatedAt()));
    }

    private static Instant instant(LocalDateTime t) {
        return t.toInstant(ZoneOffset.UTC);
    }

    private LocalDateTime now() {
        return LocalDateTime.ofInstant(clock.instant(), ZoneOffset.UTC);
    }
}
