package com.yuanyuan.cs.api;

import java.util.List;
import java.util.Map;

/**
 * 客服侧栏（外部客服工具侧栏与工作台工单详情的工单上下文）。设计 §3.1：侧栏数据由 web-admin 聚合并脱敏——本接口只返回工单上下文与关联键（买家 ID、订单号、售后单号），
 * 订单摘要（交易 OpsOrderApi.detail，收货人脱敏）、物流（履约 listPackages）、售后（售后 AftersaleQueryApi.listByOrder）由 web-admin 取并脱敏；
 * 客服不能同步调用售后（变更 iteration-3 #19）。web 模块不能调用渠道模块，外部工具侧栏请求的验签经本接口转 channel-open。迭代 3 新增，实现随切片 5。
 */
public interface CsSidebarApi {

    /**
     * 外部工具侧栏请求：经 channel-open 验签（CS 前缀错误 CS_SIDEBAR_SIGNATURE_INVALID），按 ticketId 找绑定工单；未绑定时按 buyerToken / 邮箱识别买家。
     *
     * @param headers 原始请求头（名称小写）
     * @param body 原始请求体（验签需要原文）
     */
    SidebarContextView lookupForTool(String provider, Map<String, String> headers, byte[] body);

    /** 工作台内：按工单号取上下文。 */
    SidebarContextView lookupByCase(String caseNo);

    /**
     * @param buyerId 识别出的买家，未识别为空
     * @param recentOrderNos 工单关联订单优先，其余为买家最近订单（交易只读，最多 5 个）
     * @param recentEvents 最近 10 条内部时间线
     */
    record SidebarContextView(
            CaseSummaryView caseSummary,
            Long buyerId,
            String orderNo,
            String aftersaleNo,
            List<String> recentOrderNos,
            List<CaseEventView> recentEvents) {}
}
