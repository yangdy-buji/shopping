package com.yuanyuan.cs.domain;

import com.yuanyuan.common.BizException;
import com.yuanyuan.common.i18n.MessageText;
import com.yuanyuan.common.site.SiteContext;
import com.yuanyuan.cs.api.CaseStatus;
import com.yuanyuan.cs.api.CsError;
import com.yuanyuan.cs.api.NoticeStage;
import java.time.DayOfWeek;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * 举报与侵权通知规则（设计 §3.3“通知—下架—反通知—恢复”；17 U.S.C. §512(c)(3)、§512(g)）：阶段迁移、可执行动作（工单详情 actions 与写操作校验共用）、
 * 通知与反通知的必填要素、反通知等待期（工作日）。
 *
 * <ul>
 *   <li>kind = COPYRIGHT / TRADEMARK 为侵权通知（IP_NOTICE），其余为举报（REPORT）；</li>
 *   <li>法定反通知等待期只适用版权（COPYRIGHT）：恢复须等待期届满且权利人未告知起诉；商标、仿冒、违禁不设法定等待，法务判定后可直接恢复或维持；</li>
 *   <li>一期平台自营：下架即视为已通知商家（商品运营经工作台待办处理），阶段直接进入 SELLER_NOTIFIED。</li>
 * </ul>
 */
public final class NoticeRules {

    public static final String COPYRIGHT = "COPYRIGHT";
    public static final String TRADEMARK = "TRADEMARK";
    public static final Set<String> KINDS = Set.of("PROHIBITED_ITEM", "COUNTERFEIT", COPYRIGHT, TRADEMARK, "OTHER");
    /** 等待期默认与上下限（§512(g)(2)(C)：不少于 10、不超过 14 个工作日；不扣联邦假日，默认 12 留出假日余量）。 */
    public static final int DEFAULT_WAIT_BUSINESS_DAYS = 12;

    public static final int MIN_WAIT_BUSINESS_DAYS = 10;
    public static final int MAX_WAIT_BUSINESS_DAYS = 14;
    public static final ZoneId BUSINESS_ZONE = SiteContext.businessZone();

    private static final Map<NoticeStage, Set<NoticeStage>> NEXT = Map.of(
            NoticeStage.RECEIVED, EnumSet.of(NoticeStage.TAKEN_DOWN, NoticeStage.REJECTED),
            NoticeStage.TAKEN_DOWN, EnumSet.of(NoticeStage.SELLER_NOTIFIED, NoticeStage.RESTORED, NoticeStage.UPHELD),
            NoticeStage.SELLER_NOTIFIED,
                    EnumSet.of(NoticeStage.COUNTER_RECEIVED, NoticeStage.RESTORED, NoticeStage.UPHELD),
            NoticeStage.COUNTER_RECEIVED, EnumSet.of(NoticeStage.WAITING_PERIOD, NoticeStage.UPHELD),
            NoticeStage.WAITING_PERIOD, EnumSet.of(NoticeStage.RESTORED, NoticeStage.UPHELD),
            NoticeStage.RESTORED, EnumSet.noneOf(NoticeStage.class),
            NoticeStage.UPHELD, EnumSet.noneOf(NoticeStage.class),
            NoticeStage.REJECTED, EnumSet.noneOf(NoticeStage.class));

    private static final Set<NoticeStage> DOWN = EnumSet.of(
            NoticeStage.TAKEN_DOWN,
            NoticeStage.SELLER_NOTIFIED,
            NoticeStage.COUNTER_RECEIVED,
            NoticeStage.WAITING_PERIOD);

    private NoticeRules() {}

    public static boolean isIpNotice(String kind) {
        return COPYRIGHT.equals(kind) || TRADEMARK.equals(kind);
    }

    public static boolean canMove(NoticeStage from, NoticeStage to) {
        return NEXT.get(from).contains(to);
    }

    public static void requireMove(NoticeStage from, NoticeStage to) {
        if (!canMove(from, to)) {
            throw new BizException(
                    CsError.CS_CASE_STATE, MessageText.variant(CsError.CS_CASE_STATE, "actionNotAllowed", to, from));
        }
    }

    /** 判定所需的通知事实。 */
    public record Facts(
            String kind,
            NoticeStage stage,
            boolean complete,
            boolean reviewed,
            Instant restoreDueAt,
            boolean rightsHolderAction) {}

