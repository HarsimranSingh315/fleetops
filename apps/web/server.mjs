// FND-17 (#21, SEC-13): the only way the website runs (npm run dev / npm start). It is the trust boundary
// for the client's address: before Next.js sees a request, it removes any address headers the caller
// sent and sets its own, plus a token only this process knows, so the rate limiter can tell the header
// came from here. Next.js alone keeps a caller's X-Forwarded-For when it is present, so it can't be used.
import { randomBytes } from "node:crypto";
import { createServer } from "node:http";

import { BOUNDARY_HEADER, CLIENT_ADDRESS_HEADER, clientAddress, trustedProxiesFrom } from "./boundary.mjs";

const dev = process.argv.includes("--dev");
process.env.NODE_ENV ??= dev ? "development" : "production";
const trustedProxies = trustedProxiesFrom(process.env.FLEETOPS_TRUSTED_PROXIES);
const token = randomBytes(32).toString("hex");
// Read by the rate limiter in this same process (src/lib/rate-limit.ts).
process.env.FLEETOPS_BOUNDARY_TOKEN = token;

const { default: next } = await import("next");
const port = Number.parseInt(process.env.PORT ?? "3000", 10);
const app = next({ dev, port });
const handle = app.getRequestHandler();
await app.prepare();

createServer((request, response) => {
  const address = clientAddress(request.socket.remoteAddress, request.headers["x-forwarded-for"], trustedProxies);
  delete request.headers[CLIENT_ADDRESS_HEADER];
  delete request.headers[BOUNDARY_HEADER];
  request.headers[CLIENT_ADDRESS_HEADER] = address;
  request.headers[BOUNDARY_HEADER] = token;
  if (trustedProxies === 0) {
    // No proxy in front: what the caller wrote here is not an address anyone saw.
    request.headers["x-forwarded-for"] = address;
  }
  handle(request, response);
}).listen(port, () => {
  console.log(`FleetOps web on http://localhost:${port} (${dev ? "development" : "production"}, trusted proxies: ${trustedProxies})`);
});
