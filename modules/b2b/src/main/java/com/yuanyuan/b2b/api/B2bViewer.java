package com.yuanyuan.b2b.api;

/**
 * 后台查看人。可见范围：主管看全部，业务员看自己负责的与未分派的；看不到的一律 B2B_NOT_FOUND。
 *
 * @param lead 有 b2b:opportunity-lead
 */
public record B2bViewer(long staffId, boolean lead) {}
