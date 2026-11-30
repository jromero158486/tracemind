import AxeBuilder from '@axe-core/playwright';
import { expect, test, type APIRequestContext, type Page } from '@playwright/test';
import { mkdirSync } from 'node:fs';
import path from 'node:path';
import { fileURLToPath } from 'node:url';

const GATEWAY = process.env.GATEWAY_URL ?? 'http://127.0.0.1:8080';
const CONSOLE = process.env.CONSOLE_URL ?? 'http://127.0.0.1:3000';
const DEMO = process.env.DEMO === '1';
const SHOTS = path.resolve(path.dirname(fileURLToPath(import.meta.url)), '../../artifacts/dashboard');
const RUN = Date.now().toString(36);

async function shot(page: Page, name: string, fullPage = false) {
  if (!DEMO) return;
  mkdirSync(SHOTS, { recursive: true });
  await page.screenshot({ path: path.join(SHOTS, `${name}.png`), fullPage });
}
const pause = (page: Page, ms = 1200) => (DEMO ? page.waitForTimeout(ms) : Promise.resolve());

// The incident panel sits above the map and loads its analysis later; wait so the layout stops shifting under the mouse.
async function incidentSettled(page: Page) {
  const incident = page.locator('#incident');
  await expect(incident.getByTestId('incident-analysis').or(incident.locator('.state-empty')).first()).toBeVisible({
    timeout: 45_000,
  });
}

async function checkout(request: APIRequestContext, sku: string, requestId: string) {
  const res = await request.post(`${GATEWAY}/api/checkout`, {
    data: { sku, quantity: 1 },
    headers: { 'X-Request-Id': requestId },
  });
  return { status: res.status(), traceId: res.headers()['x-trace-id'] ?? '' };
}

test.describe.configure({ mode: 'serial' });

let okTrace = '';
let errTrace = '';
const okRequestId = `e2e-m2-${RUN}-ok`;

test.beforeAll(async ({ request }) => {
  const ok = await checkout(request, 'MUG-002', okRequestId);
  expect(ok.status).toBe(201);
  okTrace = ok.traceId;
  const err = await checkout(request, 'NOPE-999', `e2e-m2-${RUN}-404`);
  expect(err.status).toBe(404);
  errTrace = err.traceId;
  for (let i = 0; i < 8; i++) await checkout(request, ['LAMP-001', 'BOOK-003', 'CABLE-004'][i % 3]!, `e2e-m2-${RUN}-${i}`);
  for (let i = 0; i < 4; i++) {
    const res = await request.get(`${GATEWAY}/api/products/CHAIR-005`, { headers: { 'X-Request-Id': `e2e-m2-${RUN}-p${i}` } });
    expect(res.status()).toBe(200);
  }
  expect(okTrace).toMatch(/^[0-9a-f]{32}$/);
  expect(errTrace).toMatch(/^[0-9a-f]{32}$/);
  // Spans reach Jaeger independently from each service; wait (via the console API) until both traces are complete.
  for (const [id, minSpans] of [[okTrace, 7], [errTrace, 5]] as const) {
    await expect
      .poll(
        async () => {
          const res = await request.get(`${CONSOLE}/api/v1/traces/${id}`);
          return res.ok() ? ((await res.json()) as { spans: unknown[] }).spans.length : 0;
        },
        { timeout: 30_000, intervals: [500, 1000] },
      )
      .toBeGreaterThanOrEqual(minSpans);
  }
});

test('service map is derived from the real traces', async ({ page }) => {
  await page.goto('/');
  await expect(page.getByTestId('status-bar')).toContainText('Jaeger up');
  await expect(page.getByTestId('status-bar')).toContainText('Prometheus up');
  // Jaeger indexes spans a few seconds after export; the dashboard polls every 10 s.
  await expect(page.getByTestId('edge-gateway-checkout')).toBeVisible({ timeout: 45_000 });
  await expect(page.getByTestId('edge-checkout-catalog')).toBeVisible();
  await expect(page.getByTestId('edge-gateway-catalog')).toBeVisible();
  // Unknown SKU: catalog answers 404, so the checkout→catalog and gateway→checkout client calls are errors.
  await expect(page.getByTestId('edge-checkout-catalog')).toHaveClass(/has-errors/);
  await expect(page.getByTestId('edge-gateway-checkout')).toHaveClass(/has-errors/);
  await expect(page.locator('[data-testid^="node-"]')).toHaveCount(3);
  await expect(page.getByTestId('node-jaeger')).toHaveCount(0);
  await pause(page);
  await shot(page, '01-overview', true);
});

test('metrics panels show measured rate, error and percentile series', async ({ page }) => {
  await page.goto('/');
  // spanmetrics flush every 5 s and Prometheus scrapes every 5 s; rate() needs two samples.
  await expect(page.getByTestId('chart-request-rate').locator('[data-series="gateway-requestRate"]')).toHaveAttribute('d', /M/, { timeout: 60_000 });
  await expect(page.getByTestId('latency-gateway').locator('[data-series="gateway-p95"]')).toHaveAttribute('d', /M/);
  await page.getByRole('button', { name: /Show PromQL/ }).click();
  await expect(page.getByText('histogram_quantile(0.99', { exact: false })).toBeVisible();
  await pause(page);
  await shot(page, '02-metrics');
});

