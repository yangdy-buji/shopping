package com.yuanyuan.payment.domain;

import java.util.Objects;

/**
 * 卡校验结果的合并规则（变更 iteration-5 #805，纯函数）。同一尝试可能多次写入（成功后补查、失败事件、重复事件、补拉），规则保证重复写入不改变结果、
 * 不用更不完整的值覆盖已有的值：
 *
 * <ul>
 *   <li>新结果属于另一笔扣款（同一 PaymentIntent 换卡重试，channel charge 不同）：整体以新结果为准
 *   <li>同一笔扣款：AVS（综合 + 地址 + 邮编 + 原始码）、CVC（结果 + 原始码）、3DS（结果 + 责任转移 + 版本 + 原文）、渠道风险（等级 + 分）各为一组，
 *       新组的确定程度更高（空 &lt; 未检查 &lt; 不可用 &lt; 匹配 / 部分 / 不匹配；3DS：空 &lt; 未进行 &lt; 有结果）才替换；同等时字段更全才替换，否则保留原值
 * </ul>
 */
public final class CardCheckRules {

    private CardCheckRules() {}

    /** 规范化后的卡校验结果（库中列的值）。 */
    public record Values(
            String charge,
            String avs,
            String addressLine,
            String postalCode,
            String avsRaw,
            String cvc,
            String cvcRaw,
            String threeDs,
            Boolean liabilityShift,
            String threeDsVersion,
            String threeDsRaw,
            String riskLevel,
            Integer riskScore) {

        /** 除扣款号外全部为空。 */
        public boolean isEmpty() {
            return avs == null
                    && addressLine == null
                    && postalCode == null
                    && avsRaw == null
                    && cvc == null
                    && cvcRaw == null
                    && threeDs == null
                    && liabilityShift == null
                    && threeDsVersion == null
                    && threeDsRaw == null
                    && riskLevel == null
                    && riskScore == null;
        }
    }

    /**
     * 合并。
     *
     * @return 合并后的值；与当前值相同（无需写库）或新结果为空时返回 null
     */
    public static Values merge(Values current, Values incoming) {
        if (incoming == null || incoming.isEmpty()) {
            return null;
        }
        if (current == null || current.isEmpty()) {
            return incoming;
        }
        if (incoming.charge() != null
                && current.charge() != null
                && !incoming.charge().equals(current.charge())) {
            return incoming.equals(current) ? null : incoming;
        }
        boolean avs = better(
                checkRank(group(incoming.avs(), incoming.addressLine(), incoming.postalCode())),
                checkRank(group(current.avs(), current.addressLine(), current.postalCode())),
                count(incoming.avs(), incoming.addressLine(), incoming.postalCode(), incoming.avsRaw()),
                count(current.avs(), current.addressLine(), current.postalCode(), current.avsRaw()));
        boolean cvc = better(
                checkRank(incoming.cvc()),
                checkRank(current.cvc()),
                count(incoming.cvc(), incoming.cvcRaw()),
                count(current.cvc(), current.cvcRaw()));
        boolean tds = better(
                threeDsRank(incoming.threeDs()),
                threeDsRank(current.threeDs()),
                count(incoming.threeDs(), incoming.liabilityShift(), incoming.threeDsVersion(), incoming.threeDsRaw()),
                count(current.threeDs(), current.liabilityShift(), current.threeDsVersion(), current.threeDsRaw()));
        int riskIn = count(incoming.riskLevel(), incoming.riskScore());
        int riskCur = count(current.riskLevel(), current.riskScore());
        boolean risk = riskIn > riskCur;
        Values out = new Values(
                current.charge() != null ? current.charge() : incoming.charge(),
                avs ? incoming.avs() : current.avs(),
                avs ? incoming.addressLine() : current.addressLine(),
                avs ? incoming.postalCode() : current.postalCode(),
                avs ? incoming.avsRaw() : current.avsRaw(),
                cvc ? incoming.cvc() : current.cvc(),
                cvc ? incoming.cvcRaw() : current.cvcRaw(),
                tds ? incoming.threeDs() : current.threeDs(),
                tds ? incoming.liabilityShift() : current.liabilityShift(),
                tds ? incoming.threeDsVersion() : current.threeDsVersion(),
                tds ? incoming.threeDsRaw() : current.threeDsRaw(),
                risk ? incoming.riskLevel() : current.riskLevel(),
                risk ? incoming.riskScore() : current.riskScore());
        return out.equals(current) ? null : out;
    }

    /** 单项校验的确定程度：空 0、UNCHECKED 1、UNAVAILABLE 2、MATCH / PARTIAL / NO_MATCH 3。 */
    static int checkRank(String v) {
        if (v == null) {
            return 0;
        }
        return switch (v) {
            case "UNCHECKED" -> 1;
            case "UNAVAILABLE" -> 2;
            default -> 3;
        };
    }

    /** 3DS 的确定程度：空 0、NOT_PERFORMED 1、有结果 2。 */
    static int threeDsRank(String v) {
        if (v == null) {
            return 0;
        }
        return "NOT_PERFORMED".equals(v) ? 1 : 2;
    }

    /** AVS 组的代表值：综合结果，没有时取两项中更确定的一项。 */
    private static String group(String avs, String line, String postal) {
        if (avs != null) {
            return avs;
        }
        return checkRank(line) >= checkRank(postal) ? line : postal;
    }

    private static boolean better(int rankIn, int rankCur, int fieldsIn, int fieldsCur) {
        return rankIn > rankCur || (rankIn == rankCur && fieldsIn > fieldsCur);
    }

    private static int count(Object... vs) {
        int n = 0;
        for (Object v : vs) {
            if (Objects.nonNull(v)) {
                n++;
            }
        }
        return n;
    }
}
