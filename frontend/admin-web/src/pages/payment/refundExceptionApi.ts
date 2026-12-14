import { request, type AdminComponents } from "@yuanyuan/api-client";
import { qs } from "../../api";
import { t } from "../../i18n";

type S = AdminComponents["schemas"];
export type RefundExceptionRow = S["RefundExceptionRow"];
export type RefundExceptionPage = S["PageResultRefundExceptionRow"];

export const REFUND_EXCEPTION_ACTIONS = [
  "ACKNOWLEDGE",
  "RESUBMIT",
  "MARK_SUCCEEDED",
  "MARK_FAILED",
] as const;
export type RefundExceptionAction = (typeof REFUND_EXCEPTION_ACTIONS)[number];

/** 异常类型：说明运营要做什么（变更 iteration-4 #183–#185）。 */
export const REFUND_EXCEPTION_TYPES: Record<
  string,
  { label: string; color: string; hint: string }
> = {
  FAILED_AFTER_SUCCEEDED: {
    label: t("成功后又失败"),
    color: "red",
    hint: t("渠道先报退款成功、后又报失败，款未退到买家。系统不自动冲回账本：请财务联系买家并线下重新退款或冲账后标记已知悉。"),
  },
  RETRY_EXHAUSTED: {
    label: t("重发超限"),
    color: "orange",
    hint: t("渠道持续不可用（5xx、限流或鉴权失败），自动重发已达上限，可退额度仍被占用。先在 Stripe 后台按退款单号核对：未退可重新提交（同一幂等键），已退或已失败按核对结果标记。"),
  },
  CHANNEL_ALREADY_REFUNDED: {
    label: t("渠道已全额退款"),
    color: "gold",
    hint: t("渠道报该笔已全额退款，系统没有释放可退额度。请在 Stripe 后台核对：确属本次退款的标记成功，否则标记失败。"),
  },
  PENDING_TOO_LONG: {
    label: t("处理中过久"),
    color: "blue",
    hint: t("退款已提交渠道，但长时间仍在处理中（天数见运行参数 payment.refund.pending-alert-days）。系统会继续查询，渠道出结果后自动关闭；也可在渠道后台按退款单号核对后标记成功或失败。"),
  },
};

export const REFUND_EXCEPTION_ACTION_LABELS: Record<
  RefundExceptionAction,
  string
> = {
  ACKNOWLEDGE: t("已知悉"),
  RESUBMIT: t("重新提交"),
  MARK_SUCCEEDED: t("标记已退款"),
  MARK_FAILED: t("标记退款失败"),
};

const base = "/api/admin/v1/payment/refund-exceptions";

/** 支付与退款 · 退款异常（payment:refund:exception）。 */
export const refundExceptionApi = {
  list: (status: string | undefined, page: number) =>
    request<RefundExceptionPage>(`${base}?${qs({ status, page, size: 20 })}`),
  resolve: (id: string, action: RefundExceptionAction, remark: string) =>
    request<RefundExceptionRow>(`${base}/${encodeURIComponent(id)}/resolve`, {
      method: "POST",
      body: { action, remark },
    }),
};
