package com.yuanyuan.cs.api;

/**
 * 反通知要素（含明文联系方式：只用于存证，加密落库，toString 已掩码）。
 */
public record CounterNoticeInput(String statement, String contactName, String contactEmail, String signature) {
    @Override
    public String toString() {
        return "CounterNoticeInput[statement=" + (statement == null ? 0 : statement.length())
                + " chars, contactName=***, contactEmail=***, signature=***]";
    }
}
