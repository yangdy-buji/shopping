package com.yuanyuan.analytics.api;

import java.time.Instant;

/**
 * 触点（引流页「来源归因」3）：买家站 Next 服务端在落地请求上调用（服务端到服务端，不带会话）；登录成功后由 web-buyer 合并到用户。
 * 采集前读同意状态（评审页 B11）：第一方触点按退出制，只有分析用途为 DENIED / WITHDRAWN 或带 GPC 信号时不记（用户决定 2026-11-17）。
 * 功能开关 {@code analytics.touchpoint} 关闭时一律不记。
 */
public interface TouchpointApi {

    /**
     * 记一条触点。{@code tracking}：本访客当前可被第一方追踪（开关打开且未退出）——买家站据此决定是否下发 / 保留 yy_aid；
     * {@code recorded}：实际写入（站内跳转、30 分钟内同一来源已记过时为 false）。匿名 id 非法时两者都为 false。
     */
    RecordResult record(RecordTouchpointCommand command);

    record RecordResult(boolean tracking, boolean recorded) {
        public static final RecordResult OFF = new RecordResult(false, false);
    }

    /** 把该匿名访客尚未归属用户的触点归到该用户（登录成功后调用）；返回更新的行数。开关关闭时不做。 */
    int mergeToUser(String anonId, long userId);

    /**
     * @param anonId 第一方 Cookie {@code yy_aid} 的随机 id（不含个人信息）
     * @param userId 已知用户时传入，可空
     * @param utmSource 等五项为落地 URL 上的 UTM 原值（服务端小写、截断）；{@code utmId} 形如 {@code sl_<短码>} 时关联短链
     * @param referrerHost 来源页主机名（只取主机，不存完整地址），可空
     * @param landingType HOME / PRODUCT / CATEGORY / CAMPAIGN / OTHER
     * @param gpc 浏览器带 {@code Sec-GPC: 1}（视为退出）
     */
    record RecordTouchpointCommand(
            String anonId,
            Long userId,
            String utmSource,
            String utmMedium,
            String utmCampaign,
            String utmContent,
            String utmId,
            String referrerHost,
            String landingType,
            Instant occurredAt,
            boolean gpc) {}
}
