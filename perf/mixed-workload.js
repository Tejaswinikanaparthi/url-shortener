import http from 'k6/http';
import { check } from 'k6';
import exec from 'k6/execution';

const BASE_URL = __ENV.BASE_URL || 'http://localhost:8080';
const SEED_COUNT = Number(__ENV.SEED_COUNT || 100);
const RUN_ID = Date.now();

export const options = {
  scenarios: {
    mixed_95_read_5_write: {
      executor: 'ramping-vus',
      startVUs: 1,
      stages: [
        { duration: '15s', target: 20 },  // ramp up
        { duration: '45s', target: 20 },  // steady mixed workload
        { duration: '10s', target: 60 },  // spike
        { duration: '20s', target: 60 },  // hold spike
        { duration: '10s', target: 0 },   // ramp down
      ],
    },
  },
  thresholds: {
    http_req_failed: ['rate<0.01'],
    'http_req_duration{op:redirect}': ['p(95)<60'],
    'http_req_duration{op:shorten}': ['p(95)<200'],
  },
};

export function setup() {
  const codes = [];
  for (let i = 0; i < SEED_COUNT; i++) {
    const res = http.post(
      `${BASE_URL}/api/urls/shorten`,
      JSON.stringify({ url: `https://example.com/perf/mixed-seed/${RUN_ID}/${i}` }),
      { headers: { 'Content-Type': 'application/json' } }
    );
    if (res.status === 201 || res.status === 200) {
      const code = res.json('code');
      codes.push(code);
      http.get(`${BASE_URL}/${code}`, { redirects: 0 });
    }
  }
  if (codes.length === 0) {
    throw new Error('Failed to seed URLs for mixed workload');
  }
  return { codes };
}

export default function (data) {
  if (Math.random() < 0.95) {
    const code = data.codes[Math.floor(Math.random() * data.codes.length)];
    const res = http.get(`${BASE_URL}/${code}`, {
      redirects: 0,
      tags: { op: 'redirect' },
    });
    check(res, {
      'redirect 302': (r) => r.status === 302,
    });
  } else {
    const url = `https://example.com/perf/mixed-write/${RUN_ID}/${exec.vu.idInTest}/${exec.vu.iterationInScenario}`;
    const res = http.post(
      `${BASE_URL}/api/urls/shorten`,
      JSON.stringify({ url }),
      {
        headers: { 'Content-Type': 'application/json' },
        tags: { op: 'shorten' },
      }
    );
    check(res, {
      'shorten 201': (r) => r.status === 201,
    });
  }
}
