import AxeBuilder from '@axe-core/playwright';
import { expect, test, type APIRequestContext, type Page } from '@playwright/test';
import { mkdirSync } from 'node:fs';
import path from 'node:path';
import { fileURLToPath } from 'node:url';

// Drives a real slow-query episode through the lab API and checks the console localises it from traces and metrics.
const GATEWAY = process.env.GATEWAY_URL ?? 'http://127.0.0.1:8080';
const DEMO = process.env.DEMO === '1';
const SHOTS = path.resolve(path.dirname(fileURLToPath(import.meta.url)), '../../artifacts/incident');
const SKUS = ['LAMP-001', 'MUG-002', 'BOOK-003', 'CABLE-004', 'CHAIR-005'];
const FAULT_SECONDS = 10;

async function shot(page: Page, name: string) {
  if (!DEMO) return;
  mkdirSync(SHOTS, { recursive: true });
  await page.getByTestId('incident-analysis').scrollIntoViewIfNeeded();
  await page.locator('#incident').screenshot({ path: path.join(SHOTS, `${name}.png`) });
}

async function traffic(request: APIRequestContext, ms: number) {
  const until = Date.now() + ms;
  await Promise.all(
    Array.from({ length: 4 }, async (_, w) => {
      for (let i = w; Date.now() < until; i++) {
        const sku = SKUS[i % SKUS.length]!;
        if (i % 2 === 0) await request.get(`${GATEWAY}/api/products/${sku}`);
        else
          await request.post(`${GATEWAY}/api/checkout`, {
            data: { sku, quantity: 1 },
          });
      }
    }),
  );
}

test.describe.configure({ mode: 'serial' });

test.beforeAll(async ({ request }) => {
  test.setTimeout(120_000);
  await request.delete(`${GATEWAY}/api/lab/scenarios`);
  // Baseline is the episode's length ending 5 s before it; "after" starts 10 s after it ends.
  await traffic(request, (FAULT_SECONDS + 10) * 1000);
  const on = await request.post(`${GATEWAY}/api/lab/scenarios/slow-query`, {
    data: { durationSeconds: FAULT_SECONDS },
  });
  expect(on.status()).toBe(200);
  await traffic(request, FAULT_SECONDS * 1000 + 500);
  await traffic(request, (FAULT_SECONDS + 15) * 1000);
});

test('incident view localises a real slow-query episode and shows recovery', async ({ page }) => {
  test.setTimeout(120_000);
  await page.goto('/');
  const episode = page.getByTestId('episode-slow-query').first();
  await expect(episode).toBeVisible({ timeout: 30_000 });
  await episode.click();
  await expect(episode).toHaveAttribute('aria-pressed', 'true');
  const latency = page.getByTestId('verdict-latency');
  await expect(latency).toHaveAttribute('data-service', 'catalog', {
    timeout: 45_000,
  });
  await expect(latency).toContainText('non_sargable');
  await expect(page.getByTestId('verdict-truth')).toContainText('localised ✓');
  await expect(page.getByTestId('incident-after-pending')).toHaveCount(0, {
    timeout: 45_000,
  });
  await expect(page.getByTestId('recovery-catalog')).toHaveAttribute('data-recovery', 'recovered');
  await expect(page.getByTestId('slope-p95-catalog')).toBeVisible();
  await expect(page.getByTestId('timebar-fault').locator('[data-service="catalog"]')).toBeVisible();
  await shot(page, '01-slow-query');

  const traces = page.getByTestId('incident-traces').getByRole('button');
  await expect(traces.first()).toBeVisible();
  await traces.first().click();
  await expect(page.locator('#trace-detail')).toBeVisible();
  await expect(page.locator('#trace-detail')).toContainText('catalog');

  const results = await new AxeBuilder({ page })
    .include('#incident')
    .withTags(['wcag2a', 'wcag2aa', 'wcag21aa'])
    .analyze();
  expect(results.violations.map((v) => `${v.id}: ${v.nodes.length}`)).toEqual([]);
});

test('incident view fits a narrow screen', async ({ page }) => {
  await page.setViewportSize({ width: 390, height: 900 });
  await page.goto('/');
  await expect(page.getByTestId('incident-verdict')).toBeVisible({
    timeout: 45_000,
  });
  const overflow = await page.evaluate(() => document.documentElement.scrollWidth - window.innerWidth);
  expect(overflow).toBeLessThanOrEqual(1);
});
