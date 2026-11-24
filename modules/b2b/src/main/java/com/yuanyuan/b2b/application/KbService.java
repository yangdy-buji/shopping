package com.yuanyuan.b2b.application;

import com.yuanyuan.b2b.api.B2bError;
import com.yuanyuan.b2b.api.Bilingual;
import com.yuanyuan.b2b.api.KbAdminApi;
import com.yuanyuan.b2b.api.KbCategory;
import com.yuanyuan.b2b.domain.BlockedTerms;
import com.yuanyuan.b2b.domain.SlugRules;
import com.yuanyuan.b2b.infrastructure.KbRepository;
import com.yuanyuan.b2b.infrastructure.KbRepository.ArticleRow;
import com.yuanyuan.b2b.infrastructure.KbRepository.VersionRow;
import com.yuanyuan.common.BizException;
import com.yuanyuan.common.CommonError;
import com.yuanyuan.common.id.IdGenerator;
import java.time.Clock;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** B2B 知识库：草稿与已发布版本分开；发布只移动文章上的 published_version_id，已发布的版本行不再被后来的草稿改动。 */
@Service
class KbService implements KbAdminApi {

    /** 不能发布的原因（资源 key，同商品展示内容的 B2B_LISTING_NOT_PUBLISHABLE.* 一组）。 */
    static final String KB_TITLE = "B2B_LISTING_NOT_PUBLISHABLE.kbTitle";

    static final String KB_BODY = "B2B_LISTING_NOT_PUBLISHABLE.kbBody";

    private final KbRepository repo;
    private final B2bSettings settings;
    private final PublishRequests publishRequests;
    private final IdGenerator ids;
    private final Clock clock;

    KbService(KbRepository repo, B2bSettings settings, PublishRequests publishRequests, IdGenerator ids, Clock clock) {
        this.repo = repo;
        this.settings = settings;
        this.publishRequests = publishRequests;
        this.ids = ids;
        this.clock = clock;
    }

    @Override
    @Transactional
    public long saveDraft(SaveKbDraftCommand cmd) {
        if (cmd.category() == null || cmd.title() == null || cmd.body() == null) {
            throw new BizException(CommonError.COMMON_INVALID_ARGUMENT);
        }
        String title = B2bJson.write(cmd.title());
        String body = B2bJson.write(cmd.body());
        LocalDateTime now = now();
        long articleId;
        try {
            if (cmd.articleId() == null) {
                String code = cmd.code() == null ? "" : cmd.code().strip();
                if (!SlugRules.isValid(code) || code.length() > 64) {
                    throw new BizException(CommonError.COMMON_INVALID_ARGUMENT);
                }
                articleId = ids.nextId();
                repo.insertArticle(articleId, code, cmd.category().name(), cmd.sort(), cmd.operatorId(), now);
                repo.insertVersion(ids.nextId(), articleId, 1, title, body, cmd.operatorId(), now);
            } else {
                articleId = cmd.articleId();
                ArticleRow article =
                        repo.findArticle(articleId).orElseThrow(() -> new BizException(B2bError.B2B_NOT_FOUND));
                if (cmd.code() != null && !cmd.code().strip().equals(article.code())) {
                    // 文章编码是对外引用的键，建后不改
                    throw new BizException(B2bError.B2B_SLUG_LOCKED);
                }
                // 加锁顺序：先版本行、后文章行（与 publish 一致，避免死锁）
                Optional<VersionRow> latest = repo.lockLatestVersion(articleId);
                repo.updateArticle(articleId, cmd.category().name(), cmd.sort(), cmd.operatorId(), now);
                if (latest.isPresent() && "DRAFT".equals(latest.get().status())) {
                    if (repo.updateDraft(latest.get().id(), title, body, cmd.operatorId(), now) == 0) {
                        throw new BizException(B2bError.B2B_CONFLICT);
                    }
                } else {
                    int next = latest.map(v -> v.versionNo() + 1).orElse(1);
                    repo.insertVersion(ids.nextId(), articleId, next, title, body, cmd.operatorId(), now);
                }
            }
        } catch (DuplicateKeyException e) {
            // 新建时是文章编码重复；编辑时是并发新建了同一版本号
            if (cmd.articleId() == null) {
                throw new BizException(B2bError.B2B_SLUG_TAKEN);
            }
            throw new BizException(B2bError.B2B_CONFLICT);
        }
        publishRequests.markDirty(cmd.operatorId());
        return articleId;
    }

