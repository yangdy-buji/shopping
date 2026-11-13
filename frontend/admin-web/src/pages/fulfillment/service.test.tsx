import { cleanup, fireEvent, screen, waitFor } from "@testing-library/react";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { calls, renderPage, serve } from "../../test-utils";
import { createServiceOffer, ServiceCatalogPage } from "./ServiceCatalogPage";
import { ServiceProvidersPage, TechnicianPage, WorkOrdersPage } from "./ServicePages";
import { recordOptions, serviceAdminApi, WORK_ORDER_STATUS } from "./serviceApi";

beforeEach(() => {
  calls.length = 0;
});
afterEach(() => {
  cleanup();
  vi.unstubAllGlobals();
});

const provider = { id: "5", providerCode: "SELF", providerType: "SELF", name: "Install Team", integrationMode: "MANUAL", priority: 10, status: "ACTIVE" };
const providerDetail = {
  provider,
  contactMasked: "***0100 / t***@example.test",
  licenses: [{ id: "71", licenseType: "GENERAL_LIABILITY", licenseNo: "GL-1", validTo: "2027-12-01", status: "PENDING_REVIEW" }],
  technicians: [{ id: "81", name: "Sam", phoneMasked: "***0155", skills: ["INSTALL"], status: "ACTIVE" }],
  areas: [{ zipPrefix: "946", serviceType: "INSTALL", timeZone: "America/Los_Angeles", leadDays: 2 }],
};
const order = {
  workOrderNo: "WO1",
  orderNo: "O1",
  serviceType: "INSTALL",
  title: "Install",
  status: "DISPATCHED",
  scheduledDate: "2026-11-08",
  windowCode: "AM",
  providerName: "Install Team",
  serviceZip: "94607",
  deliveryNo: "DL1",
  onHold: false,
};

describe("service work orders", () => {
  it("offers only the next steps of each status", () => {
    expect(recordOptions("DISPATCHED").map((o) => o.value)).toContain("STARTED");
    expect(recordOptions("DISPATCHED").map((o) => o.value)).not.toContain("COMPLETED");
    expect(recordOptions("IN_PROGRESS").map((o) => o.value)).toContain("COMPLETED");
    expect(recordOptions("SCHEDULED").map((o) => o.value)).toEqual(["TECHNICIAN_NO_SHOW"]);
    expect(recordOptions("COMPLETED")).toEqual([]);
  });

  it("has a label for every status", () => {
    for (const s of ["PENDING_SCHEDULE", "SCHEDULED", "DISPATCHED", "IN_PROGRESS", "COMPLETED", "FAILED", "CANCELLED"]) {
      expect(WORK_ORDER_STATUS[s]).toBeTruthy();
    }
  });

  it("every api call hits the expected path", async () => {
    serve(
      { method: "POST", path: "/api/admin/v1/service", body: {} },
      { method: "PUT", path: "/api/admin/v1/service", body: {} },
      { path: "/api/admin/v1/service", body: [] },
    );
    await serviceAdminApi.createProvider({ name: "x" });
    await serviceAdminApi.addLicense("5", {});
    await serviceAdminApi.reviewLicense("71", true);
    await serviceAdminApi.addTechnician("5", {});
    await serviceAdminApi.saveAreas("5", []);
    await serviceAdminApi.saveCapacity("5", {});
    await serviceAdminApi.capacity("5", "2026-11-01", "2026-11-30");
    await serviceAdminApi.setSlotOpen("9", false);
    await serviceAdminApi.suspend("5", "MANUAL");
    await serviceAdminApi.resume("5");
    await serviceAdminApi.dispatch("WO1", "5");
    await serviceAdminApi.schedule("WO1", "9");
    await serviceAdminApi.record("WO1", { status: "STARTED" });
    await serviceAdminApi.pickup("DL1");
    await serviceAdminApi.myWorkOrder("WO1");
    await serviceAdminApi.techStart("WO1");
    await serviceAdminApi.techProof("WO1", "AFTER_PHOTO", "k");
    await serviceAdminApi.techComplete("WO1");
    await serviceAdminApi.techException("WO1", "BUYER_NO_SHOW", []);
    expect(calls.find((c) => c.path.endsWith("/licenses/71/review"))?.body).toEqual({ approved: true });
    expect(calls.find((c) => c.path.endsWith("/work-orders/WO1/schedule"))?.body).toMatchObject({ slotId: "9" });
    expect(calls.some((c) => c.path.endsWith("/deliveries/DL1/pickup"))).toBe(true);
    expect(calls.find((c) => c.path.endsWith("/technician/work-orders/WO1/exception"))?.body).toMatchObject({ type: "BUYER_NO_SHOW" });
  });
});

