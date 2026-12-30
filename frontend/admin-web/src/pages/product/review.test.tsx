import { cleanup, fireEvent, screen, waitFor } from "@testing-library/react";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { MENU, filterMenu } from "../../menu";
import { calls, lastDialog, pick, renderPage, serve } from "../../test-utils";
import { ImageInput } from "./ImageInput";
import { ReviewPage } from "./ReviewPage";

const submissions = {
  items: [
    {
      submissionId: "900",
      sellerName: "Acme",
      type: "NEW_PRODUCT",
      status: "PENDING",
      payload: JSON.stringify({ familyName: "Breeze 10000", categoryId: "ID", variants: [{ title: "Coolio Breeze 10000", gtin: "4006381333931", mainImage: "https://img.example/a.jpg", detailHtml: "<p>Quiet<script>x()</script></p>", bulletPoints: ["Low noise"], weightLb: 2 }] }).replace('"ID"', "2138074670094630913"),
      evidenceUrls: ["https://coolio.example/specs"],
      offerIds: ["503"],
      createdAt: "2026-11-10T08:00:00Z",
    },
    { submissionId: "901", type: "EDIT_SUGGESTION", status: "PENDING", payload: JSON.stringify({ title: "New title" }), offerIds: [], createdAt: "2026-11-10T09:00:00Z" },
    { submissionId: "902", type: "NEW_PRODUCT", status: "PENDING", payload: "not json", offerIds: [] },
  ],
  total: 3,
  page: 1,
  size: 50,
};

