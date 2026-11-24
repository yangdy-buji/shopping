package com.yuanyuan.b2b.application;

import com.yuanyuan.b2b.api.B2bError;
import com.yuanyuan.b2b.api.Bilingual;
import com.yuanyuan.b2b.api.CategoryAdminApi;
import com.yuanyuan.b2b.domain.CategoryRules;
import com.yuanyuan.b2b.domain.MediaKeys;
import com.yuanyuan.b2b.domain.SlugRules;
import com.yuanyuan.b2b.infrastructure.CategoryRepository;
import com.yuanyuan.b2b.infrastructure.CategoryRepository.CategoryRow;
import com.yuanyuan.b2b.infrastructure.CategoryRepository.RelRow;
import com.yuanyuan.common.BizException;
import com.yuanyuan.common.CommonError;
import com.yuanyuan.common.id.IdGenerator;
import com.yuanyuan.product.api.CatalogAdminApi;
import com.yuanyuan.product.api.CatalogAdminApi.CategoryNode;
import java.time.Clock;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** B2B 展示类目。slug 唯一靠唯一键（并发安全）；绑定的前台类目只能是 product 域的叶子类目。 */
@Service
class B2bCategoryService implements CategoryAdminApi {

    private final CategoryRepository repo;
    private final CatalogAdminApi catalog;
    private final B2bSettings settings;
    private final PublishRequests publishRequests;
    private final IdGenerator ids;
    private final Clock clock;

    B2bCategoryService(
            CategoryRepository repo,
            CatalogAdminApi catalog,
            B2bSettings settings,
            PublishRequests publishRequests,
            IdGenerator ids,
            Clock clock) {
        this.repo = repo;
        this.catalog = catalog;
        this.settings = settings;
        this.publishRequests = publishRequests;
        this.ids = ids;
        this.clock = clock;
    }

    @Override
    @Transactional
    public long save(SaveB2bCategoryCommand cmd) {
        validate(cmd);
        // 启用的类目保存后直接上站（没有单独的发布），所以保存时就查
        requireClean(cmd.name(), cmd.intro(), blankToNull(cmd.coverKey()) == null ? null : cmd.coverAlt());
        List<Long> categoryIds = leafOnly(cmd.categoryIds());
        String name = B2bJson.write(cmd.name());
        String intro = B2bJson.write(cmd.intro());
        String coverKey = blankToNull(cmd.coverKey());
        String coverAlt = coverKey == null ? null : B2bJson.write(cmd.coverAlt());
        LocalDateTime now = now();
        long id;
        try {
            if (cmd.id() == null) {
                id = ids.nextId();
                repo.insert(id, cmd.slug(), name, intro, coverKey, coverAlt, cmd.sort(), cmd.operatorId(), now);
            } else {
                id = cmd.id();
                if (cmd.version() == null) {
                    throw new BizException(CommonError.COMMON_INVALID_ARGUMENT);
                }
                // 先锁类目行：发布展示内容锁同一行，二者串行
                CategoryRow cur = repo.findForUpdate(id).orElseThrow(() -> new BizException(B2bError.B2B_NOT_FOUND));
                if (cur.version() != cmd.version()) {
                    throw new BizException(B2bError.B2B_CONFLICT);
                }
                if (cur.enabled()
                        && !CategoryRules.complete(cmd.name(), cmd.intro(), coverKey, cmd.coverAlt())
                        && repo.publishedListingCount(id) > 0) {
                    throw new BizException(B2bError.B2B_CATEGORY_IN_USE);
                }
                int rows = repo.update(
                        id,
                        cmd.version(),
                        cmd.slug(),
                        name,
                        intro,
                        coverKey,
                        coverAlt,
                        cmd.sort(),
                        cmd.operatorId(),
                        now);
                if (rows == 0) {
                    throw new BizException(B2bError.B2B_CONFLICT);
                }
            }
        } catch (DuplicateKeyException e) {
            throw new BizException(B2bError.B2B_SLUG_TAKEN);
        }
        repo.replaceRels(id, categoryIds, now);
        publishRequests.markDirty(cmd.operatorId());
        return id;
    }

