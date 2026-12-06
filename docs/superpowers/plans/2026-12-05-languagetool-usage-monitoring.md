# LanguageTool usage monitoring Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** A LanguageTool section on the admin Monitoring overview showing requests and distinct active users per day, shown only when `serverConfig.languageToolEnabled`.

**Architecture:** Requests come from the existing `api_metric_bucket` rows for the two LanguageTool route templates. Active users come from `user_activity` under a new `ActivityType.LANGUAGETOOL`. A new `LanguageToolStatsRepository` merges both into a 30-day overview that the overview page renders like the Readers and Reviews sections.

**Tech Stack:** Kotlin, Ktor, SQLDelight (Postgres), Mustache, frappe charts, JUnit with `BaseTest` / `EndToEndTest`.

**Spec:** `docs/superpowers/specs/2026-12-05-languagetool-usage-monitoring-design.md`

## Global Constraints

- No new table or migration. `user_activity.activity_type` is free text.
- Section appears only when `ServerConfig.languageToolEnabled` is true.
- A user counts as active once a request passes the config check, before the rate limit.
- Requests include 429 and 502 responses; the section also shows the error count.
- UTC days, gapless 30-day series, zero-filled.
- Strings in all 8 files under `server/src/main/resources/i18n/` (`Messages_{en,de,es,fr,it,pt_BR,tr,uk}.properties`).
- No em dashes in code, comments or strings. Comments only for non-obvious things.
- Run server tests with `./gradlew server:test --tests '<class>'` from the repo root.

## Review Focus

- A rate-limited request (429) still counts the user as active (Task 1).
- LanguageTool disabled in config: no section, no extra repository work (Task 3).
- Enabled but zero usage: empty state, not a blank chart (Task 3).
- Requests from other `/api/services/...` routes, or any other route containing "languagetool", are not counted (Task 2).
- Same user on several hours of one day counts once for that day (Task 2).

---

### Task 1: Record LanguageTool activity

**Files:**
- Modify: `server/src/main/kotlin/com/darkrockstudios/apps/hammer/monitoring/UserActivityCollector.kt` (`ActivityType`)
- Modify: `server/src/main/kotlin/com/darkrockstudios/apps/hammer/services/ServicesRoutes.kt`
- Test: `server/src/test/kotlin/com/darkrockstudios/apps/hammer/e2e/LanguageToolProxyTest.kt`

**Interfaces:**
- Produces: `ActivityType.LANGUAGETOOL` with `dbValue = "LANGUAGETOOL"`. Update the `activity_type` comment in `UserActivity.sq` to list it.

- [ ] **Step 1: Write the failing tests** in `LanguageToolProxyTest`, using the existing helpers (`startUpstream`, `configure`, `account`, `auth`). Resolve the `UserActivityCollector` from the test app's Koin and call `drainToKeys()`:
  - `a check request records the user as active on languagetool`: after one successful `check`, drained keys contain an `ActivityKey` with that user id and `ActivityType.LANGUAGETOOL`.
  - `a rate limited check still records the user`: `requestsPerMinute = 1`, send two checks, second is 429; keys still contain the user.
  - `languages requests record activity too`.
  - `a disabled languagetool records nothing` is already covered by `LanguageToolDisabledTest` having no routes; do not add.
- [ ] **Step 2: Run** `./gradlew server:test --tests '*LanguageToolProxyTest'`. Expected: new tests FAIL (no LANGUAGETOOL type / no keys).
- [ ] **Step 3: Implement.** Add the enum entry. In `ServicesRoutes.kt`, extend `activeConfig` so that once `config.isConfigured` it records `ActivityType.LANGUAGETOOL` for `principal<ServerUserIdPrincipal>()!!.id` via `application.get<UserActivityCollector>()` (same lookup style as `ProjectsRoutes.kt:205`). `activeConfig` runs before `withinRateLimit` in both handlers, which gives the required ordering; add a one-line comment saying so.
- [ ] **Step 4: Run** the same command. Expected: PASS.
- [ ] **Step 5: Commit** `Record LanguageTool activity per user`.

### Task 2: LanguageToolStatsRepository

**Files:**
- Create: `server/src/main/kotlin/com/darkrockstudios/apps/hammer/monitoring/LanguageToolStatsRepository.kt`
- Modify: `server/src/main/kotlin/com/darkrockstudios/apps/hammer/dependencyinjection/mainModule.kt` (add `single<LanguageToolStatsRepository>()` beside `ReviewStatsRepository`)
- Test: `server/src/test/kotlin/com/darkrockstudios/apps/hammer/monitoring/LanguageToolStatsRepositoryTest.kt` (model on `UserActivityTest`: `BaseTest`, `SharedPostgresTestDatabase`, fixed `now = 2026-01-15T12:00:00Z`)

**Interfaces:**
- Consumes: `MetricsRepository.getHourBucketsSince(since)` and `getDayBucketsSince(since)` returning `Api_metric_bucket` (fields `route`, `bucket_start`, `request_count`, `error_count`); `UserActivityDao.getActivitySince(since)` returning rows with `user_id`, `activity_type`, `hour_bucket`; `WindowCounts(h24, d7, d30)`; `Instant.truncateToUtcDay()`.
- Produces:
  ```kotlin
  class LanguageToolStatsRepository(metricsRepository: MetricsRepository, userActivityDao: UserActivityDao) {
      suspend fun overview(now: Instant): LanguageToolStats
  }
  data class LanguageToolStats(val requests: WindowCounts, val errors: WindowCounts, val users: WindowCounts, val daily: List<LanguageToolDay>)
  data class LanguageToolDay(val day: Instant, val requests: Long, val users: Long)
  ```

