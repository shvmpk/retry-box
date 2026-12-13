// End-to-end load test: submits jobs and polls each one until it reaches a terminal state.
//
// Required stack: docker compose up --build -d
// Run:            k6 run load/k6/job-load.js
// Tune:           VUS=50 DURATION=60s k6 run load/k6/job-load.js

import http from 'k6/http';
import { check, sleep } from 'k6';
import { Counter, Trend } from 'k6/metrics';

const BASE_URL = (__ENV.BASE_URL || 'http://localhost:8080').replace(/\/$/, '');
const TENANT = __ENV.TENANT || 'k6-load';
const VUS = Number(__ENV.VUS || 20);
const DURATION = __ENV.DURATION || '30s';
const POLL_INTERVAL_MS = Number(__ENV.POLL_INTERVAL_MS || 250);
const MAX_POLLS = Number(__ENV.MAX_POLLS || 120);
const THINK_TIME_SECONDS = Number(__ENV.THINK_TIME_SECONDS || 0.1);
const RUN_ID = `${Date.now()}-${Math.random().toString(36).slice(2, 8)}`;

const submitted = new Counter('jobs_submitted');
const completed = new Counter('jobs_completed');
const failed = new Counter('jobs_failed');
const submissionLatency = new Trend('submission_latency', true);
const completionLatency = new Trend('job_completion_latency', true);

export const options = {
  scenarios: {
    job_lifecycle: {
      executor: 'constant-vus',
      vus: VUS,
      duration: DURATION,
      gracefulStop: '10s',
    },
  },
  thresholds: {
    checks: ['rate>0.99'],
    http_req_failed: ['rate<0.01'],
    submission_latency: ['p(95)<1000', 'p(99)<2000'],
    job_completion_latency: ['p(95)<15000'],
  },
};

export function setup() {
  const response = http.get(`${BASE_URL}/actuator/health/readiness`);
  const ready = check(response, { 'API is ready': (result) => result.status === 200 });
  if (!ready) {
    throw new Error(`RetryBox is not ready at ${BASE_URL}: HTTP ${response.status}`);
  }
}

export default function () {
  const startedAt = Date.now();
  const idempotencyKey = `${RUN_ID}-${__VU}-${__ITER}`;
  const submitResponse = http.post(
    `${BASE_URL}/api/jobs`,
    JSON.stringify({
      type: 'EMAIL_NOTIFICATION',
      payload: {
        recipient: `loadtest+${__VU}-${__ITER}@example.com`,
        subject: 'k6 load test',
      },
    }),
    {
      headers: {
        'Content-Type': 'application/json',
        'X-Tenant-Id': TENANT,
        'Idempotency-Key': idempotencyKey,
      },
      tags: { endpoint: 'submit' },
    },
  );

  submissionLatency.add(submitResponse.timings.duration);
  if (!check(submitResponse, { 'submission returns 202': (result) => result.status === 202 })) {
    failed.add(1);
    return;
  }

  submitted.add(1);
  const jobId = submitResponse.json('id');
  const statusOptions = {
    headers: { 'X-Tenant-Id': TENANT },
    tags: { endpoint: 'status' },
  };

  let status = null;
  for (let attempt = 0; attempt < MAX_POLLS; attempt++) {
    if (attempt > 0) {
      sleep(POLL_INTERVAL_MS / 1000);
    }
    const statusResponse = http.get(`${BASE_URL}/api/jobs/${jobId}`, statusOptions);
    if (!check(statusResponse, { 'status poll returns 200': (result) => result.status === 200 })) {
      break;
    }
    status = statusResponse.json('status');
    if (status === 'COMPLETED' || status === 'DEAD' || status === 'CANCELLED') {
      break;
    }
  }

  completionLatency.add(Date.now() - startedAt);
  const succeeded = check(status, { 'job completed': (result) => result === 'COMPLETED' });
  if (succeeded) {
    completed.add(1);
  } else {
    failed.add(1);
  }

  sleep(THINK_TIME_SECONDS);
}
