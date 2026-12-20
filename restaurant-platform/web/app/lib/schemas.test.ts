import { describe, expect, test } from 'vitest';
import { indianMobile, registration } from './schemas';
import { safeNext } from './session';

test.each(['9876543210', '98765 43210', '09876543210', '+91 98765-43210', '919876543210'])('%s is a valid mobile number', (v) => {
  expect(indianMobile.parse(v)).toBe('+919876543210');
});
test.each(['12345', '5876543210', '+1 415 555 0100', '98765432101', ''])('%s is refused', (v) => {
  expect(indianMobile.safeParse(v).success).toBe(false);
});

const good = { restaurantName: 'Spice House', ownerName: 'Asha Rao', ownerEmail: ' Asha@Example.com ', ownerPhone: '9876543210', address: { line1: '1 MG Road', city: 'Bengaluru', stateCode: '29', pinCode: '560001' }, cuisines: 'South Indian, , Tandoor ', gstin: '', fssaiLicence: '', plan: 'BASIC', cycle: 'MONTHLY' };
describe('registration', () => {
  test('cleans what people type', () => {
    expect(registration.parse(good)).toMatchObject({ ownerEmail: 'asha@example.com', ownerPhone: '+919876543210', cuisines: ['South Indian', 'Tandoor'], gstin: undefined });
  });
  test('a GSTIN must belong to the chosen state', () => {
    expect(registration.safeParse({ ...good, gstin: '29ABCDE1234F1Z5' }).success).toBe(true);
    const wrong = registration.safeParse({ ...good, gstin: '27ABCDE1234F1Z5' });
    expect(wrong.error?.issues[0]?.path).toEqual(['gstin']);
  });
  test('a PIN code never starts with zero', () => {
    expect(registration.safeParse({ ...good, address: { ...good.address, pinCode: '060001' } }).success).toBe(false);
  });
});
test.each([['/account', '/account'], ['//evil.test', null], ['/\\evil.test', null], ['https://evil.test', null], [null, null]])('after sign-in, %s leads to %s', (given, result) => {
  expect(safeNext(given)).toBe(result);
});
