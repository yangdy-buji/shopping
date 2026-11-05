package com.yuanyuan.notification.domain.ext;

import com.yuanyuan.common.ext.ExecutionPolicy;
import com.yuanyuan.common.ext.ExtensionPoint;
import com.yuanyuan.common.ext.ExtensionPointSpec;
import com.yuanyuan.common.ext.FailureMode;

/**
 * 通知模板选择（专题“模型扩展与打标”§9.3）：按订单行的标签与属性选模板，无命中或失败用默认模板。一期调用点是 ORDER_CONFIRMED（行摘要里有标签），
 * 没有生产实现（没有业务规则，变更 iteration-5 #502）。新模板要预置 EMAIL 模板行，发送映射仍看默认模板。
 */
@ExtensionPointSpec(policy = ExecutionPolicy.FIRST_MATCH, onFailure = FailureMode.SKIP)
public interface TemplateSelectExt extends ExtensionPoint {

    String templateCode(String defaultCode);
}
