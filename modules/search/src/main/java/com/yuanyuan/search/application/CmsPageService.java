package com.yuanyuan.search.application;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.yuanyuan.common.BizCoded;
import com.yuanyuan.common.BizException;
import com.yuanyuan.common.DomainEvent;
import com.yuanyuan.common.i18n.MessageText;
import com.yuanyuan.events.search.CmsPagePublished;
import com.yuanyuan.search.api.CmsPageApi;
import com.yuanyuan.search.api.SearchError;
import com.yuanyuan.search.domain.PolicyTemplateValidator;
import com.yuanyuan.search.infrastructure.CmsPageMapper;
import com.yuanyuan.search.infrastructure.CmsPageRow;
import com.yuanyuan.search.infrastructure.CmsPageVersionMapper;
import com.yuanyuan.search.infrastructure.CmsPageVersionRow;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** {@link CmsPageApi} 实现（变更 iteration-5 #243–#245）。 */
@Service
class CmsPageService implements CmsPageApi {

    static final String DRAFT = "DRAFT";
    static final String PUBLISHED = "PUBLISHED";
    static final String ARCHIVED = "ARCHIVED";
    private static final String HELP = "HELP";
    static final String POLICY = "POLICY";
    private static final Pattern SLUG = Pattern.compile("^[a-z0-9]+(-[a-z0-9]+)*$");
    private static final int SLUG_MAX = 128;
    private static final int TITLE_MAX = 255;
    private static final int CATEGORY_MAX = 64;
    private static final int SUMMARY_MAX = 512;
    /** 帮助文章足够长；防止误贴入超大内容（公开接口按此上限响应）。 */
    private static final int BODY_MAX = 100_000;

    private final CmsPageMapper pages;
    private final CmsPageVersionMapper versions;
    private final ApplicationEventPublisher events;
    private final Clock clock;

    CmsPageService(CmsPageMapper pages, CmsPageVersionMapper versions, ApplicationEventPublisher events, Clock clock) {
        this.pages = pages;
        this.versions = versions;
        this.events = events;
        this.clock = clock;
    }

    @Override
    @Transactional(readOnly = true)
    public List<HelpPageSummary> listHelpPages() {
        return pages.listLiveHelp(now()).stream()
                .map(r -> new HelpPageSummary(r.slug, r.title, r.category, instant(r.effectiveAt)))
                .toList();
    }

    @Override
    @Transactional(readOnly = true)
    public Optional<HelpPageView> findHelpPage(String slug) {
        if (slug == null || !SLUG.matcher(slug).matches()) {
            return Optional.empty();
        }
        CmsPageRow page = pages.selectOne(
                new QueryWrapper<CmsPageRow>().eq("slug", slug).eq("type", HELP).eq("status", PUBLISHED));
        if (page == null) {
            return Optional.empty();
        }
        CmsPageVersionRow live = versions.selectOne(new QueryWrapper<CmsPageVersionRow>()
                .eq("page_id", page.id)
                .eq("status", PUBLISHED)
                .le("effective_at", now())
                .orderByDesc("version_no")
                .last("LIMIT 1"));
        return Optional.ofNullable(live)
                .map(v -> new HelpPageView(
                        page.slug, v.title, page.category, v.body, v.versionNo, instant(v.effectiveAt)));
    }

    @Override
    @Transactional(readOnly = true)
    public Optional<PolicyPageView> findPolicyPage(String slug) {
        if (slug == null || !SLUG.matcher(slug).matches()) {
            return Optional.empty();
        }
        CmsPageRow page = pages.selectOne(new QueryWrapper<CmsPageRow>()
                .eq("slug", slug)
                .eq("type", POLICY)
                .eq("status", PUBLISHED));
        if (page == null) {
            return Optional.empty();
        }
        CmsPageVersionRow live = versions.selectOne(new QueryWrapper<CmsPageVersionRow>()
                .eq("page_id", page.id)
                .eq("status", PUBLISHED)
                .le("effective_at", now())
                .orderByDesc("version_no")
                .last("LIMIT 1"));
        return Optional.ofNullable(live)
                .map(v -> new PolicyPageView(page.slug, v.title, v.body, v.versionNo, instant(v.effectiveAt)));
    }

