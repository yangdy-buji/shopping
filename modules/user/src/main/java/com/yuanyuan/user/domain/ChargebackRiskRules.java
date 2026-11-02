package com.yuanyuan.user.domain;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * 拒付 / 早期欺诈预警历史的付款风险分（变更 iteration-4 #133；参考 Stripe Radar：账号有拒付或欺诈预警历史时提高风险分，
 * 默认 65 分起人工复核、75 分起拦截）。纯函数：
 *
 * <ul>
 *   <li>窗口内每个父单取最重的一类事件计分（同一笔被盗刷的交易通常先有预警、后有拒付，只算一次），没有父单号的事件各自计分
 *   <li>总分 = Σ 权重，封顶 100；≥ blockScore → BLOCK，≥ challengeScore → CHALLENGE（一期无人机验证，调用方按“稍后再试”拒绝），否则 ALLOW
 * </ul>
 * 默认权重：拒付 60、预警 35 → 一次拒付 60 分仍放行（记原因码，风险分可见），两次预警 70 分复核，拒付 + 另一笔预警或两次拒付 ≥ 95 分拦截。
 */
public final class ChargebackRiskRules {

    private ChargebackRiskRules() {}

    /** @param kind DISPUTE / EFW */
    public record Event(String kind, String parentOrderNo, String refNo) {}

    public record Weights(int dispute, int efw, int challengeScore, int blockScore) {}

    /** verdict = ALLOW / CHALLENGE / BLOCK。 */
    public record Result(int score, String verdict, int events) {}

    public static Result score(List<Event> events, Weights w) {
        Map<String, Integer> byOrder = new HashMap<>();
        for (Event e : events) {
            int weight = "DISPUTE".equals(e.kind()) ? w.dispute() : "EFW".equals(e.kind()) ? w.efw() : 0;
            String key = e.parentOrderNo() != null ? "P:" + e.parentOrderNo() : e.kind() + ":" + e.refNo();
            byOrder.merge(key, weight, Math::max);
        }
        int score = Math.min(
                100, byOrder.values().stream().mapToInt(Integer::intValue).sum());
        String verdict = score > 0 && score >= w.blockScore()
                ? "BLOCK"
                : score > 0 && score >= w.challengeScore() ? "CHALLENGE" : "ALLOW";
        return new Result(score, verdict, events.size());
    }
}
