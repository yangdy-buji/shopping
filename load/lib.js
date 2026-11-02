// k6 公共函数：读取 setup.py 输出的数据、按 VU 绑定买家会话、带 CSRF 头的请求。
import http from 'k6/http';
import { SharedArray } from 'k6/data';
import exec from 'k6/execution';

export const API = (__ENV.API || 'http://i4load-web:8080').replace(/\/$/, '');
const DATA_FILE = __ENV.DATA || '/work/data.json';

const data = new SharedArray('data', () => [JSON.parse(open(DATA_FILE))]);
export function dataset() {
  return data[0];
}

let bound = false;
/** 每个 VU 第一次调用时把自己的买家会话 Cookie 放进 VU 的 Cookie 存储（买家数须 ≥ VU 数，避免同一购物车并发） */
export function bindBuyer(offset = 0) {
  if (bound) return;
  const d = dataset();
  const buyer = d.buyers[(exec.vu.idInTest - 1 + offset) % d.buyers.length];
  const jar = http.cookieJar();
  // path 与服务端 Set-Cookie 一致（/），否则服务端轮换 XSRF-TOKEN 后会有两个同名 Cookie，双提交校验失败
  for (const [k, v] of Object.entries(buyer.cookies)) jar.set(API, k, v, { path: '/' });
  bound = true;
}

function xsrf() {
  const c = http.cookieJar().cookiesForURL(API)['XSRF-TOKEN'];
  return c && c.length ? c[0] : '';
}

export function get(path, name) {
  return http.get(`${API}${path}`, { tags: { name }, headers: { 'User-Agent': 'yuanyuan-k6' } });
}

export function post(path, body, name) {
  return http.post(`${API}${path}`, body === undefined ? null : JSON.stringify(body), {
    tags: { name },
    headers: { 'Content-Type': 'application/json', 'X-XSRF-TOKEN': xsrf(), 'User-Agent': 'yuanyuan-k6' },
  });
}

export function pick(arr) {
  return arr[Math.floor(Math.random() * arr.length)];
}

/** 提交订单用的请求体（支付确认令牌为假值：stripe-mock 下同步确认失败，订单留在待付款并占用库存） */
export function submitBody(page) {
  return {
    expectVersion: page.version,
    submitToken: page.components.submitBar.data.submitToken,
    expectedPayAmount: page.components.summary.data.payAmount,
    paymentMethod: { methodType: 'CARD', confirmationRef: `ctoken_load_${exec.vu.idInTest}_${Date.now()}` },
  };
}
