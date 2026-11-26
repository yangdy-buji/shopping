package com.yuanyuan.b2b.api;

import java.time.Instant;
import java.util.List;

/**
 * B2B 站点跳转（301，b2b-#42）：商品下架时自动写（旧商品页 → 所属类目页），后台可手工增删查。写操作同事务标记站点待发布。
 *
 * <p>商品的 slug 首次发布后锁定，“改名”= 下架旧的、发布新的，再把旧商品页的跳转改指新商品（删掉自动写的那条、手工加一条）。
 */
public interface RedirectAdminApi {

    /** 全部跳转（最多 {@code RedirectRules.MAX_REDIRECTS} 条），按来源路径排序。 */
    List<B2bRedirectView> list();

    /**
     * 手工加一条。来源与目标都须是以单个 / 开头的站内路径（B2B_REDIRECT_INVALID）；不能指向自己、不能与已有跳转成链或成环
     * （B2B_REDIRECT_LOOP）；来源不能是站点上的页面（固定页、已上架商品、站点旧跳转占用的商品页，B2B_REDIRECT_SHADOWS_PAGE）；
     * 来源已有跳转 B2B_REDIRECT_TAKEN；满了 B2B_REDIRECT_LIMIT。
     */
    long create(String fromPath, String toPath, long operatorId);

    /** 删一条（自动写的也能删）；不存在 B2B_NOT_FOUND。 */
    void delete(long id, long operatorId);

    enum RedirectKind {
        /** 商品下架时自动写。 */
        AUTO,
        MANUAL
    }

    record B2bRedirectView(
            long id,
            String fromPath,
            String toPath,
            RedirectKind kind,
            long createdBy,
            Instant createdAt,
            Instant updatedAt) {}
}
