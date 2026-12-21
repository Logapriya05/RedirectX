// k6 redirect benchmark: warm cache vs cold cache.
//   SCENARIO=warm : 50 VUs for 60 s, random code among 100 codes that were pre-warmed in Redis
//   SCENARIO=cold : run right after FLUSHDB; 50,000 distinct codes requested exactly once each,
//                   so every request is a Redis miss followed by a PostgreSQL lookup and cache populate
// Usage (Docker): docker run --rm --network host -e SCENARIO=warm -v "$PWD/loadtest:/scripts" grafana/k6 run /scripts/redirect.js
import http from 'k6/http';
import { check } from 'k6';
import exec from 'k6/execution';

const BASE = __ENV.BASE_URL || 'http://localhost:8080';
const SCENARIO = __ENV.SCENARIO || 'warm';
const code = (i) => 'bench' + String(i).padStart(5, '0');

const scenarios = {
  warm: { executor: 'constant-vus', vus: 50, duration: '60s' },
  cold: { executor: 'shared-iterations', vus: 50, iterations: 50000, maxDuration: '180s' },
};

export const options = {
  scenarios: { [SCENARIO]: scenarios[SCENARIO] },
  summaryTrendStats: ['avg', 'min', 'med', 'p(90)', 'p(95)', 'p(99)', 'max'],
  thresholds: { checks: ['rate>0.999'] },
};

export function setup() {
  if (SCENARIO === 'warm') {
    for (let i = 0; i < 100; i++) http.get(`${BASE}/r/${code(i)}`, { redirects: 0 });
  }
}

export default function () {
  // iterationInTest is global across VUs (__ITER is per-VU and would repeat codes)
  const i = SCENARIO === 'warm' ? Math.floor(Math.random() * 100) : exec.scenario.iterationInTest;
  const res = http.get(`${BASE}/r/${code(i)}`, { redirects: 0, tags: { name: '/r/{code}' } });
  check(res, { 'status is 302': (r) => r.status === 302 });
}
