import { expect, go, newGstin, openRestaurant, test, wellMade } from './support';

/**
 * Phase 6's exit test, as far as it runs without Razorpay: the owner moves to Elite during the trial, a bill is paid
 * part in cash and part by UPI, a refund comes out of the register with a credit note, the register closes, and Super
 * Admin creates an offer. Online payment, renewals, proration and webhooks are covered by the backend tests against a
 * Razorpay stand-in, because this test has no Razorpay account.
 */
test('an Elite till takes split payments, refunds from the register and closes it', async ({ page, browser, inbox }) => {
  test.setTimeout(180_000);
  const { office } = await openRestaurant(page, browser, inbox);

  // Elite, free during the trial.
  await go(page, 'Subscription');
  await expect(page.getByText(/Free trial of Pro/)).toBeVisible();
  await wellMade(page);
  await page.getByRole('button', { name: 'Choose Elite monthly' }).click();
  await expect(page.getByRole('dialog').getByText(/Changes during the trial are free/)).toBeVisible();
  await page.getByRole('dialog').getByRole('button', { name: 'Change plan' }).click();
  await expect(page.getByRole('heading', { name: 'Elite', exact: true })).toBeVisible();

  // The scene, through the API.
  const me = (await (await page.request.get('/api/v1/me')).json()) as { data: { csrfToken: string } };
  const call = async (method: 'post' | 'put', path: string, data: object, key?: string) => {
    const r = await page.request[method](`/api/v1${path}`, { data, headers: { 'X-CSRF-Token': me.data.csrfToken, ...(key ? { 'Idempotency-Key': key } : {}) } });
    expect(r.ok(), await r.text()).toBe(true);
    return ((await r.json()) as { data: { id: string } }).data;
  };
  const [first] = ((await (await page.request.get('/api/v1/branches')).json()) as { data: { id: string; address: object; name: string }[] }).data;
  const gst = await call('post', '/tax-registrations', { legalName: 'Spice House Private Limited', gstin: newGstin(), stateCode: '29', scheme: 'REGULAR' });
  await call('put', `/branches/${first!.id}`, { name: first!.name, address: first!.address, taxRegistrationId: gst.id, status: 'OPEN' });
  const mains = await call('post', '/menu/categories', { name: 'Mains', position: 0, visible: true });
  const thali = await call('post', '/menu/items', { categoryId: mains.id, name: 'Thali', diet: 'VEG', price: 20000, taxCode: 'RESTAURANT_5' });
  await call('post', '/orders', { branchId: first!.id, fulfilment: 'TAKEAWAY', lines: [{ menuItemId: thali.id, quantity: 1 }] }, crypto.randomUUID());

  // Cash needs the register.
  await go(page, 'Billing');
  await page.getByRole('button', { name: /^Make the bill for Takeaway/ }).click();
  const bill = page.getByRole('region', { name: 'Bill' });
  await expect(bill.getByRole('button', { name: 'Mark as paid' })).toBeHidden();
  await bill.getByRole('button', { name: 'Take payment' }).click();
  let dialog = page.getByRole('dialog');
  await dialog.getByLabel('Rupees').fill('100');
  await dialog.getByRole('button', { name: 'Record payment' }).click();
  await expect(dialog.getByText('Open the register at this branch before taking cash.')).toBeVisible();
  await dialog.getByRole('button', { name: 'Cancel' }).click();

  await go(page, 'Payments');
  await page.getByRole('tab', { name: 'Register' }).click();
  await page.getByLabel('Cash in the drawer, ₹').fill('500');
  await page.getByRole('button', { name: 'Open the register' }).click();
  await expect(page.getByRole('region', { name: 'Open register' })).toBeVisible();
  await wellMade(page);

  // ₹210 in two parts: ₹100 cash, then the rest by UPI.
  await go(page, 'Billing');
  await page.getByRole('button', { name: /^Order / }).first().click();
  await bill.getByRole('button', { name: 'Take payment' }).click();
  dialog = page.getByRole('dialog');
  await dialog.getByLabel('Rupees').fill('100');
  await dialog.getByRole('button', { name: 'Record payment' }).click();
  await expect(dialog.getByText('Cash payment of ₹100.00 taken.')).toBeVisible();
  await dialog.getByRole('button', { name: 'Take the rest' }).click();
  await expect(dialog.getByLabel('Rupees')).toHaveValue('110');
  await dialog.getByLabel('How it is paid').selectOption('UPI');
  await wellMade(page);
  await dialog.getByRole('button', { name: 'Record payment' }).click();
  await expect(dialog.getByText('UPI payment of ₹110.00 taken. The bill is paid.')).toBeVisible();
  await dialog.getByRole('button', { name: 'Done' }).click();
  await expect(bill.getByText(/Tax invoice INV\d{4}-1/)).toBeVisible();

  // ₹50 of the cash goes back, with a credit note.
  await go(page, 'Payments');
  await page.getByRole('button', { name: 'Refund the Cash payment of ₹100.00' }).click();
  dialog = page.getByRole('dialog');
  await dialog.getByLabel('Rupees to refund').fill('50');
  await dialog.getByLabel('Reason').fill('Missing sweet');
  await dialog.getByRole('button', { name: 'Refund' }).click();
  await expect(dialog.getByText(/Refunded ₹50.00. Credit note CN\d{4}-1./)).toBeVisible();
  await dialog.getByRole('button', { name: 'Done' }).click();

  // The register expects 500 + 100 − 50.
  await page.getByRole('tab', { name: 'Register' }).click();
  await expect(page.getByRole('region', { name: 'Open register' }).getByText('₹550.00')).toBeVisible();
  await page.getByRole('button', { name: 'Count and close' }).click();
  await page.getByRole('dialog').getByLabel('Cash counted, ₹').fill('550');
  await page.getByRole('dialog').getByRole('button', { name: 'Close the register' }).click();
  await expect(page.getByText('Matched')).toBeVisible();

  // Without the platform's Razorpay partner account, connecting is honestly not offered.
  await page.getByRole('tab', { name: 'Razorpay' }).click();
  await expect(page.getByText('Connecting a Razorpay account is not available on this platform yet.')).toBeVisible();
  await wellMade(page);

  // Super Admin creates an offer.
  await office.goto('/super-admin/billing');
  await office.getByRole('tab', { name: 'Offers' }).click();
  const code = `NEW${Date.now() % 100000}`;
  await office.getByLabel('Code').fill(code);
  await office.getByLabel('Starts').fill('2027-01-01T00:00');
  await office.getByLabel('Ends').fill('2027-01-31T23:59');
  await office.getByRole('button', { name: 'Create offer' }).click();
  await expect(office.getByText(code)).toBeVisible();
  await wellMade(office);
});
