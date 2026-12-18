# RetryBox dashboard

The web console for RetryBox operators. It shows one tenant's job counts, backlog health, recent
activity, searchable job list, and full job history. Operators can submit, cancel, and retry jobs
using the same HTTP API as any other client. For a page-by-page walkthrough with screenshots, see
[`docs/USER_GUIDE.md`](../docs/USER_GUIDE.md).

## Stack

- React 19, TypeScript, and Vite 8
- Tailwind CSS 4 with shadcn/ui (`base-nova`, neutral palette)
- Zustand for browser-local settings (tenant, recent tenants, refresh cadence)
- React Router, Recharts through the shadcn chart wrapper, sonner, and next-themes
- Vitest and Testing Library for tests

## Run locally

Start PostgreSQL, RabbitMQ, and the API from the repository root:

```bash
docker compose up -d postgres rabbitmq
./mvnw spring-boot:run
```

Then start the Vite dev server:

```bash
cd web
npm ci
npm run dev
```

Open <http://localhost:5173>. Vite proxies `/api` and `/actuator` to `localhost:8080`.

At startup the console fetches `GET /api/config` for the allowed tenants, default tenant, submission
limits, and job-type templates. It sends the selected tenant as `X-Tenant-Id` on every tenant-scoped
request. Nothing about tenants, limits, or job types is hardcoded in the frontend.

## Scripts

| Command | Purpose |
| --- | --- |
| `npm run dev` | Vite dev server with hot reload and API proxy |
| `npm run build` | Typecheck and build the production bundle in `dist/` |
| `npm run preview` | Serve the production bundle locally |
| `npm run lint` | Run Oxlint |
| `npm run typecheck` | Run `tsc -b` |
| `npm test` | Run the Vitest suite once |
| `npm run test:watch` | Run Vitest in watch mode |

## Deploy

```bash
docker compose up --build -d
```

Open <http://localhost:3000>. The `Dockerfile` builds the app with Node 24 and serves the static files
with nginx. `nginx.conf` sends `/api`, `/actuator`, `/swagger-ui`, and `/v3/api-docs` to `api:8080`,
and sends other routes to `index.html` so client-side routing works on reload. `/healthz` is the
container health check.

The job stream path disables proxy buffering and uses a longer read timeout so SSE events arrive as
they happen.

## What talks to what

- Overview and Jobs reads use `GET /api/dashboard/summary`, `GET /api/dashboard/activity`, and the
  job list endpoints. These reads do not change data.
- Submit, cancel, and retry reuse `POST /api/jobs`, `POST /api/jobs/{id}/cancel`, and
  `POST /api/jobs/{id}/retry`.
- The System card polls `GET /api/system/status` every 10 seconds while auto-refresh is on.
- Active job detail opens `GET /api/jobs/{id}/stream` for live notifications. The browser
  `EventSource` API cannot send custom headers, so the stream passes the tenant as a validated
  `tenantId` query parameter. The header wins if both are present. The stream only tells the page to
  refetch. Polling takes over whenever the stream is connecting, reconnecting, or unavailable.
- Polling pauses while the tab is hidden. Payloads are shown as inert JSON text and are never
  evaluated.

## Scope and safety

- The dashboard is for trusted internal networks. There is no authentication in v1.
- `X-Tenant-Id` separates tenant data, but it is not authorization. Anyone who can reach the console
  can choose any allowed tenant. In production, put the console and API behind an authenticating
  gateway that verifies the caller and sets the tenant header.
- `GET /api/config` and `GET /api/system/status` are unauthenticated deployment-wide endpoints.
  Actuator and Swagger are also unauthenticated. Keep them behind the same trusted boundary.
- Overview, Jobs, and summary data poll on the configured interval. Only the open job detail uses
  the live stream.