- [ ] **Step 1: Write the failing tests** (insert rows with `ApiMetricDao.upsertBucket` and `UserActivityDao.recordActivity`; create accounts like `UserActivityTest.createAccount`):
  - `counts only the two languagetool routes`: buckets for `/api/services/{userId}/languagetool/v2/check` (10 requests, 2 errors) and `/api/services/{userId}/languagetool/v2/languages` (5), plus `/api/services/{userId}` (99) and `/api/project/{userId}/{projectId}/languagetool` (99, not under services). `requests.d30 == 15`, `errors.d30 == 2`.
  - `same user in several hours of one day counts once per day`: three hours on 2026-01-14 for one user, plus a second user in one of them. `daily` entry for that day has `users == 2`; `users.d30 == 2`.
  - `ignores other activity types`: SYNC and WEB rows for a user yield zero LanguageTool users.
  - `windows`: a bucket 2h old counts in `h24`; one 3 days old in `d7` not `h24`; one 20 days old in `d30` only. A DAY bucket starting at midnight six days ago counts in `d7`.
  - `daily is gapless and zero filled`: 31 entries, oldest `2025-12-16`, newest `2026-01-15`, days without data are `0`. Day request totals merge HOUR and DAY buckets onto their UTC day.
- [ ] **Step 2: Run** `./gradlew server:test --tests '*LanguageToolStatsRepositoryTest'`. Expected: compile failure / FAIL.
- [ ] **Step 3: Implement `overview`.** A route counts when it starts with `/$API_ROUTE_PREFIX/$SERVICES_ROUTE/` and contains `/${HammerService.LANGUAGETOOL}/`. Fetch buckets since `(now - 30.days).truncateToUtcDay()`. Request windows: `h24` uses `bucket_start >= now - 24.hours`; `d7` and `d30` use the cutoff truncated to the UTC day, so DAY buckets are not dropped at the boundary (comment this). User windows use exact cutoffs on `hour_bucket`, as `UserActivityRepository.activeUsersOverview` does. Daily series from `(now - 30.days).truncateToUtcDay()` to `now.truncateToUtcDay()`.
- [ ] **Step 4: Run** the same command. Expected: PASS.
- [ ] **Step 5: Commit** `Add LanguageTool usage stats repository`.

### Task 3: Overview section

**Files:**
- Modify: `server/src/main/kotlin/com/darkrockstudios/apps/hammer/frontend/MonitoringPage.kt` (handler params, model function, chart payload)
- Modify: `server/src/main/kotlin/com/darkrockstudios/apps/hammer/frontend/admin/AdminPage.kt` (pass the repository only when `serverConfig.languageToolEnabled`, else `null`) and its caller in `Frontend.kt` (resolve the repository from Koin)
- Modify: `server/src/main/resources/templates/admin-monitoring.mustache`
- Modify: all 8 `i18n/Messages_*.properties`
- Test: `server/src/test/kotlin/com/darkrockstudios/apps/hammer/monitoring/LanguageToolStatsModelTest.kt` (model on `ReviewStatsModelTest`); fix any call sites of `adminMonitoringPages` in existing tests (`MonitoringPageAlertsTest`)

**Interfaces:**
- Consumes: `LanguageToolStatsRepository.overview(now)`.
- Produces: `adminMonitoringPages(..., languageToolStatsRepository: LanguageToolStatsRepository?, ...)`; `internal fun languageToolStatsModel(stats: LanguageToolStats): Map<String, Any>` with keys `hasLanguageToolUsage` (any window nonzero), `ltRequests24h|7d|30d`, `ltUsers24h|7d|30d`, `ltErrors30d` (formatted with `formatCount`), `languageToolChartJson` (payload `labels`, `requests`, `users`). The handler adds `languageToolEnabled = true` plus these keys only when the repository is non-null.

- [ ] **Step 1: Write the failing tests** in `LanguageToolStatsModelTest`:
  - `model formats counts and flags usage`: stats with requests `1234/5000/9000` and users `3/10/20` give `ltRequests24h == "1,234"` and `hasLanguageToolUsage == true`.
  - `all zero stats mean no usage`: `hasLanguageToolUsage == false`.
  - `chart json carries labels requests and users per day`: parse `languageToolChartJson`, labels like `Jan 15`, lists equal in length to `daily`.
  - An e2e check using the admin overview page (pattern: `AdminServerSettingsTest` or another admin page test) with `languageToolEnabled = true` asserts the page contains the section title; with the default config (disabled) asserts it does not contain it.
- [ ] **Step 2: Run** `./gradlew server:test --tests '*LanguageToolStatsModelTest'` and the page test. Expected: FAIL.
- [ ] **Step 3: Implement** the model function and `LanguageToolChartPayload` (private `@Serializable`, beside `ReadersChartPayload`); wire the handler and `AdminPage`. In the template add a `{{#languageToolEnabled}}` section after the Readers section, copying the Readers markup: three `mon-au-card` windows each with two `mon-au-stat` entries (requests, users), an error note using `ltErrors30d`, a trend title and `<div class="mon-chart" id="mon-languagetool-chart">`, and the `{{^hasLanguageToolUsage}}` empty state. Add a chart script beside the readers script with two datasets (requests `#d97706`, users `#2563eb`).
- [ ] **Step 4: Add strings** with keys `admin_mon_languagetool_title`, `_subtitle`, `_requests`, `_users`, `_errors`, `_trend`, to all 8 locale files. English first; translate the others in the style of the neighbouring `admin_mon_readers_*` entries. The subtitle notes that request counts need API metrics tracking.
- [ ] **Step 5: Run** `./gradlew server:test`. Expected: PASS, including the whole existing monitoring suite.
- [ ] **Step 6: Commit** `Show LanguageTool usage on the monitoring overview`.
