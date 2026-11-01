package com.yuanyuan.config.domain;

import com.yuanyuan.common.config.FlagContext;
import java.nio.charset.StandardCharsets;
import java.util.Set;
import java.util.zip.CRC32;

/**
 * 功能开关规则（feature_flag.rules JSON，“工程与交付规范”§8）。
 *
 * <ul>
 *   <li>envs：生效环境，为空表示所有环境；不在列表中的环境一律关闭
 *   <li>userIds / sellerIds：白名单，命中即开
 *   <li>percentage：0–100，按（开关键 + 主体 id）稳定分桶，主体优先取 userId，其次 sellerId
 * </ul>
 *
 * 只配置了 envs（没有白名单与百分比）时，环境内全量开启；配置了白名单或百分比时，命中任一条才开启。
 */
public record FlagRule(Set<String> envs, Set<Long> userIds, Set<Long> sellerIds, Integer percentage) {

    public static final FlagRule ALL = new FlagRule(Set.of(), Set.of(), Set.of(), null);

    public FlagRule {
        envs = envs == null ? Set.of() : Set.copyOf(envs);
        userIds = userIds == null ? Set.of() : Set.copyOf(userIds);
        sellerIds = sellerIds == null ? Set.of() : Set.copyOf(sellerIds);
        if (percentage != null && (percentage < 0 || percentage > 100)) {
            throw new IllegalArgumentException("percentage must be in [0, 100]");
        }
    }

    public boolean matches(String flagKey, String env, FlagContext ctx) {
        if (!envs.isEmpty() && !envs.contains(env)) {
            return false;
        }
        boolean targeted = !userIds.isEmpty() || !sellerIds.isEmpty() || percentage != null;
        if (!targeted) {
            return true;
        }
        if (ctx.userId() != null && userIds.contains(ctx.userId())) {
            return true;
        }
        if (ctx.sellerId() != null && sellerIds.contains(ctx.sellerId())) {
            return true;
        }
        if (percentage != null) {
            Long subject = ctx.userId() != null ? ctx.userId() : ctx.sellerId();
            if (subject == null) {
                return percentage == 100;
            }
            return bucket(flagKey, subject) < percentage;
        }
        return false;
    }

    /** 0–99 的稳定分桶：同一开关、同一主体每次结果相同；不同开关之间相互独立。 */
    static int bucket(String flagKey, long subjectId) {
        CRC32 crc = new CRC32();
        crc.update((flagKey + ":" + subjectId).getBytes(StandardCharsets.UTF_8));
        return (int) (crc.getValue() % 100);
    }
}
