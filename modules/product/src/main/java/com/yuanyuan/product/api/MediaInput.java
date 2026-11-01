package com.yuanyuan.product.api;

/** 媒体输入；url 为对象存储的公开地址（预签名上传后取得）。mediaType：IMAGE / VIDEO / MANUAL_PDF。 */
public record MediaInput(String mediaType, String url, String altText) {}