describe("服务商管理", () => {
  it("列出服务方，打开详情可审核资质、暂停", async () => {
    serve(
      { path: "/api/admin/v1/service/providers/5/capacity", body: [{ id: "9", date: "2026-11-08", windowCode: "AM", capacity: 5, held: 1, booked: 2, status: "OPEN" }] },
      { path: "/api/admin/v1/service/providers/5", body: providerDetail },
      { path: "/api/admin/v1/service/providers", body: [provider] },
      { method: "POST", path: "/api/admin/v1/service/licenses/71/review", body: {} },
      { method: "POST", path: "/api/admin/v1/service/providers/5/suspend", body: { count: 0 } },
    );
    renderPage(<ServiceProvidersPage />);
    expect((await screen.findAllByText("合作中")).length).toBeGreaterThan(0); // 服务方、资质、技师、时段状态走字典（变更 iteration-5 #758）
    fireEvent.click(await screen.findByRole("button", { name: /管\s?理/ }));
    expect((await screen.findAllByText("待审核")).length).toBeGreaterThan(0);
    expect(screen.queryByText("PENDING_REVIEW")).toBeNull();
    fireEvent.click(await screen.findByRole("button", { name: /通\s?过/ }));
    await waitFor(() => expect(calls.some((c) => c.path.endsWith("/licenses/71/review"))).toBe(true));
    fireEvent.click(screen.getByRole("button", { name: /暂\s?停/ }));
    await waitFor(() => expect(calls.find((c) => c.path.endsWith("/providers/5/suspend"))?.body).toEqual({ reason: "MANUAL" }));
    fireEvent.click(screen.getByRole("tab", { name: "技师" }));
    expect(await screen.findByText("在岗")).toBeTruthy();
    expect(screen.getAllByText("安装").length).toBeGreaterThan(0); // 技能走服务类型显示名
    expect(screen.queryByText("INSTALL")).toBeNull();
    fireEvent.click(screen.getByRole("tab", { name: "时段与产能" }));
    expect(await screen.findByText("开放")).toBeTruthy();
  });
});

describe("服务商资质登记", () => {
  async function fillLicense() {
    renderPage(<ServiceProvidersPage />);
    fireEvent.click(await screen.findByRole("button", { name: /管\s?理/ }));
    fireEvent.mouseDown(await screen.findByRole("combobox", { name: "" }));
    fireEvent.click(await screen.findByTitle("WORKERS_COMP"));
    fireEvent.change(screen.getByPlaceholderText("编号"), { target: { value: "WC-9" } });
    for (const [ph, day] of [["生效", "2026-11-01"], ["到期", "2027-11-01"]] as const) {
      const input = screen.getByPlaceholderText(ph);
      fireEvent.mouseDown(input);
      fireEvent.change(input, { target: { value: day } });
      fireEvent.keyDown(input, { key: "Enter", code: "Enter" });
    }
  }
  const detail = [
    { path: "/api/admin/v1/service/providers/5/capacity", body: [] },
    { path: "/api/admin/v1/service/providers/5", body: providerDetail },
    { path: "/api/admin/v1/service/providers", body: [provider] },
  ];

  it("登记成功后清空表单（变更 iteration-5 #413）；失败时保留", async () => {
    serve({ method: "POST", path: "/api/admin/v1/service/providers/5/licenses", status: 500, body: { code: "COMMON_INTERNAL", message: "boom" } }, ...detail);
    await fillLicense();
    fireEvent.click(screen.getByRole("button", { name: /登\s?记/ }));
    await waitFor(() => expect(calls.some((c) => c.path.endsWith("/providers/5/licenses"))).toBe(true));
    await waitFor(() => expect((screen.getByPlaceholderText("编号") as HTMLInputElement).value).toBe("WC-9"));
  });

  it("登记成功后清空", async () => {
    serve({ method: "POST", path: "/api/admin/v1/service/providers/5/licenses", body: { id: "72" } }, ...detail);
    await fillLicense();
    fireEvent.click(screen.getByRole("button", { name: /登\s?记/ }));
    await waitFor(() => expect((screen.getByPlaceholderText("编号") as HTMLInputElement).value).toBe(""));
    expect(calls.find((c) => c.path.endsWith("/providers/5/licenses"))?.body).toMatchObject({ licenseType: "WORKERS_COMP", licenseNo: "WC-9", validFrom: "2026-11-01", validTo: "2027-11-01" });
  });
});

