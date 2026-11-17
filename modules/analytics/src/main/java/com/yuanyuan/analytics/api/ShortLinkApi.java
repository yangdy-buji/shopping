package com.yuanyuan.analytics.api;

import java.time.Instant;
import java.util.Optional;

/**
 * 短链跳转（引流页「来源归因」2）：映射缓存在 Redis（10 分钟）；点击异步按小时累加，写失败只告警、不影响跳转（「短链服务成为单点」）。
 * 跳转本身不受功能开关影响（避免帖子链接失效），开关 {@code analytics.shortlink} 只控制是否计点击。
 */
public interface ShortLinkApi {

    /** 有效短链的跳转地址（已拼好 UTM 与 {@code utm_id=sl_<code>}）；不存在或已停用为空。 */
    Optional<ShortLinkTarget> resolve(String code);

    /** 异步记一次点击（按 UA 判定机器人与设备大类，不存 IP 与 UA）；立即返回。 */
    void recordClick(String code, String userAgent, Instant at);

    /** 当前买家站首页（码不存在或已停用时的跳转地址）。 */
    String homeUrl();

    record ShortLinkTarget(long shortLinkId, String code, String targetUrl) {}
}
