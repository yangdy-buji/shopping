package com.yuanyuan.spi.logistics;

import com.yuanyuan.spi.Address;
import java.util.List;

/**
 * @param deliverable 供应商确认可投递
 * @param suggested 标准化后的地址（大写、缩写统一、ZIP+4）；不可投递时为空
 * @param poBox 是 PO Box
 * @param military 是军邮（APO / FPO / DPO）
 * @param residential 住宅 / 商业；供应商未返回时为空
 * @param messages 面向用户的英文提示
 */
public record AddressVerification(
        boolean deliverable,
        Address suggested,
        boolean poBox,
        boolean military,
        Boolean residential,
        List<String> messages) {

    public AddressVerification {
        messages = messages == null ? List.of() : List.copyOf(messages);
    }
}
