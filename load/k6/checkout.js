// TraceMind k6 workload. Open model (constant arrival rate), so a slow service shows up as latency and dropped
// iterations instead of silently lowering the request rate the way a closed loop does.
//
// Profiles (PROFILE env):
//   smoke    - 30 s at 5 req/s, strict thresholds; used in CI
//   load     - ramps 10 -> 60 req/s, holds, ramps down
//   incident - baseline / fault / fixed phases of PHASE_SECONDS each; SCENARIO is switched on for exactly the fault
//              phase through the lab API (it expires on its own), so every request is tagged with the phase it ran in
import http from 'k6/http';
import { check, sleep } from 'k6';

const BASE = __ENV.BASE_URL || 'http://127.0.0.1:8080';
const PROFILE = __ENV.PROFILE || 'smoke';
const SCENARIO = __ENV.SCENARIO || 'slow-query';
const PHASE = Number(__ENV.PHASE_SECONDS || 30);
const RATE = Number(__ENV.RATE || 20);
const SKUS = ['LAMP-001', 'MUG-002', 'BOOK-003', 'CABLE-004', 'CHAIR-005'];
const SCENARIOS = ['slow-query', 'n-plus-one', 'timeout', 'exception', 'pool-exhaustion'];
const JSON_HEADERS = { 'Content-Type': 'application/json' };

if (PROFILE === 'incident' && !SCENARIOS.includes(SCENARIO)) {
  throw new Error(`unknown SCENARIO ${SCENARIO}`);
}

function arrival(rate, duration, startTime) {
  return {
    executor: 'constant-arrival-rate', exec: 'traffic', rate, timeUnit: '1s', duration: `${duration}s`,
    startTime: `${startTime}s`, preAllocatedVUs: 20, maxVUs: 200, gracefulStop: '5s',
  };
}

// A gap between phases lets requests still in flight (up to the 3 s client timeout) finish in the phase they began.
const GAP = 5;

const profiles = {
  smoke: {
    scenarios: { smoke: arrival(5, 30, 0) },
    thresholds: {
      http_req_failed: ['rate<0.01'],
      'http_req_duration{endpoint:checkout}': ['p(95)<500'],
      'http_req_duration{endpoint:product}': ['p(95)<250'],
      checks: ['rate>0.99'],
    },
  },
  load: {
    scenarios: {
      load: {
        executor: 'ramping-arrival-rate', exec: 'traffic', startRate: 10, timeUnit: '1s',
        preAllocatedVUs: 40, maxVUs: 300,
        stages: [{ target: 60, duration: '60s' }, { target: 60, duration: '60s' }, { target: 0, duration: '20s' }],
      },
    },
    thresholds: { http_req_failed: ['rate<0.02'], 'http_req_duration{endpoint:checkout}': ['p(95)<1000'] },
  },
  incident: {
    scenarios: {
      baseline: arrival(RATE, PHASE, 0),
      fault_switch: {
        executor: 'per-vu-iterations', exec: 'switchOn', vus: 1, iterations: 1, startTime: `${PHASE + GAP}s`,
        maxDuration: '10s',
      },
      fault: arrival(RATE, PHASE, PHASE + GAP),
      fixed: arrival(RATE, PHASE, 2 * (PHASE + GAP) + GAP),
    },
    thresholds: {
      // The fix must bring the service back: same bounds for the phase before and the phase after the incident.
      'http_req_failed{scenario:baseline}': ['rate<0.01'],
      'http_req_failed{scenario:fixed}': ['rate<0.01'],
      'http_req_duration{scenario:baseline}': ['p(95)<250'],
      'http_req_duration{scenario:fixed}': ['p(95)<250'],
      // Recorded, not asserted: k6 only reports per-phase submetrics that carry a threshold.
      'http_req_duration{scenario:fault}': ['max>=0'],
      'http_req_failed{scenario:fault}': ['rate>=0'],
    },
  },
};

export const options = {
  ...profiles[PROFILE],
  summaryTrendStats: ['avg', 'min', 'med', 'p(90)', 'p(95)', 'p(99)', 'max', 'count'],
  // Response bodies are not needed; keeps the generator cheap.
  discardResponseBodies: true,
};

// Same request mix in every phase; the endpoint mix exercises each scenario's code path.
function pick() {
  const sku = SKUS[Math.floor(Math.random() * SKUS.length)];
  const r = Math.random();
  if (r < 0.45) return { endpoint: 'product', req: () => http.get(`${BASE}/api/products/${sku}`, { tags: { endpoint: 'product' } }) };
  if (r < 0.6) return { endpoint: 'list', req: () => http.get(`${BASE}/api/products?limit=100`, { tags: { endpoint: 'list' } }) };
  return {
    endpoint: 'checkout',
    req: () => http.post(`${BASE}/api/checkout`, JSON.stringify({ sku, quantity: 1 }),
      { headers: JSON_HEADERS, tags: { endpoint: 'checkout' } }),
  };
}

export function traffic() {
  const { endpoint, req } = pick();
  const res = req();
  check(res, { [`${endpoint} ok`]: (r) => r.status === 200 || r.status === 201 });
}

export function switchOn() {
  const res = http.post(`${BASE}/api/lab/scenarios/${SCENARIO}`, JSON.stringify({ durationSeconds: PHASE }),
    { headers: JSON_HEADERS, tags: { endpoint: 'lab' } });
  if (!check(res, { 'scenario switched on': (r) => r.status === 200 })) {
    throw new Error(`could not switch on ${SCENARIO}: ${res.status}`);
  }
}

export function setup() {
  const ok = http.get(`${BASE}/actuator/health`).status === 200;
  if (!ok) throw new Error(`gateway not healthy at ${BASE}`);
  if (PROFILE === 'incident') http.del(`${BASE}/api/lab/scenarios`);
}

export function teardown() {
  if (PROFILE === 'incident') http.del(`${BASE}/api/lab/scenarios`);
  sleep(0);
}

export function handleSummary(data) {
  const out = __ENV.SUMMARY_OUT;
  const lines = [`profile=${PROFILE}${PROFILE === 'incident' ? ` scenario=${SCENARIO}` : ''}`];
  for (const [name, m] of Object.entries(data.metrics)) {
    if (name.startsWith('http_req_duration{') || name.startsWith('http_req_failed') || name === 'http_reqs'
      || name === 'dropped_iterations' || name === 'checks') {
      lines.push(`${name} ${JSON.stringify(m.values)}${m.thresholds ? ' thresholds=' + JSON.stringify(m.thresholds) : ''}`);
    }
  }
  const result = { stdout: lines.join('\n') + '\n' };
  if (out) result[out] = JSON.stringify(data, null, 2);
  return result;
}
