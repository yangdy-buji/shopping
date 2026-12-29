/** 门店地图链接与小地图地址（cn-#151）。坐标为 gcj02，高德、腾讯同一坐标系；注意两家的经纬度顺序相反。 */
export interface StorePoint {
  longitude: string;
  latitude: string;
  name: string;
  address: string;
}

/** 来源标识，两家都要求填写。 */
const SOURCE = "vsshop";
/** 小地图图片的来源，结算页 CSP 据此放行。 */
export const MAP_IMAGE_ORIGIN = "https://apis.map.qq.com";

/** 高德：经度在前；手机上会调起高德 App，没装时用网页版。 */
export function amapUrl(p: StorePoint): string {
  const q = new URLSearchParams({ position: `${p.longitude},${p.latitude}`, name: p.name, src: SOURCE, coordinate: "gaode", callnative: "1" });
  return `https://uri.amap.com/marker?${q}`;
}

/** 腾讯：纬度在前；marker 里用 ; 和 : 分隔，名称与地址里的要去掉。 */
export function tencentMapUrl(p: StorePoint): string {
  const clean = (s: string) => s.replace(/[;:|]/g, " ").trim();
  const q = new URLSearchParams({ marker: `coord:${p.latitude},${p.longitude};title:${clean(p.name)};addr:${clean(p.address)}`, referer: SOURCE });
  return `https://apis.map.qq.com/uri/v1/marker?${q}`;
}

/** 小地图（腾讯静态图）：没有配置 key 时不显示。 */
export function mapImageUrl(p: Pick<StorePoint, "longitude" | "latitude">, key: string | undefined): string | undefined {
  if (!key) return undefined;
  const at = `${p.latitude},${p.longitude}`;
  const q = new URLSearchParams({ center: at, zoom: "16", size: "640*280", scale: "2", maptype: "roadmap", markers: `color:red|${at}`, key });
  return `${MAP_IMAGE_ORIGIN}/ws/staticmap/v2/?${q}`;
}
