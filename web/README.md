# RetryBox dashboard

Internal operations console for RetryBox. It is a read-only view of tenant job inventory plus the
existing operator actions: submit, cancel, and retry. For a screenshot-by-screenshot walkthrough of
every page, dialog, and control, see [`docs/USER_GUIDE.md`](../docs/USER_GUIDE.md). The same Vite
build is served by nginx in Compose and proxies `/api`, `/actuator`, `/swagger-ui`, and
`/v3/api-docs` to the API service.

## Stack

- React 19 + TypeScript, Vite 8
- Tailwind CSS 4 with shadcn/ui (`base-nova`, neutral palette)
- Zustand for persisted operator settings (tenant, refresh cadence)
- React Router, Recharts through the shadcn chart wrapper, sonner, next-themes
- Vitest + Testing Library

## Develop

Start PostgreSQL, RabbitMQ, and the API first (from the repository root):

```bash
docker compose up -d postgres rabbitmq
./mvnw spring-boot:run
```

Then run the dashboard with the Vite dev server, which proxies API calls to `localhost:8080`:

```bash
cd web
npm ci
npm run dev
```

Open <http://localhost:5173>. The tenant is selected in the top bar and stored in local storage;
every request sends it as `X-Tenant-Id`.

## Scripts

| Command | Purpose |
| --- | --- |
| `npm run dev` | Vite dev server with HMR and API proxy |
| `npm run build` | Typecheck and produce `dist/` |
| `npm run preview` | Serve the production bundle locally |
| `npm run lint` | Oxlint |
| `npm run typecheck` | `tsc -b` |
| `npm test` | Vitest run |
| `npm run test:watch` | Vitest watch mode |

## Deploy

```bash
docker compose up --build -d
```

The dashboard is at <http://localhost:3000>. Its `Dockerfile` builds the bundle with Node 24 and
serves it from nginx; `nginx.conf` proxies API traffic to `api:8080` and falls back to
`index.html` for client-side routes. The job stream location disables proxy buffering and uses a
longer read timeout so SSE events arrive as they happen. `/healthz` is the container health
endpoint.

## Scope and safety

- The dashboard is intended for trusted internal networks. There is no authentication in v1.
- `X-Tenant-Id` is a routing and isolation boundary, not an authorization mechanism.
- Dashboard reads are backed by `GET /api/dashboard/summary` and `GET /api/dashboard/activity`;
  they never write.
- Polling pauses while the tab is hidden. Active job detail polls every three seconds only as a
  fallback while the `/api/jobs/{id}/stream` SSE connection is connecting, reconnecting, or
  unavailable; when the stream is live, events trigger debounced refetches instead.
- Browser `EventSource` cannot send `X-Tenant-Id`, so the stream URL passes the tenant as a validated
  `tenantId` query parameter. Overview, job lists, and summaries remain polled.
- Payloads are displayed as inert JSON text and are never evaluated.
