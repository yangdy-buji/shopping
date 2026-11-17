package com.yuanyuan.common.log;

import com.yuanyuan.common.BizCoded;
import org.aopalliance.intercept.MethodInterceptor;
import org.aopalliance.intercept.MethodInvocation;

/**
 * 模块事件监听入口的业务身份 MDC（平台 SPI 计划 A7，变更 platform-spi #62）：参数里第一个带非空业务身份的事件（{@link BizCoded}）
 * 在整个监听调用期间写入 {@link BizLogContext#MDC_KEY}，结束后恢复。排在异步之后、锁重试与事务之前，重试告警与事务内日志都带身份。
 * 不带业务身份的事件（与订单无关、或 platform-spi #33 未加的事件）不写。
 */
public final class BizCodeMdcInterceptor implements MethodInterceptor {

    @Override
    public Object invoke(MethodInvocation invocation) throws Throwable {
        String bizCode = null;
        for (Object arg : invocation.getArguments()) {
            if (arg instanceof BizCoded b && b.bizCode() != null && !b.bizCode().isBlank()) {
                bizCode = b.bizCode();
                break;
            }
        }
        if (bizCode == null) {
            return invocation.proceed();
        }
        try (BizLogContext.Scope ignored = BizLogContext.open(bizCode)) {
            return invocation.proceed();
        }
    }
}
