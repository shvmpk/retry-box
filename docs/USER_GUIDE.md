# RetryBox Dashboard User Guide

This guide explains every page, card, dialog, badge, metric, and button in the RetryBox operator
dashboard. It is written for people who watch background jobs, submit work, inspect failures, and
cancel or retry jobs.

> **About the screenshots:** every image below is a real screenshot of the running dashboard at
> `http://localhost:3000`, captured at 1440 px wide with full CSS and loaded from files under
> [`docs/images/`](images/). They use the built-in demo tenant (`demo`) populated through the real
> `JobService` → outbox → RabbitMQ → worker path (`RETRYBOX_DEMO_ENABLED=true`), so counts, IDs,
> and timestamps in your own environment will differ.

## Contents

1. [Before you start](#1-before-you-start)
2. [Screen layout and global controls](#2-screen-layout-and-global-controls)
3. [Overview page](#3-overview-page)
4. [Jobs page](#4-jobs-page)
5. [Submit a job dialog](#5-submit-a-job-dialog)
6. [Job detail page](#6-job-detail-page)
7. [Settings page](#7-settings-page)
8. [Not-found, empty, and error states](#8-not-found-empty-and-error-states)
9. [Reference](#9-reference)

---

## 1. Before you start

- **Address:** `http://localhost:3000` when you run the full stack with `docker compose up --build -d`
  (or `http://localhost:5173` with the Vite dev server).
- **No sign-in:** the dashboard is an internal operations console. There is no authentication in v1.
- **Tenant scope:** at startup the console loads the allowed tenants and the default tenant from
  `GET /api/config`. The active tenant in the top bar is sent as `X-Tenant-Id` on tenant-scoped API
  requests. Deployment-wide reads (`GET /api/config` and `GET /api/system/status`) do not send a
  tenant header. Requests for tenants outside the allowlist are rejected with `400 Bad Request`.
  `X-Tenant-Id` is an API boundary, **not** authorization. Run the dashboard only on a trusted
  internal network. See [Scope and safety notes](#scope-and-safety-notes).
- **Configuration errors:** if `GET /api/config` fails at startup, the whole console shows a centered
  **Deployment configuration unavailable** card with **Retry** instead of the dashboard pages. If no
  tenants are allowed, it shows **No tenants configured**.
- **Demo data:** when `RETRYBOX_DEMO_ENABLED=true` (enabled in local `compose.yaml`), `DemoDataSeeder`
  submits 9 realistic scenarios for `demo` through `JobService`: three quick completed jobs (email,
  report, and file), a 7-minute running file job, a retry-wait report that fails once before
  completing after its backoff delay, a dead job (`maxAttempts: 1`), two future-scheduled pending jobs
  (7 days and 30 days out), and a cancelled job.

### Common tasks at a glance

| If you want to… | Start here |
| --- | --- |
| Check backlog, health, and recent activity | [Overview](#3-overview-page) |
| Find a job by status, type, or ID | [Jobs page](#4-jobs-page) |
| Submit new work | [Submit job button](#22-top-bar-and-page-actions) → [Submit a job dialog](#5-submit-a-job-dialog) |
| Stop a pending, waiting, or running job | [Job detail actions](#61-header-actions-and-badges) → [Cancel dialogs](#66-cancelling-a-job) |
| Retry a DEAD job | [Job detail actions](#61-header-actions-and-badges) → [Retry dialog](#67-retrying-a-dead-job) |
| Inspect payload, attempts, and event history | [Job detail tabs](#64-tabs-payload-attempts-and-events) |
| Change tenant, theme, refresh cadence, or reset preferences | [Top bar](#2-screen-layout-and-global-controls) or [Settings](#7-settings-page) |
| Test API connectivity and open developer tools | [Settings → Connection](#74-connection-card) and [Developer links](#75-developer-links-card) |

---

## 2. Screen layout and global controls

Every page uses the same shell: a left sidebar, a sticky top bar, and a scrolling main content area.
The screenshot below shows the [Overview page](#3-overview-page) in the light theme.

![Overview page in the light theme](images/overview.png)

*Figure 1 — The dashboard shell: sidebar on the left, top bar with tenant and global actions, and the
Overview page in the main area.*

### 2.1 Sidebar

The sidebar lists navigation items and the submit action. It has no group headings or footer.

| Element | What it does |
| --- | --- |
| Header **RetryBox** | Link back to the Overview page. When the sidebar is collapsed to icons, hovering the logo shows a `RetryBox` tooltip. The header shows only the product name. |
| **Overview** | Opens `/`. Highlighted when you are on the Overview page. |
| **Jobs** | Opens `/jobs`. Stays highlighted on both the Jobs list and any Job detail page. |
| **Settings** | Opens `/settings`. |
| **Submit job** | Opens the same [Submit a job dialog](#5-submit-a-job-dialog) from any page. |

The sidebar has no footer disclaimer. The tenant boundary and internal-only notes live on the
[Settings page](#7-settings-page).

Use the **sidebar toggle** button (the panel icon at the far left of the top bar) to collapse or expand
the sidebar. The collapsed rail shows only icons for Overview, Jobs, Settings, and Submit job. Hovering
or focusing an icon shows its name in a tooltip.

![Overview page with the sidebar collapsed to an icon rail](images/sidebar-collapsed.png)

*Figure 2 — Collapsed sidebar. The main content expands to use the freed width; each icon has a
tooltip.*

### 2.2 Top bar and page actions

From left to right, the top bar contains:

1. **Sidebar toggle** — collapses or expands the sidebar.
2. **Breadcrumbs** — show your location and provide a way back:
   - Overview page: `Overview`
   - Jobs list: `Jobs`
   - Job detail: `Jobs` (link) › `Job <first 8 characters of ID>`
   - Settings: `Settings`
3. **Tenant switcher** — shows the active tenant with a building icon and chevron.
4. **Submit job** — opens the Submit a job dialog. On very small screens it collapses to an icon-only
   button with a plus icon. The button stays available and keeps the accessible label “Submit job”.
5. **Theme toggle** — sun or moon icon with the accessible label “Change theme”.

#### Tenant switcher

Click the tenant button to open its menu. It lists only the tenants enabled in the server's
deployment configuration (`GET /api/config`), with a check mark next to the active tenant.

![Tenant dropdown menu open over the Overview page](images/tenant-menu.png)

*Figure 3 — Tenant menu. Configured tenants appear here; selecting one switches immediately.*

| Menu item | What it does |
| --- | --- |
| An allowed tenant (for example `demo`) | Switches the active tenant immediately, stores it in local storage, adds it to the top of the recent-tenant list, and returns you to the Overview page if you were on another page. |

> **Switching tenant resets the view:** every count, list, job, and action is tenant-scoped. A job ID
> that belongs to another tenant returns the “Job not found for this tenant” screen. Switching from the
> top bar navigates to the Overview page; selecting a tenant on the Settings page stays on Settings.
> If local storage holds a tenant that is no longer in `config.tenants`, the console replaces it with
> `config.defaultTenant` before rendering tenant-scoped data.

#### Theme toggle

The top-bar theme button (and the Appearance card on Settings) controls the same browser-local theme
preference. Options are **Light**, **Dark**, and **System** (the default, which follows your operating
system preference). A check mark shows the active choice, and the menu has no section heading. The
theme is stored under the local-storage key `retrybox-theme` and is applied before the app renders, so
there is no light flash on reload.

![Theme dropdown menu with Light, Dark, and System options](images/theme-menu.png)

*Figure 4 — Theme menu opened from the top bar.*

![Overview page in the dark theme](images/overview-dark.png)

*Figure 5 — The same Overview page in dark mode. Layout, metrics, and controls are identical; only the
neutral palette and status accents change.*

### 2.3 Feedback, time display, and error conventions

These patterns appear throughout the console:

- **Toasts** appear bottom-right for confirmations and copy actions, for example “Copied to
  clipboard”, “Job accepted” with a **View job** action, “Cancellation requested”, “Job scheduled for
  another attempt”, “Settings reset”, or “Tenant switched to …”. Each toast has a close button; some
  errors (such as clipboard access being unavailable) also appear as toasts.
- **Relative times** such as “51m 37s ago” or “in 6m 31s” are used across tables and cards. Hover or
  focus a relative time to see a tooltip with the exact local date and time followed by the UTC date
  and time, for example `Dec 16, 2026, 10:44 AM · Dec 16, 2026, 10:44:29 AM UTC`.
- **Loading** shows skeleton cards, rows, or panels rather than a blank page. Buttons that trigger
  requests show a spinner and become disabled while the request is in flight.
- **Error banners** use a red alert titled with what failed, a human-readable reason, and a **Retry**
  button when retrying is possible. If a refresh fails after data was already loaded, the last
  successful data stays visible with a title such as “Showing the last successful snapshot”.
- **Browser storage:** tenant, recent tenants, auto-refresh, and refresh interval are stored under
  `retrybox-settings`. Theme is stored separately under `retrybox-theme`. Both are local to the browser
  profile.
- **Tooltips:** icon-only buttons (copy, refresh, collapse, generate idempotency key, etc.) have
  descriptive tooltips and accessible labels. For example, the submit dialog's dice button has the
  tooltip “Generate random key” and the accessible label “Generate idempotency key”.

---

## 3. Overview page

The Overview page is the operator's at-a-glance view of one tenant: current counts by status, hourly
lifecycle activity, backlog and windowed metrics, the newest jobs, and real infrastructure and worker
status. It is reachable from the sidebar **Overview** item, the RetryBox logo, or `/`.

![Overview page with populated dashboard](images/overview.png)

*Figure 6 — Overview page. The header sits above six status cards; below them are the Activity chart
and Operations card, then Recent jobs and the System card.*

### 3.1 Header and refresh

| Element | Meaning / behavior |
| --- | --- |
| **Overview** title | Page title only; there is no page description under it. |
| **Updated …** | Relative time of the newest successful refresh among the summary, activity, and recent-jobs reads. It changes as automatic or manual refreshes complete. |
| **Refresh dashboard** button (circular arrow) | Manually refreshes the summary, activity range, recent jobs, and system status at once. The icon spins while any of those requests is in flight. Hovering shows the tooltip “Refresh dashboard”. |

### 3.2 Status cards

Six equal cards appear in this order. Each card shows a label with an icon, the current tenant-wide
count in that state, an optional short hint, and is a clickable link to the Jobs list filtered to that
status.

| Card | Count shown | Hint | Click destination |
| --- | --- | --- | --- |
| **Pending** | Jobs waiting to be claimed (`PENDING`). | “No due backlog” when no pending job is past its scheduled time; otherwise “Oldest due `<age>` ago”. | `/jobs?status=PENDING` |
| **Running** | Jobs currently executing (`RUNNING`). | None. | `/jobs?status=RUNNING` |
| **Retry wait** | Jobs waiting for a backoff delay (`RETRY_WAIT`). | “`N` retries in 24h” from the summary window. | `/jobs?status=RETRY_WAIT` |
| **Dead** | Jobs that exhausted their attempt budget (`DEAD`). | “`N` in last 24h”. | `/jobs?status=DEAD` |
| **Completed** | Jobs that finished successfully (`COMPLETED`). | “`N` in last 24h”. | `/jobs?status=COMPLETED` |
| **Cancelled** | Jobs cancelled before completion (`CANCELLED`). | “`N` in last 24h”. | `/jobs?status=CANCELLED` |

> The card counts are the live current inventory. The window hints use the summary window in hours
> (24 hours in the default configuration), independent of the Activity range buttons below.

### 3.3 Activity chart

The **Activity** card shows lifecycle counts in hourly buckets, with axis labels in local time.

| Element | Meaning / behavior |
| --- | --- |
| Range buttons **6h / 24h / 7d** | Switch the chart window. **24h** is selected by default. The selected button is filled; the others are ghost buttons. Changing the range reloads activity for that window only; all other Overview cards keep their own windows. |
| Subtitle | “Hourly buckets · local time.” |
| Plotted series | **Submitted** (solid area), **Completed** (solid area), and **Retried** (dashed line, representing retry scheduling). The legend below the chart labels the three series. Dead and Cancelled counts are shown in the status cards and Operations card instead. |
| X axis | Bucket times formatted in your browser's local timezone: hour labels for 6h and 24h, month and day for 7d. |
| Y axis | Whole-number event counts for each hourly bucket. |
| Hover tooltip | Hover a bucket to see the exact counts for the plotted series in that hour. |
| Empty state | If there were no lifecycle events in the selected window, the card shows an inbox icon and “No activity in this window”. |

### 3.4 Operations card

The **Operations** card summarizes backlog and the server's fixed summary window (its subtitle is
“Last 24 hours.” in the default configuration). Each row shows only a metric label and value; there
are no per-metric hints or generated-timestamp footer.

| Metric | How to read it |
| --- | --- |
| **Oldest due pending** | Time since the earliest-due pending job became eligible. Shows **Nothing due** when no pending job is past its schedule. |
| **Average attempt duration** | Average duration of attempts that finished in the window, formatted in milliseconds, seconds, or minutes. Shows `—` if no attempts finished. |
| **Retry rate** | `retries scheduled ÷ jobs submitted` over the window, as a percentage with up to one decimal. Shows `—` when nothing was submitted. |
| **Dead** | Jobs that became dead in the window. |
| **Cancelled** | Jobs cancelled in the window. |

### 3.5 Recent jobs

The **Recent jobs** card lists the latest eight submissions for the current tenant, newest first.

| Element | Meaning / behavior |
| --- | --- |
| **View all →** | Opens the full [Jobs page](#4-jobs-page) (`/jobs`). |
| Job column | Short job ID (first 8 characters) as an underlined link to the job detail page. |
| Type column | Short type label: **Email**, **Report**, or **File**. |
| Status column | Color-coded [status badge](#a-job-statuses). |
| Created column | Relative submission time; hover for exact local and UTC time. |
| Empty state | An inbox icon and “No jobs yet” (no additional description). |

### 3.6 System card

The **System** card polls `GET /api/system/status` every 10 seconds while auto-refresh is on. It
reports each dependency and runtime component separately, alongside developer links. The server caches
the status snapshot for a few seconds (`RETRYBOX_STATUS_CACHE_TTL`, default `3s`), so the timestamp
reflects the last server probe rather than every browser poll. When the backend runs with
`retrybox.demo.enabled=true`, a **Demo simulator enabled** badge appears in the card header.

| Row / Element | Meaning / behavior |
| --- | --- |
| **API** | **Reachable** when `/api/system/status` responds (or **Stale** if a refresh failed after loading), with the server check timestamp. Reaching the API never implies workers or the broker are healthy. |
| **Database** | **Up** (“PostgreSQL reachable”) or **Down** (“Probe failed”) based on a short-timeout `SELECT 1` probe. |
| **Worker** | In RabbitMQ messaging mode, uses `broker.consumers` to show **Connected** (with consumer count), **Not connected** (`0 consumers`), or **Unknown** (“Broker unreachable”). In database-polling mode, reports the local process (**Running**, **Stopped**, or **Disabled**). |
| **Broker** | **Up** (with ready queue depth, consumer count, and dead-letter queue depth), **Down** (“RabbitMQ unreachable”), or **Disabled** (“Database polling mode”). |
| **Outbox** | **0 pending** (“Caught up”), **`N` pending** (with the age of the oldest unpublished event), or **Unavailable** when the database cannot be queried. |
| **Polled …** | Relative time of the last successful system status poll. |
| **API origin** | The dashboard origin shown in monospace. The adjacent **Copy API origin** icon button copies it and shows the check icon, the tooltip “Copied”, and a toast. |
| **Swagger UI** | Opens `/swagger-ui.html` in a new tab (unless Swagger UI is disabled, for example under the `prod` profile). |
| **Prometheus metrics** | Opens `/actuator/prometheus` in a new tab. |
| **RabbitMQ management** | Opens the RabbitMQ management UI at `http(s)://<current-host>:15672` in a new tab. |

### 3.7 Refresh and failure behavior on Overview

- With auto-refresh on (the default, every 5 seconds), the summary and recent jobs refresh at your
  configured interval. Activity refreshes no more often than every 15 seconds, and system status polls
  every 10 seconds. All polling pauses while the browser tab is hidden and catches up when it becomes
  visible again.
- If the initial summary read fails, an error alert titled **Dashboard summary unavailable** appears
  with a **Retry** button, and cards are not shown. If a later refresh fails, the last data remains on
  screen under an alert titled **Showing the last successful snapshot** with **Retry**.
- If `/api/system/status` is unavailable, the System card shows **System status unavailable** (or
  **Status refresh failed** over stale rows) with **Retry**, without hiding the rest of Overview.
- The Activity, Recent jobs, and other cards show their own error cards with a **Retry** button if
  their initial load fails.
- Turning **Auto-refresh** off on the Jobs page or Settings page stops every periodic poll, including
  system status checks, and disables the job-detail live stream. The manual refresh buttons still
  work; **Refresh dashboard** on Overview refreshes the summary, activity, recent jobs, and system
  status once.

---

## 4. Jobs page

The Jobs page is the tenant's searchable job inventory. Filters and pagination live in the URL, so a
filtered view can be bookmarked, reloaded, or shared within the same tenant scope.

![Jobs page with all jobs](images/jobs.png)

*Figure 7 — Jobs page for `demo`. Status tabs and counts sit above the table; the page shows 20
rows per page and pagination at the bottom.*

### 4.1 Header

| Element | Meaning / behavior |
| --- | --- |
| **Jobs** title | Page title only; there is no page description under it. |
| **Refresh** button (top-right circular arrow) | Refreshes the jobs table and the summary that supplies status-tab counts. Also spins during automatic or manual refreshes. Tooltip/accessible label: “Refresh”. |

### 4.2 Filter bar

The filter card has two rows of controls above the table.

#### Status tabs

A horizontal row of tabs: **All**, **Pending**, **Running**, **Retry wait**, **Completed**, **Dead**, and
**Cancelled**. Each status tab shows its current tenant count when summary data is loaded. Selecting a
tab sets `status` in the URL (removed for **All**) and resets to the first page. **All** is selected by
default.

![Jobs page filtered to Dead status](images/jobs-dead-filter.png)

*Figure 8 — The Dead tab selected. The URL carries `status=DEAD`, only dead jobs are listed, and the
pagination summary updates.*

#### Type filter, auto-refresh, and Open job by ID

| Control | What it does |
| --- | --- |
| **Type** dropdown | Options come from the server's job-type catalog (`GET /api/config`): **All types**, **Email notification**, **Report generation**, **File processing**. Selecting a type sets `type` in the URL and resets to the first page. Unknown `type` values from older URLs are ignored. Status and type filters combine (`AND`). |
| **Auto-refresh** switch | Shared with the Settings page and stored in local storage. When on, the label reads “every `<N>`s” using your configured interval and the list polls automatically. When off, all polling (including system status checks) stops and the job-detail live stream is also disabled; use the refresh buttons instead. |
| **Open job by ID** input | Paste or type a full job UUID. The placeholder shows the shape `00000000-0000-…`. |
| **Open** button (magnifier icon) | Validates the ID and navigates to `/jobs/<id>`, carrying the current Jobs path as the return path. If the text is not a full UUID, an inline error under the form reads “Enter a full job UUID.” A valid but unknown or other-tenant ID opens the [Job not found screen](#8-not-found-empty-and-error-states). |

### 4.3 Jobs table

Rows are ordered newest first. On narrower screens some columns hide to save space: Priority hides
below `lg`, Created hides below `md`, and Next run hides below `xl`.

| Column | What it shows |
| --- | --- |
| **Job** | First 8 characters of the job UUID as a link to the [Job detail page](#6-job-detail-page), followed by a **Copy job ID** icon button (copies the full UUID, shows a check icon, tooltip “Copied”, and a toast). |
| **Type** | Icon plus full label: **Email notification**, **Report generation**, or **File processing**. |
| **Status** | Color-coded [status badge](#a-job-statuses) with icon; Running uses a spinning loader. |
| **Attempts** | `attemptCount / maxAttempts`, right-aligned and tabular. For example `3/3` for a dead job that used all three attempts. |
| **Priority** | The job's configured priority (0–1000). Lower numbers are claimed first in database-polling mode; messaging mode delivers in FIFO order. Concurrent worker lanes can still finish out of order. See [Priority and ordering](CONFIGURATION.md#priority-and-ordering). |
| **Created** | Relative time since submission; hover for the exact local and UTC time. |
| **Next run** | For **Pending** and **Retry wait**: relative time until `nextExecutionAt` (the time the job becomes eligible), or “ago” if it is already due. For every other status, including **Running** and terminal jobs (**Completed**, **Dead**, **Cancelled**): `—`. |
| **Actions** (`…`) | Opens the per-row actions menu described below. |

#### Row actions menu

Click the `…` button at the right end of any row. The menu always contains **View detail** and **Copy
ID**, and adds state-appropriate actions:

| Menu item | When it appears | What it does |
| --- | --- | --- |
| **View detail** | Always | Navigates to the job detail page, carrying the current filtered/paginated Jobs path as the return path. Clicking the short ID does the same. |
| **Copy ID** | Always | Copies the full job UUID to the clipboard and shows a success toast. |
| **Cancel job** | For Pending, Retry wait, and Running jobs, except Running jobs whose cancellation has already been requested (`cancelRequestedAt` is set). | Opens the [Cancel dialog](#66-cancelling-a-job). Destructive styling; it is separated from the items above by a divider. |
| **Retry job** | Only for Dead jobs | Opens the [Retry dialog](#67-retrying-a-dead-job). |

A Running job with a cancellation request pending, and every Completed or Cancelled job, shows only
**View detail** and **Copy ID**.

![Row actions menu open on a Dead job](images/jobs-row-actions.png)

*Figure 9 — Row actions for a Dead job: View detail, Copy ID, and Retry job. A Pending, Running, or
Retry wait row would show Cancel job instead of Retry job.*

### 4.4 Pagination bar

The footer of the Jobs card controls paging and page size.

| Element | Meaning / behavior |
| --- | --- |
| **Showing X–Y of Z** | The visible range and total matching jobs. |
| Rows-per-page dropdown | Options: **10 / page**, **20 / page** (default), **50 / page**, **100 / page**. Changing it sets `size` in the URL and returns to the first page. |
| **Previous** | Goes to the previous page. Dimmed and disabled on page 1. |
| **`N / M`** | Current page number out of total pages. |
| **Next** | Goes to the next page. Dimmed and disabled on the last page. |

The URL uses zero-based page indexes (`page=0` is the first page). If a refresh or filter change
leaves the current page beyond the last page, the page automatically moves back to the last valid
page.

#### Returning from job detail

Opening a job from the Jobs table ID link, the row menu **View detail**, or **Open job by ID** stores
the current `/jobs` path—including status, type, page, and page size—as router location state. The
**Back to jobs** button and the **Jobs** breadcrumb link on the job detail page return to that exact
filtered and paginated view. The path is validated and must start with `/jobs` or `/jobs?`. Opening a
job directly, reloading, or arriving from Overview returns to plain `/jobs`.

### 4.5 Empty states

The Jobs card distinguishes two situations:

- **This tenant has no jobs at all** — when no filters are active and the result is empty, the card
  shows an inbox icon, “No jobs for this tenant”, and a **Submit job** button that opens the
  [Submit a job dialog](#5-submit-a-job-dialog). There is no extra description.

  ![Empty Jobs page for a tenant with no jobs](images/jobs-empty.png)

  *Figure 10 — Tenant-level empty state. Notice the zero counts in every status tab and the Submit
  job button in the middle of the card.*

- **Filters match nothing** — when a status, type, or page filter is active and returns no jobs, the
  card shows a search icon, “No jobs match these filters”, and a **Clear filters** button. There is
  no extra description. **Clear filters** removes all URL query parameters (status, type, page, and
  size), returning to the default All / All types / 20 per page / page 1 view.

  ![Jobs page showing the no-matching-jobs empty state](images/jobs-no-match.png)

  *Figure 11 — Filter-level empty state for Cancelled + Report generation, which match no jobs in
  the demo data.*

### 4.6 Loading and error behavior on Jobs

- On first load the table body shows skeleton rows.
- If the initial jobs request fails, the card shows an error panel titled **Jobs unavailable** with a
  **Retry** button.
- If a later poll fails while jobs are already displayed, an alert titled **Showing the last
  successful page** appears above the table, which remains usable.
- Status-tab counts come from the dashboard summary. They disappear rather than blocking the list if
  that summary is not available.

---

## 5. Submit a job dialog

Open the dialog with any **Submit job** button: the top bar (icon-only on very small screens), the
sidebar, or the tenant-empty state on the Jobs page. The dialog is modal, can be closed with
**Cancel**, the **X** button, or Escape, and resets its form each time it is reopened. While the
dialog stays open, each job type keeps its own payload draft.

![Submit a job dialog over the Overview page](images/submit-job-dialog.png)

*Figure 12 — Submit a job dialog with the default Email notification type and starter payload.*

### 5.1 Dialog header and job type

- **Title:** “Submit a job”. There is no description or helper paragraph.
- **Job type** dropdown (populated from `GET /api/config`, defaulting to the first configured type,
  **Email notification**):
  - **Email notification** (`EMAIL_NOTIFICATION`)
  - **Report generation** (`REPORT_GENERATION`)
  - **File processing** (`FILE_PROCESSING`)

Each job type keeps a separate payload draft. Changing the job type switches the Payload editor to that
type's draft without overwriting drafts you already typed for other types. Each draft starts as that
type's server-provided template when the dialog opens. Job types and submission limits come from
`GET /api/config`. If no job types are available, the dialog shows **Deployment configuration
unavailable** and disables submission instead of guessing limits or templates.

### 5.2 Payload editor

| Element | What it does |
| --- | --- |
| **Payload** textarea | JSON editor in a monospace font. Must contain a JSON **object** (not an array, string, number, or null). The payload is stored as data and is never evaluated by the dashboard. |
| **Format JSON** button | Parses the current text and reformats it with 2-space indentation. If the text is not valid JSON, it leaves the text alone and shows a form error (“Payload must be valid JSON.” or a more specific parse message). |
| **Use template** button | Replaces only the current job type's draft in the editor with that type's starter object, leaving the other types' drafts untouched:<br>• Email: `recipient`, `subject`, `template`<br>• Report: `reportId`, `format`<br>• File: `fileId`, `operation` |
| Byte counter | Shows the compact JSON byte size against the allowed payload limit, e.g. `73 B / 64.0 KiB`. The size and counter turn destructive if the payload exceeds the limit. |
| Validation | If the text is empty, invalid JSON, not an object, or too large, the editor is marked invalid and **Submit job** is disabled. **Format JSON** reports JSON parse errors in the **Check the form** alert, and the byte counter turns destructive when the payload exceeds the server's `limits.maxPayloadBytes` from `GET /api/config` (64 KiB in the default configuration). |

### 5.3 Submission options

| Field | Default / limits | Details |
| --- | --- | --- |
| **Priority** | Type default (`100`); allowed `0`–`limits.priorityMax` (`1000`) | Whole number. Lower priority values are claimed first when database polling is used. In RabbitMQ messaging mode, priority is stored metadata and the single ready queue is FIFO. Invalid input shows “Priority must be between 0 and `<priorityMax>`.” |
| **Max attempts** | Blank; placeholder `Type default <N> · max <M>` (for example `Type default 8 · max 20`) | Optional. Leave blank to use the per-type `defaultMaxAttempts` from the server retry policy. If provided, must be a whole number from 1 to `limits.maxAttempts` (20 in the default configuration). Invalid input shows “Max attempts must be between 1 and `<maxAttempts>`.” |
| **Scheduled at** | Current local date and time when the dialog opens, in `datetime-local` format | Interpreted in your local timezone and sent to the API as UTC. A time in the past makes the job immediately eligible. |
| **Idempotency key** | Blank; maximum 128 characters | Optional. Reusing the same key with an identical request (type, canonical payload, priority, attempts, schedule, and schema version) returns the original job instead of creating a duplicate. Reusing a key with a different payload causes a conflict. |
| Generate key button (dice icon) | — | Icon-only button with accessible label “Generate idempotency key” that fills the field with a random UUID. Hover tooltip: “Generate random key”. |

### 5.4 Buttons, validation errors, and success

| Element | Behavior |
| --- | --- |
| **Cancel** / **X** | Closes the dialog without submitting. |
| **Submit job** (plus icon) | Sends `POST /api/jobs` with the `X-Tenant-Id` header and optional `Idempotency-Key`. Shows a spinner and is disabled while in flight. The button is also disabled while the payload is invalid or oversized. |
| **Check the form** alert | Red alert at the bottom of the form for client-side validation failures (payload, priority, max attempts, invalid scheduled time, or a malformed-JSON error from Format JSON). |
| API error alert | Uses a specific title and message when the server rejects the request:<br>• 409 — **Idempotency conflict**: key already used with a different payload.<br>• 429 — **Admission limit exceeded**: tenant pending queue is full; includes “Retry after Ns” when the server sends `Retry-After`.<br>• 503 — **Service unavailable**: job store temporarily unavailable; includes `Retry-After` when present.<br>• Other responses — **Submission failed**, with the server detail and any field errors listed as `field: message`. |
| Success toast | The dialog closes and a toast appears. For a new job: **Job accepted** with “Job `<first 8>` is queued.” For an idempotent replay: **Existing job returned** with “The idempotency key matched an earlier submission.” Both include a **View job** action that opens the job detail page. |

---

## 6. Job detail page

Open a job from the Jobs table ID link, the Overview Recent jobs link, the row **View detail** action,
or directly at `/jobs/<uuid>`. This page shows the job's state, lifecycle timing, error, payload,
attempt history, and append-only event history, and provides cancel and retry actions.

![Job detail page for a dead file processing job](images/job-detail.png)

*Figure 13 — Dead job detail. The header summarizes status, live stream state, and type; the
red Last error alert precedes the Lifecycle card; tabs below show Payload, Attempts, and Events.*

### 6.1 Header actions and badges

Above the title is a **← Back to jobs** button; the **Jobs** breadcrumb link does the same. If you
arrived from the Jobs list (including a filtered or paginated view, or **Open job by ID**), both return
to that exact Jobs path; otherwise they return to `/jobs`. The page title is
`Job <first 8 characters of ID>`.

Under the title, these badges and labels appear left to right:

| Element | Meaning |
| --- | --- |
| **Status badge** | The current job status with its icon and accent color (see [Status reference](#a-job-statuses)). |
| **Stream indicator** | Shows the live-update connection state: **Connecting**, **Live**, **Reconnecting**, or **Polling**. Hovering gives a one-line explanation. If auto-refresh is off, the indicator is hidden. See [Live updates and polling fallback](#65-live-updates-and-polling-fallback). |
| **Type label** | Icon and full type name, e.g. **Email notification**. |

The header actions on the right adapt to the job state:

| Action | When it is shown | What it does |
| --- | --- | --- |
| **Copy job ID** (icon button) | Always | Copies the full UUID (not just the short title ID); shows a check icon and toast. |
| **Refresh** (icon button) | Always | Re-fetches the job, attempts, and events. Spins while refreshing. |
| **Cancel job** (red button) | Pending or Retry wait | Opens the non-running [Cancel dialog](#66-cancelling-a-job). |
| **Request cancellation** (outline button) | Running and no cancellation request yet (`cancelRequestedAt` not set) | Opens the cooperative [Request cancellation dialog](#66-cancelling-a-job). Hidden once a cancellation request is recorded. |
| **Retry job** (dark button) | Dead | Opens the [Retry dialog](#67-retrying-a-dead-job). |
| No cancel/retry button | Completed, Cancelled, or Running after a cancellation request | Terminal states cannot be cancelled or retried, and the request button is hidden once cancellation is already requested. |

Two additional screenshots show how the page looks for other states:

![Retry wait job detail with last error and next execution time](images/job-detail-retry-wait.png)

*Figure 14 — A Retry wait job. It shows the Last error from the previous failed attempt, a future
Next execution time, attempts `1 / 3`, and a red Cancel job button. The Payload tab is selected by
default.*

![Running job detail with a cancellation requested alert](images/job-detail-running.png)

*Figure 15 — A Running job after cancellation was requested. The **Cancellation requested** alert
appears above Lifecycle, Cancel requested shows a relative timestamp, Completed shows `—`, and the
Request cancellation button is hidden because a request is already recorded.*

### 6.2 Alerts

Up to three alerts can appear between the header and the Lifecycle card:

| Alert | When it appears | Text / purpose |
| --- | --- | --- |
| **Cancellation requested** (neutral info alert) | Job is `RUNNING` and `cancelRequestedAt` is set. | “The worker will stop at its next heartbeat. The job may still complete first.” |
| **Last error** (red alert) | The job has a non-empty `lastError`. | Displays the stored error message in monospace, for example `SMTP delivery timed out after 30000 ms` or `Object storage returned 503 SlowDown`. It remains visible for Dead jobs and Retry wait jobs until a later attempt clears it. |
| **Showing the last successful snapshot** (red error state) | A background refresh failed while job data was already loaded. | Keeps the last loaded details visible and offers **Retry**. The error message explains what failed. |

### 6.3 Lifecycle card

The **Lifecycle** card has no description and displays a grid of 12 read-only fields. Relative
timestamps update as the page re-renders and show exact local/UTC values on hover; empty timestamps
show `—`.

| Field | What it represents |
| --- | --- |
| **Created** | When the job was accepted and committed. |
| **Started** | When the first attempt began (`startedAt`), or `—` if never claimed. |
| **Completed** | When the job reached a terminal state (Completed, Dead, or Cancelled), or `—` while active. |
| **Next execution** | For Pending and Retry wait: relative time until `nextExecutionAt` (when the job is next eligible to run). Shows `—` for every other status, including Running and terminal jobs. |
| **Attempts** | `attemptCount / maxAttempts`. A Dead job typically shows equal numbers, e.g. `3 / 3`; a retried job's max attempts has been extended. |
| **Priority** | Configured priority 0–1000. |
| **Payload schema** | Payload schema version, e.g. `v1`. |
| **Version** | Internal optimistic-concurrency row version. It increments as the job is updated; it is not the attempt count. |
| **Cancel requested** | When cancellation was requested, or `No`. |
| **Updated** | When the job row last changed. |
| **Job ID** | First 12 characters of the UUID in monospace, with an inline **Copy full job ID** icon button. |
| **Tenant** | Tenant that owns the job. |

### 6.4 Tabs: Payload, Attempts, and Events

Below Lifecycle is a tab strip with **Payload**, **Attempts `<count>`**, and **Events `<count>`**.
Counts come from the loaded attempt and event lists. **Payload** is selected by default.

#### Payload tab

The default tab shows a **Payload** card with:

- Subtitle `Schema v<version> · <size>` using the formatted compact byte size (for example
  `129 B`).
- A **Copy payload** icon button in the card's top-right corner. It copies the pretty-printed JSON
  shown in the panel and shows the usual check icon and toast.
- The payload rendered as readable, pretty-printed JSON in a scrollable monospace block. It is inert
  text: payloads are stored as JSON and never evaluated by the dashboard.

There is no footer note or priority/FIFO explanation in the card.

#### Attempts tab

Select **Attempts** to see the execution history. Each claim creates one attempt row.

![Attempts tab showing a failed attempt for a dead job](images/job-detail-attempts.png)

*Figure 16 — Attempts tab for the dead job (`maxAttempts: 1`), showing the failed attempt recorded
by the worker.*

| Column | What it shows |
| --- | --- |
| **#** | Attempt number, 1-based and right-aligned. |
| **Outcome** | Outcome badge with icon. If the attempt is still running (`outcome` is null), shows a spinner with **Running**. Otherwise one of the [attempt outcomes](#b-attempt-outcomes): **Succeeded**, **Failed**, **Abandoned**, **Stale**, or **Cancelled**. |
| **Worker** | Worker ID in monospace (hidden below `md`). |
| **Started** | Relative start time; hover for exact local/UTC time. |
| **Duration** | Duration in milliseconds, or `—` for an attempt still in progress. |
| **Error** | Error type in monospace plus error message (truncated to two lines with the full message in the hover tooltip), or `—` if there is no error. Hidden below `lg`. |

If no attempt has been claimed yet, the tab shows an inbox icon and “No attempts yet” (no additional
description). If loading fails, an inline **Attempts unavailable** error with **Retry** is shown.

#### Events tab

Select **Events** to see the append-only lifecycle timeline, newest first.

![Events tab showing lifecycle timeline](images/job-detail-events.png)

*Figure 17 — Events tab showing the append-only lifecycle timeline (`Submitted`, `Claimed by worker`,
`Moved to dead`) with state transition badges and expandable Metadata toggles.*

Each timeline entry contains:

- A colored icon and a human-readable event label (table in [Lifecycle events](#c-lifecycle-events)).
- The event time in local format. Hovering the timestamp shows the UTC time via the browser title.
- State transition badges in the form `previous state → new state` when states are present. For
  example `Running → Dead`, `Pending → Running`, or `Retry wait → Pending`. Initial submission shows
  just `Pending`.
- A **Metadata** expand/collapse button with a chevron, shown only when the event has metadata.
  Expanding reveals the metadata as pretty-printed JSON, including fields such as `workerId`,
  `attemptId`, `errorType`, `errorMessage`, `attemptOutcome`, `claimGeneration`, and
  `executionDurationMs` where relevant.

If there are no events, the tab shows an inbox icon and “No lifecycle events” (no additional
description). If loading fails, an **Events unavailable** error with **Retry** appears.

> **Retention:** events for terminal jobs can be deleted after the retention window (30 days by
> default). Active jobs keep their full timeline, and jobs and attempts are never deleted.

### 6.5 Live updates and polling fallback

The job detail page keeps active jobs current in two layers:

1. **Live updates (SSE)** — when auto-refresh is on, the page opens
   `GET /api/jobs/{id}/stream?tenantId=<tenant>` (the tenant travels as a validated query parameter
   because browser `EventSource` cannot send `X-Tenant-Id`). The stream is an invalidation hint, not a
   data feed: after the initial `ready` event, on every reconnect, and after bursts of `job-change`
   events (debounced by 250 ms), the page re-fetches the job, attempts, and events. The server sends a
   keepalive and closes after 30 minutes; the browser reconnects automatically and the page
   re-fetches again.
2. **Polling fallback** — while the stream is not live and the job is still active, the job polls
   every 3 seconds and attempts/events poll every 5 seconds. This covers the connecting period, a
   dropped connection, or an unavailable stream. All polling pauses while the tab is hidden.

The **stream indicator** next to the status badge tells you which layer is active:

| Indicator | Dot | Meaning | Page behavior |
| --- | --- | --- | --- |
| **Connecting** | Pulsing gray | Opening the stream; polling is active until it opens. | Polling fallback runs. |
| **Live** | Green | Stream connected. | Scheduled polling is paused; stream events trigger refetch. |
| **Reconnecting** | Pulsing amber | Stream interrupted; browser is reconnecting. | Polling fallback runs. |
| **Polling** | Amber | Stream closed/unavailable. | Polling fallback runs. |

When **Auto-refresh** is off, the stream is not opened and the indicator is hidden; manual **Refresh**
still works. Overview, Jobs lists, and summary counts are fetched with ordinary requests (and polled
only while auto-refresh is on); they are not streamed.

### 6.6 Cancelling a job

Cancellation is opened from the header button or the Jobs row actions menu. The confirm button is
always labeled **Cancel job**, and **Keep as is** closes the dialog without changing anything. While
the action is running, both buttons are disabled and the confirm button shows a spinner. If the API
rejects the request, a red **Action failed** alert appears inside the dialog with the error message.
Once a Running job has a cancellation request recorded, both the header **Request cancellation** button
and the row **Cancel job** action are hidden.

There are two versions of the confirmation, depending on state:

**Pending or Retry wait (or row menu on a non-running job)**

![Cancel confirmation dialog for a pending job](images/job-cancel-dialog.png)

*Figure 18 — Cancel dialog for a Pending job: the job will not be executed and the action cannot be
undone.*

- Title: **Cancel this job?**
- Description: “Job `<full UUID>` will not be executed. This cannot be undone.”
- On success: toast **Job cancelled** — “The job will not be executed.” The state moves to
  `CANCELLED`.

**Running**

![Cancel confirmation dialog for a running job](images/job-request-cancel-dialog.png)

*Figure 19 — Request cancellation dialog for a Running job. Cancellation is cooperative, not
instantaneous.*

- Title: **Cancel this job?**
- Description: “Job `<full UUID>` is running. The worker will stop at its next heartbeat; the job may
  still complete first.”
- On success: toast **Cancellation requested** — “The worker will stop at its next heartbeat.” The
  job remains `RUNNING` with `cancelRequestedAt` set; the page shows the **Cancellation requested**
  alert and hides the cancel actions. The job then finishes as `COMPLETED` or `CANCELLED` depending on
  whether the handler completes before noticing the request.

### 6.7 Retrying a Dead job

A **Retry job** button (or Jobs row action) is available only when the job is `DEAD`.

![Retry confirmation dialog for a dead job](images/job-retry-dialog.png)

*Figure 20 — Retry dialog for a Dead job.*

- Title: **Retry this job?**
- Description: “Job `<full UUID>` will return to PENDING with an extended attempt budget. History is
  preserved.”
- **Keep as is** closes the dialog. **Retry job** submits the retry; while in flight both buttons are
  disabled and a spinner shows. Errors appear inline in an **Action failed** alert.
- On success: toast **Job scheduled for another attempt** — “The attempt budget was extended and
  history is preserved.” The job returns to `PENDING`, and existing attempts and events stay in the
  tabs.

### 6.8 Loading, errors, and missing jobs

- While loading, the page shows skeleton placeholders for the header and cards.
- If the job cannot be loaded, an error state titled **Job unavailable** appears with **Retry** (unless
  the server returned 404, which uses the screen below).
- If the job exists but a background refresh fails, the last successful data stays visible under a
  **Showing the last successful snapshot** alert.
- If the job ID is unknown or belongs to a different tenant, the page shows a search icon,
  **Job not found for this tenant**, “It may belong to another tenant, or the ID is incorrect.”, and a
  **Back to jobs** button.

![Job not found screen for a job belonging to another tenant](images/job-not-found.png)

*Figure 21 — Job not found screen shown when opening a job that exists only for another tenant.*

---

## 7. Settings page

Settings holds browser-local operator preferences, a connection check, links to external tools, and
the reset action. Open it from the sidebar **Settings** item or `/settings`. Changes to tenant,
auto-refresh, refresh interval, and theme are saved immediately; there is no global Save button for
the page.

![Settings page with two columns of cards](images/settings.png)

*Figure 22 — Settings page. Cards are Tenant and Refresh (top), Appearance and Connection (middle),
Developer links and Reset (bottom).*

### 7.1 Tenant card

| Element | Meaning / behavior |
| --- | --- |
| **Active tenant** select | Choose from the tenants enabled by this deployment's configuration (`GET /api/config`). Changing the selection switches the active tenant immediately, stays on Settings, clears any previous connection test result, and shows a toast “Tenant switched to `<tenant>`”. |
| **Recent tenants** | One-click buttons for recent tenants that remain in the configured allowlist (up to five). The current tenant is highlighted. Clicking another tenant switches immediately. Hidden if the filtered recent list is empty. |

### 7.2 Refresh card

| Element | Meaning / behavior |
| --- | --- |
| **Auto-refresh** switch | Turns polling and the job-detail live stream on or off. When off, all periodic polling stops, including system status checks. |
| **Refresh interval** dropdown | Polling cadence: **3 seconds**, **5 seconds** (default), **10 seconds**, or **30 seconds**. |

Polling pauses while the browser tab is hidden and catches up when it becomes visible again. The
interval drives Overview summary/recent jobs, the Jobs list, and job detail data. Activity refreshes
no more often than every 15 seconds, and system status checks every 10 seconds, independent of the
selected interval. While the live stream is not connected and a job is active, job detail polls the
job every 3 seconds and attempts/events every 5 seconds. All of these fixed cadences apply only while
auto-refresh is on.

### 7.3 Appearance card

Three radio options share the same preference as the top-bar theme menu:

- **Light** (sun icon)
- **Dark** (moon icon)
- **System** (laptop icon) — follows the operating system setting.

The choice applies immediately, is stored in local storage, and does not reset when you reset the
tenant/refresh settings. The card has no descriptive note.

### 7.4 Connection card

| Element | Meaning / behavior |
| --- | --- |
| **Test connection** button | Sends a dashboard summary read with the current tenant. While running it shows a spinner and is disabled; the button displays the dashboard origin next to it. Starting a new test clears the previous result, and changing the tenant clears it as well. |
| Success alert | Green-tinted **Connection healthy** alert: “Connected in `<N>` ms · `<N>` pending jobs.” |
| Failure alert | Red **Connection failed** alert with a human-readable description of the failed request. |

The screenshot at the top of this section shows a successful test with the compact connection message.

### 7.5 Developer links card

Three external-link buttons open system-wide tools in a new tab. They are **not** tenant-scoped views:

| Link | Destination |
| --- | --- |
| **Swagger UI** | `/swagger-ui.html` on the dashboard/API origin (when enabled) |
| **Prometheus metrics** | `/actuator/prometheus` |
| **RabbitMQ management** | `http(s)://<current-host>:15672` |

The same three links, with icons, also appear in the [System card](#36-system-card) on the Overview
page.

### 7.6 Reset card and dialog

The **Reset** card has no description and contains only the red **Reset settings** button, which opens
a confirmation dialog.

![Reset all dashboard settings confirmation dialog](images/settings-reset-dialog.png)

*Figure 23 — Reset confirmation dialog. Theme is explicitly excluded from the reset.*

| Dialog element | What it does |
| --- | --- |
| Title and description | “Reset all dashboard settings?” — “Tenant returns to `<defaultTenant>`, recent tenants are cleared, and refresh settings return to defaults. Theme is unchanged.” (`demo` in the default configuration). |
| **Keep settings** | Closes the dialog without changing anything. |
| **Reset** | Restores defaults: tenant `config.defaultTenant` (`demo`), empty recent-tenant list, auto-refresh on, refresh interval 5 seconds. Clears any connection result. The theme is untouched. Shows a toast “Settings reset”. Does not affect jobs, API data, or server configuration. |

---

## 8. Not-found, empty, and error states

Most empty and error states appear inline where they occur and are documented with their pages
([Overview errors](#37-refresh-and-failure-behavior-on-overview),
[Jobs empty states](#45-empty-states), [Job not found](#68-loading-errors-and-missing-jobs)). The
console also has a catch-all page for unknown frontend routes.

![Page not found screen for an unknown dashboard URL](images/page-not-found.png)

*Figure 24 — Catch-all “Page not found” screen for an unknown URL such as `/operations/unknown`.*

| State | Where it appears | What it shows |
| --- | --- | --- |
| **Deployment configuration unavailable** | Whole console at startup when `GET /api/config` fails or no tenants are allowed | Centered card. A failed read shows **Deployment configuration unavailable** with a **Retry** button; an empty allowlist shows **No tenants configured** with a configuration hint. |
| **Page not found** | Any route other than `/`, `/jobs`, `/jobs/:id`, and `/settings` | Compass icon, “Page not found”, “The page you requested does not exist.”, and a **Back to overview** button that navigates to `/`. |
| **No jobs for this tenant** | Jobs page with no filters and zero jobs | Inbox icon, title, and **Submit job** button (no description). |
| **No jobs match these filters** | Jobs page with filters that return zero jobs | Search icon, title, and **Clear filters** button (no description). |
| **No jobs yet** | Overview Recent jobs card when a tenant has no jobs | Inbox icon and title (no description). |
| **No activity in this window** | Overview Activity card when the selected range has no events | Inbox icon and title (no description). |
| **No attempts yet** | Job detail Attempts tab before any claim | Inbox icon and title (no description). |
| **No lifecycle events** | Job detail Events tab when the list is empty | Inbox icon and title (no description). |
| **Error alert with Retry** | Any data card or page whose initial load fails | Red alert naming what is unavailable, the error message, and a **Retry** button. |
| **Stale snapshot alert** | Any loaded page whose later refresh fails | Red alert titled “Showing the last successful snapshot/page” above the still-usable last data with **Retry**. |
| **Action failed** | Inside Cancel or Retry dialog when the API rejects the action | Red alert in the dialog; the dialog stays open so you can retry or cancel. |

---

## 9. Reference

### A. Job statuses

The six statuses appear as badges in tables, cards, headers, and event transitions.

| Status | Badge label / icon | Meaning | Terminal? | Cancel from UI? | Retry from UI? |
| --- | --- | --- | --- | --- | --- |
| `PENDING` | **Pending** — outline clock | Waiting to be claimed; eligible at `nextExecutionAt`. | No | Yes (immediate) | No |
| `RUNNING` | **Running** — spinning loader | Claimed by a worker and executing under a lease. | No | Yes (cooperative request; hidden once requested) | No |
| `RETRY_WAIT` | **Retry wait** — amber rotate icon | Waiting for a retry backoff delay to elapse; then promoted back to `PENDING`. | No | Yes (immediate) | No |
| `COMPLETED` | **Completed** — emerald check | Finished successfully. | Yes | No | No |
| `DEAD` | **Dead** — red x | Permanent failure or attempt budget exhausted. | Yes | No | Yes (returns to `PENDING` with extended budget) |
| `CANCELLED` | **Cancelled** — gray ban | Cancelled before completion. | Yes | No | No |

### B. Attempt outcomes

| Outcome | Badge label | Meaning |
| --- | --- | --- |
| `SUCCEEDED` | **Succeeded** (emerald check) | Handler completed successfully. |
| `FAILED` | **Failed** (red x) | Handler threw an error classified as failed/retryable. |
| `ABANDONED` | **Abandoned** (gray ban) | Worker lost its lease or stopped without a normal result. |
| `STALE` | **Stale** (amber history icon) | A late result from an old worker/claim generation was rejected by fencing. |
| `CANCELLED` | **Cancelled** (gray ban) | Attempt stopped because of a cancellation request. |
| `null` (in progress) | **Running** (spinner) | The attempt has started but has no outcome yet. |

### C. Lifecycle events

Timeline labels and their icons on the Events tab:

| Event type | Timeline label | Notes |
| --- | --- | --- |
| `SUBMITTED` | Submitted | Job accepted and committed. |
| `CLAIMED` | Claimed by worker | A worker claimed the job; an attempt starts. |
| `CLAIM_RELEASED` | Claim released | A claim was released without a recorded outcome. |
| `COMPLETED` | Completed | Job reached `COMPLETED`. |
| `RETRY_SCHEDULED` | Retry scheduled | Job moved to `RETRY_WAIT` after a failed attempt. |
| `RETRY_PROMOTED` | Retry promoted | Backoff elapsed; job returned to `PENDING`. |
| `DEAD` | Moved to dead | Job reached `DEAD`. |
| `CANCELLED` | Cancelled | Job reached `CANCELLED`. |
| `CANCEL_REQUESTED` | Cancellation requested | Cooperative cancellation requested for a running job. |
| `MANUAL_RETRY` | Manual retry | A dead job was returned to `PENDING` from the dashboard/API. |
| `LEASE_EXPIRED` | Lease expired | Worker lease timed out; recovery reclaimed or rescheduled the work. |
| `STALE_RESULT_REJECTED` | Stale result rejected | A late, fenced-out completion was rejected. |

Unknown event types fall back to the type in lowercase with underscores replaced by spaces and a
generic history icon.

### D. Job types

| API type | Full label | Short label (Recent jobs) | Starter template keys (initial draft and **Use template**) |
| --- | --- | --- | --- |
| `EMAIL_NOTIFICATION` | Email notification | Email | `recipient`, `subject`, `template` |
| `REPORT_GENERATION` | Report generation | Report | `reportId`, `format` |
| `FILE_PROCESSING` | File processing | File | `fileId`, `operation` |

### E. UI actions and API endpoints

Tenant-scoped requests include `X-Tenant-Id: <current tenant>`. `GET /api/config` and
`GET /api/system/status` are deployment-wide and do not use a tenant header. Dashboard reads are
read-only.

| UI action | HTTP request |
| --- | --- |
| Startup deployment configuration (tenants, limits, job types & templates) | `GET /api/config` (unauthenticated, fetched once before rendering the shell) |
| Overview status cards, Jobs counts, Connection test | `GET /api/dashboard/summary` |
| Overview Activity chart (6h / 24h / 7d) | `GET /api/dashboard/activity?hours=6\|24\|168` |
| Overview Recent jobs | `GET /api/jobs?page=0&size=8` |
| Jobs list and filters | `GET /api/jobs?status=&type=&page=&size=` |
| Overview System card (API, DB, worker, broker, outbox) | `GET /api/system/status` (unauthenticated, polled every 10s while auto-refresh is on) |
| Job detail, Refresh | `GET /api/jobs/{id}` |
| Attempts tab / refresh | `GET /api/jobs/{id}/attempts` |
| Events tab / refresh | `GET /api/jobs/{id}/events` |
| Live stream (EventSource) | `GET /api/jobs/{id}/stream?tenantId={tenant}` |
| Submit job | `POST /api/jobs` (optional `Idempotency-Key` header) |
| Cancel pending/retry-wait job, or request running cancellation | `POST /api/jobs/{id}/cancel` |
| Retry dead job | `POST /api/jobs/{id}/retry` |
| Status/type filters, page, page size | Update the URL, then `GET /api/jobs` with the active query parameters. |
| Copy actions, theme toggle, preference changes | No API request; clipboard or browser local storage only. |

Cancellation and retry return `409 Conflict` if the job state does not allow the action. A `404`
response for a job is shown as the tenant-scoped Job not found screen.

### F. Defaults and persistence

| Setting | Default | Stored in | Notes |
| --- | --- | --- | --- |
| Tenant | Server `defaultTenant` (`demo`) | `retrybox-settings` (localStorage) | Up to 5 recent tenants are remembered and filtered to the configured allowlist; disallowed or invalid stored values are replaced with `defaultTenant`. |
| Auto-refresh | On | `retrybox-settings` | When off, all polling (including system status checks) and the job-detail stream stop; manual refresh still works. |
| Refresh interval | 5 seconds | `retrybox-settings` | Options: 3, 5, 10, 30 seconds. While auto-refresh is on: Activity ≥ 15s, system status 10s, active job-detail fallback job 3s and attempts/events 5s. |
| Theme | System | `retrybox-theme` (localStorage) | Light, Dark, or System. Not changed by Reset settings. |
| Jobs page filters and pagination | All / All types / page 1 (index 0) / 20 per page | URL query string | Reload, back/forward, and bookmarking preserve the view. Opening a job detail and using Back to jobs or the Jobs breadcrumb returns to the same filtered and paginated view. |
| Submit dialog payload drafts | Per-type starter templates | Component state | Each job type keeps its own draft while the dialog is open; closing and reopening resets all drafts. **Use template** replaces only the current type's draft. |
| Selected job-detail tab | Payload | Component state | Switching jobs or reloading returns to Payload. |
| Table column visibility | Responsive | Viewport width | Priority, Created, Next run, Worker, and Error columns hide at narrow breakpoints. |

### Priority and ordering

Every job has a priority from 0 to 1000. In database-polling mode
(`RETRYBOX_MESSAGING_ENABLED=false`), lower numbers are claimed first: claims order by priority, due
time, and creation time. With RabbitMQ messaging enabled, the single ready queue is FIFO, so priority
is recorded and displayed but does not reorder deliveries. In either mode, concurrent worker lanes can
finish jobs out of order. The dashboard records priority at submission and displays the value in the
Jobs table and Lifecycle card, without inline explanatory copy about ordering modes.

### Scope and safety notes

- **Internal-only, no authentication:** the console is meant for trusted internal networks. Do not
  expose it to untrusted users or the public internet.
- **Tenant header is a boundary, not authorization:** `X-Tenant-Id` separates tenant data in every
  tenant-scoped query and action, but anyone who can reach the dashboard can choose any tenant ID.
  The job stream uses a validated `tenantId` query parameter only because `EventSource` cannot send
  custom headers; the header still takes precedence when both are present.
- **No bulk job creation:** the dashboard's Submit dialog creates one job at a time. Use the API or a
  separate batch/import path for bulk work.
- **Inert payloads:** payload JSON is displayed as escaped text and never executed or evaluated in
  the browser.
- **What you cannot do here:** edit a submitted payload, change priority after submission, delete
  jobs, or cancel/retry a job from a state that does not allow it. Completed and Cancelled jobs have
  no cancel or retry action.
- **Delivery semantics:** RetryBox promises at-least-once execution. A job may run again after a
  worker crash, lease expiry, or duplicate notification, so handler design must be idempotent.
