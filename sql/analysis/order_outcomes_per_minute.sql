-- Orders per minute: volume, error rate and the dominant failure reason.
-- Window: SET tracemind.window_minutes = N (default 60).
WITH params AS (
    SELECT coalesce(nullif(current_setting('tracemind.window_minutes', true), ''), '60')::int AS minutes
), windowed AS (
    SELECT date_trunc('minute', o.created_at) AS minute, o.status, o.failure_reason
    FROM checkout.orders o, params p
    WHERE o.created_at >= now() - make_interval(mins => p.minutes)
)
SELECT minute,
       count(*)                                                     AS orders,
       count(*) FILTER (WHERE status = 'FAILED')                    AS failed,
       round(100.0 * count(*) FILTER (WHERE status = 'FAILED') / count(*), 1) AS error_pct,
       mode() WITHIN GROUP (ORDER BY failure_reason)
           FILTER (WHERE status = 'FAILED')                         AS top_failure_reason
FROM windowed
GROUP BY minute
ORDER BY minute;
