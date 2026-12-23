/**
 * 中国站“配送至”省份（商品页与购物车的运费、预计送达共用，只存在本浏览器；变更 cn-#99）。
 * 结算页选定收货地址后同步过来，与美国站的配送邮编（delivery-zip.ts）对应。值为省级 6 位行政区划代码。
 */
export const REGION_KEY = "shop.shipRegion";
const CHANGED = "shop:ship-region";
/** 本地存储不可用（隐私模式等）时只在本次页面生效。 */
let memory = "";

export function readShipRegion(): string {
  try {
    return window.localStorage.getItem(REGION_KEY) ?? memory;
  } catch {
    return memory;
  }
}

/** 记住省份；传市、区代码时取所在省，格式不对时忽略。 */
export function rememberShipRegion(regionCode: string | undefined | null): void {
  if (!/^[1-9]\d{5}$/.test(regionCode ?? "")) return;
  const province = `${regionCode!.slice(0, 2)}0000`;
  if (province === readShipRegion()) return;
  memory = province;
  try {
    window.localStorage.setItem(REGION_KEY, province);
  } catch {
    // 隐私模式等：只在本次页面生效（memory）
  }
  window.dispatchEvent(new Event(CHANGED));
}

/** useSyncExternalStore 的订阅：同页修改（自定义事件）与其他标签页（storage）。 */
export function subscribeShipRegion(onChange: () => void): () => void {
  window.addEventListener(CHANGED, onChange);
  window.addEventListener("storage", onChange);
  return () => {
    window.removeEventListener(CHANGED, onChange);
    window.removeEventListener("storage", onChange);
  };
}
