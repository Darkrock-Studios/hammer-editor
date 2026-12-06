# LanguageTool usage monitoring

## Intent
The admin Monitoring overview shows how much the server's LanguageTool proxy is used:
requests and distinct active users per day. It appears only when `languageToolEnabled` is on.

## Goals
- Daily requests and daily active users over 30 days, plus 24h / 7d / 30d totals.
- Same look and structure as the Reviews and Readers sections.

## Non-goals
- No per-user breakdown, no latency view (Performance already has it per route).
- No new request counter or table.

## Approaches
1. **Reuse existing data (chosen).** Requests come from `api_metric_bucket`, filtered to the two
   LanguageTool route templates. Active users come from `user_activity` with a new
   `ActivityType.LANGUAGETOOL`. No migration (`activity_type` is free text).
2. Dedicated LanguageTool request counter and table. Duplicates the API metrics and needs a
   migration; rejected.

## Decisions
- A user is recorded as active once the request passes the config check, before the rate limit,
  so a rate-limited user still counts.
- Requests include 429 and 502 responses; the section also shows the error count.
- Request counts need "track API metrics" on. With it off the requests figure stays zero.
- Gapless 30-day series, UTC days, zero-filled.

## Left to the builder
Exact CSS/markup reuse from the Readers section, locale strings for all 8 locale files, test layout.
