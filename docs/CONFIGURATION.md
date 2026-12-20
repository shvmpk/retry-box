# Configuration

RetryBox is configured through environment variables and `application.yml` properties. For the
project overview, see [`README.md`](../README.md).

## Environment variables

Every listed setting can be overridden with an environment variable. The most important ones:

| Variable | Default | Purpose |
| --- | --- | --- |
| `RETRYBOX_DB_URL` | `jdbc:postgresql://localhost:5432/retrybox` | PostgreSQL JDBC URL |
| `RETRYBOX_DB_USER` / `RETRYBOX_DB_PASSWORD` | `retrybox` | Database credentials |
| `RETRYBOX_DB_POOL_SIZE` | `10` | Maximum database connections per process |
| `RETRYBOX_RABBIT_HOST` / `RETRYBOX_RABBIT_PORT` | `localhost` / `5672` | RabbitMQ endpoint |
| `RETRYBOX_RABBIT_USER` / `RETRYBOX_RABBIT_PASSWORD` | `retrybox` | RabbitMQ credentials |
| `RETRYBOX_MESSAGING_ENABLED` | `true` | RabbitMQ publishing and consumption |
| `RETRYBOX_WORKER_ENABLED` | `true` | Job claiming and execution |
| `RETRYBOX_WORKER_CONCURRENCY` | `4` | Handlers that can run at once |
| `RETRYBOX_WORKER_QUEUE_CAPACITY` | `4` | Extra claimed jobs waiting for a polling worker thread; `0` means direct handoff |
| `RETRYBOX_ALLOWED_TENANTS` | `demo` | Comma-separated tenant allowlist; the first entry is the dashboard default |
| `RETRYBOX_DEMO_ENABLED` | `false` | Opt-in demo seeder and payload simulator (`true` in `compose.yaml`, `false` in `prod`) |
| `RETRYBOX_DEMO_TENANT` | `demo` | Tenant used by the demo seeder; must be in the allowlist when demo mode is on |
| `RETRYBOX_STATUS_CACHE_TTL` | `3s` | Server-side cache for `/api/system/status`; `0s` disables caching |
| `RETRYBOX_RETENTION_ENABLED` | `true` | Bounded cleanup of aged outbox rows and terminal job events |
| `RETRYBOX_HTTP_PORT` | `8080` | HTTP port |

The RabbitMQ client uses `spring.amqp.rabbitmq.*`, not the older `spring.rabbitmq.*` keys. Startup
rejects unsafe timing combinations, such as a heartbeat or poll interval that is not shorter than
the lease, a publisher lease that is not longer than the publish confirm timeout, a negative status
cache TTL, or an invalid retention value. It also rejects demo mode with the `prod` profile and
requires the demo tenant to be allowed when demo mode is on.

Retention defaults to 30 days for published outbox rows and for events of terminal jobs. It sweeps
hourly in batches of 1,000 with a cap of 10 batches per table per run. Unpublished outbox rows,
events of active jobs, jobs, and attempts are never deleted. See
`src/main/resources/application.yml` for all worker, retry, messaging, recovery, status, and
retention defaults, including `RETRYBOX_RETENTION_*` overrides.

Retry policy is global by default and can be overridden per job type under `retrybox.retry.policies`.
Each policy can set `initial-delay`, `max-delay`, `multiplier`, `jitter`, and `default-max-attempts`.
Omitted fields inherit the global values. By default, emails get 8 attempts, reports get 3, and file
processing gets 5.

Run with the `prod` profile to disable Swagger UI and API docs and write ECS JSON logs:

```bash
SPRING_PROFILES_ACTIVE=prod ./mvnw spring-boot:run
```

## Priority and ordering

Every job has a priority from 0 to 1000. In database-polling mode, lower numbers are claimed first:
claims order by priority, due time, and creation time. Messaging mode uses one FIFO ready queue, so
priority is stored and displayed but does not reorder broker deliveries. This is a deliberate
trade-off: a steady stream of high-priority work cannot starve lower-priority work. Use
`RETRYBOX_MESSAGING_ENABLED=false` if you want claims to follow priority order. Multiple worker lanes
mean execution and completion order are never guaranteed.
