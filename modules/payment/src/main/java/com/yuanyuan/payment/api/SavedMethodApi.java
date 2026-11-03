package com.yuanyuan.payment.api;

import com.yuanyuan.payment.api.PaymentApi.SavedMethodView;
import java.util.List;

/**
 * 已保存的支付方式（支付“服务接口”SavedMethodApi；“交互校验补充：一次性购买的已保存支付方式（G5）”，切片 P A28，变更 iteration-4 #366）。
 * 调用方：web-buyer（结算页列出、账号页查看 / 设默认 / 删除）。
 *
 * <p>保存：买家在结算页勾选“保存此卡”，支付以 setup_future_usage = on_session 创建，收款成功后按渠道返回的支付方式落库（同一张卡按支付方式身份去重，保留最新的）。
 * 使用：结算页选已保存的卡（StartPaymentCommand.savedMethodId），PaymentIntent 带 customer 与 payment_method 直接确认，必要时仍要 3DS。
 * 只列出未过期的卡；一次性购买与订阅共用同一张表（订阅占用随二期）。
 */
public interface SavedMethodApi {

    /** 买家的已保存支付方式（默认在前，过期的不列）。 */
    List<SavedMethodView> listSavedMethods(long userId);

    /** @throws com.yuanyuan.common.BizException PAY_METHOD_NOT_FOUND（不存在、已删除或不属于该买家） */
    void setDefault(long userId, long savedMethodId);

    /**
     * 删除：先在渠道解除关联，再本地置 DETACHED；被有效订阅占用时抛 PAY_METHOD_IN_USE。幂等（已删除视为成功）。
     *
     * @throws com.yuanyuan.common.BizException PAY_METHOD_NOT_FOUND / PAY_METHOD_IN_USE / PAY_CHANNEL_UNAVAILABLE
     */
    void deleteSavedMethod(long userId, long savedMethodId);
}
