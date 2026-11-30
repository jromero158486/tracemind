-- Stock reserved in catalog for which checkout has no confirmed order: what the timeout scenario leaves behind when
-- checkout gives up while catalog still commits. Joins the two services' data through the shared trace ID.
-- Reservations younger than 10 s are skipped (checkout may still be writing its order row).
-- Shows the 50 most recent; orphans_in_window is the total.
-- Window: SET tracemind.window_minutes = N (default 60).
WITH params AS (
    SELECT coalesce(nullif(current_setting('tracemind.window_minutes', true), ''), '60')::int AS minutes
)
SELECT count(*) OVER () AS orphans_in_window, s.sold_at, s.sku, s.quantity, s.trace_id,
       f.failure_reason AS checkout_saw, f.http_status AS checkout_status
FROM sales s
CROSS JOIN params p
LEFT JOIN checkout.orders f ON f.trace_id = s.trace_id AND f.status = 'FAILED'
WHERE s.trace_id IS NOT NULL
  AND s.sold_at >= now() - make_interval(mins => p.minutes)
  AND s.sold_at < now() - interval '10 seconds'
  AND NOT EXISTS (SELECT 1 FROM checkout.orders c WHERE c.trace_id = s.trace_id AND c.status = 'CONFIRMED')
ORDER BY s.sold_at DESC
LIMIT 50;
