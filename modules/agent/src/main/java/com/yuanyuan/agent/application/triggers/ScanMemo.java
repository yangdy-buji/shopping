package com.yuanyuan.agent.application.triggers;

import com.yuanyuan.agent.domain.AgentSkill;
import java.time.Clock;
import java.time.Duration;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

/**
 * 扫描型触发器的“已看过”记录与每轮预算（全局 review H13，变更 iteration-5 #819）。
 *
 * <p>扫描任务每隔几分钟把待处理队列过一遍。提交过动作的对象靠动作幂等键跳过；但模型判定“不提交”（转人工、无可执行建议）
 * 或调用失败的对象原先不留痕，只要它还在队列里，每一轮都会再调一次模型、再计一次费。这里按同一个幂等键记下结果：
 *
 * <ul>
 *   <li>NO_ACTION：模型已经明确判定不提交，之后不再对它调模型（对象交给人工处理）。
 *   <li>ERROR：调用或输出校验失败。连续失败 {@link #MAX_ERRORS} 次后停 {@link #ERROR_COOL_OFF}，到期再试一次，
 *       避免提供方故障期间把同一批对象反复打满，也不会因为一次故障永久跳过。
 * </ul>
 *
 * <p>{@link Round} 是一轮扫描的模型调用预算：队列积压时一轮最多调 {@link #MAX_CALLS_PER_ROUND} 次，剩下的留给下一轮。
 */
@Component
public class ScanMemo {

    static final int MAX_ERRORS = 3;
    static final Duration ERROR_COOL_OFF = Duration.ofHours(24);
    static final int MAX_CALLS_PER_ROUND = 50;
    private static final String NO_ACTION = "NO_ACTION";
    private static final String ERROR = "ERROR";

    private final JdbcClient jdbc;
    private final Clock clock;

    ScanMemo(JdbcClient jdbc, Clock clock) {
        this.jdbc = jdbc;
        this.clock = clock;
    }

    /** 这一条不用再调模型：已判定不提交，或失败次数到上限且还在冷却期内。 */
    public boolean settled(String key) {
        return jdbc.sql("SELECT outcome, attempts, updated_at FROM agt_scan_memo WHERE memo_key = ?")
                .param(key)
                .query((rs, n) -> settled(
                        rs.getString("outcome"),
                        rs.getInt("attempts"),
                        rs.getObject("updated_at", LocalDateTime.class),
                        now()))
                .optional()
                .orElse(false);
    }

    static boolean settled(String outcome, int attempts, LocalDateTime updatedAt, LocalDateTime now) {
        if (NO_ACTION.equals(outcome)) {
            return true;
        }
        return attempts >= MAX_ERRORS && updatedAt.plus(ERROR_COOL_OFF).isAfter(now);
    }

    /** 模型判定不提交。 */
    public void noAction(String key, AgentSkill skill) {
        upsert(key, skill, NO_ACTION);
    }

    /** 调用或校验失败（累计次数）。 */
    public void failed(String key, AgentSkill skill) {
        upsert(key, skill, ERROR);
    }

    private void upsert(String key, AgentSkill skill, String outcome) {
        LocalDateTime now = now();
        jdbc.sql("""
                        INSERT INTO agt_scan_memo (memo_key, skill, outcome, attempts, created_at, updated_at)
                        VALUES (?, ?, ?, 1, ?, ?)
                        ON DUPLICATE KEY UPDATE outcome = VALUES(outcome), attempts = attempts + 1,
                                                updated_at = VALUES(updated_at)""").params(key, skill.name(), outcome, now, now).update();
    }

    private LocalDateTime now() {
        return LocalDateTime.ofInstant(clock.instant(), ZoneOffset.UTC);
    }

    /** 开始一轮扫描。 */
    public Round round() {
        return new Round(MAX_CALLS_PER_ROUND);
    }

    /** 一轮扫描的模型调用预算；不跨轮、不跨线程。 */
    public static final class Round {
        private int left;

        Round(int budget) {
            this.left = budget;
        }

        /** 取一次调用额度；false 表示这一轮的额度用完，应结束本轮。 */
        public boolean take() {
            if (left <= 0) {
                return false;
            }
            left--;
            return true;
        }
    }
}
