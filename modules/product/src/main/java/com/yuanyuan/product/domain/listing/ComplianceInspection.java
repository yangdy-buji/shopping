package com.yuanyuan.product.domain.listing;

import com.yuanyuan.common.crypto.Hashes;
import com.yuanyuan.product.api.Compliance;
import com.yuanyuan.product.api.ComplianceRulesApi.InspectionHit;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import java.util.stream.Collectors;

/** 已上架商品巡检的判定（管理后台 #5）。纯函数：逐字段跑规则（去重），再查类目必备警示有没有填。 */
public final class ComplianceInspection {

    public static final String MISSING_WARNING = "MISSING_WARNING";

    private ComplianceInspection() {}

    public record Field(String name, String text) {}

    public static List<InspectionHit> inspect(
            RuleBook rules, List<Field> fields, Set<String> requiredFlags, Compliance compliance) {
        List<InspectionHit> out = new ArrayList<>();
        for (Field f : fields) {
            rules.scan(f.text()).stream()
                    .map(h -> new InspectionHit(h.ruleCode(), h.kind(), f.name(), h.matched()))
                    .distinct()
                    .forEach(out::add);
        }
        for (String flag : new TreeSet<>(requiredFlags)) {
            if (RuleBook.WARNING_FLAGS.contains(flag) && !declared(flag, compliance)) {
                out.add(new InspectionHit("warning." + flag, MISSING_WARNING, "Compliance", flag));
            }
        }
        return out;
    }

    private static boolean declared(String flag, Compliance c) {
        if (c == null) {
            return false;
        }
        return switch (flag) {
            case "PROP65" -> c.prop65() != null;
            case "HAZMAT" -> c.hazmat() != null;
            case "BATTERIES" -> c.batteries() != null;
            case "CHILDREN" -> c.children() != null;
            default -> true;
        };
    }

    /** 这组命中的指纹（与顺序无关）：命中不变就不重复开案。 */
    public static String hash(List<InspectionHit> hits) {
        return Hashes.sha256Hex(hits.stream()
                .map(h -> h.ruleCode() + "|" + h.field() + "|" + h.matched())
                .sorted()
                .collect(Collectors.joining("\n")));
    }
}
