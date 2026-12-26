import type { Page } from '@playwright/test';
import { gzipSync } from 'node:zlib';
import { expect, openRestaurant, test } from './support';

/**
 * The brief's page targets, checked in a real browser: core pages become usable within about 2 seconds, and the
 * first visit downloads a bounded amount of script. Measured on the CI machine with no network throttling, so the
 * limits leave room for a phone on 4G; docs/performance.md has the reasoning and the numbers.
 */
const USABLE_MS = 2000;
/** Script a first-time visitor downloads, compressed as the server sends it: about a second on a slow 4G connection. */
const FIRST_VISIT_SCRIPT_KB = 200;

async function timeToUsable(page: Page, path: string, ready: () => Promise<void>): Promise<number> {
  const started = Date.now();
  await page.goto(path);
  await ready();
  return Date.now() - started;
}

test('core pages are usable within two seconds and the first visit stays small', async ({ page, browser, inbox }, info) => {
  test.skip(info.project.name !== 'desktop', 'Timed once, at desktop size');
  test.setTimeout(120_000);

  // A first-time visitor on the sign-in page: count the script it downloads.
  const scripts: number[] = [];
  page.on('response', async (r) => {
    if (r.request().resourceType() === 'script' && r.ok()) scripts.push(gzipSync(await r.body().catch(() => Buffer.alloc(0))).length);
  });
  const signIn = await timeToUsable(page, '/login', () => expect(page.getByRole('button', { name: 'Send code' })).toBeVisible());
  const kb = Math.round(scripts.reduce((a, b) => a + b, 0) / 1024);
  page.removeAllListeners('response');

  await openRestaurant(page, browser, inbox);
  const dashboard = await timeToUsable(page, '/restaurant/dashboard', () => expect(page.getByRole('heading', { name: 'Sales and orders' })).toBeVisible());
  const menu = await timeToUsable(page, '/restaurant/menu', () => expect(page.getByRole('heading', { level: 1 })).toBeVisible());
  const reports = await timeToUsable(page, '/restaurant/subscription', () => expect(page.getByRole('heading', { level: 1 })).toBeVisible());

  const timings = { signIn, dashboard, menu, subscription: reports, firstVisitScriptKbCompressed: kb };
  console.log(`Page timings (ms) and first-visit script: ${JSON.stringify(timings)}`);
  await info.attach('timings', { body: JSON.stringify(timings, null, 2), contentType: 'application/json' });
  for (const [name, ms] of Object.entries({ signIn, dashboard, menu, subscription: reports })) expect(ms, `${name} page`).toBeLessThan(USABLE_MS);
  expect(kb, 'script on the first visit, in KB compressed').toBeLessThan(FIRST_VISIT_SCRIPT_KB);
});
