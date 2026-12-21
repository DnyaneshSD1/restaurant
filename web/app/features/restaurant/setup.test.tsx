import { screen, within } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { expect, test } from 'vitest';
import { toPaise, toRupees } from '~/lib/format';
import { branch, manager, mockApi, order, renderAt, waiter } from '~/test-utils';
import { Branches } from './branches';
import { Menu, nextMorning } from './menu';
import { RestaurantOverview } from './overview';
import { AuditLog, Settings, Support } from './settings';
import { Tables, tableState } from './tables';
import { Team } from './team';

const me = { 'GET /me': { data: manager }, 'GET /branches': { data: [branch] } };
const mains = { id: 'c1', name: 'Mains', position: 0, visible: true };
const dal = { id: 'dal', categoryId: 'c1', name: 'Dal', diet: 'VEG', allergens: [], price: 18000, taxCode: 'RESTAURANT_5', visible: true, variants: [], addonGroups: [], combo: [], schedules: [], version: 3 };
const menu = { ...me, 'GET /menu/categories': { data: [mains] }, 'GET /menu/items': { data: [dal] }, 'GET /menu/addon-groups': { data: [] }, 'GET /branches/b1/menu-items': { data: [] } };
const t1 = { id: 'tb1', branchId: 'b1', label: 'T1', seats: 4, active: true, assignedTo: [] };

test('rupees become paise exactly', () => {
  expect(['140', '140.5', '₹1,140.05', '1.1', '0'].map(toPaise)).toEqual([14000, 14050, 114005, 110, 0]);
  expect(['', 'free', '1.234', '-5'].map(toPaise)).toEqual([null, null, null, null]);
  expect([14000, 14050, 5].map(toRupees)).toEqual(['140', '140.50', '0.05']);
});
test('sold out today lasts until the coming morning', () => {
  expect(new Date(nextMorning(new Date(2026, 11, 20, 21, 0))).getDate()).toBe(21);
  expect(new Date(nextMorning(new Date(2026, 11, 20, 1, 0))).getDate()).toBe(20);
});