    /**
     * 通知的坐席动作：REVIEW_NOTICE、TAKEDOWN、COUNTER_NOTICE（版权）、RESTORE、UPHOLD、RIGHTS_HOLDER_ACTION（侵权通知）。工单已结案时无动作。
     */
    public static List<String> actions(CaseStatus caseStatus, Facts f, Instant now) {
        List<String> a = new ArrayList<>();
        if (!CaseTransitions.isOpen(caseStatus) || f == null) {
            return a;
        }
        if (f.stage() == NoticeStage.RECEIVED && !f.reviewed()) {
            a.add("REVIEW_NOTICE");
        }
        if (f.stage() == NoticeStage.RECEIVED && f.reviewed() && f.complete()) {
            a.add("TAKEDOWN");
        }
        if (COPYRIGHT.equals(f.kind())
                && (f.stage() == NoticeStage.TAKEN_DOWN || f.stage() == NoticeStage.SELLER_NOTIFIED)) {
            a.add("COUNTER_NOTICE");
        }
        if (restoreBlocker(f, now).isEmpty()) {
            a.add("RESTORE");
        }
        if (DOWN.contains(f.stage())) {
            a.add("UPHOLD");
        }
        if (isIpNotice(f.kind()) && DOWN.contains(f.stage()) && !f.rightsHolderAction()) {
            a.add("RIGHTS_HOLDER_ACTION");
        }
        return a;
    }

    /**
     * 已下架、尚未恢复或维持的通知不能用通用结案 / 关闭（RESOLVE、CLOSE）结束——否则商品会一直封禁而通知没有结论；须走 RESTORE / UPHOLD。
     */
    public static boolean blocksGenericClose(Facts f) {
        return f != null && DOWN.contains(f.stage());
    }

    /**
     * 工单坐席动作合并通知动作：已下架时去掉 RESOLVE / CLOSE，以及 WAIT_REQUESTER（等待买家 7 天无回复会被自动关单，同样绕过恢复或维持）。
     */
    public static List<String> merge(List<String> caseActions, CaseStatus caseStatus, Facts f, Instant now) {
        List<String> a = new ArrayList<>(caseActions);
        if (blocksGenericClose(f)) {
            a.remove("RESOLVE");
            a.remove("CLOSE");
            a.remove("WAIT_REQUESTER");
        }
        a.addAll(actions(caseStatus, f, now));
        return a;
    }

    /** 请求方动作：已下架的举报不能由买家撤回（撤回会关单而商品一直封禁）。 */
    public static List<String> requesterActions(List<String> actions, Facts f) {
        List<String> a = new ArrayList<>(actions);
        if (blocksGenericClose(f)) {
            a.remove("WITHDRAW");
        }
        return a;
    }

    /**
     * 恢复的阻断原因：版权须在 WAITING_PERIOD 且等待期届满（CS_RESTORE_NOT_DUE）、权利人未告知起诉（CS_RESTORE_BLOCKED）；
     * 其他类型在下架后（TAKEN_DOWN / SELLER_NOTIFIED）即可恢复。不在下架阶段为 CS_CASE_STATE。
     */
    public static Optional<CsError> restoreBlocker(Facts f, Instant now) {
        if (f.rightsHolderAction() && DOWN.contains(f.stage())) {
            return Optional.of(CsError.CS_RESTORE_BLOCKED);
        }
        if (COPYRIGHT.equals(f.kind())) {
            if (f.stage() == NoticeStage.COUNTER_RECEIVED
                    || (f.stage() == NoticeStage.WAITING_PERIOD
                            && (f.restoreDueAt() == null || now.isBefore(f.restoreDueAt())))) {
                return Optional.of(CsError.CS_RESTORE_NOT_DUE);
            }
            return f.stage() == NoticeStage.WAITING_PERIOD ? Optional.empty() : Optional.of(CsError.CS_CASE_STATE);
        }
        return f.stage() == NoticeStage.TAKEN_DOWN || f.stage() == NoticeStage.SELLER_NOTIFIED
                ? Optional.empty()
                : Optional.of(CsError.CS_CASE_STATE);
    }

