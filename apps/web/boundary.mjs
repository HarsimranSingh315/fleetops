// FND-17 (#21, SEC-13): which client address the website trusts. Plain JavaScript, because the
// boundary server (server.mjs) runs before Next.js and TypeScript. Tested in test/boundary.test.mts.
import { isIP } from "node:net";

/** Header names the boundary sets on every request (any value sent by the caller is removed first). */
export const CLIENT_ADDRESS_HEADER = "x-fleetops-client-address";
export const BOUNDARY_HEADER = "x-fleetops-boundary";

function normalize(address) {
  if (typeof address !== "string") {
    return null;
  }
  let value = address.trim();
  if (value.startsWith("::ffff:") && isIP(value.slice(7)) === 4) {
    value = value.slice(7);
  }
  return isIP(value) ? value : null;
}

/**
 * The address of the client as the outermost TRUSTED machine saw it.
 *  - trustedProxies = 0 (local development, CI, or no proxy): the connection's own address. Anything in
 *    X-Forwarded-For was written by the caller and is ignored.
 *  - trustedProxies = N: each proxy appends the address it received from, so the Nth entry from the right
 *    of X-Forwarded-For is the one the outermost trusted proxy saw. Entries further left are the caller's
 *    own claims and are ignored. A missing or malformed entry falls back to the connection's address.
 * Returns "unknown" if nothing usable is found (one shared, strict bucket).
 */
export function clientAddress(socketAddress, forwardedFor, trustedProxies) {
  const socket = normalize(socketAddress);
  const hops = Number.isInteger(trustedProxies) && trustedProxies > 0 ? trustedProxies : 0;
  if (hops === 0) {
    return socket ?? "unknown";
  }
  const header = Array.isArray(forwardedFor) ? forwardedFor.join(",") : forwardedFor ?? "";
  const entries = header.split(",").map((entry) => entry.trim()).filter((entry) => entry.length > 0);
  const seen = entries.length >= hops ? normalize(entries[entries.length - hops]) : null;
  return seen ?? socket ?? "unknown";
}

/** FLEETOPS_TRUSTED_PROXIES as a whole number of proxies (default 0); anything else is refused. */
export function trustedProxiesFrom(value) {
  if (value === undefined || value === "") {
    return 0;
  }
  if (!/^\d{1,2}$/.test(value)) {
    throw new Error("FLEETOPS_TRUSTED_PROXIES must be a whole number of proxies (0 when none)");
  }
  return Number.parseInt(value, 10);
}
