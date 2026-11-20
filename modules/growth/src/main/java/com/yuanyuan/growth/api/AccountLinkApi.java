package com.yuanyuan.growth.api;

import java.time.Instant;
import java.util.List;

/**
 * 社媒账号在聚合发布服务上的授权（平台 SPI 计划 G3）。OAuth 走聚合服务的连接链接，平台令牌由聚合服务保管，平台只存它的账号引用（不存令牌）；
 * 聚合服务的 API key 在 Secrets（连接 {@code ayrshare-main} / {@code zernio-main}）。一个账号在主用、备用两家各有一个引用。
 */
public interface AccountLinkApi {

    /** 账号在各绑定提供方上的授权状态（按主备顺序；没授权过的也列出，status = NONE）。 */
    List<AccountLinkView> links(long accountId);

    /**
     * 取连接链接：运营在浏览器里打开、在聚合服务页面授权，回到 {@code shop.admin.base-url}/growth/accounts，带签名 state（绑定账号、提供方与操作人，30 分钟）。
     * 提供方没有连接链接接口（Ayrshare Premium）时给其后台页面地址，授权后点「同步授权状态」。
     */
    ConnectLinkView connectLink(long accountId, String providerCode, long operatorId);

    /** 授权回来：校验 state 后与提供方同步（只认提供方列出的账号，回调参数里的账号 id 只作优先匹配）。 */
    List<AccountLinkView> completeLink(
            long accountId, String providerCode, String state, String accountRef, long operatorId);

    /** 与各绑定提供方同步：按平台 + 账号名匹配（提供方在该平台只有一个账号时直接认它），对不上的置 UNLINKED。 */
    List<AccountLinkView> syncLinks(long accountId, long operatorId);

    /**
     * @param providerCode ayrshare / zernio
     * @param providerName 显示名
     * @param primary 主用（绑定顺序第一个）
     * @param available 接入包已加载且覆盖该平台
     * @param status NONE / LINKED / NEEDS_REAUTH / UNLINKED
     * @param accountRef 提供方侧账号引用（不是令牌）
     */
    record AccountLinkView(
            String providerCode,
            String providerName,
            boolean primary,
            boolean available,
            String status,
            String accountRef,
            String handle,
            Instant linkedAt,
            Instant checkedAt,
            String lastError) {}

    /** @param expiresAt 链接失效时间（空 = 不过期或提供方没说，如 Ayrshare 后台页面） */
    record ConnectLinkView(String url, Instant expiresAt) {}
}
