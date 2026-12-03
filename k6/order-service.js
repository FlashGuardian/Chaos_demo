import http from 'k6/http';
import { check } from 'k6';
import { Counter, Rate } from 'k6/metrics';

const BASE_URL = __ENV.ORDER_BASE_URL || 'http://localhost:8080';
const DURATION = __ENV.TEST_DURATION || '2m';

const orderSuccessRate = new Rate('order_success_rate');
const productSuccessRate = new Rate('product_success_rate');
const businessRejections = new Counter('order_business_rejections');

export const options = {
  scenarios: {
    browse_catalog: {
      executor: 'constant-arrival-rate',
      exec: 'browseCatalog',
      rate: 7,
      timeUnit: '1s',
      duration: DURATION,
      preAllocatedVUs: 10,
      maxVUs: 30,
    },
    place_orders: {
      executor: 'constant-arrival-rate',
      exec: 'placeOrder',
      rate: 2,
      timeUnit: '1s',
      duration: DURATION,
      preAllocatedVUs: 5,
      maxVUs: 20,
    },
    read_orders: {
      executor: 'constant-arrival-rate',
      exec: 'readOrder',
      rate: 1,
      timeUnit: '1s',
      duration: DURATION,
      preAllocatedVUs: 3,
      maxVUs: 10,
    },
  },
  thresholds: {
    checks: ['rate>=0.99'],
    product_success_rate: ['rate>=0.99'],
    order_success_rate: ['rate>=0.99'],
    'http_req_duration{endpoint:order_post}': ['p(95)<=800'],
    'http_req_duration{endpoint:order_get}': ['p(95)<=100'],
  },
};

export function setup() {
  const response = http.post(
    `${BASE_URL}/orders`,
    JSON.stringify({
      customerId: 'k6-read-seed',
      items: [{ sku: 'SKU-001', quantity: 1 }],
    }),
    {
      headers: {
        'Content-Type': 'application/json',
        'Idempotency-Key': `k6-seed-${Date.now()}`,
        'X-Correlation-Id': `k6-seed-${Date.now()}`,
      },
      tags: { endpoint: 'setup_order' },
    },
  );

  if (response.status !== 201 && response.status !== 202) {
    throw new Error(`Could not create seed order: HTTP ${response.status} ${response.body}`);
  }

  const orderId = response.json('orderId');
  if (!orderId) {
    throw new Error('Seed order response did not contain orderId');
  }
  return { orderId };
}

export function browseCatalog() {
  const response = http.get(`${BASE_URL}/products`, {
    headers: { 'X-Correlation-Id': `k6-${__VU}-${__ITER}` },
    tags: { endpoint: 'products' },
  });
  const ok = response.status === 200;
  productSuccessRate.add(ok);
  check(response, { 'GET /products returns 200': () => ok });
}

export function placeOrder() {
  const response = http.post(
    `${BASE_URL}/orders`,
    JSON.stringify({
      customerId: `k6-${__VU}-${__ITER}`,
      items: [{ sku: 'SKU-001', quantity: 1 }],
    }),
    {
      headers: {
        'Content-Type': 'application/json',
        'Idempotency-Key': `k6-${__VU}-${__ITER}-${Date.now()}`,
        'X-Correlation-Id': `k6-${__VU}-${__ITER}`,
      },
      tags: { endpoint: 'order_post' },
    },
  );

  const responseBody = response.status === 201 || response.status === 202 || response.status === 409
    ? response.json()
    : null;
  const isBusinessRejection = response.status === 409
    && responseBody
    && responseBody.status === 'REJECTED';

  if (isBusinessRejection) {
    businessRejections.add(1);
  } else {
    orderSuccessRate.add(response.status === 201 || response.status === 202);
  }

  check(response, {
    'POST /orders returns a known outcome': () => (
      response.status === 201 || response.status === 202 || isBusinessRejection
    ),
  });
}

export function readOrder(data) {
  const response = http.get(`${BASE_URL}/orders/${encodeURIComponent(data.orderId)}`, {
    headers: { 'X-Correlation-Id': `k6-read-${__VU}-${__ITER}` },
    tags: { endpoint: 'order_get' },
  });
  check(response, { 'GET /orders/{id} returns 200': (r) => r.status === 200 });
}
