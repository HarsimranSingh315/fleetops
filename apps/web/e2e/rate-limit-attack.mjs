// FND-17 (#21, SEC-13): the 10,000-attempt test. Runs in the rate-limit CI step against the production
// build with the real thresholds (and a short test window). Exits non-zero on any failed expectation.
//  1. 10,000 made-up sign-in callbacks from one address (127.0.0.2), each with forged forwarding headers:
//     at most the allowed number per window get through, every other answer is 429 with Retry-After,
//     no answer sets a session cookie and no session row is created.
//  2. The forged headers don't move the bucket: the next request from ANOTHER real address (127.0.0.3)
//     is not refused.
//  3. Guessing invitation tokens from one address (127.0.0.4): 10 tries, then 429.
import http from "node:http";
import { randomBytes } from "node:crypto";

import pg from "pg";

const BASE = { host: "127.0.0.1", port: Number(process.env.E2E_WEB_PORT ?? 3000) };
const ORIGIN = process.env.APP_BASE_URL ?? "http://localhost:3000";
const WINDOW_SECONDS = Number(process.env.FLEETOPS_TEST_RATE_LIMIT_WINDOW_SECONDS ?? 900);
const CALLBACK_LIMIT = 20;
const INVITATION_LIMIT = 10;
const admin = new pg.Pool({ connectionString: process.env.E2E_ADMIN_DATABASE_URL, max: 1 });
const agents = new Map();
const failures = [];

function expect(condition, message) {
  if (!condition) {
    failures.push(message);
    console.error(`FAIL: ${message}`);
  }
}

function agentFor(localAddress) {
  if (!agents.has(localAddress)) {
    agents.set(localAddress, new http.Agent({ keepAlive: true, maxSockets: 25, localAddress }));
  }
  return agents.get(localAddress);
}

function send(localAddress, method, path, headers = {}, body = null) {
  return new Promise((resolve, reject) => {
    const request = http.request({ ...BASE, method, path, agent: agentFor(localAddress), headers }, (response) => {
      response.resume();
      response.on("end", () => resolve({ status: response.statusCode, headers: response.headers }));
    });
    request.on("error", reject);
    if (body) {
      request.write(body);
    }
    request.end();
  });
}

function forgedHeaders() {
  const fake = () => `${1 + (randomBytes(1)[0] % 223)}.${randomBytes(1)[0]}.${randomBytes(1)[0]}.${randomBytes(1)[0]}`;
  return {
    "X-Forwarded-For": `${fake()}, ${fake()}`,
    "X-Real-IP": fake(),
    "x-fleetops-client-address": fake(),
    "x-fleetops-boundary": randomBytes(32).toString("hex"),
  };
}

async function sessions() {
  return (await admin.query("SELECT count(*)::int AS n FROM web_session.session")).rows[0].n;
}

const sessionsBefore = await sessions();

// 1. 10,000 made-up callbacks, 25 at a time.
const started = Date.now();
let allowed = 0;
let refused = 0;
let withoutRetryAfter = 0;
let sessionCookies = 0;
const statuses = {};
let next = 0;
async function worker() {
  while (next < 10_000) {
    const i = next++;
    const code = randomBytes(16).toString("hex");
    const answer = await send("127.0.0.2", "GET", `/auth/callback?code=${code}&state=${i}`, forgedHeaders());
    statuses[answer.status] = (statuses[answer.status] ?? 0) + 1;
    if (answer.status === 429) {
      refused += 1;
      if (!(Number(answer.headers["retry-after"]) > 0)) {
        withoutRetryAfter += 1;
      }
    } else {
      allowed += 1;
    }
    if ([].concat(answer.headers["set-cookie"] ?? []).some((cookie) => cookie.startsWith("__fleetops_session="))) {
      sessionCookies += 1;
    }
  }
}
await Promise.all(Array.from({ length: 25 }, worker));
const seconds = (Date.now() - started) / 1000;
const windows = Math.ceil(seconds / WINDOW_SECONDS) + 1;
console.log(`10,000 made-up callbacks in ${seconds.toFixed(1)} s: answers ${JSON.stringify(statuses)}`);
expect(allowed >= 1, "the first callbacks are let through to sign-in (and fail there)");
expect(allowed <= CALLBACK_LIMIT * windows, `at most ${CALLBACK_LIMIT} per window got through (got ${allowed} over at most ${windows} windows)`);
expect(refused >= 10_000 - CALLBACK_LIMIT * windows, `the rest were refused with 429 (got ${refused})`);
expect(withoutRetryAfter === 0, `every 429 says when to try again (${withoutRetryAfter} without Retry-After)`);
expect(sessionCookies === 0, `no answer set a session cookie (${sessionCookies} did)`);
expect((await sessions()) === sessionsBefore, "no session was created");

// 2. Another real address is counted on its own, whatever the forged headers said.
const other = await send("127.0.0.3", "GET", `/auth/callback?code=x&state=y`, forgedHeaders());
expect(other.status !== 429, `another address is not refused (got ${other.status})`);

// 3. Guessing invitation tokens.
const guesses = [];
for (let i = 0; i < INVITATION_LIMIT + 20; i++) {
  const token = randomBytes(32).toString("base64url").slice(0, 43);
  const answer = await send("127.0.0.4", "POST", "/api/session/invitations/open",
    { ...forgedHeaders(), Origin: ORIGIN, "Content-Type": "application/json" }, JSON.stringify({ token }));
  guesses.push(answer.status);
}
console.log(`invitation guesses: ${JSON.stringify(guesses)}`);
expect(guesses.slice(0, INVITATION_LIMIT).every((status) => status !== 429), "the first 10 guesses are handled");
expect(guesses.slice(INVITATION_LIMIT).every((status) => status === 429), "every guess after 10 is refused with 429");

await admin.end();
for (const agent of agents.values()) {
  agent.destroy();
}
if (failures.length > 0) {
  console.error(`${failures.length} expectation(s) failed`);
  process.exit(1);
}
console.log("SEC13_tenThousandAttemptsGetNoSession: passed");
