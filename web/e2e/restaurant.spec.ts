import { type Browser, type Page } from '@playwright/test';
import { expect, fillRegistration, newEmail, newName, newPhone, signInByCode, superAdmin, test, wellMade } from './support';

const PASSWORD = 'spices from the coast';

/** An owner with a fresh, approved restaurant, signed in to the portal. */
async function openRestaurant(page: Page, browser: Browser, inbox: Parameters<typeof superAdmin>[1]) {
  const [email, name] = [newEmail('owner'), newName('Spice House')];
  const office = await (await browser.newContext()).newPage();
  await superAdmin(office, inbox);
  await office.goto('/super-admin/restaurants/new');
  await fillRegistration(office, name, email);
  await office.getByLabel('Mobile number').fill(newPhone());
  await office.getByRole('button', { name: 'Create and invite the owner' }).click();
  await expect(office.getByRole('heading', { name })).toBeVisible();
  await page.goto(await inbox.link(email));
  await page.getByLabel('Your name').fill('Asha Rao');
  await page.getByLabel('New password').fill(PASSWORD);
  await page.getByLabel('Type it again').fill(PASSWORD);
  await page.getByRole('button', { name: 'Join' }).click();
  await expect(page.getByRole('heading', { name })).toBeVisible();
  return { name, office };
}
const go = (page: Page, link: string) => page.getByRole('navigation', { name: 'Main' }).getByRole('link', { name: link, exact: true }).click();

test('an owner sets up a branch, menu, tables and QR codes, and a guest’s order reaches the kitchen', async ({ page, browser, inbox }, info) => {
  test.setTimeout(120_000);
  const { name } = await openRestaurant(page, browser, inbox);
  const steps = page.getByRole('region', { name: 'Getting ready' });
  await expect(steps.getByText('To do')).toHaveCount(5);
  await wellMade(page);

  await go(page, 'Branches');
  await page.getByRole('button', { name: 'Edit Main' }).click();
  await page.getByLabel('Status').selectOption('OPEN');
  await page.getByLabel('GST registration').selectOption({ index: 1 });
  await page.getByRole('button', { name: 'Add hours on Monday' }).click();
  await wellMade(page);
  await page.getByRole('button', { name: 'Save' }).click();
  await expect(page.getByText('Open, 1 MG Road, Bengaluru')).toBeVisible();

  await go(page, 'Menu');
  await page.getByRole('button', { name: 'Import' }).click();
  await page.getByLabel('CSV file').setInputFiles({ name: 'menu.csv', mimeType: 'text/csv', buffer: Buffer.from('category,name,description,diet,price\nMains,Dal,Yellow lentils,veg,180\nMains,Biryani,,non-veg,320.50\n') });
  await page.getByRole('dialog').getByRole('button', { name: 'Import' }).click();
  await expect(page.getByText('2 added, 0 updated.')).toBeVisible();
  await page.getByRole('button', { name: 'Close' }).click();
  await page.getByRole('button', { name: 'Add an item to Mains' }).click();
  await page.getByLabel('Name', { exact: true }).fill('Paneer Tikka');
  await page.getByRole('button', { name: 'Add a size' }).click();
  await page.getByLabel('Size 1', { exact: true }).fill('Full');
  await page.getByLabel('Price 1 (₹)').fill('240');
  await wellMade(page);
  await page.getByRole('button', { name: 'Save' }).click();
  await expect(page.getByRole('heading', { name: 'Paneer Tikka' })).toBeVisible();
  await page.getByRole('button', { name: 'Stock and price of Biryani' }).click();
  await page.getByLabel('Sold out until tomorrow morning').check();
  await page.getByRole('button', { name: 'Save' }).click();
  await expect(page.getByText('sold out')).toBeVisible();
  await wellMade(page);
  const download = page.waitForEvent('download');
  await page.getByRole('link', { name: 'Export' }).click();
  expect((await download).suggestedFilename()).toBe('menu.csv');

  await go(page, 'Tables and QR');
  await page.getByRole('button', { name: 'Add a table to Main' }).click();
  await page.getByLabel('Number or name').fill('T1');
  await page.getByRole('button', { name: 'Save' }).click();
  await page.getByRole('button', { name: /^T1/ }).click();
  const table = page.getByRole('dialog');
  await table.getByRole('button', { name: 'Make a QR code' }).click();
  await expect(table.getByRole('img', { name: 'QR code' })).toBeVisible();
  await expect.poll(() => table.getByRole('img', { name: 'QR code' }).evaluate((i: HTMLImageElement) => i.naturalWidth)).toBe(1024);
  await wellMade(page);
  const codes = (await (await page.request.get('/api/v1/qr-codes')).json()) as { data: { url: string }[] };
  await table.getByRole('button', { name: 'Close' }).click();

  const guest = await (await browser.newContext({ ...info.project.use })).newPage();
  await guest.goto(codes.data[0]!.url);
  await expect(guest.getByRole('heading', { name })).toBeVisible();
  await expect(guest.getByText('Dal')).toBeHidden();
  await wellMade(guest);
  await signInByCode(guest, inbox, newPhone());
  await expect(guest.getByText('You are at table T1')).toBeVisible();
  await expect(guest.getByText('Sold out')).toBeVisible();
  await guest.getByRole('button', { name: 'Add Dal' }).click();
  await guest.getByRole('button', { name: 'Add Paneer Tikka' }).click();
  await guest.getByRole('button', { name: 'Add for ₹240.00' }).click();
  await expect(guest.getByText('Review 2 items')).toBeVisible();
  // The restaurant registered without a GSTIN, so it may not charge GST.
  await expect(guest.getByRole('definition').filter({ hasText: '₹420.00' }).last()).toBeVisible();
  await wellMade(guest);
  await guest.getByRole('button', { name: 'Place order' }).click();
  await expect(guest.getByText('Sent. Waiting for the restaurant')).toBeVisible();

  await go(page, 'Orders');
  const ticket = page.getByRole('article');
  await expect(ticket).toHaveCount(1);
  await wellMade(page);
  for (const [action, word] of [['Confirm', 'Confirmed'], ['Accept', 'Accepted by the kitchen'], ['Start cooking', 'Being prepared'], ['Mark ready', 'Ready']] as const) {
    await ticket.getByRole('button', { name: action }).click();
    await expect(ticket.getByRole('banner').or(ticket.locator('header')).getByText(word, { exact: true })).toBeVisible();
  }
  await expect(guest.getByRole('heading', { name: 'Ready' })).toBeVisible({ timeout: 15_000 });
  await ticket.getByRole('button', { name: 'Complete' }).click();
  await expect(page.getByText('No open orders.')).toBeVisible();
  await page.goto('/restaurant/dashboard');
  await expect(page.getByRole('heading', { name })).toBeVisible();
  await expect(page.getByText('What your plan includes')).toBeVisible();
  await expect(steps).toBeHidden();
});

