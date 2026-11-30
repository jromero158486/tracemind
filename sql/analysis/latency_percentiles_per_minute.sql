-- Exact p50/p95/p99 of checkout latency per minute, computed from every stored order (not histogram estimates).
-- Window: SET tracemind.window_minutes = N (default 60).
WITH params AS (
    SELECT coalesce(nullif(current_setting('tracemind.window_minutes', true), ''), '60')::int AS minutes
)
SELECT date_trunc('minute', o.created_at)                                       AS minute,
       count(*)                                                                 AS orders,
       round(percentile_cont(0.50) WITHIN GROUP (ORDER BY o.latency_ms)::numeric, 1) AS p50_ms,
       round(percentile_cont(0.95) WITHIN GROUP (ORDER BY o.latency_ms)::numeric, 1) AS p95_ms,
       round(percentile_cont(0.99) WITHIN GROUP (ORDER BY o.latency_ms)::numeric, 1) AS p99_ms,
       round(max(o.latency_ms), 1)                                              AS max_ms
FROM checkout.orders o, params p
WHERE o.created_at >= now() - make_interval(mins => p.minutes)
GROUP BY 1
ORDER BY 1;
