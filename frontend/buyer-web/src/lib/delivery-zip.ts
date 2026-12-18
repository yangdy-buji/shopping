/**
 * 配送邮编（顶栏 “Deliver to” 与商品页预计送达共用，只存在本浏览器）。
 * 结算页选定美国收货地址后同步过来（买家验收：保存旧金山地址并下单后顶栏仍是 10001），并通知同页的顶栏刷新。
 */
export const ZIP_KEY = "shop.deliveryZip";
const CHANGED = "shop:delivery-zip";
/** 本地存储不可用（隐私模式等）时只在本次页面生效。 */
let memory = "";

export function readDeliveryZip(): string {
  try {
    return window.localStorage.getItem(ZIP_KEY) ?? memory;
  } catch {
    return memory;
  }
}

export function rememberDeliveryZip(zip: string | undefined | null): void {
  const five = (zip ?? "").trim().slice(0, 5);
  if (!/^\d{5}$/.test(five) || five === readDeliveryZip()) return;
  memory = five;
  try {
    window.localStorage.setItem(ZIP_KEY, five);
  } catch {
    // 隐私模式等：只在本次页面生效（memory）
  }
  window.dispatchEvent(new Event(CHANGED));
}

/** useSyncExternalStore 的订阅：同页修改（自定义事件）与其他标签页（storage）。 */
export function subscribeDeliveryZip(onChange: () => void): () => void {
  window.addEventListener(CHANGED, onChange);
  window.addEventListener("storage", onChange);
  return () => {
    window.removeEventListener(CHANGED, onChange);
    window.removeEventListener("storage", onChange);
  };
}