test('a new dish with sizes is saved in paise', async () => {
  const calls = mockApi({ ...menu, 'POST /menu/items': { status: 201, data: dal } });
  renderAt(<Menu />);
  await userEvent.click(await screen.findByRole('button', { name: 'Add an item to Mains' }));
  const form = within(screen.getByRole('dialog'));
  await userEvent.type(form.getByLabelText('Name'), 'Paneer Tikka');
  await userEvent.click(form.getByRole('button', { name: 'Add a size' }));
  await userEvent.type(form.getByLabelText('Size 1'), 'Half');
  await userEvent.type(form.getByLabelText('Price 1 (₹)'), '140.50');
  await userEvent.click(form.getByRole('button', { name: 'Add a rule' }));
  await userEvent.click(form.getByRole('button', { name: 'Sun' }));
  await userEvent.click(form.getByRole('button', { name: 'Save' }));
  await expect.poll(() => calls.find((c) => c.method === 'POST')?.body).toMatchObject({ categoryId: 'c1', name: 'Paneer Tikka', price: 14050, variants: [{ name: 'Half', price: 14050 }], schedules: [{ kind: 'AVAILABILITY', weekdays: [1, 2, 3, 4, 5, 6], starts: '08:00', ends: '11:00' }] });
  await expect.poll(() => screen.queryByRole('dialog')).toBeNull();
});
test('an edit sends the version, and removing asks twice', async () => {
  const calls = mockApi({ ...menu, 'PUT /menu/items/dal': { status: 409, code: 'CONFLICT', message: 'Someone else changed this item. Reload it and try again.' }, 'DELETE /menu/items/dal': {} });
  renderAt(<Menu />);
  await userEvent.click(await screen.findByRole('button', { name: 'Edit Dal' }));
  await userEvent.click(screen.getByRole('button', { name: 'Save' }));
  expect((await screen.findByRole('alert')).textContent).toContain('Someone else changed');
  expect(calls.find((c) => c.method === 'PUT')?.body).toMatchObject({ version: 3, price: 18000 });
  await userEvent.click(screen.getByRole('button', { name: 'Remove item' }));
  expect(calls.some((c) => c.method === 'DELETE')).toBe(false);
  await userEvent.click(screen.getByRole('button', { name: 'Yes, remove Dal' }));
  await expect.poll(() => calls.some((c) => c.method === 'DELETE')).toBe(true);
});
test('stock is set for one branch', async () => {
  const calls = mockApi({ ...menu, 'PUT /branches/b1/menu-items/dal': { data: {} } });
  renderAt(<Menu />);
  await userEvent.click(await screen.findByRole('button', { name: 'Stock and price of Dal' }));
  await userEvent.click(screen.getByLabelText('Not sold here'));
  await userEvent.type(screen.getByLabelText('Price here (₹)'), '200');
  await userEvent.click(screen.getByRole('button', { name: 'Save' }));
  await expect.poll(() => calls.find((c) => c.method === 'PUT')?.body).toEqual({ menuItemId: 'dal', price: 20000, available: false });
});
test('a failed import lists the rows', async () => {
  const calls = mockApi({ ...menu, 'POST /menu/import': { data: { created: 0, updated: 0, problems: [{ row: 3, message: 'Price must be a number such as 140 or 140.50' }] } } });
  renderAt(<Menu />);
  await userEvent.click(await screen.findByRole('button', { name: 'Import' }));
  const dialog = within(screen.getByRole('dialog'));
  await userEvent.upload(dialog.getByLabelText('CSV file'), new File(['category,name\nMains,Dal'], 'menu.csv', { type: 'text/csv' }));
  await userEvent.click(dialog.getByRole('button', { name: 'Import' }));
  expect((await dialog.findByRole('alert')).textContent).toContain('Row 3: Price must be a number');
  expect(calls.find((c) => c.path === '/menu/import')?.body).toBe('category,name\nMains,Dal');
  expect(calls.find((c) => c.path === '/menu/import')?.headers.get('Content-Type')).toBe('text/csv');
});

test('a table shows where its order is', () => {
  const at = { ...order, tableLabel: 'T1' };
  expect(tableState(t1, [])).toBe('FREE');
  expect(tableState({ ...t1, openSessionId: 's' }, [])).toBe('SEATED');
  expect(tableState(t1, [at, { ...at, status: 'READY' }])).toBe('READY');
  expect(tableState({ ...t1, branchId: 'b2' }, [at])).toBe('FREE');
});
test('a table gets its QR code, and guests leaving is recorded', async () => {
  const codes: object[] = [];
  const calls = mockApi({ ...me, 'GET /tables': { data: [{ ...t1, openSessionId: 's1' }] }, 'GET /orders': { data: [] }, 'GET /members': { data: [] }, 'GET /qr-codes': () => ({ data: codes }),
    'POST /qr-codes': () => { const c = { id: 'q1', tableId: 'tb1', branchId: 'b1', url: 'http://x/q/1', pngUrl: '/a.png', pdfUrl: '/a.pdf' }; codes.push(c); return { status: 201, data: c }; },
    'POST /tables/tb1/clear': { status: 409, code: 'CONFLICT', message: 'This table still has open orders. Complete or cancel them first.' } });
  renderAt(<Tables />);
  await userEvent.click(await screen.findByRole('button', { name: /T1/ }));
  const dialog = within(screen.getByRole('dialog'));
  await userEvent.click(await dialog.findByRole('button', { name: 'Make a QR code' }));
  expect((await dialog.findByRole('link', { name: 'Card to print (PDF)' })).getAttribute('href')).toBe('/a.pdf');
  expect(calls.find((c) => c.path === '/qr-codes' && c.method === 'POST')?.body).toEqual({ tableId: 'tb1', foreground: '#000000', logo: false });
  await userEvent.click(dialog.getByRole('button', { name: 'Guests have left' }));
  expect((await dialog.findByRole('alert')).textContent).toContain('still has open orders');
});
test('a waiter sees tables without the editing tools', async () => {
  mockApi({ 'GET /me': { data: waiter }, 'GET /branches': { data: [branch] }, 'GET /tables': { data: [t1] }, 'GET /orders': { data: [] } });
  renderAt(<Tables />);
  await userEvent.click(await screen.findByRole('button', { name: /T1/ }));
  expect(screen.getByRole('link', { name: 'New order' }).getAttribute('href')).toBe('/restaurant/orders/new?table=tb1');
  expect(screen.queryByRole('button', { name: /Edit table|Add a table|QR/ })).toBeNull();
});

