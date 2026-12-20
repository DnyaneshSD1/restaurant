import { expect, fillRegistration, newEmail, newName, newPhone, signInByCode, superAdmin, test, wellMade } from './support';

test('an owner registers, Super Admin approves, and the restaurant opens', async ({ page, browser, inbox }) => {
  const [phone, email, name] = [newPhone(), newEmail('owner'), newName('Spice House')];
  await page.goto('/register');
  await signInByCode(page, inbox, phone);
  await fillRegistration(page, name, email);
  await wellMade(page);
  await page.getByRole('button', { name: 'Send registration' }).click();
  await expect(page.getByText(`${name} is waiting for approval.`)).toBeVisible();

  const office = await (await browser.newContext()).newPage();
  await superAdmin(office, inbox);
  await wellMade(office);
  await office.getByRole('link', { name: 'Registrations', exact: true }).click();
  await wellMade(office);
  while (!(await office.getByRole('button', { name: `Approve ${name}` }).isVisible())) {
    await office.getByRole('button', { name: 'Show more' }).click();
    await office.waitForLoadState('networkidle');
  }
  await office.getByRole('button', { name: `Approve ${name}` }).click();
  await expect(office.getByRole('heading', { name })).toBeHidden();

  await page.reload();
  await page.getByRole('button', { name: 'Open your restaurant' }).click();
  await expect(page.getByRole('heading', { name })).toBeVisible();
  await expect(page.getByText('Pro plan, free trial')).toBeVisible();
  await expect(page.getByRole('listitem').filter({ hasText: 'Online payments' })).toContainText('Locked. Needs Elite');
  await wellMade(page);

  // The address in the form is proved by a link, which also sets a password for it.
  const away = await (await browser.newContext()).newPage();
  await away.goto(await inbox.link(email));
  await away.getByLabel('New password').fill('spices from the coast');
  await away.getByLabel('Type it again').fill('spices from the coast');
  await away.getByRole('button', { name: 'Save password' }).click();
  await away.getByRole('link', { name: 'Sign in' }).click();
  await away.getByRole('button', { name: 'Email' }).click();
  await away.getByLabel('Email').fill(email);
  await away.getByLabel('Password').fill('spices from the coast');
  await away.getByRole('button', { name: 'Sign in' }).click();
  await expect(away.getByRole('heading', { name })).toBeVisible();
});

test('Super Admin adds a restaurant, suspends it, and its owner is signed out', async ({ page, browser, inbox }) => {
  const [email, name] = [newEmail('owner'), newName('Coastal Kitchen')];
  await superAdmin(page, inbox);
  await page.goto('/super-admin/restaurants/new');
  await fillRegistration(page, name, email);
  await page.getByLabel('Mobile number').fill(newPhone());
  await page.getByRole('button', { name: 'Create and invite the owner' }).click();
  await expect(page.getByRole('heading', { name })).toBeVisible();

  const guest = await (await browser.newContext()).newPage();
  const invitation = await inbox.link(email);
  await guest.goto(invitation);
  await expect(guest).toHaveURL('/invite'); // the token is gone from the address bar
  await wellMade(guest);
  await guest.getByLabel('Your name').fill('Meera Nair');
  await guest.getByLabel('New password').fill('fresh fish every day');
  await guest.getByLabel('Type it again').fill('fresh fish every day');
  await guest.getByRole('button', { name: 'Join' }).click();
  await expect(guest.getByRole('heading', { name })).toBeVisible();

  await page.getByRole('button', { name: `Suspend ${name}` }).click();
  await page.getByLabel('Reason').fill('Licence expired');
  await page.getByRole('dialog').getByRole('button', { name: 'Suspend' }).click();
  await expect(page.getByRole('button', { name: `Reactivate ${name}` })).toBeVisible();
  await guest.reload();
  await expect(guest.getByRole('heading', { name: 'Sign in' })).toBeVisible();

  await page.goto('/super-admin/audit-log');
  await expect(page.getByText('Licence expired').first()).toBeVisible();
  await wellMade(page);
});