    /** 执行前校验：动作不可执行时抛对应错误码（恢复按阻断原因）。 */
    public static void require(String action, CaseStatus caseStatus, Facts f, Instant now) {
        if (actions(caseStatus, f, now).contains(action)) {
            return;
        }
        if ("RESTORE".equals(action) && CaseTransitions.isOpen(caseStatus)) {
            CsError e = restoreBlocker(f, now).orElse(CsError.CS_CASE_STATE);
            if (e != CsError.CS_CASE_STATE) {
                throw new BizException(e);
            }
        }
        throw new BizException(
                CsError.CS_CASE_STATE,
                MessageText.variant(
                        CsError.CS_CASE_STATE, "actionNotAllowed", action, f == null ? caseStatus : f.stage()));
    }

    // ---------------------------------------------------------------- 要素

    /** 公开表单提交的通知要素。 */
    public record Submission(
            String kind,
            int offerCount,
            int urlCount,
            String description,
            String workDescription,
            String name,
            String email,
            String phone,
            String address,
            boolean goodFaith,
            boolean accuracy,
            String signature) {}

    /**
     * 缺失的要素（字段名，按表单顺序）。侵权通知按 §512(c)(3)(A)：作品说明 workDescription、侵权材料位置（infringingUrls 或 offerIds）、
     * 联系方式（name、email、phone、address）、善意声明 goodFaithStatement、准确性与授权声明 accuracyStatement、电子签名 signature；
     * 举报：说明 description、涉及的商品（offerIds 或 infringingUrls）、联系邮箱（游客）。
     */
    public static List<String> missing(Submission s, boolean signedInBuyer) {
        List<String> m = new ArrayList<>();
        if (isIpNotice(s.kind())) {
            if (blank(s.workDescription())) {
                m.add("workDescription");
            }
            if (s.urlCount() == 0 && s.offerCount() == 0) {
                m.add("infringingUrls");
            }
            for (var e : List.of(
                    Map.entry("name", nz(s.name())),
                    Map.entry("email", nz(s.email())),
                    Map.entry("phone", nz(s.phone())),
                    Map.entry("address", nz(s.address())))) {
                if (blank(e.getValue())) {
                    m.add(e.getKey());
                }
            }
            if (!s.goodFaith()) {
                m.add("goodFaithStatement");
            }
            if (!s.accuracy()) {
                m.add("accuracyStatement");
            }
            if (blank(s.signature())) {
                m.add("signature");
            }
            return m;
        }
        if (blank(s.description())) {
            m.add("description");
        }
        if (s.urlCount() == 0 && s.offerCount() == 0) {
            m.add("offerIds");
        }
        if (!signedInBuyer && blank(s.email())) {
            m.add("email");
        }
        return m;
    }

    /** 反通知缺失的要素（§512(g)(3)）：statement、materialLocation、contactName、contactEmail、contactPhone、contactAddress、consentToJurisdiction、signature。 */
    public static List<String> missingCounter(
            String statement,
            String materialLocation,
            String name,
            String email,
            String phone,
            String address,
            boolean consent,
            String signature) {
        List<String> m = new ArrayList<>();
        for (var e : List.of(
                Map.entry("statement", nz(statement)),
                Map.entry("materialLocation", nz(materialLocation)),
                Map.entry("contactName", nz(name)),
                Map.entry("contactEmail", nz(email)),
                Map.entry("contactPhone", nz(phone)),
                Map.entry("contactAddress", nz(address)))) {
            if (blank(e.getValue())) {
                m.add(e.getKey());
            }
        }
        if (!consent) {
            m.add("consentToJurisdiction");
        }
        if (blank(signature)) {
            m.add("signature");
        }
        return m;
    }

    // ---------------------------------------------------------------- 等待期

    /** 等待期天数：配置值夹在 10–14 个工作日之间。 */
    public static int clampWaitDays(int configured) {
        return Math.max(MIN_WAIT_BUSINESS_DAYS, Math.min(MAX_WAIT_BUSINESS_DAYS, configured));
    }

    /** 从 from 起加 n 个工作日（站点业务日时区的日历，周六日不计；联邦假日暂不扣除），保留当天时刻。 */
    public static Instant plusBusinessDays(Instant from, int n) {
        ZonedDateTime t = from.atZone(BUSINESS_ZONE);
        int added = 0;
        while (added < n) {
            t = t.plusDays(1);
            DayOfWeek d = t.getDayOfWeek();
            if (d != DayOfWeek.SATURDAY && d != DayOfWeek.SUNDAY) {
                added++;
            }
        }
        return t.toInstant();
    }

    private static boolean blank(String s) {
        return s == null || s.isBlank();
    }

    private static String nz(String s) {
        return s == null ? "" : s;
    }
}
