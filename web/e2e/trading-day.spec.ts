import { expect, go, newGstin, openRestaurant, test, wellMade } from './support';

/**
 * A day at the restaurant on one owner's account: the order reaches the kitchen screen by itself through live updates,
 * the cook moves it dish by dish, the person who took it is told it is ready, and the till discounts, settles and prints.
 */
test('an order goes from the floor through the kitchen to a paid, printed bill', async ({ page, browser, inbox }) => {
  test.setTimeout(150_000);
  await openRestaurant(page, browser, inbox);
  const me = (await (await page.request.get('/api/v1/me')).json()) as { data: { csrfToken: string } };
  const call = async (method: 'post' | 'put', path: string, data: object) => {
    const r = await page.request[method](`/api/v1${path}`, { data, headers: { 'X-CSRF-Token': me.data.csrfToken } });
    expect(r.ok(), await r.text()).toBe(true);
    return ((await r.json()) as { data: { id: string } }).data;
  };
  const [first] = ((await (await page.request.get('/api/v1/branches')).json()) as { data: { id: string; taxRegistrationId: string; address: object; name: string }[] }).data;
  // Registered for GST, so the bill carries CGST and SGST and the invoice is a tax invoice.
  const gst = await call('post', '/tax-registrations', { legalName: 'Spice House Private Limited', gstin: newGstin(), stateCode: '29', scheme: 'REGULAR' });
  await call('put', `/branches/${first!.id}`, { name: first!.name, address: first!.address, taxRegistrationId: gst.id, status: 'OPEN' });
  const mains = await call('post', '/menu/categories', { name: 'Mains', position: 0, visible: true });
  await call('post', '/menu/items', { categoryId: mains.id, name: 'Dal', diet: 'VEG', price: 18050, taxCode: 'RESTAURANT_5' });
  await call('post', '/menu/items', { categoryId: mains.id, name: 'Naan', diet: 'VEG', price: 4000, taxCode: 'RESTAURANT_5' });
  await call('post', '/tables', { branchId: first!.id, label: 'T1', seats: 4, active: true });

  // The kitchen screen on its own tab, as on a tablet on the wall. It is never reloaded below.
  const kitchen = await page.context().newPage();
  await kitchen.goto('/chef/kitchen');
  await expect(kitchen.getByRole('heading', { name: 'Kitchen' })).toBeVisible();
  await expect(kitchen.getByText('No new orders')).toBeVisible();
  await expect(kitchen.getByText(/Live updates are reconnecting/)).toBeHidden();
  await wellMade(kitchen);

  await page.goto('/restaurant/orders/new');
  await page.getByLabel('For', { exact: true }).selectOption({ label: 'Table T1' });
  await page.getByRole('button', { name: 'Add Dal' }).click();
  await page.getByRole('button', { name: 'One more Dal' }).click();
  await page.getByRole('button', { name: 'Add Naan' }).click();
  await page.getByRole('button', { name: 'Send to the kitchen' }).click();
  await expect(page.getByRole('article', { name: /Table T1, Confirmed/ })).toBeVisible();

  const ticket = kitchen.getByRole('article', { name: /Table T1, New/ });
  await expect(ticket).toBeVisible({ timeout: 15_000 });
  await ticket.getByRole('button', { name: 'Accept' }).click();
  const cooking = kitchen.getByRole('region', { name: 'Cooking' });
  await cooking.getByRole('button', { name: '2 Dal: start' }).click();
  await expect(cooking.getByRole('article', { name: /Table T1, Preparing/ })).toBeVisible();
  await cooking.getByRole('button', { name: '2 Dal: mark done' }).click();
  await cooking.getByRole('button', { name: '1 Naan: start' }).click();
  await cooking.getByRole('button', { name: '1 Naan: mark done' }).click();
  await expect(kitchen.getByRole('region', { name: 'Ready to serve' }).getByRole('article', { name: /Table T1, Ready/ })).toBeVisible();

  // The person who took the order hears that it is ready, without reloading.
  await expect(page.getByRole('button', { name: 'Notifications, 1 unread' })).toBeVisible({ timeout: 15_000 });
  await page.getByRole('button', { name: 'Notifications, 1 unread' }).click();
  await expect(page.getByRole('dialog').getByText(/Table T1: order .* is ready to serve/)).toBeVisible();
  await page.getByRole('dialog').getByRole('button', { name: 'Mark all as read' }).click();
  await page.getByRole('dialog').getByRole('button', { name: 'Close' }).click();

  await go(page, 'Billing');
  await page.getByRole('button', { name: 'Make the bill for Table T1' }).click();
  const bill = page.getByRole('region', { name: 'Bill' });
  const total = bill.getByText('Total', { exact: true }).locator('..');
  // 2 × 180.50 + 40 = 401.00, GST 10.03 + 10.03, rounded to 421
  await expect(total).toHaveText('Total₹421.00');
  await expect(bill.getByText('CGST').locator('..')).toHaveText('CGST₹10.03');
  await wellMade(page);
  await bill.getByRole('button', { name: 'Discount' }).click();
  await page.getByLabel('Percent off').fill('10');
  await page.getByLabel('Reason').fill('Regular guest');
  await page.getByRole('button', { name: 'Give discount' }).click();
  await expect(total).toHaveText('Total₹379.00');
  await bill.getByRole('button', { name: 'Mark as paid' }).click();
  await page.getByRole('dialog').getByRole('button', { name: 'Mark as paid' }).click();
  await expect(bill.getByText(/Tax invoice INV\d{4}-1, paid/)).toBeVisible();
  const receipt = await page.request.get((await bill.getByRole('link', { name: 'Print receipt' }).getAttribute('href'))!);
  expect(receipt.headers()['content-type']).toBe('application/pdf');
  expect((await receipt.body()).subarray(0, 4).toString()).toBe('%PDF');

  // The kitchen screen forgets the order once it is paid, and the table is free again.
  await expect(kitchen.getByRole('article', { name: /Table T1/ })).toBeHidden({ timeout: 15_000 });
  await go(page, 'Overview');
  await expect(page.getByRole('region', { name: 'Sales and orders' }).getByText('₹379.00').first()).toBeVisible();
});
