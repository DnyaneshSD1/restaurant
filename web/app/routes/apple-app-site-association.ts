/**
 * Lets iOS open table codes and restaurant links in the customer app. Needs the app's ID as Apple shows it,
 * team ID then bundle ID: APPLE_APP_ID=ABCDE12345.com.platform.customer. Without it, links open here.
 */
export function loader() {
  const app = process.env.APPLE_APP_ID ?? '';
  if (!/^[A-Z0-9]{10}\.[A-Za-z0-9.-]+$/.test(app)) return new Response('Not set up', { status: 404 });
  const body = { applinks: { details: [{ appIDs: [app], components: [{ '/': '/q/*' }, { '/': '/r/*' }, { '/': '/restaurant/*' }] }] } };
  return Response.json(body, { headers: { 'Cache-Control': 'public, max-age=3600' } });
}
