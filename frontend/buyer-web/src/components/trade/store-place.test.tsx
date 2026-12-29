import { cleanup, fireEvent, render, screen } from "@testing-library/react";
import { afterEach, beforeAll, describe, expect, it, vi } from "vitest";
import { SiteParamsProvider } from "@/components/site/site-params";
import { DEFAULT_SITE_SETTINGS } from "@/lib/site";
import { amapUrl, mapImageUrl, tencentMapUrl } from "@/lib/store-map";
import { StorePlace } from "./store-place";

const KEY = "AAAAA-BBBBB-CCCCC-DDDDD-EEEEE-FFFFF";
const at = { longitude: "119.978000", latitude: "30.247000" };
const place = { name: "余杭店", address: "浙江省杭州市余杭区文一西路 1 号" };

beforeAll(() => {
  HTMLDialogElement.prototype.showModal ??= function (this: HTMLDialogElement) {
    this.open = true;
  };
});
afterEach(cleanup);

/** 门店地图与照片（cn-#151）。 */
describe("StorePlace", () => {
  it("两家地图的经纬度顺序相反；腾讯的分隔符从名称里去掉", () => {
    expect(new URL(amapUrl({ ...at, ...place })).searchParams.get("position")).toBe("119.978000,30.247000");
    const marker = new URL(tencentMapUrl({ ...at, ...place, name: "店;coord:1,2" })).searchParams.get("marker")!;
    expect(marker.startsWith("coord:30.247000,119.978000;title:")).toBe(true);
    expect(marker.split(";")).toHaveLength(3);
    expect(mapImageUrl(at, undefined)).toBeUndefined();
    expect(new URL(mapImageUrl(at, KEY)!).searchParams.get("center")).toBe("30.247000,119.978000");
  });

  it("没有坐标时只有复制地址", async () => {
    const writeText = vi.fn().mockResolvedValue(undefined);
    vi.stubGlobal("navigator", { ...navigator, clipboard: { writeText } });
    render(<StorePlace {...place} />);
    expect(screen.queryAllByRole("link")).toHaveLength(0);
    fireEvent.click(screen.getByRole("button", { name: "Copy address" }));
    expect(await screen.findByText("Address copied")).toBeTruthy();
    expect(writeText).toHaveBeenCalledWith(place.address);
    vi.unstubAllGlobals();
  });

  it("有坐标没配 key：只有导航按钮；配了 key 才有小地图，加载失败就收起", () => {
    const { unmount } = render(<StorePlace {...place} {...at} />);
    expect(screen.queryByRole("img")).toBeNull();
    expect(screen.getAllByRole("link")).toHaveLength(2);
    unmount();
    render(
      <SiteParamsProvider value={{ ...DEFAULT_SITE_SETTINGS.site, storeMapKey: KEY }}>
        <StorePlace {...place} {...at} />
      </SiteParamsProvider>,
    );
    fireEvent.error(screen.getByRole("img"));
    expect(screen.queryByRole("img")).toBeNull();
    expect(screen.getAllByRole("link")).toHaveLength(2);
  });

  it("照片点开看大图", () => {
    render(<StorePlace {...place} photos={["https://static.example/1.jpg", "https://static.example/2.jpg"]} />);
    fireEvent.click(screen.getByRole("button", { name: /storefront/ }));
    expect(screen.getByRole("dialog").querySelector("img")?.getAttribute("alt")).toBe("余杭店 storefront");
  });
});
