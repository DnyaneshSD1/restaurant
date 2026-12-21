// What nginx does in compose: one address for the website and the API, so cookies are first-party.
import http from 'node:http';
import { randomInt } from 'node:crypto';

const port = Number(process.env.GATEWAY_PORT ?? 8000);
// A new address for each run, so limits counted for an earlier run do not apply.
const caller = `203.0.113.${randomInt(1, 255)}`;
const server = http.createServer((req, res) => {
  const target = req.url.startsWith('/api/') ? 8080 : 3000;
  const onward = http.request({ port: target, path: req.url, method: req.method, headers: { ...req.headers, 'x-forwarded-for': caller, 'x-forwarded-proto': 'http' } }, (r) => {
    res.writeHead(r.statusCode, r.headers);
    r.pipe(res);
  });
  onward.on('error', () => { res.writeHead(502); res.end(); });
  req.pipe(onward);
});
// Live updates: pass the WebSocket upgrade through to the API, as nginx does for /api/v1/live.
server.on('upgrade', (req, socket, head) => {
  const onward = http.request({ port: 8080, path: req.url, method: req.method, headers: { ...req.headers, 'x-forwarded-for': caller, 'x-forwarded-proto': 'http' } });
  onward.on('upgrade', (r, upstream, upstreamHead) => {
    socket.write(`HTTP/1.1 101 Switching Protocols\r\n${Object.entries(r.headers).map(([k, v]) => `${k}: ${v}`).join('\r\n')}\r\n\r\n`);
    if (upstreamHead.length) socket.write(upstreamHead);
    if (head.length) upstream.write(head);
    upstream.pipe(socket).pipe(upstream);
    upstream.on('error', () => socket.destroy());
    socket.on('error', () => upstream.destroy());
  });
  onward.on('response', (r) => { socket.end(`HTTP/1.1 ${r.statusCode} ${r.statusMessage}\r\n\r\n`); });
  onward.on('error', () => socket.destroy());
  onward.end();
});
server.listen(port, () => console.log(`Gateway on ${port}`));
