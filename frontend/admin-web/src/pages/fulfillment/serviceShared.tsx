/** 送装服务页共用的工单状态颜色（从 ServicePages 拆出）。 */
/** 状态码 → Tag 颜色（成功 green、处理中 blue、警告 orange、失败 red、已结束 default）。 */
export const STATUS_COLOR: Record<string, string> = {
  AVAILABLE: "green", VALID: "green", ACTIVE: "green", OPEN: "green", SUCCEEDED: "green",
  ALLOCATED: "blue", PENDING_REVIEW: "blue", PENDING: "blue", PROCESSING: "processing", CREATED: "blue",
  EXPIRING: "orange", ON_LEAVE: "orange", SUSPENDED: "orange",
  EXPIRED: "red", REJECTED: "red", FAILED: "red",
  VOIDED: "default", LEFT: "default", CLOSED: "default", CANCELED: "default",
};
