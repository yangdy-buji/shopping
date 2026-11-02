// 热门单品抢购（非功能与安全基线 §8）：VUS 个买家同时对同一商品“立即购买”并提交，库存 hot.stock 件。
// 期望：提交成功数 ≤ 库存，其余被库存不足拒绝；之后由 run-local.sh 查库核对预占 / 扣减不超过入库数、可售不为负。
//
//   k6 run -e VUS=100 load/hot-item.js
import { check } from 'k6';
import { Counter } from 'k6/metrics';
import exec from 'k6/execution';
import { bindBuyer, dataset, post, submitBody } from './lib.js';

const VUS = Number(__ENV.VUS || 100);
const success = new Counter('hot_submit_success');
const rejected = new Counter('hot_submit_rejected');
const errors = new Counter('hot_submit_error');

export const options = {
  scenarios: {
    flash: { executor: 'per-vu-iterations', vus: VUS, iterations: 1, maxDuration: '2m' },
  },
  summaryTrendStats: ['avg', 'med', 'p(95)', 'p(99)', 'max'],
};

export default function () {
  // 与混合场景错开买家（买家列表后半段），每个 VU 一个买家、一个收货地址
  bindBuyer(Math.floor(dataset().buyers.length / 2));
  const hot = dataset().hot;
  const s = post('/api/buyer/v1/checkout/sessions', { source: 'BUY_NOW', buyNowLines: [{ offerId: hot.offerId, quantity: '1' }] }, 'hot_checkout');
  if (s.status >= 400 && s.status < 500) {
    rejected.add(1, { stage: 'checkout', code: codeOf(s) });
    return;
  }
  if (!check(s, { 'hot checkout 2xx': (r) => r.status === 200 })) {
    errors.add(1, { stage: 'checkout', status: String(s.status) });
    return;
  }
  const page = s.json();
  // 结算页已提示缺货时不提交
  if ((page.messages || []).some((m) => /STOCK|SOLD_OUT/.test(m.code || ''))) {
    rejected.add(1, { stage: 'checkout-message' });
    return;
  }
  const r = post(`/api/buyer/v1/checkout/sessions/${page.sid}/submit`, submitBody(page), 'hot_submit');
  if (r.status === 200 && (r.json().orderNos || []).length) {
    success.add(1);
  } else if (r.status >= 400 && r.status < 500) {
    rejected.add(1, { stage: 'submit', code: codeOf(r) });
  } else {
    errors.add(1, { stage: 'submit', status: String(r.status), vu: String(exec.vu.idInTest) });
  }
}

function codeOf(res) {
  try {
    return res.json().code || String(res.status);
  } catch (e) {
    return String(res.status);
  }
}
