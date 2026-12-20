import { expect, newPhone, signInByCode, test, wellMade } from './support';

test('signed-out visitors return to the page they wanted', async ({ page, inbox }) => {
  await page.goto('/account');
  await expect(page).toHaveURL(/\/login\?next=%2Faccount/);
  await wellMade(page);
  await signInByCode(page, inbox, newPhone());
  await expect(page).toHaveURL('/account');
  await expect(page.getByText('This device')).toBeVisible();
  await wellMade(page);
});

test('a customer saves a name and consent, downloads their data and erases the account', async ({ page, inbox }) => {
  const phone = newPhone();
  await page.goto('/login');
  await signInByCode(page, inbox, phone);
  await page.getByLabel('Full name').fill('Ravi Kumar');
  await page.getByRole('button', { name: 'Save' }).click();
  await expect(page.getByText('Saved.')).toBeVisible();
  const offers = page.getByLabel('Send me offers from restaurants I have ordered from');
  await offers.click();
  await expect(offers).toBeChecked();
  await page.reload();
  await expect(page.getByLabel('Full name')).toHaveValue('Ravi Kumar');
  await expect(offers).toBeChecked();

  // A browser that comes back with only the long-lived cookie refreshes by itself.
  await page.context().clearCookies({ name: 'access' });
  await page.reload();
  await expect(page.getByLabel('Full name')).toHaveValue('Ravi Kumar');

  const download = page.waitForEvent('download');
  await page.getByRole('button', { name: 'Download my data' }).click();
  expect((await download).suggestedFilename()).toBe('my-data.json');

  await page.getByRole('button', { name: 'Erase my account' }).click();
  await page.getByRole('button', { name: 'Erase for good' }).click();
  await expect(page).toHaveURL('/');
  await page.goto('/account');
  await expect(page).toHaveURL(/\/login/);
});

test('public pages are complete without JavaScript and in both themes', async ({ browser }) => {
  for (const colorScheme of ['light', 'dark'] as const) {
    const context = await browser.newContext({ javaScriptEnabled: false, colorScheme });
    const page = await context.newPage();
    await page.goto('/');
    await expect(page.getByRole('heading', { level: 1 })).toBeVisible();
    await expect(page.locator('link[rel=canonical]')).toHaveAttribute('href', 'http://localhost:8000/');
    expect((await page.goto('/nothing-here'))?.status()).toBe(404);
    await expect(page.getByRole('heading', { level: 1 })).toHaveText('We could not find that page');
    await context.close();
  }
});
