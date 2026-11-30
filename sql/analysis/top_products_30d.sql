-- Best sellers over the last 30 days by revenue, with their share of total revenue (window functions).
SELECT rank() OVER (ORDER BY sum(s.quantity * p.price_cents) DESC)          AS rank,
       p.sku, p.name,
       sum(s.quantity)                                                     AS units,
       round(sum(s.quantity * p.price_cents) / 100.0, 2)                   AS revenue,
       round(100.0 * sum(s.quantity * p.price_cents)
             / sum(sum(s.quantity * p.price_cents)) OVER (), 2)            AS revenue_share_pct,
       p.stock                                                             AS stock_left
FROM sales s
JOIN products p ON p.sku = s.sku
WHERE s.sold_at >= now() - interval '30 days'
GROUP BY p.sku, p.name, p.stock
ORDER BY rank
LIMIT 10;
