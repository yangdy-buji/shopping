package com.yuanyuan.user.api;

/**
 * 法律保留查询（隐私与合规“法律保留”；一期收尾 A1，设计变更 iteration-4 #309）。调用方：各模块的删除执行器与到期删除任务（cs），
 * 删除前检查，命中则跳过并记录。建立与解除在管理后台（PrivacyAdminApi，记审计）。
 */
public interface LegalHoldApi {

    String SCOPE_USER = "USER";
    String SCOPE_ORDER = "ORDER";
    String SCOPE_CASE = "CASE";

    /** 生效中（未解除）的保留返回 true。 */
    boolean isHeld(String scopeType, String scopeId);
}
