// 混合场景（非功能与安全基线 §8）：浏览与搜索 70%、购物车 20%、结算与提交 10%。
// 按到达率加压（每秒迭代数），每次迭代是一个用户动作；结算动作提交后立即取消，避免待付款配额与库存被压测订单占满。
//
//   k6 run -e RATE=50 -e DURATION=3m load/mixed.js          # 稳态 50 次动作 / 秒
//   k6 run -e RATE=200 -e RAMP=1 load/mixed.js              # 阶梯加压到 RATE，找拐点
//
// 目标（类生产环境）：后端 600 次/秒、下单 10 单/秒持续 30 分钟，p95 在 SLO 内，错误率 < 0.1%。本机只做相对比较。
import { check } from 'k6';
import { Counter } from 'k6/metrics';
import { bindBuyer, dataset, get, pick, post, submitBody } from './lib.js';

const RATE = Number(__ENV.RATE || 30);
const DURATION = __ENV.DURATION || '3m';
const bizErrors = new Counter('biz_errors');
const orders = new Counter('orders_submitted');

export const options = {
  scenarios: {
    mixed: __ENV.RAMP
      ? {
          executor: 'ramping-arrival-rate',
          startRate: Math.max(1, Math.floor(RATE / 10)),
          timeUnit: '1s',
          preAllocatedVUs: 50,
          maxVUs: Number(__ENV.MAX_VUS || 110),
          stages: [
            { target: Math.floor(RATE / 4), duration: '1m' },
            { target: Math.floor(RATE / 2), duration: '1m' },
            { target: RATE, duration: '1m' },
            { target: RATE, duration: '1m' },
          ],
        }
      : {
          executor: 'constant-arrival-rate',
          rate: RATE,
          timeUnit: '1s',
          duration: DURATION,
          preAllocatedVUs: 50,
          maxVUs: Number(__ENV.MAX_VUS || 110),
        },
  },
  // SLO（非功能与安全基线 §3）；本机结果只作参考，不作为达标依据
  thresholds: {
    'http_req_duration{name:pdp}': ['p(95)<300'],
    'http_req_duration{name:cart_add}': ['p(95)<300'],
    'http_req_duration{name:cart_get}': ['p(95)<300'],
    'http_req_duration{name:checkout_create}': ['p(95)<800'],
    'http_req_duration{name:submit}': ['p(95)<1500'],
    http_req_failed: ['rate<0.001'],
  },
  summaryTrendStats: ['avg', 'med', 'p(90)', 'p(95)', 'p(99)', 'max'],
  // 买家会话在 VU 首次迭代时放进 Cookie 存储，迭代之间不清空（k6 默认每次迭代清空）
  noCookiesReset: true,
};

function ok(res, name) {
  const passed = check(res, { [`${name} 2xx`]: (r) => r.status >= 200 && r.status < 300 });
  if (!passed) {
    bizErrors.add(1, { name, status: String(res.status) });
    // DEBUG=1 时打印失败请求（状态码与错误码），排查脚本或环境问题
    if (__ENV.DEBUG) console.warn(`${name} ${res.status} ${String(res.body).slice(0, 160)}`);
  }
  return passed;
}

function browse(d) {
  const r = Math.random();
  if (r < 0.15) {
    ok(get('/api/buyer/v1/catalog/home', 'home'), 'home');
  } else if (r < 0.55) {
    ok(get(`/api/buyer/v1/catalog/search?q=${encodeURIComponent(pick(d.keywords))}&size=20`, 'search'), 'search');
  } else {
    ok(get(`/api/buyer/v1/product-families/${pick(d.offers).familyId}`, 'pdp'), 'pdp');
  }
}

function cartLines(res) {
  try {
    return Object.values(res.json().components || {}).filter((c) => c.type === 'line').map((c) => c.data.lineKey);
  } catch (e) {
    return [];
  }
}

function cart(d) {
  ok(post('/api/buyer/v1/cart/items', { offerId: pick(d.offers).offerId, quantity: '1' }, 'cart_add'), 'cart_add');
  const c = get('/api/buyer/v1/cart', 'cart_get');
  ok(c, 'cart_get');
  const lines = cartLines(c);
  if (lines.length > 3) {
    // 购物车行多了删掉旧的（保持购物车小，避免越压越慢）
    const body = { expectVersion: c.json().version, actions: [{ type: 'REMOVE', lineKeys: lines.slice(0, lines.length - 1) }] };
    ok(post('/api/buyer/v1/cart/actions', body, 'cart_action'), 'cart_action');
  }
}

function checkout(d) {
  const s = post('/api/buyer/v1/checkout/sessions', { source: 'BUY_NOW', buyNowLines: [{ offerId: pick(d.offers).offerId, quantity: '1' }] }, 'checkout_create');
  if (!ok(s, 'checkout_create')) return;
  const page = s.json();
  const r = post(`/api/buyer/v1/checkout/sessions/${page.sid}/submit`, submitBody(page), 'submit');
  if (!ok(r, 'submit')) return;
  orders.add(1);
  const nos = r.json().orderNos || [];
  if (nos.length) ok(post(`/api/buyer/v1/orders/${nos[0]}/cancel`, { reason: 'load test' }, 'cancel'), 'cancel');
}

export default function () {
  bindBuyer();
  const d = dataset();
  const r = Math.random();
  if (r < 0.7) browse(d);
  else if (r < 0.9) cart(d);
  else checkout(d);
}
