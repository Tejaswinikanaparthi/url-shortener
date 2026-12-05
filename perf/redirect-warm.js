import http from 'k6/http';
import { check } from 'k6';

const BASE_URL = __ENV.BASE_URL || 'http://localhost:8080';
const SEED_COUNT = Number(__ENV.SEED_COUNT || 50);

export const options = {
  scenarios: {
    warm_redirect_ramp_and_spike: {
      executor: 'ramping-vus',
      startVUs: 1,
      stages: [
        { duration: '15s', target: 20 },  // ramp up
        { duration: '30s', target: 20 },  // steady state
        { duration: '10s', target: 80 },  // spike
        { duration: '20s', target: 80 },  // hold spike
        { duration: '10s', target: 0 },   // ramp down
      ],
    },
  },
  thresholds: {
    http_req_failed: ['rate<0.01'],
    http_req_duration: ['p(95)<50', 'p(99)<150'],
  },
};

export function setup() {
  const codes = [];
  const runId = Date.now();
  for (let i = 0; i < SEED_COUNT; i++) {
    const res = http.post(
      `${BASE_URL}/api/urls/shorten`,
      JSON.stringify({ url: `https://example.com/perf/warm/${runId}/${i}` }),
      { headers: { 'Content-Type': 'application/json' } }
    );
    if (res.status === 201 || res.status === 200) {
      const code = res.json('code');
      codes.push(code);
      // Warm Redis cache before measurement starts
      http.get(`${BASE_URL}/${code}`, { redirects: 0 });
    }
  }
  if (codes.length === 0) {
    throw new Error('Failed to seed any short codes (check rate limit settings)');
  }
  return { codes };
}

export default function (data) {
  const code = data.codes[Math.floor(Math.random() * data.codes.length)];
  const res = http.get(`${BASE_URL}/${code}`, { redirects: 0 });
  check(res, {
    'status is 302': (r) => r.status === 302,
    'has Location header': (r) => Boolean(r.headers['Location']),
  });
}
