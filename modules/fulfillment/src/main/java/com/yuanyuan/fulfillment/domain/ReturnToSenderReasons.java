package com.yuanyuan.fulfillment.domain;

import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * 退回发件人原因（一期收尾切片 F，变更 iteration-4 #394）：仓库扫到退回包裹时，按该包裹的轨迹（tracking_event.raw_code = "status/status_detail"、
 * description = 承运商文字）判定 ReturnToSenderReceived.returnReason，售后据此决定是否提供“地址原因 7 天内免费重发”（#382）。
 *
 * <ol>
 *   <li>status_detail 精确匹配：EasyPost 文档值 address_correction → ADDRESS、refused → REFUSED、expired → UNCLAIMED；
 *       另防御性接受承运商侧常见的地址类明细（address_not_found、incorrect_address、insufficient_address 等）；</li>
 *   <li>status_detail 为通用值（如 return）时看承运商文字（USPS “Return to Sender - Insufficient Address / No Such Number / Refused /
 *       Unclaimed …”）：先判拒收、再判无人领取、最后判地址（“Refused by addressee” 含 address 字样，不能先判地址）；地址只认短语，不认单词 address；</li>
 *   <li>退回那一条只有通用文字时，从新到旧回看更早的轨迹（承运商常把原因写在退回前的异常扫描上），取第一条能判定的；都判定不了为 OTHER。</li>
 * </ol>
 *
 * 2026-12-03 用 EasyPost 测试 key 核实（checklist F1）：测试运单号 EZ5000000005 的退回轨迹为 status_detail = return、
 * 文字 “Address Does Not Exist - Returning to Sender”，即通用 return 加承运商文字，走第 2 条；status_detail 精确值仍以首批真实退回件为准。
 */
public final class ReturnToSenderReasons {

    /** 与事件 ReturnToSenderReceived.returnReason 的取值一致。 */
    public enum Reason {
        ADDRESS,
        REFUSED,
        UNCLAIMED,
        OTHER
    }

    /** 一条轨迹：rawCode 形如 "return_to_sender/return"，message 为承运商文字（可空）。 */
    public record Point(String rawCode, String message) {}

    private static final Map<String, Reason> DETAILS = Map.ofEntries(
            Map.entry("address_correction", Reason.ADDRESS),
            Map.entry("address_not_found", Reason.ADDRESS),
            Map.entry("incorrect_address", Reason.ADDRESS),
            Map.entry("insufficient_address", Reason.ADDRESS),
            Map.entry("invalid_address", Reason.ADDRESS),
            Map.entry("undeliverable_address", Reason.ADDRESS),
            Map.entry("refused", Reason.REFUSED),
            Map.entry("expired", Reason.UNCLAIMED),
            Map.entry("unclaimed", Reason.UNCLAIMED));

    private static final Set<String> REFUSED_WORDS = Set.of("refused", "rejected by recipient", "delivery declined");
    private static final Set<String> UNCLAIMED_WORDS =
            Set.of("unclaimed", "not picked up", "not collected", "pickup period expired", "held beyond");
    private static final Set<String> ADDRESS_PHRASES = Set.of(
            "insufficient address",
            "incomplete address",
            "incorrect address",
            "invalid address",
            "bad address",
            "wrong address",
            "address not found",
            "address unknown",
            "address does not exist",
            "address correction",
            "no such number",
            "no such street",
            "not deliverable as addressed",
            "undeliverable as addressed",
            "attempted not known",
            "attempted - not known",
            "attempted-not known",
            "vacant",
            "no mail receptacle",
            "unable to forward",
            "left no address",
            "no forwarding");

    private ReturnToSenderReasons() {}

    /** 按轨迹（从新到旧）判定；空列表为 OTHER。 */
    public static Reason classify(List<Point> newestFirst) {
        if (newestFirst == null) {
            return Reason.OTHER;
        }
        for (Point p : newestFirst) {
            Reason r = of(p.rawCode(), p.message());
            if (r != Reason.OTHER) {
                return r;
            }
        }
        return Reason.OTHER;
    }

    /** 单条轨迹：rawCode 可以是 "status/status_detail" 或单独的 status_detail。 */
    public static Reason of(String rawCode, String message) {
        String detail = detail(rawCode);
        Reason byDetail = detail == null ? null : DETAILS.get(detail);
        if (byDetail != null) {
            return byDetail;
        }
        if (message == null || message.isBlank()) {
            return Reason.OTHER;
        }
        String m = message.toLowerCase(Locale.ROOT).replaceAll("\\s+", " ");
        if (containsAny(m, REFUSED_WORDS)) {
            return Reason.REFUSED;
        }
        if (containsAny(m, UNCLAIMED_WORDS)) {
            return Reason.UNCLAIMED;
        }
        if (containsAny(m, ADDRESS_PHRASES)) {
            return Reason.ADDRESS;
        }
        return Reason.OTHER;
    }

    private static String detail(String rawCode) {
        if (rawCode == null || rawCode.isBlank()) {
            return null;
        }
        int slash = rawCode.indexOf('/');
        String d = slash < 0 ? rawCode : rawCode.substring(slash + 1);
        return d.trim().toLowerCase(Locale.ROOT);
    }

    private static boolean containsAny(String text, Set<String> words) {
        for (String w : words) {
            if (text.contains(w)) {
                return true;
            }
        }
        return false;
    }
}
