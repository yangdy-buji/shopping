import { cleanup, fireEvent, render, screen, waitFor } from "@testing-library/react";
import { afterEach, describe, expect, it, vi } from "vitest";
import { SourceSurvey } from "./source-survey";

const calls: { method: string; path: string; body?: unknown; headers?: HeadersInit }[] = [];

function serve(status: unknown, post: { status?: number; body?: unknown } = {}) {
  vi.stubGlobal(
    "fetch",
    vi.fn(async (url: string, init?: RequestInit) => {
      const method = init?.method ?? "GET";
      calls.push({ method, path: String(url), body: init?.body ? JSON.parse(String(init.body)) : undefined, headers: init?.headers });
      const body = method === "GET" ? status : (post.body ?? { show: false, parentOrderNo: "P1", answer: "FRIEND" });
      return new Response(JSON.stringify(body), {
        status: method === "GET" ? 200 : (post.status ?? 200),
        headers: { "content-type": "application/json" },
      });
    }),
  );
}

describe("支付后来源问卷", () => {
  afterEach(() => {
    cleanup();
    vi.unstubAllGlobals();
    calls.length = 0;
  });

  it("可跳过：提交 SKIPPED 后整块收起，不留致谢", async () => {
    serve({ show: true, parentOrderNo: "P1" }, { body: { show: false, parentOrderNo: "P1", answer: "SKIPPED" } });
    render(<SourceSurvey orderNo="S1" />);
    expect(await screen.findByText("How did you hear about us?")).toBeTruthy();
    expect(calls[0].path).toBe("/api/buyer/v1/orders/S1/source-survey");
    fireEvent.click(screen.getByRole("button", { name: "Skip" }));
    await waitFor(() => expect(screen.queryByText("How did you hear about us?")).toBeNull());
    expect(calls.at(-1)).toMatchObject({ method: "POST", body: { answer: "SKIPPED" } });
    expect(screen.queryByText("Thanks for letting us know.")).toBeNull();
  });

  it("选择后提交，之后隐藏并致谢；其他来源带补充说明", async () => {
    serve({ show: true, parentOrderNo: "P1" });
    render(<SourceSurvey orderNo="S1" />);
    const submit = await screen.findByRole("button", { name: "Submit" });
    expect((submit as HTMLButtonElement).disabled).toBe(true);
    fireEvent.click(screen.getByLabelText("Other"));
    fireEvent.change(screen.getByLabelText("Tell us where (optional)"), { target: { value: " A podcast " } });
    fireEvent.click(submit);
    expect(await screen.findByText("Thanks for letting us know.")).toBeTruthy();
    expect(screen.queryByText("How did you hear about us?")).toBeNull();
    expect(calls.at(-1)).toMatchObject({ method: "POST", body: { answer: "OTHER", otherText: "A podcast" } });
  });

  it("开关关闭或已答过（show = false）时不渲染", async () => {
    serve({ show: false, parentOrderNo: "P1", answer: "FRIEND" });
    const { container } = render(<SourceSurvey orderNo="S1" />);
    await waitFor(() => expect(calls).toHaveLength(1));
    expect(container.innerHTML).toBe("");
  });

  it("别处已答（409 ANA_SURVEY_ANSWERED）也收起；其他失败提示重试", async () => {
    serve({ show: true, parentOrderNo: "P1" }, { status: 409, body: { code: "ANA_SURVEY_ANSWERED", message: "answered" } });
    render(<SourceSurvey orderNo="S1" />);
    fireEvent.click(await screen.findByLabelText("A friend"));
    fireEvent.click(screen.getByRole("button", { name: "Submit" }));
    await waitFor(() => expect(screen.queryByText("How did you hear about us?")).toBeNull());

    cleanup();
    serve({ show: true, parentOrderNo: "P1" }, { status: 500, body: { code: "COMMON_INTERNAL", message: "boom" } });
    render(<SourceSurvey orderNo="S1" />);
    fireEvent.click(await screen.findByRole("button", { name: "Skip" }));
    expect(await screen.findByRole("alert")).toBeTruthy();
    expect(screen.getByText("How did you hear about us?")).toBeTruthy();
  });
});
