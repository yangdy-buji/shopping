package com.yuanyuan.app.site;

import com.yuanyuan.search.api.CmsPageApi;
import com.yuanyuan.search.api.CmsPageApi.CmsPageAdminView;
import com.yuanyuan.search.api.CmsPageApi.CmsPageDetailView;
import com.yuanyuan.search.api.CmsPageApi.CmsPageVersionView;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import org.springframework.core.io.ClassPathResource;

/**
 * 站点初始化的 CMS 步骤（中国站设计 §5.13，C5-2c，变更 cn-#52）：把 {@code shop.site-init.cms-pages} 列出的页面（中文政策页与帮助中心）发布到 CMS。
 *
 * <ul>
 *   <li>页面不存在：新建（只允许 HELP；政策页由迁移预置，不存在说明迁移缺失，直接失败）并发布
 *   <li>生效版本的标题与正文与文件一致：跳过（幂等）
 *   <li>不一致：保存草稿并立即发布（不标重大变更）；变更摘要写 {@code site-init <内容摘要>}
 *   <li>例外：生效版本由员工在后台发布（publishedBy &gt; 0），且当前文件内容 site-init 已发布过，说明是运营在那之后改的，保留运营版本
 *   <li>分组与排序与配置不一致时改回配置
 * </ul>
 *
 * 迁移后来给同一 slug 加的英文版本（publishedBy 为 0）会在下次运行时被换回中文。
 */
final class SiteInitCms {

    static final String SUMMARY_PREFIX = "site-init ";

    private final CmsPageApi cms;

    SiteInitCms(CmsPageApi cms) {
        this.cms = cms;
    }

    /** 要发布的页面内容（标题已去首尾空白）。 */
    record Content(String slug, String type, String title, String category, Integer sortOrder, String body) {

        String digest() {
            try {
                byte[] h = MessageDigest.getInstance("SHA-256")
                        .digest((title + "\n" + body).getBytes(StandardCharsets.UTF_8));
                return HexFormat.of().formatHex(h, 0, 6);
            } catch (NoSuchAlgorithmException e) {
                throw new IllegalStateException(e);
            }
        }

        String summary() {
            return SUMMARY_PREFIX + digest();
        }
    }

    static Content load(SiteInitProperties.CmsPage p) {
        ClassPathResource r = new ClassPathResource(p.file());
        try (InputStream in = r.getInputStream()) {
            String body = new String(in.readAllBytes(), StandardCharsets.UTF_8);
            return new Content(p.slug(), p.type(), p.title().strip(), p.category(), p.sortOrder(), body);
        } catch (IOException e) {
            throw new UncheckedIOException("shop.site-init.cms-pages " + p.slug() + ": cannot read " + p.file(), e);
        }
    }

    /** 下一步要做什么（纯判定，便于单测）。 */
    enum Action {
        NONE,
        CREATE,
        PUBLISH,
        KEEP_STAFF_EDIT
    }

    static Action decide(Content c, Optional<CmsPageDetailView> current) {
        if (current.isEmpty()) {
            return Action.CREATE;
        }
        CmsPageDetailView d = current.get();
        Integer liveNo = d.page().liveVersionNo();
        Optional<CmsPageVersionView> live = d.versions().stream()
                .filter(v -> liveNo != null && v.versionNo() == liveNo)
                .findFirst();
        if (live.isPresent()
                && c.title().equals(live.get().title())
                && c.body().equals(live.get().body())) {
            return Action.NONE;
        }
        boolean staffLive = live.isPresent()
                && live.get().publishedBy() != null
                && live.get().publishedBy() > 0;
        boolean alreadyPublished = d.versions().stream()
                .anyMatch(v -> v.publishedAt() != null && c.summary().equals(v.changeSummary()));
        return staffLive && alreadyPublished ? Action.KEEP_STAFF_EDIT : Action.PUBLISH;
    }

    static boolean metaDiffers(Content c, CmsPageAdminView page) {
        return (c.category() != null && !c.category().strip().equals(page.category()))
                || (c.sortOrder() != null && c.sortOrder() != page.sortOrder());
    }

    /**
     * 处理一个页面（调用方包事务并写审计）。
     *
     * @return 做了的变更描述，空表示已是目标状态
     */
    Optional<String> apply(Content c, List<CmsPageAdminView> pages) {
        Optional<CmsPageAdminView> found =
                pages.stream().filter(p -> p.slug().equals(c.slug())).findFirst();
        if (found.isPresent() && !Objects.equals(found.get().type(), c.type())) {
            throw new IllegalStateException("shop.site-init.cms-pages " + c.slug() + ": type is "
                    + found.get().type() + ", configured " + c.type());
        }
        Optional<CmsPageDetailView> current = found.map(p -> cms.getPage(p.id()));
        Action action = decide(c, current);
        String done = null;
        CmsPageDetailView d = current.orElse(null);
        switch (action) {
            case CREATE -> {
                if (!"HELP".equals(c.type())) {
                    throw new IllegalStateException(
                            "shop.site-init.cms-pages " + c.slug() + ": policy page missing (seeded by migration)");
                }
                d = cms.createPage(new CmsPageApi.CreateCmsPageCommand(
                        c.slug(), c.title(), c.category(), c.sortOrder(), c.body(), c.summary(), 0));
                d = cms.publish(new CmsPageApi.PublishCmsPageCommand(
                        d.page().id(), null, d.page().version(), 0));
                done = "cms created " + c.slug();
            }
            case PUBLISH -> {
                d = cms.saveDraft(new CmsPageApi.SaveCmsDraftCommand(
                        d.page().id(),
                        c.title(),
                        c.body(),
                        c.summary(),
                        d.page().version(),
                        0));
                d = cms.publish(new CmsPageApi.PublishCmsPageCommand(
                        d.page().id(), null, d.page().version(), 0));
                done = "cms published " + c.slug();
            }
            case KEEP_STAFF_EDIT, NONE -> {
                // 已是目标状态，或保留运营在后台发布的版本
            }
        }
        if (d != null && metaDiffers(c, d.page())) {
            String category = c.category() == null ? d.page().category() : c.category();
            Integer sort = c.sortOrder() == null ? d.page().sortOrder() : c.sortOrder();
            cms.updateMeta(new CmsPageApi.UpdateCmsMetaCommand(
                    d.page().id(), category, sort, d.page().version(), 0));
            done = done == null ? "cms meta " + c.slug() : done;
        }
        return Optional.ofNullable(done);
    }
}
