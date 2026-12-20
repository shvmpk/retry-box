# Tests, CI, and load testing

Run the backend suite from the repository root:

```bash
./mvnw verify
```

This runs unit tests, PostgreSQL- and RabbitMQ-backed integration tests through Testcontainers,
multi-worker tests, broker restart and worker-loss recovery, graceful shutdown, database outage
recovery, process restart, retention cleanup, a 200-job concurrent burst, ArchUnit rules, JaCoCo,
and Spotless. Testcontainers needs Docker. Format the code with `./mvnw spotless:apply`.

GitHub Actions runs `./mvnw verify` on every push to `main` and every pull request, lints and tests
the dashboard, validates the Prometheus rules, Grafana dashboard JSON, local and production Compose
files, Caddyfile, shell scripts, and Terraform, and builds both images. See
[`.github/workflows/ci.yml`](../.github/workflows/ci.yml). Deployment to AWS is a separate workflow
([`.github/workflows/deploy.yml`](../.github/workflows/deploy.yml)) that is manual/dormant until
enabled and documented in [`deploy/README.md`](../deploy/README.md).

The dashboard has its own gates:

```bash
cd web
npm ci
npm run lint
npm run typecheck
npm test
npm run build
```

## k6 load test

The k6 scenario in [`load/k6/job-load.js`](../load/k6/job-load.js) submits jobs and polls until they
finish, using the same HTTP path as a real client.

```bash
docker compose up --build -d
TENANT=demo k6 run load/k6/job-load.js

TENANT=demo VUS=50 DURATION=30s k6 run load/k6/job-load.js

docker compose down -v
```

Set `VUS`, `DURATION`, `BASE_URL`, or `TENANT` to change the run. `TENANT` defaults to `k6-load` in
the script, so pass `TENANT=demo` or add `k6-load` to `RETRYBOX_ALLOWED_TENANTS` when targeting the
default Compose stack. The scenario fails if more than 1% of checks fail, submission p95 exceeds
1 second, or completion p95 exceeds 15 seconds.

Example runs on a local Apple Silicon host:

| VUs | Jobs completed | Throughput | Submission p95 | Completion p95 |
| --- | --- | --- | --- | --- |
| 20 | 1,109 in 30 s | 36.5 jobs/s | 24 ms | 528 ms |
| 50 | 2,652 in 30 s | 86.8 jobs/s | 25 ms | 531 ms |

These numbers show behavior, not a capacity guarantee.
