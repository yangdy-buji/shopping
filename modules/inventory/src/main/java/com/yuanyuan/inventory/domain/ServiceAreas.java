package com.yuanyuan.inventory.domain;

import com.yuanyuan.common.BizException;
import com.yuanyuan.common.CommonError;
import com.yuanyuan.common.i18n.MessageText;
import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;

/**
 * 仓库配送区域判定（warehouse_service_area；设计 Warehouse.covers：排除规则优先，精确度 ZIP5 > ZIP3 > STATE）。
 *
 * <p>取与收货地匹配的最精确一级：该级有排除行即不覆盖，否则有包含行即覆盖；任何一级都没匹配时，仓库没有配置包含行即视为全国配送
 * （迭代 1 预置的默认仓没有区域行，变更 #41），否则不覆盖。
 */
public final class ServiceAreas {

    private ServiceAreas() {}

    public enum AreaType {
        STATE,
        ZIP3,
        ZIP5
    }

    public record Area(AreaType type, String code, boolean excluded) {}

    private static final Pattern STATE = Pattern.compile("[A-Z]{2}");
    private static final Pattern ZIP3 = Pattern.compile("\\d{3}");
    private static final Pattern ZIP5 = Pattern.compile("\\d{5}");

    /** 校验并规范化（州代码转大写），非法抛 COMMON_INVALID_ARGUMENT。 */
    public static Area normalize(String type, String code, boolean excluded) {
        AreaType t;
        try {
            t = AreaType.valueOf(type);
        } catch (IllegalArgumentException | NullPointerException e) {
            throw new BizException(
                    CommonError.COMMON_INVALID_ARGUMENT,
                    MessageText.variant(CommonError.COMMON_INVALID_ARGUMENT, "inventory.areaType"));
        }
        String c = code == null ? "" : code.trim().toUpperCase(Locale.ROOT);
        Pattern p = switch (t) {
            case STATE -> STATE;
            case ZIP3 -> ZIP3;
            case ZIP5 -> ZIP5;
        };
        if (!p.matcher(c).matches()) {
            throw new BizException(
                    CommonError.COMMON_INVALID_ARGUMENT,
                    MessageText.variant(
                            CommonError.COMMON_INVALID_ARGUMENT, "inventory.areaCode", String.valueOf(code)));
        }
        return new Area(t, c, excluded);
    }

    /**
     * @param zip 收货邮编（可为 ZIP+4，只取前 5 位）
     * @param state 收货州，可空（空时 STATE 级不参与匹配）
     */
    public static boolean covers(List<Area> areas, String zip, String state) {
        if (areas == null || areas.isEmpty()) {
            return true;
        }
        String z5 = zip == null ? "" : zip.trim();
        z5 = z5.length() >= 5 ? z5.substring(0, 5) : z5;
        String z3 = z5.length() >= 3 ? z5.substring(0, 3) : "";
        String st = state == null ? "" : state.trim().toUpperCase(Locale.ROOT);
        for (AreaType level : new AreaType[] {AreaType.ZIP5, AreaType.ZIP3, AreaType.STATE}) {
            String key = switch (level) {
                case ZIP5 -> z5;
                case ZIP3 -> z3;
                case STATE -> st;
            };
            if (key.isEmpty()) {
                continue;
            }
            List<Area> matched = areas.stream()
                    .filter(a -> a.type() == level && a.code().equals(key))
                    .toList();
            if (matched.stream().anyMatch(Area::excluded)) {
                return false;
            }
            if (!matched.isEmpty()) {
                return true;
            }
        }
        // 各级都没命中：只配了排除行的仓视为“全国配送、排除少数地区”，配了包含行的仓视为“只送包含地区”
        return areas.stream().allMatch(Area::excluded);
    }
}
