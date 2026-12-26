package com.yuanyuan.trade.api;

/**
 * 订单动作编码（交易“服务接口”注释与专题“交易状态机与钱货一致性”§4）。迭代 2 用到 PAY、CANCEL、VIEW_LOGISTICS（无包裹时不可用）；
 * 其余随对应迭代启用。挂在服务行上的动作后缀行号，如 BOOK_SERVICE:{itemId}。
 */
public final class OrderActionCodes {

    private OrderActionCodes() {}

    public static final String PAY = "PAY";
    /** 待支付取消（关单并释放资源）。 */
    public static final String CANCEL = "CANCEL";
    /** 付款后取消：冷静期内一键取消、之后申请取消（迭代 3）。 */
    public static final String CANCEL_AFTER_PAY = "CANCEL_AFTER_PAY";

    public static final String MODIFY_ADDRESS = "MODIFY_ADDRESS";
    /** 按商品行申请售后，后缀行号 APPLY_RETURN:{itemId}；由售后判定（AftersaleQueryApi.orderEntries），买家接口层并入订单详情。 */
    public static final String APPLY_RETURN = "APPLY_RETURN";
    /** 商品行已有进行中的售后，改为查看进度，后缀行号 VIEW_RETURN:{itemId}；判定来源同 APPLY_RETURN。 */
    public static final String VIEW_RETURN = "VIEW_RETURN";
    /** 报未收到货（整张子单）；判定来源同 APPLY_RETURN。 */
    public static final String REPORT_NOT_RECEIVED = "REPORT_NOT_RECEIVED";

    public static final String VIEW_LOGISTICS = "VIEW_LOGISTICS";
    public static final String DOWNLOAD_RECEIPT = "DOWNLOAD_RECEIPT";
    public static final String REBUY = "REBUY";
    /** 查看二维码 / 凭证。 */
    public static final String VIEW_CODE = "VIEW_CODE";
    /** 买家确认收货（中国站 §5.11 第 3 条，C4-1a，cn-#40）：已发货的实物子单由买家主动完成；只在中国站的阶段白名单内。 */
    public static final String CONFIRM_RECEIPT = "CONFIRM_RECEIPT";
    /** 买家删除订单（变更 iteration-5 #1057）：已完成或已取消的子单从买家侧隐藏，数据保留。 */
    public static final String DELETE = "DELETE";
    /** 确认上门服务完成（二期）。 */
    public static final String CONFIRM_SERVICE = "CONFIRM_SERVICE";

    public static final String BOOK_SERVICE = "BOOK_SERVICE";
    public static final String RESCHEDULE_SERVICE = "RESCHEDULE_SERVICE";
    public static final String VIEW_SERVICE = "VIEW_SERVICE";
    // 管理后台侧
    public static final String ADD_REMARK = "ADD_REMARK";
    public static final String INTERCEPT = "INTERCEPT";
    public static final String FORCE_CLOSE = "FORCE_CLOSE";
    public static final String COMPLETE_BY_OPS = "COMPLETE_BY_OPS";
    public static final String POSTPONE_COMPLETION = "POSTPONE_COMPLETION";
    /** 客服代取消（已付款未出库，规则同买家申请取消；迭代 3 切片 4 追加）。 */
    public static final String CANCEL_BY_OPS = "CANCEL_BY_OPS";
}
