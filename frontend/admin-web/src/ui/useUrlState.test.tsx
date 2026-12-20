import { act, cleanup, renderHook } from "@testing-library/react";
import type { ReactNode } from "react";
import { MemoryRouter, useLocation, useNavigationType } from "react-router";
import { afterEach, describe, expect, it } from "vitest";
import { pageOf, pageParam, useUrlState } from "./useUrlState";

const DEFAULTS = { status: "FAILED", keyword: undefined, page: undefined };

function setup(entries: string[], index?: number) {
  const wrapper = ({ children }: { children: ReactNode }) => (
    <MemoryRouter initialEntries={entries} initialIndex={index}>
      {children}
    </MemoryRouter>
  );
  return renderHook(
    () => {
      const [q, setQ] = useUrlState(DEFAULTS);
      const location = useLocation();
      return { q, setQ, search: location.search, navigationType: useNavigationType() };
    },
    { wrapper },
  );
}

describe("useUrlState 列表筛选写进地址栏", () => {
  afterEach(cleanup);

  it("读初值：地址里有的用地址的，没有的用缺省值", () => {
    const { result } = setup(["/list?keyword=RF1&page=3"]);
    expect(result.current.q).toEqual({ status: "FAILED", keyword: "RF1", page: "3" });
  });

  it("写回：合并更新；空值与缺省值不写进地址，其他参数原样保留", () => {
    const { result } = setup(["/list?tab=orders&keyword=RF1"]);
    act(() => result.current.setQ({ status: "ALL", page: "2" }));
    expect(result.current.search).toBe("?tab=orders&keyword=RF1&status=ALL&page=2");
    expect(result.current.q).toEqual({ status: "ALL", keyword: "RF1", page: "2" });
    act(() => result.current.setQ({ status: "FAILED", keyword: "", page: undefined }));
    expect(result.current.search).toBe("?tab=orders");
    expect(result.current.q).toEqual({ status: "FAILED", keyword: undefined, page: undefined });
  });

  it("同一次事件里连续 set 会叠加，不互相覆盖", () => {
    const { result } = setup(["/list"]);
    act(() => {
      result.current.setQ({ keyword: "abc" });
      result.current.setQ({ page: "4" });
    });
    expect(result.current.q).toEqual({ status: "FAILED", keyword: "abc", page: "4" });
  });

  it("用 replace 回写：不新增历史记录", () => {
    const { result } = setup(["/before", "/list"], 1);
    act(() => result.current.setQ({ keyword: "abc" }));
    expect(result.current.search).toBe("?keyword=abc");
    expect(result.current.navigationType).toBe("REPLACE");
  });

  it("页码：非正整数按第 1 页；第 1 页不写进地址", () => {
    expect(pageOf(undefined)).toBe(1);
    expect(pageOf("abc")).toBe(1);
    expect(pageOf("0")).toBe(1);
    expect(pageOf("2.5")).toBe(1);
    expect(pageOf("7")).toBe(7);
    expect(pageParam(1)).toBeUndefined();
    expect(pageParam(3)).toBe("3");
  });
});