    @Override
    @Transactional
    public void setEnabled(long id, int version, boolean enabled, long operatorId) {
        // 先锁类目行再数已发布的展示内容：发布展示内容（T3）锁同一行，二者串行
        CategoryRow cur = repo.findForUpdate(id).orElseThrow(() -> new BizException(B2bError.B2B_NOT_FOUND));
        if (enabled && !cur.enabled()) {
            // 词表可能在保存之后改过
            requireClean(B2bJson.read(cur.name()), B2bJson.read(cur.intro()), B2bJson.read(cur.coverAlt()));
        }
        if (!enabled && repo.publishedListingCount(id) > 0) {
            throw new BizException(B2bError.B2B_CATEGORY_IN_USE);
        }
        if (repo.setEnabled(id, version, enabled, operatorId, now()) == 0) {
            throw new BizException(B2bError.B2B_CONFLICT);
        }
        publishRequests.markDirty(operatorId);
    }

    @Override
    @Transactional(readOnly = true)
    public List<B2bCategoryView> list() {
        Map<Long, List<Long>> rels = new HashMap<>();
        for (RelRow r : repo.allRels()) {
            rels.computeIfAbsent(r.b2bCategoryId(), k -> new ArrayList<>()).add(r.categoryId());
        }
        return repo.list().stream()
                .map(r -> view(r, rels.getOrDefault(r.id(), List.of())))
                .toList();
    }

    @Override
    @Transactional(readOnly = true)
    public B2bCategoryView get(long id) {
        CategoryRow r = repo.find(id).orElseThrow(() -> new BizException(B2bError.B2B_NOT_FOUND));
        return view(r, repo.relsOf(id));
    }

    private static B2bCategoryView view(CategoryRow r, List<Long> categoryIds) {
        return new B2bCategoryView(
                r.id(),
                r.version(),
                r.slug(),
                B2bJson.read(r.name()),
                B2bJson.read(r.intro()),
                r.coverKey(),
                B2bJson.read(r.coverAlt()),
                r.sort(),
                r.enabled(),
                categoryIds,
                r.updatedAt().toInstant(ZoneOffset.UTC));
    }

    private void requireClean(Bilingual name, Bilingual intro, Bilingual coverAlt) {
        if (!CategoryRules.blockedHits(settings.blockedTerms(), name, intro, coverAlt)
                .isEmpty()) {
            throw new BizException(B2bError.B2B_CONTENT_BLOCKED);
        }
    }

    private static void validate(SaveB2bCategoryCommand cmd) {
        if (!SlugRules.isValid(cmd.slug(), 64) || !complete(cmd.name()) || !complete(cmd.intro())) {
            throw new BizException(CommonError.COMMON_INVALID_ARGUMENT);
        }
        String coverKey = blankToNull(cmd.coverKey());
        if (coverKey != null && (!MediaKeys.valid(coverKey) || !complete(cmd.coverAlt()))) {
            // 有封面时 key 须是公开图片、双语替代文本必填
            throw new BizException(CommonError.COMMON_INVALID_ARGUMENT);
        }
    }

    private static boolean complete(Bilingual b) {
        return b != null && b.complete();
    }

    private static String blankToNull(String s) {
        return s == null || s.isBlank() ? null : s.strip();
    }

    /** 只允许 product 域的叶子类目；其余（含不存在的）按“未找到”。 */
    private List<Long> leafOnly(List<Long> requested) {
        if (requested == null || requested.isEmpty()) {
            return List.of();
        }
        Set<Long> leaves = new HashSet<>();
        collectLeaves(catalog.getCategoryTree(), leaves);
        Set<Long> distinct = new LinkedHashSet<>(requested);
        for (Long id : distinct) {
            if (id == null || !leaves.contains(id)) {
                throw new BizException(B2bError.B2B_NOT_FOUND);
            }
        }
        return new ArrayList<>(distinct);
    }

    private static void collectLeaves(List<CategoryNode> nodes, Set<Long> out) {
        if (nodes == null) {
            return;
        }
        for (CategoryNode n : nodes) {
            if (n.leaf()) {
                out.add(n.categoryId());
            }
            collectLeaves(n.children(), out);
        }
    }

    private LocalDateTime now() {
        return LocalDateTime.ofInstant(clock.instant(), ZoneOffset.UTC);
    }
}
