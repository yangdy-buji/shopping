import { cleanup, fireEvent, screen, waitFor, within } from "@testing-library/react";
import { afterEach, describe, expect, it, vi } from "vitest";
import { lastDialog, renderPage } from "../../test-utils";
import { IssueModal } from "./TemplatesTab";

const template = { id: "9", name: "$5 off", type: "AMOUNT_OFF", status: "ACTIVE" };

afterEach(() => {
  cleanup();
  vi.unstubAllGlobals();
});

/** 上传文件发券（变更 iteration-4 #385）：签发预签名 PUT → 直传 → 带 fileKey 发券；没选文件不提交；直传失败提示。 */
describe("发券：上传 CSV 名单", () => {
  function stub(putStatus = 200) {
    const seen: { method: string; url: string; body?: unknown; headers?: HeadersInit }[] = [];
    vi.stubGlobal(
      "fetch",
      vi.fn(async (url: string, init?: RequestInit) => {
        const method = init?.method ?? "GET";
        seen.push({
          method,
          url: String(url),
          body: typeof init?.body === "string" ? JSON.parse(init.body) : init?.body,
          headers: init?.headers,
        });
        if (String(url).endsWith("/issues/uploads")) {
          return Response.json({ fileKey: "promotion/issue-list/2026/11/a.csv", uploadUrl: "https://minio.test/put?sig=1" });
        }
        if (String(url).startsWith("https://minio.test/")) {
          return new Response(null, { status: putStatus });
        }
        return Response.json({ batchNo: "ISS-1", planned: 2, issued: 0, skipped: 0, status: "PENDING" });
      }),
    );
    return seen;
  }

  it("签发、直传、带 fileKey 发券", async () => {
    const seen = stub();
    const onClose = vi.fn();
    renderPage(<IssueModal template={template} onClose={onClose} />);
    const dialog = await lastDialog();
    fireEvent.click(within(dialog).getByLabelText("上传 CSV"));
    const input = (await within(dialog).findByLabelText("名单文件")) as HTMLInputElement;
    const file = new File(["buyer_id\n101\n102\n"], "list.csv", { type: "text/csv" });
    fireEvent.change(input, { target: { files: [file] } });
    fireEvent.click(within(dialog).getByRole("button", { name: /确\s*定|OK/ }));
    await waitFor(() => expect(onClose).toHaveBeenCalled());
    expect(seen[0]).toMatchObject({ method: "POST", body: { contentLength: file.size } });
    expect(seen[1]).toMatchObject({ method: "PUT", url: "https://minio.test/put?sig=1", body: file });
    expect(seen[2].body).toMatchObject({ templateId: "9", fileKey: "promotion/issue-list/2026/11/a.csv" });
    expect((seen[2].body as Record<string, unknown>).buyerIds).toBeUndefined();
  });

  it("未选文件提示，直传失败提示", async () => {
    const seen = stub(403);
    const onClose = vi.fn();
    renderPage(<IssueModal template={template} onClose={onClose} />);
    const dialog = await lastDialog();
    fireEvent.click(within(dialog).getByLabelText("上传 CSV"));
    await within(dialog).findByLabelText("名单文件");
    fireEvent.click(within(dialog).getByRole("button", { name: /确\s*定|OK/ }));
    expect(await screen.findByText("请选择 CSV 文件")).toBeTruthy();
    expect(seen).toHaveLength(0);
    fireEvent.change(within(dialog).getByLabelText("名单文件"), {
      target: { files: [new File(["1\n"], "l.csv", { type: "text/csv" })] },
    });
    fireEvent.click(within(dialog).getByRole("button", { name: /确\s*定|OK/ }));
    expect(await screen.findByText("发券失败")).toBeTruthy();
    expect(onClose).not.toHaveBeenCalled();
  });
});
