import { expect, go, openRestaurant, test, wellMade } from './support';

test('a Zomato order is typed in from the tablet and cooked; delivery apps and Borzo explain what they need', async ({ page, browser, inbox }) => {
  test.setTimeout(150_000);
  const { name } = await openRestaurant(page, browser, inbox);
  // An open branch and a dish, set up through the API; other journeys cover those screens.
  const me = (await (await page.request.get('/api/v1/me')).json()) as { data: { csrfToken: string } };
  const call = async (method: 'post' | 'put', path: string, data: object) => {
    const r = await page.request[method](`/api/v1${path}`, { data, headers: { 'X-CSRF-Token': me.data.csrfToken } });
    expect(r.ok(), await r.text()).toBe(true);
    return ((await r.json()) as { data: { id: string } }).data;
  };
  const [first] = ((await (await page.request.get('/api/v1/branches')).json()) as { data: { id: string; taxRegistrationId: string; address: object; name: string }[] }).data;
  await call('put', `/branches/${first!.id}`, { name: first!.name, address: first!.address, taxRegistrationId: first!.taxRegistrationId, status: 'OPEN' });
  const mains = await call('post', '/menu/categories', { name: 'Mains', position: 0, visible: true });
  await call('post', '/menu/items', { categoryId: mains.id, name: 'Dal', diet: 'VEG', price: 18000, taxCode: 'RESTAURANT_5' });

  await page.goto('/restaurant/orders/new');
  await page.getByLabel('For').selectOption('APP:ZOMATO');
  await page.getByRole('button', { name: 'Add Dal' }).click();
  await page.getByLabel("Zomato's order ID").fill('ZOM-5521');
  await expect(page.getByText('Paid on the app, which also pays the GST. Its rider collects it.')).toBeVisible();
  await wellMade(page);
  await page.getByRole('button', { name: 'Send to the kitchen' }).click();
  await expect(page).toHaveURL(/\/restaurant\/orders$/);
  const ticket = page.getByRole('article', { name: /Zomato ZOM-5521/ });
  await expect(ticket).toBeVisible();
  await wellMade(page);
  for (const [action, word] of [['Accept', 'Accepted by the kitchen'], ['Start cooking', 'Being prepared'], ['Mark ready', 'Ready']] as const) {
    await ticket.getByRole('button', { name: action }).click();
    await expect(ticket.getByText(word, { exact: true })).toBeVisible();
  }
  await ticket.getByRole('button', { name: 'Complete' }).click();
  await expect(page.getByText('No open orders.')).toBeVisible();

  // The same order typed again is recognised, not doubled.
  const again = await page.request.post('/api/v1/partner-orders', { headers: { 'X-CSRF-Token': me.data.csrfToken },
    data: { branchId: first!.id, provider: 'ZOMATO', externalRef: 'ZOM-5521', lines: [{ menuItemId: (await (await page.request.get('/api/v1/menu/items')).json()).data[0].id, quantity: 1 }] } });
  expect(again.status()).toBe(200);

  await go(page, 'Delivery apps');
  await expect(page.getByRole('heading', { name: 'Delivery apps' })).toBeVisible();
  await expect(page.getByText(/Connecting delivery apps needs the Elite plan/)).toBeVisible(); // the restaurant is on Pro
  await wellMade(page);

  await go(page, 'Deliveries');
  await page.getByRole('tab', { name: 'Borzo' }).click();
  await page.getByLabel('API token').fill('test-token-from-borzo');
  await page.getByLabel('Callback secret key').fill('test-callback-key');
  await wellMade(page);
  await page.getByRole('button', { name: 'Connect Borzo' }).click();
  await expect(page.getByText(/\/api\/v1\/webhooks\/borzo\/[\w-]{32}$/)).toBeVisible();
  await expect(page.getByText('test-token-from-borzo')).toHaveCount(0);
  await wellMade(page);
  expect(name).toBeTruthy();
});
