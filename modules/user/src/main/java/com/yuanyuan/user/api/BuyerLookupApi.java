package com.yuanyuan.user.api;

import java.util.Optional;

/**
 * 按邮箱哈希识别买家（只读；一期收尾 A8，设计变更 iteration-4 #310）。调用方：客服（外部客服工具 webhook 只带邮箱哈希）。
 * 哈希口径与 common {@code Hashes.emailHash} 相同（小写去空白后 SHA-256）；只返回正常状态的买家（已注销、封禁不返回）。
 */
public interface BuyerLookupApi {

    Optional<Long> buyerIdByEmailHash(String emailHash);
}
