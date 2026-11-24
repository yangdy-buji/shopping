package com.yuanyuan.b2b.domain;

/** 站点存储失败；消息只有操作与错误类别，不带原异常（其消息里有端点）。 */
public class SiteStorageException extends RuntimeException {

    public SiteStorageException(String message) {
        super(message);
    }
}
