/**
 * 浏览器定位给的是 WGS-84，国内地图与配送公司用 GCJ-02，两者相差几百米，要先换算（cn-#170）。公开的近似算法，误差在 1–2 米内。
 */
const A = 6378245;
const EE = 0.00669342162296594323;

function shift(x: number, y: number): [lat: number, lng: number] {
  const wave = (20 * Math.sin(6 * x * Math.PI) + 20 * Math.sin(2 * x * Math.PI)) * (2 / 3);
  let lat = -100 + 2 * x + 3 * y + 0.2 * y * y + 0.1 * x * y + 0.2 * Math.sqrt(Math.abs(x)) + wave;
  lat += ((20 * Math.sin(y * Math.PI) + 40 * Math.sin((y / 3) * Math.PI)) * 2) / 3;
  lat += ((160 * Math.sin((y / 12) * Math.PI) + 320 * Math.sin((y * Math.PI) / 30)) * 2) / 3;
  let lng = 300 + x + 2 * y + 0.1 * x * x + 0.1 * x * y + 0.1 * Math.sqrt(Math.abs(x)) + wave;
  lng += ((20 * Math.sin(x * Math.PI) + 40 * Math.sin((x / 3) * Math.PI)) * 2) / 3;
  lng += ((150 * Math.sin((x / 12) * Math.PI) + 300 * Math.sin((x / 30) * Math.PI)) * 2) / 3;
  return [lat, lng];
}

/** 返回 6 位小数的字符串，直接给收货地址接口用。 */
export function wgs84ToGcj02(longitude: number, latitude: number): { longitude: string; latitude: string } {
  const [dLat, dLng] = shift(longitude - 105, latitude - 35);
  const rad = (latitude / 180) * Math.PI;
  const magic = 1 - EE * Math.sin(rad) ** 2;
  const sqrt = Math.sqrt(magic);
  return {
    longitude: (longitude + (dLng * 180) / ((A / sqrt) * Math.cos(rad) * Math.PI)).toFixed(6),
    latitude: (latitude + (dLat * 180) / (((A * (1 - EE)) / (magic * sqrt)) * Math.PI)).toFixed(6),
  };
}