    @Override
    @Transactional(readOnly = true)
    public List<CmsPageAdminView> listPages() {
        List<CmsPageRow> rows =
                pages.selectList(new QueryWrapper<CmsPageRow>().orderByAsc("category", "sort_order", "id"));
        // 列表不读正文
        Map<Long, List<CmsPageVersionRow>> byPage = versions
                .selectList(
                        new QueryWrapper<CmsPageVersionRow>().select("page_id", "version_no", "status", "effective_at"))
                .stream()
                .collect(Collectors.groupingBy(v -> v.pageId));
        return rows.stream()
                .map(p -> adminView(p, byPage.getOrDefault(p.id, List.of())))
                .toList();
    }

    @Override
    @Transactional(readOnly = true)
    public CmsPageDetailView getPage(long pageId) {
        return detail(require(pageId));
    }

    @Override
    @Transactional
    public CmsPageDetailView createPage(CreateCmsPageCommand cmd) {
        String slug = cmd.slug() == null ? "" : cmd.slug().strip();
        if (slug.length() > SLUG_MAX || !SLUG.matcher(slug).matches()) {
            throw invalid("slug");
        }
        String title = title(cmd.title());
        String body = body(cmd.body());
        LocalDateTime now = now();
        CmsPageRow page = new CmsPageRow();
        page.slug = slug;
        page.type = HELP;
        page.title = title;
        page.category = category(cmd.category());
        page.sortOrder = cmd.sortOrder() == null ? 0 : cmd.sortOrder();
        page.status = DRAFT;
        page.version = 0;
        page.createdBy = cmd.operatorId();
        page.createdAt = now;
        page.updatedAt = now;
        try {
            pages.insert(page);
        } catch (DuplicateKeyException e) {
            throw new BizException(SearchError.CMS_PAGE_SLUG_TAKEN);
        }
        insertDraft(page.id, 1, title, body, summary(cmd.changeSummary()), cmd.operatorId(), now);
        return detail(page);
    }

    @Override
    @Transactional
    public CmsPageDetailView saveDraft(SaveCmsDraftCommand cmd) {
        CmsPageRow page = require(cmd.pageId());
        String title = title(cmd.title());
        String body = body(cmd.body());
        policyTemplate(page, body);
        String summary = summary(cmd.changeSummary());
        LocalDateTime now = now();
        bump(page, title, page.category, page.sortOrder, page.status, cmd.expectedVersion(), now);
        List<CmsPageVersionRow> all = versionsOf(page.id);
        Optional<CmsPageVersionRow> draft =
                all.stream().filter(v -> DRAFT.equals(v.status)).findFirst();
        if (draft.isPresent()) {
            CmsPageVersionRow d = draft.get();
            d.title = title;
            d.body = body;
            d.changeSummary = summary;
            d.updatedAt = now;
            versions.updateById(d);
        } else {
            int next = all.stream().mapToInt(v -> v.versionNo).max().orElse(0) + 1;
            insertDraft(page.id, next, title, body, summary, cmd.operatorId(), now);
        }
        return detail(require(page.id));
    }

    @Override
    @Transactional
    public CmsPageDetailView updateMeta(UpdateCmsMetaCommand cmd) {
        CmsPageRow page = require(cmd.pageId());
        bump(
                page,
                page.title,
                category(cmd.category()),
                cmd.sortOrder() == null ? page.sortOrder : cmd.sortOrder(),
                page.status,
                cmd.expectedVersion(),
                now());
        return detail(require(page.id));
    }

