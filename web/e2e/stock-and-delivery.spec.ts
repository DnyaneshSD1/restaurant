import { expect, go, newGstin, openRestaurant, test, wellMade } from './support';

/**
 * Phase 5's exit test: paneer is bought from a supplier and received into stock, an order uses it through its recipe,
 * and a phone order is delivered by an outside service, with the fee on the bill.
 */
test('stock is bought, used by an order through its recipe, and a phone order is delivered', async ({ page, browser, inbox }) => {
  test.setTimeout(180_000);
  await openRestaurant(page, browser, inbox);
  const me = (await (await page.request.get('/api/v1/me')).json()) as { data: { csrfToken: string } };
  const call = async (method: 'post' | 'put', path: string, data: object, key?: string) => {
    const r = await page.request[method](`/api/v1${path}`, { data, headers: { 'X-CSRF-Token': me.data.csrfToken, ...(key ? { 'Idempotency-Key': key } : {}) } });
    expect(r.ok(), await r.text()).toBe(true);
    return ((await r.json()) as { data: { id: string; version: number } }).data;
  };
  const [first] = ((await (await page.request.get('/api/v1/branches')).json()) as { data: { id: string; address: object; name: string }[] }).data;
  const gst = await call('post', '/tax-registrations', { legalName: 'Spice House Private Limited', gstin: newGstin(), stateCode: '29', scheme: 'REGULAR' });
  await call('put', `/branches/${first!.id}`, { name: first!.name, address: first!.address, taxRegistrationId: gst.id, status: 'OPEN' });
  const mains = await call('post', '/menu/categories', { name: 'Mains', position: 0, visible: true });
  await call('post', '/menu/items', { categoryId: mains.id, name: 'Paneer Tikka', diet: 'VEG', price: 24000, taxCode: 'RESTAURANT_5' });
  await call('post', '/suppliers', { name: 'Fresh Dairy' });

  // An ingredient and a recipe, through the screens.
  await go(page, 'Inventory');
  await page.getByRole('tab', { name: 'Ingredients' }).click();
  await page.getByRole('button', { name: 'Add an ingredient' }).click();
  await page.getByRole('dialog').getByLabel('Name').fill('Paneer');
  await wellMade(page);
  await page.getByRole('dialog').getByRole('button', { name: 'Save' }).click();
  await expect(page.getByText('counted in grams')).toBeVisible();
  await page.getByRole('tab', { name: 'Recipes' }).click();
  await page.getByLabel('Dish').selectOption({ label: 'Paneer Tikka' });
  const recipe = page.getByRole('region', { name: 'Recipe: The dish' });
  await recipe.getByRole('button', { name: 'Add an ingredient' }).click();
  await recipe.getByLabel('Ingredient').selectOption({ label: 'Paneer' });
  await recipe.getByLabel('Amount').fill('150');
  await recipe.getByRole('button', { name: 'Save recipe' }).click();
  await expect(recipe.getByText('Saved.')).toBeVisible();

  // Bought and received.
  await go(page, 'Purchasing');
  await page.getByRole('button', { name: 'New purchase order' }).click();
  const draft = page.getByRole('dialog');
  await draft.getByLabel('Supplier', { exact: true }).selectOption({ label: 'Fresh Dairy' });
  await draft.getByLabel('Ingredient').selectOption({ label: 'Paneer' });
  await draft.getByLabel('Amount').fill('2');
  await draft.getByLabel('₹ per kg').fill('320');
  await expect(draft.getByText('About ₹640.00')).toBeVisible();
  await wellMade(page);
  await draft.getByRole('button', { name: 'Save draft' }).click();
  await page.getByRole('button', { name: 'Mark as sent' }).click();
  await page.getByRole('button', { name: 'Receive goods' }).click();
  await page.getByRole('dialog').getByLabel('Batch').fill('P-12');
  await page.getByRole('dialog').getByRole('button', { name: 'Receive into stock' }).click();
  await expect(page.getByRole('dialog').getByText('2 kg arrived')).toBeVisible();
  await page.getByRole('dialog').getByRole('button', { name: 'Close' }).click();

  await go(page, 'Inventory');
  await expect(page.getByText('2 kg', { exact: true })).toBeVisible();
  await expect(page.getByText('Worth ₹640.00 at cost')).toBeVisible();

  // An order uses 2 × 150 g when the kitchen accepts it.
  const items = ((await (await page.request.get('/api/v1/menu/items')).json()) as { data: { id: string }[] }).data;
  const order = await call('post', '/orders', { branchId: first!.id, fulfilment: 'TAKEAWAY', lines: [{ menuItemId: items[0]!.id, quantity: 2 }] }, crypto.randomUUID());
  await call('post', `/orders/${order.id}/transitions`, { to: 'ACCEPTED', version: 1 });
  await page.reload();
  await expect(page.getByText('1.7 kg', { exact: true })).toBeVisible();
  await page.getByRole('tab', { name: 'History' }).click();
  await expect(page.getByText('Used by an order')).toBeVisible();
  await wellMade(page);

  // Delivery: a zone and an outside service, then a phone order.
  await go(page, 'Deliveries');
  await page.getByRole('tab', { name: 'Zones' }).click();
  await page.getByRole('button', { name: 'Add a zone' }).click();
  const zone = page.getByRole('dialog');
  await zone.getByLabel('Name').fill('Near');
  await zone.getByLabel('PIN codes').fill('560038');
  await zone.getByLabel('Fee, ₹').fill('30');
  await wellMade(page);
  await zone.getByRole('button', { name: 'Save' }).click();
  await page.getByRole('tab', { name: 'Partners' }).click();
  await page.getByRole('button', { name: 'Add a partner' }).click();
  const partner = page.getByRole('dialog');
  await partner.getByRole('button', { name: 'Outside service' }).click();
  await partner.getByLabel('Service').fill('Porter');
  await partner.getByLabel('Name on the dispatch list').fill('Porter');
  await partner.getByRole('button', { name: 'Save' }).click();
  await expect(page.getByText('Outside service: Porter')).toBeVisible();

  await page.goto('/restaurant/orders/new');
  await page.getByLabel('For', { exact: true }).selectOption({ label: 'Delivery' });
  await page.getByLabel("Guest's name").fill('Asha Rao');
  await page.getByLabel('Mobile number').fill('9876500001');
  await page.getByLabel('Street address').fill('4 Lake View Road');
  await page.getByLabel('City').fill('Bengaluru');
  await page.getByLabel('PIN code').fill('560038');
  await page.getByRole('button', { name: 'Add Paneer Tikka' }).click();
  await expect(page.getByRole('complementary', { name: 'This order' }).getByText('₹30.00')).toBeVisible();
  await wellMade(page);
  await page.getByRole('button', { name: 'Send to the kitchen' }).click();
  await expect(page.getByRole('article', { name: /Delivery, Confirmed/ })).toBeVisible();

  await go(page, 'Deliveries');
  const card = page.getByRole('article', { name: /^Delivery .*, Confirmed$/ });
  await expect(card.getByText('Collect ₹282.00')).toBeVisible(); // 240 + 12 GST + 30 delivery
  await card.getByLabel('Delivered by').selectOption({ label: 'Porter' });
  await card.getByRole('button', { name: /^Assign/ }).click();
  // Wait for the assignment to be saved before moving the order on, and take each version from the API.
  await expect(card.getByRole('button', { name: /^Assign/ })).toBeDisabled();
  const deliveries = async () => ((await (await page.request.get('/api/v1/deliveries')).json()) as { data: { orderId: string; partnerName?: string; version: number }[] }).data;
  await expect.poll(async () => (await deliveries())[0]?.partnerName).toBe('Porter');
  const id = (await deliveries())[0]!.orderId;
  for (const to of ['ACCEPTED', 'PREPARING', 'READY']) {
    const now = ((await (await page.request.get(`/api/v1/orders/${id}`)).json()) as { data: { version: number } }).data;
    await call('post', `/orders/${id}/transitions`, { to, version: now.version });
  }
  await page.reload();
  await page.getByRole('button', { name: /^Picked up/ }).click();
  await page.getByRole('button', { name: /^Delivered/ }).click();
  await expect(page.getByRole('article', { name: /Delivered$/ })).toBeVisible();

  // The cash comes back to the till, and the bill matches it.
  await go(page, 'Billing');
  await page.getByRole('button', { name: /^Make the bill for Delivery/ }).click();
  const bill = page.getByRole('region', { name: 'Bill' });
  await expect(bill.getByText('Total', { exact: true }).locator('..')).toHaveText('Total₹282.00');
  await bill.getByRole('button', { name: 'Mark as paid' }).click();
  await page.getByRole('dialog').getByRole('button', { name: 'Mark as paid' }).click();
  await expect(bill.getByText(/Tax invoice INV\d{4}-1/)).toBeVisible();
  await go(page, 'Deliveries');
  await expect(page.getByText(/No deliveries on the way/)).toBeVisible();
});
