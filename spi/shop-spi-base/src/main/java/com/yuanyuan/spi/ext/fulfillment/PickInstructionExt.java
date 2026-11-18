package com.yuanyuan.spi.ext.fulfillment;

import com.yuanyuan.spi.ext.ExecutionPolicy;
import com.yuanyuan.spi.ext.ExtensionPoint;
import com.yuanyuan.spi.ext.ExtensionPointSpec;
import com.yuanyuan.spi.ext.FailureMode;

/**
 * 作业指引（专题“模型扩展与打标”§9.3；平台 SPI 计划 R4 从 fulfillment 的 {@code domain.ext} 搬到契约包 {@code com.yuanyuan.spi.ext.fulfillment}，
 * 礼品单、大件、锂电池场景包实现它，变更 platform-spi #261）。设计写 FIRST_MATCH，但同一行可以既是大件又带锂电池、两条都要打印，所以按 ALL 逐行执行（变更 iteration-5 #501）。
 * 指引进拣货单（PDF 只支持 ASCII），是英文，不走资源文件；不含个人信息。
 */
@ExtensionPointSpec(policy = ExecutionPolicy.ALL, onFailure = FailureMode.SKIP)
public interface PickInstructionExt extends ExtensionPoint {

    /**
     * @param lineTitle 行标题；订单级判定时为空
     * @param giftOrder 整单是礼物订单
     * @return 指引文本；不产生指引时为空
     */
    String instruction(String lineTitle, boolean giftOrder);
}
