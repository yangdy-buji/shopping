import {
  cleanup,
  fireEvent,
  screen,
  waitFor,
  within,
} from "@testing-library/react";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { calls, lastDialog, renderPage, serve } from "../../test-utils";
import { RefundExceptionsPage } from "./RefundExceptionsPage";

const row = (over: Record<string, unknown> = {}) => ({
  id: "11",
  refundNo: "RF1",
  attemptNo: "RA1",
  type: "CHANNEL_ALREADY_REFUNDED",
  failCode: "CHANNEL_PAYMENT_ALREADY_REFUNDED",
  amount: { amount: "12.50", currency: "USD" },
  bizType: "AFTERSALE",
  bizNo: "AS1",
  refundStatus: "PROCESSING",
  status: "OPEN",
  createdAt: "2026-11-02T00:00:00Z",
  allowedActions: ["MARK_FAILED", "MARK_SUCCEEDED"],
  ...over,
});

describe("退款异常", () => {
  beforeEach(() => {
    calls.length = 0;
  });
  afterEach(() => {
    cleanup();
    vi.unstubAllGlobals();
  });

  it("默认列出待处理，按类型给出动作，备注必填后提交", async () => {
    serve(
      {
        method: "POST",
        path: "/api/admin/v1/payment/refund-exceptions/11/resolve",
        body: row({ status: "RESOLVED" }),
      },
      {
        path: "/api/admin/v1/payment/refund-exceptions",
        body: {
          items: [
            row(),
            row({
              id: "12",
              refundNo: "RF2",
              type: "FAILED_AFTER_SUCCEEDED",
              allowedActions: ["ACKNOWLEDGE"],
            }),
          ],
          total: 2,
          page: 1,
          size: 20,
        },
      },
    );
    renderPage(<RefundExceptionsPage />, "/payment/refund-exceptions");
    expect(await screen.findAllByText("$12.50")).toHaveLength(2);
    expect(screen.getByText("渠道已全额退款")).toBeTruthy();
    expect(screen.getByText("成功后又失败")).toBeTruthy();
    expect(screen.getByRole("button", { name: "已知悉" })).toBeTruthy();
    expect(calls.some((c) => c.path.includes("status=OPEN"))).toBe(true);

    fireEvent.click(screen.getByRole("button", { name: "标记退款失败" }));
    const dialog = await lastDialog();
    expect(within(dialog).getByText(/没有释放可退额度/)).toBeTruthy();
    fireEvent.click(within(dialog).getByRole("button", { name: /确\s?认/ }));
    expect(await within(dialog).findByText("请填写备注")).toBeTruthy();
    fireEvent.change(within(dialog).getByLabelText("备注"), {
      target: { value: " no refund in Stripe " },
    });
    fireEvent.click(within(dialog).getByRole("button", { name: /确\s?认/ }));
    await waitFor(() =>
      expect(calls.find((c) => c.method === "POST")?.body).toEqual({
        action: "MARK_FAILED",
        remark: "no refund in Stripe",
      }),
    );
  });

  it("已处理页签显示处理结果；处理失败提示错误", async () => {
    serve(
      {
        method: "POST",
        path: "/api/admin/v1/payment/refund-exceptions/11/resolve",
        status: 409,
        body: {
          code: "PAY_REFUND_EXCEPTION_STATE",
          message: "This refund exception has already been handled.",
        },
      },
      {
        path: "/api/admin/v1/payment/refund-exceptions",
        body: {
          items: [
            row(),
            row({
              id: "13",
              status: "RESOLVED",
              resolution: "AUTO",
              allowedActions: [],
            }),
            row({
              id: "14",
              status: "RESOLVED",
              resolution: "RESUBMIT",
              remark: "recovered",
              allowedActions: [],
            }),
          ],
          total: 3,
          page: 1,
          size: 20,
        },
      },
    );
    renderPage(<RefundExceptionsPage />, "/payment/refund-exceptions");
    expect(await screen.findByText("渠道结果到达自动关闭")).toBeTruthy();
    expect(screen.getByText("重新提交：recovered")).toBeTruthy();
    fireEvent.click(screen.getByText("已处理"));
    await waitFor(() =>
      expect(calls.some((c) => c.path.includes("status=RESOLVED"))).toBe(true),
    );
    fireEvent.click(screen.getByText("全部"));
    await waitFor(() =>
      expect(calls.some((c) => !c.path.includes("status="))).toBe(true),
    );

    fireEvent.click(screen.getAllByRole("button", { name: "标记已退款" })[0]);
    const dialog = await lastDialog();
    fireEvent.change(within(dialog).getByLabelText("备注"), {
      target: { value: "seen in dashboard" },
    });
    fireEvent.click(within(dialog).getByRole("button", { name: /确\s?认/ }));
    expect(
      await screen.findByText(
        "This refund exception has already been handled.",
      ),
    ).toBeTruthy();
  });

  it("首次提交超过 23 小时：提示到渠道后台核对，不给重新提交（review 2026-12-21 S3）", async () => {
    serve({
      path: "/api/admin/v1/payment/refund-exceptions",
      body: {
        items: [
          row({
            id: "21",
            refundNo: "RF21",
            type: "RETRY_EXHAUSTED",
            failCode: "IDEMPOTENCY_WINDOW_EXPIRED",
            // 后端已去掉 RESUBMIT；页面按标志再过滤一次
            allowedActions: ["MARK_FAILED", "MARK_SUCCEEDED", "RESUBMIT"],
            resubmitWindowExpired: true,
          }),
          row({
            id: "22",
            refundNo: "RF22",
            type: "RETRY_EXHAUSTED",
            allowedActions: ["MARK_FAILED", "MARK_SUCCEEDED", "RESUBMIT"],
            resubmitWindowExpired: false,
          }),
        ],
        total: 2,
        page: 1,
        size: 20,
      },
    });
    renderPage(<RefundExceptionsPage />, "/payment/refund-exceptions");
    expect(await screen.findByText(/超过 23 小时/)).toBeTruthy();
    expect(screen.getAllByText(/超过 23 小时/)).toHaveLength(1);
    // 只有未过期的那条有“重新提交”
    expect(screen.getAllByRole("button", { name: "重新提交" })).toHaveLength(1);
    expect(screen.getAllByRole("button", { name: "标记退款失败" })).toHaveLength(2);
    // 处理弹窗：过期的那条不再显示“未退可重新提交”的类型说明
    fireEvent.click(screen.getAllByRole("button", { name: "标记退款失败" })[0]);
    const dialog = await lastDialog();
    expect(within(dialog).getByText(/超过 23 小时/)).toBeTruthy();
    expect(within(dialog).queryByText(/未退可重新提交/)).toBeNull();
  });

  it("加载失败显示错误", async () => {
    serve({
      path: "/api/admin/v1/payment/refund-exceptions",
      status: 403,
      body: { code: "COMMON_FORBIDDEN", message: "Forbidden." },
    });
    renderPage(<RefundExceptionsPage />, "/payment/refund-exceptions");
    expect(await screen.findByText("Forbidden.")).toBeTruthy();
  });
});
