import { cleanup, fireEvent, screen, waitFor, within } from "@testing-library/react";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { calls, renderPage, serve } from "../../test-utils";
import { SearchOpsPage } from "./SearchOpsPage";

const OPS = "/api/admin/v1/search/ops";

function routes() {
  return [
    { path: `${OPS}/status`, body: { breakerState: "CLOSED", forcedDegraded: false, indexAvailable: true } },
    { path: `${OPS}/query-report`, body: { items: [], total: 0, page: 1, size: 20 } },
    { path: `${OPS}/synonyms`, body: [] },
    { path: `${OPS}/term-rules`, body: [] },
    {
      path: `${OPS}/hot-terms`,
      body: [
        { id: "8", term: "air fryer", source: "STAT", sort: 1000, status: "ACTIVE", version: 0 },
        { id: "7", term: "desk lamp", source: "OPS", sort: 10, status: "OFFLINE", version: 3 },
      ],
    },
    { path: `${OPS}/suggest-terms`, body: [{ id: "9", term: "mugs", action: "HIDE", weight: 100, status: "ACTIVE", version: 2 }] },
    { method: "POST", path: `${OPS}/hot-terms`, body: { id: "10" } },
    { method: "PUT", path: `${OPS}/hot-terms/7`, body: { id: "7" } },
    { method: "PUT", path: `${OPS}/hot-terms/8`, body: { id: "8" } },
    { method: "POST", path: `${OPS}/suggest-terms`, body: { id: "11" } },
    { method: "PUT", path: `${OPS}/suggest-terms/9`, body: { id: "9" } },
  ];
}

const sent = (method: string, suffix: string) => calls.find((c) => c.method === method && c.path.endsWith(suffix));

describe("搜索运营：热搜与联想词", () => {
  beforeEach(() => {
    calls.length = 0;
  });
  afterEach(() => {
    cleanup();
    vi.unstubAllGlobals();
  });

  it("热搜词：新建、编辑运营词、下线统计词", async () => {
    serve(...routes());
    renderPage(<SearchOpsPage />);
    fireEvent.click(await screen.findByRole("tab", { name: "热搜词" }));
    await screen.findByText("desk lamp");

    fireEvent.click(screen.getByRole("button", { name: "新建热搜词" }));
    const drawer = await screen.findByRole("dialog");
    fireEvent.change(within(drawer).getByLabelText("词"), { target: { value: "standing desk" } });
    fireEvent.click(within(drawer).getByRole("button", { name: /保\s*存/ }));
    await waitFor(() => expect(sent("POST", "/hot-terms")).toBeTruthy());
    expect(sent("POST", "/hot-terms")!.body).toMatchObject({ term: "standing desk", sort: 100, status: "ACTIVE" });

    fireEvent.click(screen.getByRole("button", { name: /编\s*辑/ }));
    const edit = await screen.findByRole("dialog", { name: "编辑热搜词" });
    fireEvent.click(within(edit).getByRole("button", { name: /保\s*存/ }));
    await waitFor(() => expect(sent("PUT", "/hot-terms/7")).toBeTruthy());
    expect(sent("PUT", "/hot-terms/7")!.body).toMatchObject({ term: "desk lamp", sort: 10, status: "OFFLINE", version: 3 });

    fireEvent.click(screen.getByRole("button", { name: /下\s*线/ }));
    await waitFor(() => expect(sent("PUT", "/hot-terms/8")).toBeTruthy());
    expect(sent("PUT", "/hot-terms/8")!.body).toMatchObject({ status: "OFFLINE", version: 0 });
  });

  it("联想词：新建、编辑、下线", async () => {
    serve(...routes());
    renderPage(<SearchOpsPage />);
    fireEvent.click(await screen.findByRole("tab", { name: "联想词干预" }));
    await screen.findByText("mugs");

    fireEvent.click(screen.getByRole("button", { name: "新建联想词" }));
    const drawer = await screen.findByRole("dialog");
    fireEvent.change(within(drawer).getByLabelText("词"), { target: { value: "tumbler" } });
    fireEvent.click(within(drawer).getByRole("button", { name: /保\s*存/ }));
    await waitFor(() => expect(sent("POST", "/suggest-terms")).toBeTruthy());
    expect(sent("POST", "/suggest-terms")!.body).toMatchObject({ term: "tumbler", action: "ADD", weight: 100, status: "ACTIVE" });

    fireEvent.click(screen.getByRole("button", { name: /编\s*辑/ }));
    const edit = await screen.findByRole("dialog", { name: "编辑联想词" });
    fireEvent.click(within(edit).getByRole("button", { name: /保\s*存/ }));
    await waitFor(() => expect(sent("PUT", "/suggest-terms/9")).toBeTruthy());
    expect(sent("PUT", "/suggest-terms/9")!.body).toMatchObject({ term: "mugs", action: "HIDE", status: "ACTIVE", version: 2 });

    calls.length = 0;
    fireEvent.click(screen.getByRole("button", { name: /下\s*线/ }));
    await waitFor(() => expect(sent("PUT", "/suggest-terms/9")).toBeTruthy());
    expect(sent("PUT", "/suggest-terms/9")!.body).toMatchObject({ status: "OFFLINE" });
  });
});
