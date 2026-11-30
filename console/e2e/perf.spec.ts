import { expect, test } from '@playwright/test';
import { writeFileSync } from 'node:fs';
import path from 'node:path';
import { fileURLToPath } from 'node:url';

// Opt-in (PERF=1): cold page loads of the built console against the running Compose stack.
test.skip(process.env.PERF !== '1', 'set PERF=1 to measure');

const OUT = path.resolve(path.dirname(fileURLToPath(import.meta.url)), '../../artifacts/dashboard/ui-timing.json');
const RUNS = 7;

test('time until every panel has rendered real data', async ({ browser }) => {
  test.setTimeout(180_000);
  const runs: { domContentLoadedMs: number; mapMs: number; allPanelsMs: number; jsHeapMB: number | null }[] = [];
  for (let i = 0; i < RUNS; i++) {
    const context = await browser.newContext({ viewport: { width: 1440, height: 1000 } });
    const page = await context.newPage();
    const t0 = Date.now();
    await page.goto('/', { waitUntil: 'domcontentloaded' });
    const dcl = Date.now() - t0;
    await expect(page.getByTestId('service-map')).toBeVisible({ timeout: 30_000 });
    const map = Date.now() - t0;
    for (const id of ['topology', 'traffic', 'latency', 'traces']) {
      await expect(page.locator(`#${id}`)).toHaveAttribute('data-state', 'ready', { timeout: 30_000 });
    }
    const all = Date.now() - t0;
    const heap = await page.evaluate(() => {
      const m = (performance as Performance & { memory?: { usedJSHeapSize: number } }).memory;
      return m ? Math.round((m.usedJSHeapSize / 1048576) * 10) / 10 : null;
    });
    runs.push({ domContentLoadedMs: dcl, mapMs: map, allPanelsMs: all, jsHeapMB: heap });
    await context.close();
  }
  const median = (k: 'domContentLoadedMs' | 'mapMs' | 'allPanelsMs') => {
    const s = runs.map((r) => r[k]).sort((a, b) => a - b);
    return s[Math.floor(s.length / 2)];
  };
  const summary = {
    method: `${RUNS} fresh browser contexts (cold cache), headless Chromium, wall clock from page.goto`,
    medianDomContentLoadedMs: median('domContentLoadedMs'),
    medianServiceMapMs: median('mapMs'),
    medianAllPanelsReadyMs: median('allPanelsMs'),
    runs,
  };
  writeFileSync(OUT, `${JSON.stringify(summary, null, 2)}\n`);
  console.log(summary);
});
