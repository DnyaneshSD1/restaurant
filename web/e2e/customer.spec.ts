import type { Page } from '@playwright/test';
import { expect, newPhone, openRestaurant, signInByCode, test, wellMade } from './support';

/** An open branch with a dish, a table and its QR code, set up through the API; other specs cover those screens. */
async function stage(page: Page) {
  const me = (await (await page.request.get('/api/v1/me')).json()) as { data: { csrfToken: string } };
  const call = async (method: 'post' | 'put', path: string, data: object) => {
    const r = await page.request[method](`/api/v1${path}`, { data, headers: { 'X-CSRF-Token': me.data.csrfToken } });
    expect(r.ok(), await r.text()).toBe(true);
    return ((await r.json()) as { data: { id: string; url: string; version: number } }).data;
  };
  const [first] = ((await (await page.request.get('/api/v1/branches')).json()) as { data: { id: string; taxRegistrationId: string; address: object; name: string }[] }).data;
  await call('put', `/branches/${first!.id}`, { name: first!.name, address: first!.address, taxRegistrationId: first!.taxRegistrationId, status: 'OPEN' });
  const mains = await call('post', '/menu/categories', { name: 'Mains', position: 0, visible: true });
  await call('post', '/menu/items', { categoryId: mains.id, name: 'Dal', diet: 'VEG', price: 18000, taxCode: 'RESTAURANT_5' });
  const table = await call('post', '/tables', { branchId: first!.id, label: 'T1', seats: 4, active: true });
  const qr = await call('post', '/qr-codes', { tableId: table.id });
  const { slug } = ((await (await page.request.get('/api/v1/restaurant')).json()) as { data: { slug: string } }).data;
  /** The restaurant moves an order along, as its staff would. */
  const advance = async (order: string, ...to: string[]) => {
    for (const status of to) {
      const { version } = ((await (await page.request.get(`/api/v1/orders/${order}`)).json()) as { data: { version: number } }).data;
      await call('post', `/orders/${order}/transitions`, { to: status, version });
    }
  };
  return { qrUrl: qr.url, slug, advance };
}

test('a guest goes from scanning the table code to a placed order in under a minute', async ({ page, browser, inbox }, info) => {
  test.setTimeout(150_000);
  const { name } = await openRestaurant(page, browser, inbox);
  const { qrUrl } = await stage(page);
  const guest = await (await browser.newContext({ ...info.project.use })).newPage();

  const started = Date.now();
  await guest.goto(qrUrl);
  await signInByCode(guest, inbox, newPhone());
  await guest.getByRole('button', { name: 'Add Dal' }).click();
  const place = guest.getByRole('button', { name: 'Place order' });
  await expect(place).toBeEnabled();
  await place.click();
  await expect(guest.getByText('Sent. Waiting for the restaurant')).toBeVisible();
  const took = Date.now() - started;
  expect(took, `QR scan to placed order took ${took} ms`).toBeLessThan(60_000);

  await guest.getByRole('link', { name: 'Follow this order' }).click();
  await expect(guest.getByRole('heading', { name: /^Order / })).toBeVisible();
  await expect(guest.getByText(`${name}, Main, table T1`)).toBeVisible();
  await wellMade(guest);
});

test('a customer orders pick-up from the restaurant’s link, follows it, reviews it and finds it in their history', async ({ page, browser, inbox }, info) => {
  test.setTimeout(150_000);
  const { name } = await openRestaurant(page, browser, inbox);
  const { slug, advance } = await stage(page);

  // The restaurant's page is rendered on the server, ready for link previews and search.
  const html = await (await page.request.get(`/restaurant/${slug}`)).text();
  expect(html).toContain(`<h1 class="text-3xl font-bold">${name}</h1>`);
  expect(html).toContain('"@type":"Restaurant"');
  expect((await page.request.get('/restaurant/no-such-restaurant')).status()).toBe(404);
  const short = await page.request.get(`/r/${slug}`, { maxRedirects: 0 });
  expect([short.status(), short.headers().location]).toEqual([301, `/restaurant/${slug}`]);

  const customer = await (await browser.newContext({ ...info.project.use })).newPage();
  await customer.goto(`/restaurant/${slug}`);
  await expect(customer.getByRole('heading', { name, level: 1 })).toBeVisible();
  await expect(customer.getByText('No reviews yet.')).toBeVisible();
  await wellMade(customer);
  await customer.getByRole('button', { name: 'Add Dal' }).click();
  await signInByCode(customer, inbox, newPhone());
  await expect(customer.getByText('Pay the restaurant when you collect it.')).toBeVisible();
  const place = customer.getByRole('button', { name: 'Place order' });
  await expect(place).toBeEnabled();
  await wellMade(customer);
  await place.click();

  await expect(customer).toHaveURL(/\/orders\/[0-9a-f-]{36}$/);
  await expect(customer.getByRole('status')).toContainText('Sent. Waiting for the restaurant');
  await expect(customer.getByRole('button', { name: /online/ })).toBeHidden(); // Pro plan: no online payment
  await wellMade(customer);
  const order = customer.url().split('/').pop()!;
  await advance(order, 'CONFIRMED', 'ACCEPTED', 'PREPARING', 'READY', 'COMPLETED');
  await expect(customer.getByRole('status')).toContainText('Enjoy your meal', { timeout: 20_000 });

  await customer.getByRole('radio', { name: '5 stars' }).check({ force: true });
  await customer.getByLabel(/Tell others/).fill('Dal just like home');
  await wellMade(customer);
  await customer.getByRole('button', { name: 'Post review' }).click();
  await expect(customer.getByRole('region', { name: 'Your review' })).toContainText('Dal just like home');

  await customer.getByRole('link', { name: 'My orders' }).click();
  await expect(customer.getByRole('heading', { name: 'My orders' })).toBeVisible();
  await expect(customer.getByRole('link', { name: /Completed/ })).toContainText(name);
  await wellMade(customer);

  await customer.getByRole('link', { name: 'Addresses' }).click();
  await customer.getByLabel('House and street').fill('4 Lake View');
  await customer.getByLabel('City').fill('Bengaluru');
  await customer.getByLabel('State').selectOption('29');
  await customer.getByLabel('PIN code').fill('560038');
  await customer.getByRole('button', { name: 'Save address' }).click();
  await expect(customer.getByText('4 Lake View, Bengaluru, 560038')).toBeVisible();
  await wellMade(customer);

  await customer.goto(`/restaurant/${slug}`);
  await expect(customer.getByText('Dal just like home')).toBeVisible();
  await customer.goto('/restaurants/bengaluru');
  await expect(customer.getByText('Searching for restaurants is not open yet.')).toBeVisible();
});
