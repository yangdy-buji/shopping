package com.yuanyuan.plugin.logisticssf;

import com.yuanyuan.spi.tck.tax.TaxStubServer.Response;
import java.util.Map;

/** 顺丰形状的应答（按开放平台公开文档的示例写，全部是虚构值；费用的 name 故意与 type 对不上或缺失，解析只看 type）。 */
final class SfFixtures {

    static final String TIMES =
            "{\"success\":true,\"errorCode\":\"S0000\",\"errorMsg\":null,\"msgData\":{\"deliverTmDto\":["
                    + "{\"businessType\":\"1\",\"businessTypeDesc\":\"顺丰特快\",\"deliverTime\":\"2026-12-25 12:00:00,2026-12-25 12:00:00\"},"
                    + "{\"businessType\":\"2\",\"businessTypeDesc\":\"顺丰标快\",\"deliverTime\":\"2026-12-26 18:00:00,2026-12-27 12:00:00\","
                    + "\"fee\":null,\"searchPrice\":\"0\",\"closeTime\":null}]}}";

    static final String FEES =
            "{\"success\":true,\"errorCode\":\"S0000\",\"errorMsg\":null,\"msgData\":{\"waybillInfo\":{"
                    + "\"waybillNo\":\"SF1000000000001\",\"customerAcctCode\":\"0000000000\",\"meterageWeightQty\":1.5,\"realWeightQty\":1.2,"
                    + "\"addresseeContName\":\"小小\"},\"waybillFeeList\":[{\"type\":\"1\",\"name\":\"保费\",\"value\":15.0,"
                    + "\"paymentTypeCode\":\"1\",\"settlementTypeCode\":\"2\"},{\"type\":\"3\",\"value\":6.0},"
                    + "{\"type\":\"102\",\"name\":\"优惠\",\"value\":2.5}]}}";

    private SfFixtures() {}

    static Response ok(String data) {
        return Response.json(SfShippingProvider.JSON.writeValueAsString(
                Map.of("apiResultCode", "A1000", "apiErrorMsg", "", "apiResponseID", "tck", "apiResultData", data)));
    }

    static Response gateway(String code) {
        return Response.json("{\"apiResultCode\":\"" + code + "\",\"apiErrorMsg\":\"partnerID TCKPARTNER rejected\","
                + "\"apiResponseID\":\"tck\",\"apiResultData\":\"\"}");
    }

    /** 官方失败示例：字段名是 errorMessage、错误码带前导空格。 */
    static String error(String code) {
        return "{\"success\":false,\"errorCode\":\" " + code + "\",\"errorMessage\":\"tck\"}";
    }
}
