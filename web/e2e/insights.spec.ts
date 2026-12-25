import { expect, go, openRestaurant, test, wellMade } from './support';

test('an Elite Plus owner reads the dashboard, reports and insights, and asks the assistant; Super Admin sees only totals', async ({ page, browser, inbox }) => {
  test.setTimeout(150_000);
  const { office } = await openRestaurant(page, browser, inbox, 'ELITE_PLUS');
  const me = (await (await page.request.get('/api/v1/me')).json()) as { data: { csrfToken: string } };
  const call = async (method: 'post' | 'put', path: string, data: object) => {
    const r = await page.request[method](`/api/v1${path}`, { data, headers: { 'X-CSRF-Token': me.data.csrfToken } });
    expect(r.ok(), await r.text()).toBe(true);
    return ((await r.json()) as { data: { id: string } }).data;
  };
  const [first] = ((await (await page.request.get('/api/v1/branches')).json()) as { data: { id: string; taxRegistrationId: string; address: object; name: string }[] }).data;
  await call('put', `/branches/${first!.id}`, { name: first!.name, address: first!.address, taxRegistrationId: first!.taxRegistrationId, status: 'OPEN' });
  const mains = await call('post', '/menu/categories', { name: 'Mains', position: 0, visible: true });
  const dal = await call('post', '/menu/items', { categoryId: mains.id, name: 'Dal', diet: 'VEG', price: 18000, taxCode: 'RESTAURANT_5' });
  for (const ref of ['ZOM-1', 'ZOM-2']) await call('post', '/partner-orders', { branchId: first!.id, provider: 'ZOMATO', externalRef: ref, lines: [{ menuItemId: dal.id, quantity: 2 }] });

  await page.goto('/restaurant/dashboard');
  const sales = page.getByRole('region', { name: 'Sales and orders' });
  await expect(sales.getByText('₹720.00').first()).toBeVisible();
  await expect(sales.getByRole('img', { name: /Sales by hour/ })).toBeVisible();
  await expect(sales.getByText('1. Dal')).toBeVisible();
  await wellMade(page);
  await sales.getByRole('radio', { name: 'Last 7 days' }).click();
  await expect(sales.getByRole('img', { name: /Sales by day/ })).toBeVisible();
  await expect(page).toHaveURL(/range=7d/);

  await go(page, 'Reports');
  await expect(page.getByRole('heading', { name: 'Reports' })).toBeVisible();
  await expect(page.getByRole('link', { name: 'Download sales (CSV)' })).toBeVisible();
  await wellMade(page);
  await page.getByRole('tab', { name: 'Busy times' }).click();
  await expect(page.getByRole('tabpanel', { name: 'Busy times' })).toBeVisible();

  await go(page, 'Insights');
  await expect(page.getByText(/Nothing to suggest right now/)).toBeVisible();
  await wellMade(page);
  await page.getByRole('tab', { name: 'Forecasts' }).click();
  await expect(page.getByText(/No forecast for this day/)).toBeVisible();
  await page.getByRole('tab', { name: 'Ask' }).click();
  await expect(page.getByText(/Typed questions need an AI model/)).toBeVisible();
  await page.getByRole('button', { name: 'What were my best-selling dishes this month?' }).click();
  const answer = page.getByRole('article', { name: 'What were my best-selling dishes this month?' });
  await expect(answer).toBeVisible();
  await expect(answer.getByText(/Answered by the platform/)).toBeVisible();
  await wellMade(page);

  await office.goto('/super-admin/analytics');
  await expect(office.getByRole('heading', { name: 'Analytics' })).toBeVisible();
  await expect(office.getByText("Totals across restaurants only. A restaurant's own figures stay with that restaurant.")).toBeVisible();
  await wellMade(office);
});
