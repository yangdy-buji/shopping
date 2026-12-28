package com.yuanyuan.web.admin.inventory;

import com.yuanyuan.user.api.GeoRegionApi;

/** 后台录入中国地址时按区县级行政区划代码回填省市区名称（C4-2d2，cn-#47）；名称以区划表为准，不信任前端传的名称。 */
public final class ChinaRegions {

    /** 回填后的省、市、区县名称。 */
    public record Names(String province, String city, String district) {}

    private ChinaRegions() {}

    /**
     * @return 区划代码是启用的末级时返回名称；否则为 null（调用方按各自的错误码报错）
     */
    public static Names resolve(GeoRegionApi geo, String regionCode) {
        String code = regionCode == null ? null : regionCode.strip();
        if (code == null || !code.matches("\\d{6}")) {
            return null;
        }
        GeoRegionApi.RegionPath path = geo.path(code).orElse(null);
        if (path == null || !path.leaf() || !path.enabled()) {
            return null;
        }
        // 直辖市等没有地级名称时城市回落为省份名；不设区的地级市（如东莞）本身是末级，区县回落为城市名（快递鸟要求区县非空）
        String city = path.city() == null || path.city().isBlank() ? path.province() : path.city();
        String district = path.district() == null || path.district().isBlank() ? city : path.district();
        return new Names(path.province(), city, district);
    }
}
