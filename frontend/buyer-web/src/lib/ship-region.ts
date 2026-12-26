/**
 * 中国站“配送至”省或市（商品页与购物车的运费、预计送达共用，只存在本浏览器；变更 cn-#99、cn-#126）。
 * 结算页选定收货地址后同步过来，与美国站的配送邮编（delivery-zip.ts）对应。值为省级或市级 6 位行政区划代码；以前存下的省级代码照常可用。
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

/** 直辖市：区直接挂在省级下，没有市一级。 */
export function isMunicipality(regionCode: string): boolean {
  return /^(11|12|31|50)/.test(regionCode);
}

/** 省级代码。 */
export function provinceOf(regionCode: string): string {
  return regionCode ? `${regionCode.slice(0, 2)}0000` : "";
}

/** 区代码取所在市；直辖市取省级；省直辖县级市（第 3、4 位为 90，如 429004 仙桃）自己就是市一级。 */
function cityOf(regionCode: string): string {
  if (isMunicipality(regionCode)) return provinceOf(regionCode);
  return regionCode.slice(2, 4) === "90" ? regionCode : `${regionCode.slice(0, 4)}00`;
}

/** 记住省或市；传区代码时取所在市，格式不对时忽略。 */
export function rememberShipRegion(regionCode: string | undefined | null): void {
  if (!/^[1-9]\d{5}$/.test(regionCode ?? "")) return;
  const region = cityOf(regionCode!);
  if (region === readShipRegion()) return;
  try {
    window.localStorage.setItem(REGION_KEY, region);
    memory = "";
  } catch {
    // 隐私模式等：只在本次页面生效
    memory = region;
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