describe("服务工单", () => {
  it("看板按队列查询，打开工单可提货", async () => {
    serve(
      { path: "/api/admin/v1/service/work-orders/WO1/slots", body: [{ slotId: "9", date: "2026-11-08", windowCode: "AM", start: "08:00", end: "12:00", available: true }] },
      { path: "/api/admin/v1/service/work-orders/WO1", body: { workOrder: order, addressLine: "1 Market St", noShowCount: 0, rescheduleCount: 0, reassignCount: 0, timeline: [{ action: "DISPATCH", toStatus: "DISPATCHED", operatorType: "OPS", at: "2026-11-04T00:00:00Z" }] } },
      { path: "/api/admin/v1/service/work-orders", body: { items: [order], total: 1, page: 1, size: 20 } },
      { path: "/api/admin/v1/service/providers", body: [provider] },
      { method: "POST", path: "/api/admin/v1/service/deliveries/DL1/pickup", body: {} },
    );
    renderPage(<WorkOrdersPage />);
    fireEvent.click(await screen.findByRole("button", { name: /处\s?理/ }));
    expect(await screen.findByText("1 Market St")).toBeTruthy();
    // 时间线动作、状态、操作人走字典（变更 iteration-5 #758）
    expect(screen.getByText("派单")).toBeTruthy();
    expect(screen.getByText("运营")).toBeTruthy();
    expect(screen.queryByText("DISPATCH")).toBeNull();
    expect(calls.some((c) => c.path.includes("queue=PENDING_DISPATCH"))).toBe(true);
    fireEvent.click(screen.getByRole("button", { name: "代录到仓提货" }));
    await waitFor(() => expect(calls.some((c) => c.path.endsWith("/deliveries/DL1/pickup"))).toBe(true));
  });
});

describe("技师工单", () => {
  it("账号没绑定技师（404）不显示成“今天没有工单”（功能验证 #397）", async () => {
    serve({ path: "/api/admin/v1/service/technician/work-orders", status: 404, body: { code: "FUL_WORK_ORDER_NOT_FOUND", message: "x" } });
    renderPage(<TechnicianPage />);
    expect(await screen.findByText("当前账号没有绑定服务技师")).toBeTruthy();
    expect(screen.queryByText("今天没有工单")).toBeNull();
  });

  it("开工", async () => {
    serve(
      { path: "/api/admin/v1/service/technician/work-orders", body: [order] },
      { method: "POST", path: "/api/admin/v1/service/technician/work-orders/WO1/start", body: {} },
    );
    renderPage(<TechnicianPage />);
    fireEvent.click(await screen.findByRole("button", { name: /开\s?工/ }));
    await waitFor(() => expect(calls.some((c) => c.path.endsWith("/WO1/start"))).toBe(true));
  });

  it("照片直传后才能完工，登记的是签发的文件键", async () => {
    const put = vi.fn(async () => new Response(null, { status: 200 }));
    serve(
      { path: "/api/admin/v1/service/technician/work-orders", body: [{ ...order, status: "IN_PROGRESS" }] },
      {
        method: "POST",
        path: "/api/admin/v1/service/technician/work-orders/WO1/proof-uploads",
        body: { fileKey: "service/WO1/a.jpg", putUrl: "https://minio.test/put?sig=1", contentType: "image/jpeg" },
      },
      { method: "POST", path: "/api/admin/v1/service/technician/work-orders/WO1", body: {} },
    );
    const api = globalThis.fetch;
    vi.stubGlobal("fetch", (url: string, init?: RequestInit) => (String(url).startsWith("https://minio.test/") ? put() : api(url, init)));
    renderPage(<TechnicianPage />);
    const done = await screen.findByRole("button", { name: /完\s?工$/ });
    expect((done as HTMLButtonElement).disabled).toBe(true);
    const photo = new File(["x"], "a.jpg", { type: "image/jpeg" });
    fireEvent.change(screen.getByLabelText("现场照片或完工照片"), { target: { files: [photo] } });
    await screen.findByRole("button", { name: /现场照片或完工照片：已上传/ });
    fireEvent.change(screen.getByLabelText("买家签字照片"), { target: { files: [photo] } });
    await screen.findByRole("button", { name: /买家签字照片：已上传/ });
    expect(put).toHaveBeenCalledTimes(2);
    expect((calls.find((c) => c.path.endsWith("/WO1/proof-uploads"))?.body as { contentType: string }).contentType).toBe("image/jpeg");
    fireEvent.click(screen.getByRole("button", { name: /完\s?工$/ }));
    await waitFor(() => expect(calls.some((c) => c.path.endsWith("/WO1/complete"))).toBe(true));
    const proofs = calls.filter((c) => c.path.endsWith("/WO1/proofs")).map((c) => c.body as { proofType: string; fileKey: string });
    expect(proofs.map((p) => p.proofType)).toEqual(["AFTER_PHOTO", "SIGNATURE"]);
    expect(proofs[0].fileKey).toBe("service/WO1/a.jpg");
  });

  it("上传失败提示且不能完工", async () => {
    serve(
      { path: "/api/admin/v1/service/technician/work-orders", body: [{ ...order, status: "IN_PROGRESS" }] },
      {
        method: "POST",
        path: "/api/admin/v1/service/technician/work-orders/WO1/proof-uploads",
        body: { fileKey: "service/WO1/a.jpg", putUrl: "https://minio.test/put?sig=1", contentType: "image/jpeg" },
      },
    );
    const api = globalThis.fetch;
    vi.stubGlobal("fetch", (url: string, init?: RequestInit) =>
      String(url).startsWith("https://minio.test/") ? Promise.resolve(new Response(null, { status: 403 })) : api(url, init),
    );
    renderPage(<TechnicianPage />);
    const done = await screen.findByRole("button", { name: /完\s?工$/ });
    fireEvent.change(screen.getByLabelText("现场照片或完工照片"), { target: { files: [new File(["x"], "a.jpg", { type: "image/jpeg" })] } });
    await waitFor(() => expect(calls.some((c) => c.path.endsWith("/proof-uploads"))).toBe(true));
    expect((done as HTMLButtonElement).disabled).toBe(true);
    expect(screen.queryByRole("button", { name: /已上传/ })).toBeNull();
  });
});