const role = { id: 'r1', code: 'WAITER', name: 'Waiter', homeScreen: 'WAITER', allBranches: false, permissions: ['order.view', 'order.create'], standard: true };
const ravi = { id: 'm1', fullName: 'Ravi', phone: '+919876500000', roleId: 'r1', roleName: 'Waiter', branchIds: ['b1'], status: 'ACTIVE', grants: [], denials: [], isMe: false, version: 2 };
const team = { ...me, 'GET /members': { data: [ravi] }, 'GET /roles': { data: [role] }, 'GET /invitations': { data: [] }, 'GET /permissions': { data: [{ code: 'order.create', description: 'Submit and edit an order' }, { code: 'menu.manage', description: 'Edit the menu and prices' }] } };
test('an invitation goes to a phone number at the only branch', async () => {
  const calls = mockApi({ ...team, 'POST /invitations': { status: 201, data: {} } });
  renderAt(<Team />);
  await screen.findByText('Ravi');
  await screen.findByRole('heading', { name: 'Roles' });
  await userEvent.click(screen.getByRole('button', { name: 'Invite someone' }));
  await userEvent.type(screen.getByLabelText('Mobile number or email'), '12345');
  await userEvent.click(screen.getByRole('button', { name: 'Send invitation' }));
  expect((await screen.findByRole('alert')).textContent).toContain('10-digit');
  await userEvent.clear(screen.getByLabelText('Mobile number or email'));
  await userEvent.type(screen.getByLabelText('Mobile number or email'), '98765 43210');
  await userEvent.click(screen.getByRole('button', { name: 'Send invitation' }));
  await expect.poll(() => calls.find((c) => c.method === 'POST')?.body).toEqual({ phone: '+919876543210', roleId: 'r1', branchIds: ['b1'] });
});
test('only differences from the role are saved', async () => {
  const calls = mockApi({ ...team, 'PATCH /members/m1': { data: ravi } });
  renderAt(<Team />);
  await userEvent.click(await screen.findByRole('button', { name: 'Change Ravi' }));
  await userEvent.click(screen.getByText('What this person may do'));
  await userEvent.click(await screen.findByLabelText('Edit the menu and prices'));
  await userEvent.click(screen.getByLabelText('Submit and edit an order'));
  await userEvent.click(screen.getByLabelText('Submit and edit an order'));
  await userEvent.click(screen.getByRole('button', { name: 'Save' }));
  await expect.poll(() => calls.find((c) => c.method === 'PATCH')?.body).toEqual({ version: 2, roleId: 'r1', branchIds: ['b1'], status: 'ACTIVE', grants: ['menu.manage'], denials: [] });
});