    @Override
    @Transactional
    public CmsPageDetailView publish(PublishCmsPageCommand cmd) {
        CmsPageRow page = require(cmd.pageId());
        CmsPageVersionRow draft = versionsOf(page.id).stream()
                .filter(v -> DRAFT.equals(v.status))
                .findFirst()
                .orElseThrow(() -> new BizException(SearchError.CMS_PAGE_NO_DRAFT));
        if (cmd.materialChange() && !POLICY.equals(page.type)) {
            throw invalid("materialChange");
        }
        policyTemplate(page, draft.body);
        Instant nowInstant = clock.instant();
        Instant effective =
                cmd.effectiveAt() == null || cmd.effectiveAt().isBefore(nowInstant) ? nowInstant : cmd.effectiveAt();
        LocalDateTime now = utc(nowInstant);
        // 已下线的页面发布新版本不改变下线状态（先恢复才对买家可见）
        String status = ARCHIVED.equals(page.status) ? ARCHIVED : PUBLISHED;
        bump(page, draft.title, page.category, page.sortOrder, status, cmd.expectedVersion(), now);
        draft.status = PUBLISHED;
        draft.effectiveAt = utc(effective);
        draft.publishedBy = cmd.operatorId();
        draft.publishedAt = now;
        draft.updatedAt = now;
        draft.materialChange = cmd.materialChange();
        // 定时版本留空，到点由 announceDueVersions 再通告一次
        draft.effectiveAnnouncedAt = effective.isAfter(nowInstant) ? null : now;
        versions.updateById(draft);
        events.publishEvent(new CmsPagePublished(
                DomainEvent.newEventId(),
                page.slug,
                nowInstant,
                page.slug,
                draft.versionNo,
                cmd.materialChange(),
                effective,
                BizCoded.NONE));
        return detail(require(page.id));
    }

    @Override
    @Transactional
    public int announceDueVersions() {
        Instant nowInstant = clock.instant();
        LocalDateTime now = utc(nowInstant);
        int announced = 0;
        for (CmsPageVersionRow v : versions.selectList(new QueryWrapper<CmsPageVersionRow>()
                .eq("status", PUBLISHED)
                .isNull("effective_announced_at")
                .le("effective_at", now)
                .orderByAsc("effective_at")
                .last("LIMIT 100"))) {
            if (versions.markAnnounced(v.id, now) != 1) {
                continue; // 另一实例已通告
            }
            CmsPageRow page = pages.selectById(v.pageId);
            events.publishEvent(new CmsPagePublished(
                    DomainEvent.newEventId(),
                    page.slug,
                    nowInstant,
                    page.slug,
                    v.versionNo,
                    false, // 重大变更在发布时已告知，到点不再群发
                    instant(v.effectiveAt),
                    BizCoded.NONE));
            announced++;
        }
        return announced;
    }

    @Override
    @Transactional
    public CmsPageDetailView setArchived(long pageId, boolean archived, int expectedVersion, long operatorId) {
        CmsPageRow page = require(pageId);
        if (archived && POLICY.equals(page.type)) {
            throw new BizException(SearchError.CMS_PAGE_POLICY_NOT_ARCHIVABLE);
        }
        String status;
        if (archived) {
            status = ARCHIVED;
        } else {
            boolean hasPublished = versionsOf(pageId).stream().anyMatch(v -> PUBLISHED.equals(v.status));
            status = hasPublished ? PUBLISHED : DRAFT;
        }
        bump(page, page.title, page.category, page.sortOrder, status, expectedVersion, now());
        return detail(require(pageId));
    }

    private void bump(
            CmsPageRow page,
            String title,
            String category,
            int sortOrder,
            String status,
            int expected,
            LocalDateTime now) {
        if (pages.updateIfVersion(page.id, title, category, sortOrder, status, expected, now) != 1) {
            throw new BizException(SearchError.CMS_PAGE_VERSION_CONFLICT);
        }
    }

    private void insertDraft(
            long pageId, int versionNo, String title, String body, String summary, long operator, LocalDateTime now) {
        CmsPageVersionRow v = new CmsPageVersionRow();
        v.pageId = pageId;
        v.versionNo = versionNo;
        v.title = title;
        v.body = body;
        v.changeSummary = summary;
        v.materialChange = false;
        v.status = DRAFT;
        v.createdBy = operator;
        v.createdAt = now;
        v.updatedAt = now;
        versions.insert(v);
    }

