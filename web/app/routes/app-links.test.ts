import { afterEach, expect, test, vi } from 'vitest';
import { loader as apple } from './apple-app-site-association';
import { loader as android } from './assetlinks';

afterEach(() => vi.unstubAllEnvs());
const print = Array.from({ length: 32 }, () => 'AB').join(':');

test('app links are published only once the store details are set', async () => {
  expect(android().status).toBe(404);
  expect(apple().status).toBe(404);
  vi.stubEnv('ANDROID_APP_CERT_SHA256', `${print.toLowerCase()}, nonsense`);
  vi.stubEnv('APPLE_APP_ID', 'ABCDE12345.com.platform.customer');
  expect(await android().json()).toEqual([{ relation: ['delegate_permission/common.handle_all_urls'], target: { namespace: 'android_app', package_name: 'com.platform.customer', sha256_cert_fingerprints: [print] } }]);
  expect(await apple().json()).toMatchObject({ applinks: { details: [{ appIDs: ['ABCDE12345.com.platform.customer'] }] } });
  vi.stubEnv('APPLE_APP_ID', 'not an id');
  expect(apple().status).toBe(404);
});
