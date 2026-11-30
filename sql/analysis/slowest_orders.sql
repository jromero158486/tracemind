-- The ten slowest orders in the window, each with the trace to open in Jaeger.
-- Window: SET tracemind.window_minutes = N (default 60).
WITH params AS (
    SELECT coalesce(nullif(current_setting('tracemind.window_minutes', true), ''), '60')::int AS minutes
)
SELECT o.created_at, o.sku, o.status, o.failure_reason, o.http_status, o.latency_ms, o.trace_id,
       'http://127.0.0.1:16686/trace/' || o.trace_id AS jaeger_url
FROM checkout.orders o, params p
WHERE o.created_at >= now() - make_interval(mins => p.minutes)
ORDER BY o.latency_ms DESC
LIMIT 10;
