package com.yuanyuan.aftersale.api;

import com.yuanyuan.trade.api.ActionView;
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

    /**
     * 子单上进行中的售后进度（买家订单详情 “Cancellation in progress / Refund in progress”，变更 iteration-5 #743）：
     * 任一售后单退款中 → REFUND_IN_PROGRESS，否则拦截中 → CANCELING，都没有为空。调用方须先校验订单归属。
     */
    Optional<OrderAftersaleProgress> orderProgress(String orderNo);

    /**
     * 买家订单详情上的售后入口（变更 iteration-5 #1048）：APPLY_RETURN:{itemId}、VIEW_RETURN:{itemId}、REPORT_NOT_RECEIVED，
     * 只返回当前可用的，没有则为空。只对已发货 / 已完成的子单有值；包裹退回途中由交易判定，调用方另行过滤。调用方须先校验订单归属。
     */
    List<ActionView> orderEntries(String orderNo);

    /**
     * 站点缺省的无理由退货天数（sys_config {@code aftersale.return-window-days}，美国站 30、中国站 site-init 写 7；中国站 C5-2b）：
     * 买家站公告条与政策页展示用，与售后资格判定读同一份配置（商品 / 类目另设的天数以资格接口为准）。
     */
    int returnWindowDays();
}