test('opening a branch says what it costs and needs a registration from the same state', async () => {
  const calls = mockApi({ ...me, 'GET /branches': { data: [{ ...branch, status: 'DRAFT', taxRegistrationId: undefined }] }, 'GET /tax-registrations': { data: [{ id: 'tax1', legalName: 'Spice', gstin: '29ABCDE1234F1Z5', stateCode: '29', scheme: 'REGULAR' }, { id: 'tax2', legalName: 'Spice', gstin: '27ABCDE1234F1Z5', stateCode: '27', scheme: 'REGULAR' }] }, 'PUT /branches/b1': { data: branch } });
  renderAt(<Branches />);
  await userEvent.click(await screen.findByRole('button', { name: 'Edit Indiranagar' }));
  await userEvent.selectOptions(screen.getByLabelText('Status'), 'OPEN');
  expect(screen.getByText(/counts towards your subscription/)).toBeTruthy();
  await screen.findByRole('option', { name: '29ABCDE1234F1Z5' });
  expect(screen.queryByRole('option', { name: '27ABCDE1234F1Z5' })).toBeNull();
  await userEvent.selectOptions(screen.getByLabelText('GST registration'), 'tax1');
  await userEvent.click(screen.getByRole('button', { name: 'Add hours on Monday' }));
  await userEvent.click(screen.getByRole('button', { name: 'Save' }));
  await expect.poll(() => calls.find((c) => c.method === 'PUT')?.body).toMatchObject({ status: 'OPEN', taxRegistrationId: 'tax1', hours: [{ weekday: 1, opens: '11:00', closes: '23:00' }] });
});
test('settings save the profile and refuse a file that is not a picture', async () => {
  const restaurant = { id: 't1', slug: 's', name: 'Spice House', cuisines: ['Tandoor'], status: 'ACTIVE' };
  const calls = mockApi({ ...me, 'GET /restaurant': { data: restaurant }, 'GET /tax-registrations': { data: [] }, 'PATCH /restaurant': { data: restaurant }, 'POST /uploads': { status: 201, data: { id: 'up1', url: '/x' } } });
  renderAt(<Settings />);
  const cuisines = await screen.findByLabelText('Cuisines');
  await userEvent.clear(cuisines);
  await userEvent.type(cuisines, 'Tandoor, Chaat');
  await userEvent.upload(screen.getByLabelText('Logo'), new File(['x'], 'a.png', { type: 'image/png' }));
  await userEvent.click(screen.getByRole('button', { name: 'Save' }));
  expect(await screen.findByText('Saved.')).toBeTruthy();
  expect(calls.find((c) => c.method === 'PATCH')?.body).toEqual({ name: 'Spice House', cuisines: ['Tandoor', 'Chaat'], logoUploadId: 'up1' });
  expect(calls.find((c) => c.path === '/uploads')?.headers.get('Content-Type')).toBe('image/png');
});
test('support and the audit log speak plainly', async () => {
  const calls = mockApi({ 'GET /support-tickets': { data: [{ id: 's1', subject: 'Printer', body: 'x', status: 'WAITING', createdAt: '2026-12-20T10:00:00Z' }] }, 'POST /support-tickets': { status: 201, data: {} }, 'GET /audit-log': { data: [{ at: '2026-12-20T10:00:00Z', actorKind: 'PLATFORM_ADMIN', action: 'Opened restaurant data', entity: 'tenant', entityId: 't1', reason: 'Support ticket 4' }] } });
  renderAt(<><Support /><AuditLog /></>);
  expect(await screen.findByText(/Waiting for you/)).toBeTruthy();
  expect((await screen.findByText('Opened restaurant data')).parentElement?.textContent).toBe('Opened restaurant data by the platform teamSupport ticket 4');
  await userEvent.type(screen.getByLabelText('Subject'), 'Menu');
  await userEvent.type(screen.getByLabelText('What happened?'), 'It is empty');
  await userEvent.click(screen.getByRole('button', { name: 'Send' }));
  await expect.poll(() => calls.find((c) => c.method === 'POST')?.body).toEqual({ subject: 'Menu', body: 'It is empty' });
});
test('the overview lists what is left before the first order', async () => {
  mockApi({ ...me, 'GET /me/entitlements': { data: { plan: 'PRO', subscriptionStatus: 'TRIAL', features: [] } }, 'GET /tables': { data: [] }, 'GET /menu/items': { data: [dal] }, 'GET /qr-codes': { data: [] }, 'GET /orders': { data: [] } });
  renderAt(<RestaurantOverview me={manager} />);
  const steps = within(await screen.findByRole('region', { name: 'Getting ready' })).getAllByRole('listitem').map((l) => l.textContent);
  expect(steps).toEqual(['Open a branchDone', 'Add your menuDone', 'Add your tablesTo do', 'Make a QR code for a tableTo do', 'Place a test orderTo do']);
});
