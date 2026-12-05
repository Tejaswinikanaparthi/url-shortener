import http from 'k6/http';
import { check } from 'k6';
import exec from 'k6/execution';

const BASE_URL = __ENV.BASE_URL || 'http://localhost:8080';
const RUN_ID = Date.now();

export const options = {
  scenarios: {
    shorten_ramp_and_spike: {
      executor: 'ramping-vus',
      startVUs: 1,
      stages: [
        { duration: '15s', target: 10 },
        { duration: '30s', target: 10 },
        { duration: '10s', target: 30 },
        { duration: '15s', target: 30 },
        { duration: '10s', target: 0 },
      ],
    },
  },
  thresholds: {
    http_req_failed: ['rate<0.01'],
    http_req_duration: ['p(95)<150', 'p(99)<300'],
  },
};

export default function () {
  const uniqueUrl = `https://example.com/perf/write/${RUN_ID}/${exec.vu.idInTest}/${exec.vu.iterationInScenario}`;
  const res = http.post(
    `${BASE_URL}/api/urls/shorten`,
    JSON.stringify({ url: uniqueUrl }),
    { headers: { 'Content-Type': 'application/json' } }
  );
  check(res, {
    'status is 201': (r) => r.status === 201,
    'has code': (r) => Boolean(r.json('code')),
  });
}
