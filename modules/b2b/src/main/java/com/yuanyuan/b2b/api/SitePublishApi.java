package com.yuanyuan.b2b.api;

import com.yuanyuan.common.PageQuery;
import com.yuanyuan.common.PageResult;
import java.time.Instant;

/**
 * 站点快照发布（后台；设计 22-B2B 贸易站 §4.3）。请求与回滚只写发布记录，构建、上传与触发站点构建由 worker 做
 * （每 30 秒一轮），所以可以放在审计的事务里调用。
 */
public interface SitePublishApi {

    /**
     * 要求发布，返回发布记录 id。已有排队或构建中的发布 B2B_PUBLISH_RUNNING；等待上线期间可以再发（新的出去后旧的记 SUPERSEDED）。
     * 开关关闭或没配好 B2B_PUBLISH_DISABLED。
     */
    long request(long operatorId);

    /**
     * 回到曾经上线过的快照版本（没有上线过的 B2B_NOT_FOUND），返回发布记录 id；其余同 {@link #request}。
     * 回滚执行时清掉此前积压的待发布标记，站点停在旧快照，直到下一次会影响站点的修改、产品封禁或手动发布才会发出库里的最新内容。
     * 旧快照涉及的产品有封禁的、查不到的或不清楚的，回滚失败。
     */
    long rollback(String catalogVersion, long operatorId);

    PublishStatusView status();

    /** 按发布记录新到旧。 */
    PageResult<PublishRunView> runs(PageQuery page);

    /**
     * @param catalogVersion 快照版本；还没产生快照的（排队、内容没变、构建失败）为空
     * @param failCode 失败分类（跳过的可能有 ROLLED_BACK_HASH_UNKNOWN），没有为空
     */
    record PublishRunView(
            long id,
            String catalogVersion,
            String contentSha256,
            PublishRunStatus status,
            PublishTrigger trigger,
            Long triggerBy,
            Instant requestedAt,
            Instant buildingAt,
            Instant liveAt,
            PublishFailCode failCode,
            String failDetail) {}

    /**
     * @param enabled 开关 b2b.site-publish
     * @param configured 站点桶、构建钩子、站点地址都配好
     * @param dirty 有修改等待自动发布
     * @param current 排队、构建中或等待上线的发布；没有为空
     * @param last 最近一次发布；没有为空
     * @param liveVersion 最近一次确认上线的快照版本；没有为空
     * @param forced 有产品封禁等待强制发布
     * @param rolledBack 站点停在回滚版本，下一次会影响站点的修改（或产品封禁、手动发布）会发出库里的最新内容
     * @param rolledBackHashUnknown 站点停在回滚版本，有修改但分不清是不是回滚之后的，没有自动发；要上站需手动发布
     */
    record PublishStatusView(
            boolean enabled,
            boolean configured,
            boolean dirty,
            Instant dirtySince,
            PublishRunView current,
            PublishRunView last,
            String liveVersion,
            boolean forced,
            boolean rolledBack,
            boolean rolledBackHashUnknown) {}
}