    private CmsPageRow require(long pageId) {
        CmsPageRow page = pages.selectById(pageId);
        if (page == null) {
            throw new BizException(SearchError.CMS_PAGE_NOT_FOUND);
        }
        return page;
    }

    private List<CmsPageVersionRow> versionsOf(long pageId) {
        return versions.selectList(
                new QueryWrapper<CmsPageVersionRow>().eq("page_id", pageId).orderByDesc("version_no"));
    }

    private CmsPageDetailView detail(CmsPageRow page) {
        List<CmsPageVersionRow> all = versionsOf(page.id);
        return new CmsPageDetailView(
                adminView(page, all),
                all.stream()
                        .map(v -> new CmsPageVersionView(
                                v.versionNo,
                                v.title,
                                v.body,
                                v.changeSummary,
                                Boolean.TRUE.equals(v.materialChange),
                                v.status,
                                instant(v.effectiveAt),
                                v.publishedBy,
                                instant(v.publishedAt),
                                instant(v.updatedAt)))
                        .toList());
    }

    private CmsPageAdminView adminView(CmsPageRow p, List<CmsPageVersionRow> all) {
        LocalDateTime now = now();
        Integer live = all.stream()
                .filter(v -> PUBLISHED.equals(v.status) && !v.effectiveAt.isAfter(now))
                .map(v -> v.versionNo)
                .max(Comparator.naturalOrder())
                .orElse(null);
        Integer draft = all.stream()
                .filter(v -> DRAFT.equals(v.status))
                .map(v -> v.versionNo)
                .findFirst()
                .orElse(null);
        Instant scheduled = all.stream()
                .filter(v -> PUBLISHED.equals(v.status)
                        && v.effectiveAt.isAfter(now)
                        && (live == null || v.versionNo > live))
                .map(v -> v.effectiveAt)
                .min(Comparator.naturalOrder())
                .map(CmsPageService::instant)
                .orElse(null);
        return new CmsPageAdminView(
                p.id,
                p.slug,
                p.type,
                p.title,
                p.category,
                p.sortOrder,
                p.status,
                p.version,
                live,
                draft,
                scheduled,
                instant(p.updatedAt));
    }

    private static String title(String title) {
        String t = title == null ? "" : title.strip();
        if (t.isEmpty() || t.length() > TITLE_MAX) {
            throw invalid("title");
        }
        return t;
    }

    private static String body(String body) {
        if (body == null || body.isBlank() || body.length() > BODY_MAX) {
            throw invalid("body");
        }
        return body;
    }

    private static void policyTemplate(CmsPageRow page, String body) {
        if (POLICY.equals(page.type) && !PolicyTemplateValidator.isValid(body)) {
            throw invalid("policyTemplate");
        }
    }

    private static String category(String category) {
        String c = category == null || category.isBlank() ? "General" : category.strip();
        if (c.length() > CATEGORY_MAX) {
            throw invalid("category");
        }
        return c;
    }

    private static String summary(String summary) {
        if (summary == null || summary.isBlank()) {
            return null;
        }
        String s = summary.strip();
        if (s.length() > SUMMARY_MAX) {
            throw invalid("summary");
        }
        return s;
    }

    private static BizException invalid(String variant) {
        return new BizException(
                SearchError.CMS_PAGE_INVALID, MessageText.variant(SearchError.CMS_PAGE_INVALID, variant));
    }

    private LocalDateTime now() {
        return utc(clock.instant());
    }

    private static LocalDateTime utc(Instant i) {
        return LocalDateTime.ofInstant(i, ZoneOffset.UTC);
    }

    private static Instant instant(LocalDateTime t) {
        return t == null ? null : t.toInstant(ZoneOffset.UTC);
    }
}
