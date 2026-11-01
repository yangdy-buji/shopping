package com.yuanyuan.aftersale.api;

import java.util.List;
import java.util.Optional;

/**
 * 售后只读查询（迭代 3 新增，设计未单列）：供 web-admin 聚合客服侧栏的售后摘要（客服不能同步调用售后，设计“侧栏数据由 web-admin 聚合并脱敏”）
 * 与管理后台订单详情的售后记录（变更 iteration-3 #19）。不含个人信息。
 */
public interface AftersaleQueryApi {

    /** 子单下的售后单（按创建时间倒序）。 */
    List<AftersaleSummaryView> listByOrder(String orderNo);

    Optional<AftersaleSummaryView> find(String aftersaleNo);
}
