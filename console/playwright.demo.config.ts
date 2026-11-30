import { defineConfig, devices } from '@playwright/test';
import base from './playwright.config';

// Same specs, recorded: DEMO=1 makes the spec pause between steps and write screenshots to docs/assets/m2-dashboard.
process.env.DEMO = '1';
export default defineConfig({
  ...base,
  timeout: 180_000,
  outputDir: 'test-results-demo',
  use: {
    ...base.use,
    video: { mode: 'on', size: { width: 1440, height: 1000 } },
    launchOptions: { slowMo: 150 },
  },
  projects: [{ name: 'chromium', use: { ...devices['Desktop Chrome'], viewport: { width: 1440, height: 1000 } } }],
});
