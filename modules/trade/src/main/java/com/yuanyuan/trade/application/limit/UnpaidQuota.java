package com.yuanyuan.trade.application.limit;

import com.yuanyuan.common.BizException;
import com.yuanyuan.common.config.SysConfig;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/**
 * 待付款配额（专题“防恶意占库存与限购”§2）：同一买家按账号、标准化地址哈希、设备三个维度分别计数，任一维度达上限（默认 3，sys_config
 * trade.unpaid-quota）即拒绝提交。Redis 键 trade:unpaid:{维度}:{值}：提交成功加 1（事务回滚时扣回），付款或关单时减 1。
 * 计数以待付款父单为准：进程中断等留下的残留由 {@link CounterReconciler#reconcileUnpaid()} 修正（worker 任务
 * trade.unpaid-quota-reconcile，每小时第 17 分，连续两轮观察到同一差异才改）；键另带 1 天过期兜底（变更 #85）。
 */
@Component
public class UnpaidQuota {

    static final String PREFIX = "trade:unpaid:";
    private static final Duration TTL = Duration.ofDays(1);

    /** KEYS = 各维度计数键；ARGV[1] = 上限，ARGV[2] = TTL 秒。任一达上限返回 0，否则全部加 1 返回 1。 */
    private static final DefaultRedisScript<Long> ACQUIRE = new DefaultRedisScript<>(
            "for i, k in ipairs(KEYS) do\n"
                    + "  if tonumber(redis.call('GET', k) or '0') >= tonumber(ARGV[1]) then return 0 end\n"
                    + "end\n"
                    + "for i, k in ipairs(KEYS) do redis.call('INCR', k); redis.call('EXPIRE', k, tonumber(ARGV[2])) end\n"
                    + "return 1",
            Long.class);

    /** 减 1，不低于 0。 */
    private static final DefaultRedisScript<Long> RELEASE = new DefaultRedisScript<>(
            "for i, k in ipairs(KEYS) do\n"
                    + "  local v = tonumber(redis.call('GET', k) or '0')\n"
                    + "  if v > 0 then redis.call('DECR', k) end\n"
                    + "end\n"
                    + "return 1",
            Long.class);

    private final StringRedisTemplate redis;
    private final SysConfig config;

    UnpaidQuota(StringRedisTemplate redis, SysConfig config) {
        this.redis = redis;
        this.config = config;
    }

    static List<String> keys(long userId, String addressHash, String deviceHash) {
        List<String> keys = new ArrayList<>();
        keys.add(PREFIX + "ACCOUNT:" + userId);
        if (addressHash != null && !addressHash.isBlank()) {
            keys.add(PREFIX + "ADDRESS:" + addressHash);
        }
        if (deviceHash != null && !deviceHash.isBlank()) {
            keys.add(PREFIX + "DEVICE:" + deviceHash);
        }
        return keys;
    }

    /** 提交事务内调用：占用配额，当前事务回滚时扣回。超限抛 TRADE_UNPAID_QUOTA_EXCEEDED。 */
    public void acquire(long userId, String addressHash, String deviceHash) {
        List<String> keys = keys(userId, addressHash, deviceHash);
        int max = config.getInt("trade.unpaid-quota", 3);
        Long ok = redis.execute(ACQUIRE, keys, String.valueOf(max), String.valueOf(TTL.toSeconds()));
        if (ok == null || ok == 0L) {
            throw new BizException(com.yuanyuan.trade.api.TradeError.TRADE_UNPAID_QUOTA_EXCEEDED);
        }
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCompletion(int status) {
                    if (status != STATUS_COMMITTED) {
                        redis.execute(RELEASE, keys);
                    }
                }
            });
        }
    }

    /** 付款或关单后减 1（事务提交后执行）。 */
    public void release(long userId, String addressHash, String deviceHash) {
        List<String> keys = keys(userId, addressHash, deviceHash);
        Runnable r = () -> redis.execute(RELEASE, keys);
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    r.run();
                }
            });
        } else {
            r.run();
        }
    }
}
