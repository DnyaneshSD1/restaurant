/**
 * Lets Android open table codes and restaurant links in the customer app. Needs the SHA-256 fingerprint of the
 * key the Play Store signs the app with: ANDROID_APP_CERT_SHA256, several separated by commas. Without it, links open here.
 */
export function loader() {
  const prints = (process.env.ANDROID_APP_CERT_SHA256 ?? '').split(',').map((p) => p.trim().toUpperCase()).filter((p) => /^([0-9A-F]{2}:){31}[0-9A-F]{2}$/.test(p));
  if (prints.length === 0) return new Response('Not set up', { status: 404 });
  const body = [{ relation: ['delegate_permission/common.handle_all_urls'], target: { namespace: 'android_app', package_name: process.env.ANDROID_APP_ID ?? 'com.platform.customer', sha256_cert_fingerprints: prints } }];
  return Response.json(body, { headers: { 'Cache-Control': 'public, max-age=3600' } });
}
