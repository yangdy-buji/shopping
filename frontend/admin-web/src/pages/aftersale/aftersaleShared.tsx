import { INSPECT_RESULTS } from "./aftersaleApi";

/** 售后页共用的常量（从 AftersalePage 拆出）。 */
export const INSPECT_LABELS: Record<string, string> = Object.fromEntries(INSPECT_RESULTS);

/** 强制退款复核页签（迭代 4 #123）：只对有 aftersale:force_refund 的员工显示。 */
export const FORCE_REVIEW_TAB = "FORCE_REFUND_REVIEW";