describe("商品审核", () => {
  beforeEach(() => {
    calls.length = 0;
  });
  afterEach(() => {
    cleanup();
    vi.unstubAllGlobals();
  });

  it("菜单：商品审核与召回单需要 product:review", () => {
    const menu = filterMenu(MENU, new Set(["product:review"]));
    // 发品提交记录的列表接口接受 listing:submission 或 product:review，菜单与之一致（变更 iteration-5 #770）
    // 菜单分组后（变更 iteration-5 #802）商品在“零售运营”分组内，组内按使用频率排
    const product = menu.flatMap((g) => g.children ?? []).find((m) => m.key === "product");
    expect(product?.children?.map((c) => c.key)).toEqual(["product-reviews", "listing-submissions", "listing-inspection", "recalls"]);
  });

  it("展开后看得到商家、类目名、图片、卖点和重量", async () => {
    serve(
      { path: "/api/admin/v1/product-reviews/submissions", body: submissions },
      { path: "/api/admin/v1/catalog/categories", body: [{ categoryId: "1", name: "Home", children: [{ categoryId: "2138074670094630913", name: "Air conditioners" }] }] },
      { path: "/api/admin/v1/catalog/brands", body: [] },
    );
    renderPage(<ReviewPage />);
    expect(await screen.findByText("Acme")).toBeTruthy();
    fireEvent.click(screen.getAllByRole("button", { name: /Expand row|展开行/ })[0]);
    expect(await screen.findByText("Air conditioners")).toBeTruthy();
    expect(screen.getByText("Low noise")).toBeTruthy();
    expect(screen.getByText(/^Quiet/)).toBeTruthy();
    expect(screen.getByText("2 磅")).toBeTruthy();
    expect(document.querySelector('img[src="https://img.example/a.jpg"]')).toBeTruthy();
  });

  it("产品提交：通过与驳回（须填原因）", async () => {
    serve(
      { method: "POST", path: "/api/admin/v1/product-reviews/submissions/900/review", body: { submissionId: "900", status: "APPROVED", productId: "310", boundOfferIds: ["503"] } },
      { method: "POST", path: "/api/admin/v1/product-reviews/submissions/901/review", body: { submissionId: "901", status: "REJECTED" } },
      { path: "/api/admin/v1/product-reviews/submissions", body: submissions },
    );
    renderPage(<ReviewPage />);
    expect(await screen.findByText("Breeze 10000：Coolio Breeze 10000（GTIN 4006381333931）")).toBeTruthy();
    expect(screen.getByText("标题 → New title")).toBeTruthy(); // 字段名改为中文（变更 iteration-5 #797）
    expect(screen.getByText("not json")).toBeTruthy();
    fireEvent.click(screen.getAllByRole("button", { name: /通\s*过/ })[0]);
    await waitFor(() => expect(calls.some((c) => c.path.endsWith("/900/review"))).toBe(true));
    expect(calls.find((c) => c.path.endsWith("/900/review"))!.body).toMatchObject({ approve: true });

    fireEvent.click(screen.getAllByRole("button", { name: /驳\s*回/ })[1]);
    fireEvent.change(await screen.findByLabelText("驳回原因"), { target: { value: "Missing evidence" } });
    fireEvent.click(await screen.findByRole("button", { name: /确\s*定|OK/ }));
    await waitFor(() => expect(calls.some((c) => c.path.endsWith("/901/review"))).toBe(true));
    expect(calls.find((c) => c.path.endsWith("/901/review"))!.body).toEqual({ approve: false, note: "Missing evidence" });

    await pick("提交状态", "已通过");
    await waitFor(() => expect(calls.some((c) => c.path.includes("status=APPROVED"))).toBe(true));
  });

  it("商品内容与品牌授权审核", async () => {
    serve(
      { method: "POST", path: "/api/admin/v1/product-reviews/offers/501/content-review", status: 204 },
      { method: "POST", path: "/api/admin/v1/product-reviews/brand-authorizations/80/review", status: 409, body: { code: "PRODUCT_ILLEGAL_STATE", message: "This action isn't allowed in the current status." } },
      { path: "/api/admin/v1/product-reviews/offers", body: { items: [{ offerId: "501", sellerSku: "BRZ-BLK", title: "Breeze Black", status: "DRAFT", contentReviewStatus: "PENDING" }], total: 1, page: 1, size: 50 } },
      { path: "/api/admin/v1/product-reviews/brand-authorizations", body: { items: [{ authId: "80", brandName: "Coolio", authType: "AUTHORIZED_DEALER", evidence: ["http://x/auth.pdf"], status: "PENDING" }], total: 1, page: 1, size: 50 } },
      { path: "/api/admin/v1/product-reviews/submissions", body: { items: [], total: 0, page: 1, size: 50 } },
    );
    renderPage(<ReviewPage />);
    fireEvent.click(screen.getByRole("tab", { name: "商品内容" }));
    expect(await screen.findByText("Breeze Black")).toBeTruthy();
    fireEvent.click(screen.getByRole("button", { name: /通\s*过/ }));
    await waitFor(() => expect(calls.some((c) => c.path.endsWith("/501/content-review"))).toBe(true));

    fireEvent.click(screen.getByRole("tab", { name: "品牌授权" }));
    expect(await screen.findByText("Coolio")).toBeTruthy();
    expect(screen.getByText("长期")).toBeTruthy();
    fireEvent.click(screen.getAllByRole("button", { name: /通\s*过/ }).at(-1)!);
    expect(await screen.findByText("This action isn't allowed in the current status.")).toBeTruthy();
  });

  it("封禁（须填原因）与解封", async () => {
    serve(
      { method: "POST", path: "/api/admin/v1/product-reviews/offers/ban", body: { succeeded: ["502"], failed: {} } },
      { method: "POST", path: "/api/admin/v1/product-reviews/offers/unban", body: { succeeded: [], failed: { "504": "PRODUCT_BLOCKED" } } },
      {
        path: "/api/admin/v1/product-reviews/offers",
        body: {
          items: [
            { offerId: "502", sellerSku: "BRZ-WHT", title: "Breeze White", status: "ON_SHELF" },
            { offerId: "504", sellerSku: "BRZ-OLD", title: "Breeze Old", status: "BANNED", banReason: "CPSC" },
          ],
          total: 2,
          page: 1,
          size: 50,
        },
      },
      { path: "/api/admin/v1/product-reviews/submissions", body: { items: [], total: 0, page: 1, size: 50 } },
    );
    renderPage(<ReviewPage />);
    fireEvent.click(screen.getByRole("tab", { name: "封禁管理" }));
    expect(await screen.findByText("Breeze White")).toBeTruthy();
    fireEvent.click(screen.getByRole("button", { name: /封\s*禁/ }));
    const dialog = await lastDialog();
    fireEvent.change(await screen.findByLabelText("封禁原因"), { target: { value: "IP_NOTICE:CS1" } });
    fireEvent.click(dialog.querySelector(".ant-btn-primary")!);
    await waitFor(() => expect(calls.some((c) => c.path.endsWith("/ban"))).toBe(true));
    expect(calls.find((c) => c.path.endsWith("/ban"))!.body).toEqual({ offerIds: ["502"], reason: "IP_NOTICE:CS1" });
    fireEvent.click(screen.getByRole("button", { name: /解\s*封/ }));
    expect(await screen.findByText("操作失败")).toBeTruthy();
  });

  it("图片：预签名直传后回填公开地址", async () => {
    const onChange = vi.fn();
    serve({ method: "POST", path: "/api/admin/v1/product-library/media/uploads", body: { objectKey: "product/2026/11/1.jpg", putUrl: "http://localhost:9100/shop-media/product/2026/11/1.jpg?X-Amz-Signature=x", publicUrl: "http://localhost:9100/shop-media/product/2026/11/1.jpg", contentType: "image/jpeg" } });
    const fetchMock = globalThis.fetch as unknown as ReturnType<typeof vi.fn>;
    const original = fetchMock.getMockImplementation() as (u: string, i?: RequestInit) => Promise<Response>;
    fetchMock.mockImplementation(async (url: string, init?: RequestInit) =>
      String(url).startsWith("http://localhost:9100") ? new Response(null, { status: 200 }) : original(url, init),
    );
    renderPage(<ImageInput value="http://x/old.png" onChange={onChange} />);
    const file = new File(["x"], "front.jpg", { type: "image/jpeg" });
    fireEvent.change(screen.getByTestId("image-file"), { target: { files: [file] } });
    await waitFor(() => expect(onChange).toHaveBeenCalledWith("http://localhost:9100/shop-media/product/2026/11/1.jpg"));
    const put = fetchMock.mock.calls.find((c) => String(c[0]).startsWith("http://localhost:9100"))!;
    expect((put[1] as RequestInit).method).toBe("PUT");
    expect(calls.find((c) => c.path.endsWith("/media/uploads"))!.body).toEqual({ fileName: "front.jpg", contentType: "image/jpeg", sizeBytes: 1 });
    fireEvent.change(screen.getByPlaceholderText("https://…"), { target: { value: "" } });
    expect(onChange).toHaveBeenLastCalledWith(undefined);
  });

  it("图片：上传失败提示", async () => {
    serve({ method: "POST", path: "/api/admin/v1/product-library/media/uploads", status: 400, body: { code: "PRODUCT_MEDIA_INVALID", message: "Only JPEG, PNG or WebP images up to 10 MB are supported." } });
    renderPage(<ImageInput />);
    fireEvent.change(screen.getByTestId("image-file"), { target: { files: [new File(["x"], "a.gif", { type: "image/gif" })] } });
    expect(await screen.findByText("Only JPEG, PNG or WebP images up to 10 MB are supported.")).toBeTruthy();
  });
});
