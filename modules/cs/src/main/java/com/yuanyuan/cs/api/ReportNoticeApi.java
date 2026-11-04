package com.yuanyuan.cs.api;

import java.util.List;

/**
 * 公开举报与侵权通知（设计 §3.3 受理；迭代 5 切片 5D）。调用方：web-buyer 公开表单（限频与人机验证在接口层完成），游客可提交。
 *
 * <p>kind = COPYRIGHT / TRADEMARK 建 IP_NOTICE 工单（请求方 RIGHTS_HOLDER，队列 IP_NOTICE，自动法律保留），须带齐通知要素
 * （17 U.S.C. §512(c)(3)：作品说明、侵权材料位置、联系方式（姓名、邮箱、电话、地址）、善意声明、准确性与授权声明、电子签名），缺项抛
 * COMMON_INVALID_ARGUMENT（field 指出缺的要素）；PROHIBITED_ITEM / COUNTERFEIT / OTHER 建 REPORT 工单（登录买家为 BUYER，否则 GUEST）。
 * 联系方式 AES-GCM 加密存 cs_contact；站外请求方收到不含正文的受理回执。幂等键 requestId。
 */
public interface ReportNoticeApi {

    String KIND_PROHIBITED_ITEM = "PROHIBITED_ITEM";
    String KIND_COUNTERFEIT = "COUNTERFEIT";
    String KIND_COPYRIGHT = "COPYRIGHT";
    String KIND_TRADEMARK = "TRADEMARK";
    String KIND_OTHER = "OTHER";

    ReportResult submit(SubmitReportCommand cmd);

    /**
     * @param buyerId 已登录买家，游客为 0
     * @param offerIds 从商品页“Report this item”进入时带上；侵权通知可只给链接
     * @param infringingUrls 侵权材料所在的页面地址
     * @param description 举报说明（REPORT 必填）
     * @param workDescription 被侵权作品或商标说明、登记号（IP_NOTICE 必填）
     */
    record SubmitReportCommand(
            String requestId,
            long buyerId,
            String kind,
            List<Long> offerIds,
            List<String> infringingUrls,
            String description,
            String workDescription,
            String name,
            String email,
            String phone,
            String address,
            boolean goodFaithStatement,
            boolean accuracyStatement,
            String signature) {

        @Override
        public String toString() {
            return "SubmitReportCommand[requestId=" + requestId + ", kind=" + kind + "]";
        }
    }

    /** @param caseType REPORT / IP_NOTICE；created = false 表示同一 requestId 的重复提交 */
    record ReportResult(String caseNo, String caseType, boolean created) {}
}
