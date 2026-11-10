package com.yuanyuan.fulfillment.domain.ext;

import com.yuanyuan.common.ext.ExecutionPolicy;
import com.yuanyuan.common.ext.ExtensionPoint;
import com.yuanyuan.common.ext.ExtensionPointSpec;
import com.yuanyuan.common.ext.FailureMode;

/**
 * 作业指引（专题“模型扩展与打标”§9.3）。设计写 FIRST_MATCH，但同一行可以既是大件又带锂电池、两条都要打印，所以按 ALL 逐行执行（变更 iteration-5 #501）。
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
