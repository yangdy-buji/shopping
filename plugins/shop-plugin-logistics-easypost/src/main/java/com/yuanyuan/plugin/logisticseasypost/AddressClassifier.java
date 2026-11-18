package com.yuanyuan.plugin.logisticseasypost;

import java.util.Locale;
import java.util.Set;
import java.util.regex.Pattern;

/** 地址分类的本地规则：PO Box 与军邮（APO / FPO / DPO）。与平台的 {@code AddressClassifier}（本地桩用）规则相同，各有一份（包不能依赖平台类）。 */
final class AddressClassifier {

    private static final Pattern PO_BOX = Pattern.compile(
            "\\b(P\\.?\\s*O\\.?\\s*BOX|POST\\s+OFFICE\\s+BOX|PO\\s*BOX|P\\s*O\\s*B)\\b", Pattern.CASE_INSENSITIVE);
    private static final Set<String> MILITARY_STATES = Set.of("AA", "AE", "AP");
    private static final Pattern MILITARY_CITY = Pattern.compile("^(APO|FPO|DPO)$", Pattern.CASE_INSENSITIVE);

    private AddressClassifier() {}

    static boolean isPoBox(String line1, String line2) {
        return PO_BOX.matcher(nz(line1)).find() || PO_BOX.matcher(nz(line2)).find();
    }

    static boolean isMilitary(String city, String region) {
        return MILITARY_STATES.contains(nz(region).toUpperCase(Locale.ROOT))
                || MILITARY_CITY.matcher(nz(city).trim()).matches();
    }

    private static String nz(String s) {
        return s == null ? "" : s;
    }
}
