package com.yuanyuan.plugin.logisticskdniao;

/** 快递鸟推送样例（技术文档 v6.0 §4.2.2 的形状）：两单，一单派件中、一单暂无轨迹。 */
final class KdniaoFixtures {

    static final String PUSH =
            "{\"PushTime\":\"2026-12-03 10:00:00\",\"EBusinessID\":\"1237100\",\"Count\":\"2\",\"Data\":["
                    + "{\"EBusinessID\":\"1237100\",\"OrderCode\":\"D20261203001-1\",\"ShipperCode\":\"SF\",\"LogisticCode\":\"SF1000000000001\","
                    + "\"Success\":true,\"State\":\"2\",\"StateEx\":\"202\",\"Location\":\"杭州市\",\"Traces\":["
                    + "{\"AcceptTime\":\"2026-12-02 18:00:00\",\"AcceptStation\":\"顺丰速运 已收取快件\",\"Location\":\"深圳市\",\"Action\":\"1\"},"
                    + "{\"AcceptTime\":\"2026-12-03 09:30:00\",\"AcceptStation\":\"快件交给张师傅，正在派送途中\",\"Location\":\"杭州市\",\"Action\":\"202\"}]},"
                    + "{\"EBusinessID\":\"1237100\",\"OrderCode\":\"\",\"ShipperCode\":\"ZTO\",\"LogisticCode\":\"7300000000001\","
                    + "\"Success\":false,\"Reason\":\"暂无轨迹信息\",\"State\":\"0\",\"Traces\":[]}]}";

    private KdniaoFixtures() {}
}
