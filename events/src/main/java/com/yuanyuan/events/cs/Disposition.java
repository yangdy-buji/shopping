package com.yuanyuan.events.cs;

/**
 * 投诉处置。
 *
 * @param type COMPENSATION / TAKEDOWN / WARNING / PENALTY_SUGGESTED
 */
public record Disposition(String type, String refNo) {}