test('an invited waiter takes an order and sees only a waiter’s tools', async ({ page, browser, inbox }, info) => {
  test.setTimeout(120_000);
  await openRestaurant(page, browser, inbox);
  // The scene is set through the API; the first test covers these screens.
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
  await call('post', '/tables', { branchId: first!.id, label: 'T1', seats: 4, active: true });

  await go(page, 'Employees');
  const email = newEmail('ravi');
  await page.getByRole('button', { name: 'Invite someone' }).click();
  await page.getByLabel('Mobile number or email').fill(email);
  await page.getByLabel('Role', { exact: true }).selectOption({ label: 'Waiter' });
  await expect(page.getByRole('checkbox', { name: 'Main' })).toBeChecked();
  await wellMade(page);
  await page.getByRole('button', { name: 'Send invitation' }).click();
  await expect(page.getByRole('region', { name: 'Open invitations' }).getByText(email)).toBeVisible();

  const waiter = await (await browser.newContext({ ...info.project.use })).newPage();
  await waiter.goto(await inbox.link(email));
  await waiter.getByLabel('Your name').fill('Ravi Kumar');
  await waiter.getByLabel('New password').fill(PASSWORD);
  await waiter.getByLabel('Type it again').fill(PASSWORD);
  await waiter.getByRole('button', { name: 'Join' }).click();
  await expect(waiter.getByRole('heading', { name: 'Orders' })).toBeVisible();
  await expect(waiter.getByRole('link', { name: 'Settings' })).toBeHidden();
  await waiter.getByRole('link', { name: 'New order' }).click();
  await waiter.getByLabel('For', { exact: true }).selectOption({ label: 'Table T1' });
  await waiter.getByRole('button', { name: 'Add Dal' }).click();
  await wellMade(waiter);
  await waiter.getByRole('button', { name: 'Send to the kitchen' }).click();
  const ticket = waiter.getByRole('article', { name: /Table T1, Confirmed/ });
  await expect(ticket).toBeVisible();
  await expect(ticket.getByRole('button', { name: 'Accept' })).toBeHidden();

  // Turning someone off signs them out at once.
  await page.reload();
  await page.getByRole('button', { name: 'Change Ravi Kumar' }).click();
  await wellMade(page);
  await page.getByLabel('Works here').uncheck();
  await page.getByRole('button', { name: 'Save' }).click();
  await expect(page.getByText('No longer works here')).toBeVisible();
  await waiter.reload();
  await expect(waiter.getByRole('heading', { name: 'Sign in' })).toBeVisible();

  await go(page, 'Support');
  await page.getByLabel('Subject').fill('Printer');
  await page.getByLabel('What happened?').fill('It prints twice');
  await page.getByRole('button', { name: 'Send' }).click();
  await expect(page.getByText('You can follow it below')).toBeVisible();
  await go(page, 'Audit log');
  await expect(page.getByText('Changed an employee')).toBeVisible();
  await go(page, 'Settings');
  await expect(page.getByLabel('Restaurant name')).toBeVisible();
  await wellMade(page);
});
