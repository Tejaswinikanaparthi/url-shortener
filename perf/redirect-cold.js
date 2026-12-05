import http from 'k6/http';
import { check } from 'k6';
import exec from 'k6/execution';

const BASE_URL = __ENV.BASE_URL || 'http://localhost:8080';
const SEED_COUNT = Number(__ENV.SEED_COUNT || 500);

export const options = {
  scenarios: {
    cold_redirect: {
      executor: 'shared-iterations',
      vus: 10,
      iterations: SEED_COUNT,
      maxDuration: '2m',
    },
  },
  thresholds: {
    http_req_failed: ['rate<0.01'],
    http_req_duration: ['p(95)<150'],
  },
};

export function setup() {
  const codes = [];
  const runId = Date.now();
  for (let i = 0; i < SEED_COUNT; i++) {
    const res = http.post(
      `${BASE_URL}/api/urls/shorten`,
      JSON.stringify({ url: `https://example.com/perf/cold/${runId}/${i}` }),
      { headers: { 'Content-Type': 'application/json' } }
    );
    if (res.status === 201 || res.status === 200) {
      codes.push(res.json('code'));
    }
  }
  if (codes.length === 0) {
    throw new Error('Failed to seed cold URLs (raise RATE_LIMIT_SHORTEN for load tests)');
  }
  return { codes };
}

export default function (data) {
  // Each iteration hits a distinct code once -> guaranteed Redis miss -> PostgreSQL read.
  const idx = exec.scenario.iterationInTest % data.codes.length;
  const code = data.codes[idx];
  const res = http.get(`${BASE_URL}/${code}`, { redirects: 0 });
  check(res, {
    'status is 302': (r) => r.status === 302,
  });
}