describe("服务商品配置", () => {
  it("新建服务走产品、offer、审核、设价", async () => {
    serve(
      { method: "POST", path: "/api/admin/v1/product-library/families", body: { id: "1" } },
      { method: "POST", path: "/api/admin/v1/product-library/products", body: { productId: "2" } },
      { method: "POST", path: "/api/admin/v1/offers", body: { offerId: "3" } },
      { method: "POST", path: "/api/admin/v1/product-reviews/offers/3/content-review", body: {} },
      { method: "POST", path: "/api/admin/v1/prices/changes", body: {} },
    );
    const id = await createServiceOffer({
      categoryId: "c",
      brandId: "b",
      title: "Install",
      kind: "INSTALL",
      price: "80.00",
      requiredLicenses: "EPA_608, STATE_CONTRACTOR",
      includes: "Mounting",
      completedServiceRefund: "SELLER_FAULT",
    });
    expect(id).toBe("3");
    const product = calls.find((c) => c.path.endsWith("/products"))?.body as { type: string; serviceSpec: { requiredLicenses: string[]; excludes: string[] } };
    expect(product.type).toBe("SERVICE");
    expect(product.serviceSpec.requiredLicenses).toEqual(["EPA_608", "STATE_CONTRACTOR"]);
    expect(product.serviceSpec.excludes).toEqual([]);
    expect((calls.find((c) => c.path.endsWith("/offers"))?.body as { fulfillmentType: string }).fulfillmentType).toBe("SERVICE_APPOINTMENT");
  });

  it("商品搭配读取、添加并整体保存", async () => {
    serve(
      { path: "/api/admin/v1/offers/7/services", body: [{ serviceOfferId: "10", mode: "OPTIONAL", requiresOnSite: false, sortOrder: 0 }] },
      { method: "PUT", path: "/api/admin/v1/offers/7/services", body: {} },
    );
    renderPage(<ServiceCatalogPage />);
    fireEvent.click(screen.getByRole("tab", { name: "商品搭配" }));
    fireEvent.change(await screen.findByLabelText("主商品 offer id"), { target: { value: "7" } });
    fireEvent.click(screen.getByRole("button", { name: /读\s?取/ }));
    expect(await screen.findByText("10")).toBeTruthy();
    fireEvent.change(screen.getByLabelText("服务 offer id"), { target: { value: "11" } });
    fireEvent.click(screen.getByRole("button", { name: /添\s?加/ }));
    fireEvent.click(screen.getByRole("button", { name: /保\s?存/ }));
    await waitFor(() => expect(calls.some((c) => c.method === "PUT")).toBe(true));
    expect((calls.find((c) => c.method === "PUT")?.body as unknown[]).length).toBe(2);
  });

  it("仓库提货能力按邮编前缀保存", async () => {
    serve({ method: "PUT", path: "/api/admin/v1/inventory/warehouses/3/service-capabilities", body: {} });
    renderPage(<ServiceCatalogPage />);
    fireEvent.click(screen.getByRole("tab", { name: "仓库提货能力" }));
    fireEvent.change(await screen.findByLabelText("仓库 id"), { target: { value: "3" } });
    fireEvent.change(screen.getByLabelText("邮编前缀"), { target: { value: "946, 947" } });
    fireEvent.click(screen.getByRole("button", { name: /保\s?存/ }));
    await waitFor(() => expect(calls.some((c) => c.method === "PUT")).toBe(true));
    expect(calls.find((c) => c.method === "PUT")?.body).toMatchObject({
      capabilities: [{ serviceType: "DELIVERY_INSTALL", zipPrefixes: ["946", "947"], enabled: true }],
    });
  });
});