test('coordinated highlighting and service filtering', async ({ page }) => {
  await page.goto('/');
  const node = page.getByTestId('node-checkout');
  await expect(node).toBeVisible({ timeout: 45_000 });
  await expect(page.getByTestId('trace-table')).toBeVisible();
  await incidentSettled(page);
  await node.hover();
  await expect(node).toHaveAttribute('data-highlighted', 'true');
  await expect(page.getByTestId('latency-checkout')).toHaveClass(/is-highlighted/);
  await expect(page.locator('[data-series="checkout-requestRate"]')).toHaveAttribute('data-highlighted', 'true');
  // Under live traffic the newest-50 list changes, so check every visible row instead of fixed trace IDs:
  // exactly the rows whose trace contains a checkout span are highlighted.
  const rows = page.locator('[data-testid="trace-table"] tbody tr');
  await expect(rows.first()).toBeVisible();
  const rowState = await rows.evaluateAll((trs) =>
    trs.map((tr) => ({
      hasCheckout: (tr.getAttribute('data-services') ?? '').split(' ').includes('checkout'),
      highlighted: tr.classList.contains('is-highlighted'),
    })),
  );
  expect(rowState.length).toBeGreaterThan(0);
  expect(rowState.every((r) => r.hasCheckout === r.highlighted)).toBe(true);
  await pause(page);
  await shot(page, '03-highlight');
  await node.click();
  await expect(page.getByRole('checkbox', { name: 'checkout', exact: true })).toBeChecked();
  // Filtered search: only traces that touched checkout are listed.
  await expect(page.locator('[data-testid="trace-table"] tbody tr:not([data-services~="checkout"])')).toHaveCount(0);
  await expect(page.locator('[data-testid="trace-table"] tbody tr[data-services~="checkout"]').first()).toBeVisible();
  await page.mouse.move(5, 5);
  await pause(page);
  await shot(page, '04-filter-checkout');
});

test('trace search opens the span hierarchy with propagated IDs', async ({ page }) => {
  await page.goto('/');
  await page.getByLabel('Trace ID').fill(okTrace);
  await page.getByRole('button', { name: 'Open trace', exact: true }).click();
  const waterfall = page.getByTestId('waterfall');
  await expect(waterfall).toBeVisible();
  // Behavioural checks: the cross-service path and parent links, not a fixed span count.
  await expect(page.getByTestId('service-path')).toContainText('gateway→checkout');
  await expect(page.getByTestId('service-path')).toContainText('checkout→catalog');
  await expect(page.getByTestId('request-ids')).toHaveText(okRequestId);
  const depth = async (service: string, kind: string) =>
    Number(await waterfall.locator(`tr[data-service="${service}"]`).filter({ hasText: kind }).first().getAttribute('data-depth'));
  expect(await depth('gateway', 'server')).toBe(0);
  expect(await depth('checkout', 'server')).toBeGreaterThan(await depth('gateway', 'server'));
  expect(await depth('catalog', 'server')).toBeGreaterThan(await depth('checkout', 'server'));
  await expect(waterfall.locator('tr[data-error="true"]')).toHaveCount(0);
  await pause(page);
  await shot(page, '05-trace-detail');
});

test('error trace shows error status and status message', async ({ page }) => {
  await page.goto(`/#trace=${errTrace}`);
  const waterfall = page.getByTestId('waterfall');
  await expect(waterfall.locator('tr[data-error="true"]').first()).toBeVisible();
  await expect(waterfall).toContainText('HTTP 404');
  // The order is rejected before any stock reservation is attempted.
  await expect(waterfall).not.toContainText(/reservation/i);
  await pause(page);
  await shot(page, '06-error-trace');
});

test('invalid input and unknown traces produce clear states', async ({ page }) => {
  await page.goto('/');
  await page.getByLabel('Trace ID').fill('xyz');
  await page.getByRole('button', { name: 'Open trace', exact: true }).click();
  await expect(page.getByText('16 or 32 hexadecimal')).toBeVisible();
  await page.getByLabel('Trace ID').fill('0123456789abcdef0123456789abcdef');
  await page.getByRole('button', { name: 'Open trace', exact: true }).click();
  await expect(page.getByText('Could not load trace detail')).toBeVisible();
  await pause(page);
  await shot(page, '07-unknown-trace');
});

test('the API proxy is read-only and hides the monitoring backends', async ({ request, baseURL }) => {
  const post = await request.post(`${baseURL}/api/v1/traces`, { data: {} });
  expect(post.status()).toBe(403);
  const raw = await request.get(`${baseURL}/api/v3/traces`);
  expect(raw.status()).toBe(404);
  const promql = await request.get(`${baseURL}/api/v1/metrics?query=up`);
  expect(promql.status()).toBe(200); // unknown params are ignored; only fixed PromQL templates exist
  const bad = await request.get(`${baseURL}/api/v1/traces?services=../../etc`);
  expect(bad.status()).toBe(400);
  const page = await request.get(`${baseURL}/`);
  expect(page.headers()['content-security-policy']).toContain("default-src 'self'");
});

test('no automatically detectable accessibility violations', async ({ page }) => {
  await page.goto(`/#trace=${okTrace}`);
  await expect(page.getByTestId('waterfall')).toBeVisible({ timeout: 30_000 });
  await expect(page.getByTestId('chart-request-rate')).toBeVisible({ timeout: 30_000 });
  const results = await new AxeBuilder({ page }).withTags(['wcag2a', 'wcag2aa', 'wcag21aa']).analyze();
  expect(results.violations.map((v) => `${v.id}: ${v.nodes.length}`)).toEqual([]);
});

test('responsive layout on a narrow screen', async ({ page }) => {
  await page.setViewportSize({ width: 390, height: 844 });
  await page.goto('/');
  await expect(page.getByTestId('service-map')).toBeVisible({ timeout: 45_000 });
  const overflow = await page.evaluate(() => document.documentElement.scrollWidth - window.innerWidth);
  expect(overflow).toBeLessThanOrEqual(1);
  await pause(page);
  await shot(page, '08-mobile', true);
});