    @Override
    @Transactional
    public void publish(long articleId, long operatorId) {
        ArticleRow article = repo.findArticle(articleId).orElseThrow(() -> new BizException(B2bError.B2B_NOT_FOUND));
        VersionRow latest =
                repo.lockLatestVersion(articleId).orElseThrow(() -> new BizException(B2bError.B2B_NOT_FOUND));
        if (!"DRAFT".equals(latest.status())) {
            return;
        }
        Bilingual title = B2bJson.read(latest.title());
        Bilingual body = B2bJson.read(latest.body());
        List<String> reasons = new java.util.ArrayList<>();
        if (title == null || !title.complete()) {
            reasons.add(KB_TITLE);
        }
        if (body == null || !body.complete()) {
            reasons.add(KB_BODY);
        }
        if (!reasons.isEmpty()) {
            throw new BizException(
                    B2bError.B2B_LISTING_NOT_PUBLISHABLE,
                    B2bError.B2B_LISTING_NOT_PUBLISHABLE.defaultMessage(),
                    java.util.Map.of("reasons", List.copyOf(reasons)));
        }
        List<String> hits =
                BlockedTerms.hits(settings.blockedTerms(), List.of(title.en(), title.zh(), body.en(), body.zh()));
        if (!hits.isEmpty()) {
            throw new BizException(B2bError.B2B_CONTENT_BLOCKED);
        }
        LocalDateTime now = now();
        if (repo.markPublished(latest.id(), operatorId, now) == 0) {
            throw new BizException(B2bError.B2B_CONFLICT);
        }
        repo.setPublishedVersion(article.id(), latest.id(), operatorId, now);
        publishRequests.markDirty(operatorId);
    }

    @Override
    @Transactional
    public void setEnabled(long articleId, boolean enabled, long operatorId) {
        if (repo.findArticle(articleId).isEmpty()) {
            throw new BizException(B2bError.B2B_NOT_FOUND);
        }
        repo.setEnabled(articleId, enabled, operatorId, now());
        publishRequests.markDirty(operatorId);
    }

    @Override
    @Transactional(readOnly = true)
    public List<KbArticleView> list(KbCategory category) {
        return repo.listArticles(category == null ? null : category.name()).stream()
                .map(this::view)
                .toList();
    }

    @Override
    @Transactional(readOnly = true)
    public KbArticleView get(long articleId) {
        return view(repo.findArticle(articleId).orElseThrow(() -> new BizException(B2bError.B2B_NOT_FOUND)));
    }

    private KbArticleView view(ArticleRow a) {
        KbVersionView published = a.publishedVersionId() == null
                ? null
                : repo.findVersion(a.publishedVersionId())
                        .map(KbService::versionView)
                        .orElse(null);
        KbVersionView latest =
                repo.latestVersion(a.id()).map(KbService::versionView).orElse(null);
        return new KbArticleView(
                a.id(),
                a.code(),
                KbCategory.valueOf(a.category()),
                a.sort(),
                a.enabled(),
                a.version(),
                a.ownerId(),
                published,
                latest);
    }

    private static KbVersionView versionView(VersionRow v) {
        return new KbVersionView(
                v.id(),
                v.versionNo(),
                B2bJson.read(v.title()),
                B2bJson.read(v.body()),
                v.status(),
                v.publishedAt() == null ? null : v.publishedAt().toInstant(ZoneOffset.UTC));
    }

    private LocalDateTime now() {
        return LocalDateTime.ofInstant(clock.instant(), ZoneOffset.UTC);
    }
}
