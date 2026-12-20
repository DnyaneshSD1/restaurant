// What nginx does in compose: one address for the website and the API, so cookies are first-party.
import http from 'node:http';
import { randomInt } from 'node:crypto';

const port = Number(process.env.GATEWAY_PORT ?? 8000);
// A new address for each run, so limits counted for an earlier run do not apply.
const caller = `203.0.113.${randomInt(1, 255)}`;
http.createServer((req, res) => {
  const target = req.url.startsWith('/api/') ? 8080 : 3000;
  const onward = http.request({ port: target, path: req.url, method: req.method, headers: { ...req.headers, 'x-forwarded-for': caller, 'x-forwarded-proto': 'http' } }, (r) => {
    res.writeHead(r.statusCode, r.headers);
    r.pipe(res);
  });
  onward.on('error', () => { res.writeHead(502); res.end(); });
  req.pipe(onward);
}).listen(port, () => console.log(`Gateway on ${port}`));
