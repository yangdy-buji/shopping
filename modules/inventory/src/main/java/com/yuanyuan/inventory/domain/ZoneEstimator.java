package com.yuanyuan.inventory.domain;

import java.util.Map;

/**
 * 运费分区的“直线距离”退化（库存与仓储“就近”：查不到 shipping_zone 时退化为直线距离）。距离按发货州与收货州的地理中心点
 * 粗略计算（州中心点为近似值，同州按 0 距离），再按 USPS 的分区距离段换算为 zone 1–8；未知地区返回 {@link #UNKNOWN}。
 * 真实分区以导入 shipping_zone 的 USPS / UPS 分区表为准（变更 #43）。
 *
 * <p>精度说明：同州恒为 zone 1，大州（CA、TX）内的远近无法区分；它用于选仓“就近”规则在候选仓之间排序，以及履约 estimateDelivery 按“服务级别 × 分区”查在途天数；运费模板按州与重量计费，不用分区。
 */
public final class ZoneEstimator {

    private ZoneEstimator() {}

    /** 无法判断时的分区（排在所有已知分区之后）。 */
    public static final int UNKNOWN = 9;

    /** 各州（含 DC、PR、VI、GU）地理中心的近似经纬度。 */
    static final Map<String, double[]> CENTROIDS = Map.ofEntries(
            Map.entry("AL", new double[] {32.8, -86.8}),
            Map.entry("AK", new double[] {61.4, -152.3}),
            Map.entry("AZ", new double[] {34.2, -111.7}),
            Map.entry("AR", new double[] {34.9, -92.4}),
            Map.entry("CA", new double[] {37.2, -119.5}),
            Map.entry("CO", new double[] {39.0, -105.5}),
            Map.entry("CT", new double[] {41.6, -72.7}),
            Map.entry("DE", new double[] {39.0, -75.5}),
            Map.entry("DC", new double[] {38.9, -77.0}),
            Map.entry("FL", new double[] {28.6, -82.4}),
            Map.entry("GA", new double[] {32.7, -83.4}),
            Map.entry("HI", new double[] {20.8, -156.3}),
            Map.entry("ID", new double[] {44.4, -114.6}),
            Map.entry("IL", new double[] {40.0, -89.2}),
            Map.entry("IN", new double[] {39.9, -86.3}),
            Map.entry("IA", new double[] {42.1, -93.5}),
            Map.entry("KS", new double[] {38.5, -98.4}),
            Map.entry("KY", new double[] {37.5, -85.3}),
            Map.entry("LA", new double[] {31.1, -92.0}),
            Map.entry("ME", new double[] {45.4, -69.2}),
            Map.entry("MD", new double[] {39.0, -76.8}),
            Map.entry("MA", new double[] {42.3, -71.8}),
            Map.entry("MI", new double[] {44.3, -85.4}),
            Map.entry("MN", new double[] {46.3, -94.3}),
            Map.entry("MS", new double[] {32.7, -89.7}),
            Map.entry("MO", new double[] {38.4, -92.5}),
            Map.entry("MT", new double[] {47.0, -109.6}),
            Map.entry("NE", new double[] {41.5, -99.8}),
            Map.entry("NV", new double[] {39.3, -116.6}),
            Map.entry("NH", new double[] {43.7, -71.6}),
            Map.entry("NJ", new double[] {40.2, -74.7}),
            Map.entry("NM", new double[] {34.4, -106.1}),
            Map.entry("NY", new double[] {42.9, -75.5}),
            Map.entry("NC", new double[] {35.6, -79.4}),
            Map.entry("ND", new double[] {47.5, -100.5}),
            Map.entry("OH", new double[] {40.3, -82.8}),
            Map.entry("OK", new double[] {35.6, -97.5}),
            Map.entry("OR", new double[] {43.9, -120.6}),
            Map.entry("PA", new double[] {40.9, -77.8}),
            Map.entry("RI", new double[] {41.7, -71.5}),
            Map.entry("SC", new double[] {33.9, -80.9}),
            Map.entry("SD", new double[] {44.4, -100.2}),
            Map.entry("TN", new double[] {35.9, -86.4}),
            Map.entry("TX", new double[] {31.5, -99.3}),
            Map.entry("UT", new double[] {39.3, -111.7}),
            Map.entry("VT", new double[] {44.1, -72.7}),
            Map.entry("VA", new double[] {37.5, -78.9}),
            Map.entry("WA", new double[] {47.4, -120.5}),
            Map.entry("WV", new double[] {38.6, -80.6}),
            Map.entry("WI", new double[] {44.6, -89.9}),
            Map.entry("WY", new double[] {43.0, -107.6}),
            Map.entry("PR", new double[] {18.2, -66.5}),
            Map.entry("VI", new double[] {18.3, -64.9}),
            Map.entry("GU", new double[] {13.4, 144.8}));

    /** 两州之间的估算分区；任一州未知（军邮 AA / AE / AP 等）返回 {@link #UNKNOWN}。 */
    public static int zone(String originState, String destState) {
        double[] a = originState == null ? null : CENTROIDS.get(originState);
        double[] b = destState == null ? null : CENTROIDS.get(destState);
        if (a == null || b == null) {
            return UNKNOWN;
        }
        return zoneForMiles(miles(a[0], a[1], b[0], b[1]));
    }

    /** USPS 分区距离段：≤50 → 1，≤150 → 2，≤300 → 3，≤600 → 4，≤1000 → 5，≤1400 → 6，≤1800 → 7，其余 8。 */
    public static int zoneForMiles(double miles) {
        double[] limits = {50, 150, 300, 600, 1000, 1400, 1800};
        for (int i = 0; i < limits.length; i++) {
            if (miles <= limits[i]) {
                return i + 1;
            }
        }
        return 8;
    }

    static double miles(double lat1, double lon1, double lat2, double lon2) {
        double r = 3958.8;
        double dLat = Math.toRadians(lat2 - lat1);
        double dLon = Math.toRadians(lon2 - lon1);
        double h = Math.sin(dLat / 2) * Math.sin(dLat / 2)
                + Math.cos(Math.toRadians(lat1))
                        * Math.cos(Math.toRadians(lat2))
                        * Math.sin(dLon / 2)
                        * Math.sin(dLon / 2);
        return 2 * r * Math.asin(Math.min(1, Math.sqrt(h)));
    }
}
