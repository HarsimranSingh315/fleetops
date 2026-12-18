// TEST ONLY (PB-02). Seeds SYNTHETIC work for the Action Required browser tests through the API's real commands:
// customers, orders, assignments, dispatch, stop events, charges, problems and claims. Each call runs as a synthetic
// member, with a token from the test sign-in server (POST /__test/access-token, TEST_OIDC_MINT=1, CI only).
// Never run against anything but the CI test stack. No real company, driver or customer data.
//
// Usage: node e2e/seed-work.mjs   (FLEETOPS_API_URL, default http://localhost:8080; TEST_OIDC_HTTP, default
//        http://localhost:4000). Expects organization e2e-work and its members provisioned by CI first.
import { randomUUID } from "node:crypto";

const API = process.env.FLEETOPS_API_URL ?? "http://localhost:8080";
const OIDC = process.env.TEST_OIDC_HTTP ?? "http://localhost:4000";
const OWNER = "auth0|e2e-work-owner";
const DISPATCHER = "auth0|e2e-work-dispatcher";
const ACCOUNTING = "auth0|e2e-work-accounting";

const tokens = new Map();
async function token(sub) {
  if (!tokens.has(sub)) {
    const response = await fetch(`${OIDC}/__test/access-token`, { method: "POST", body: JSON.stringify({ sub }) });
    if (!response.ok) throw new Error(`token for ${sub}: HTTP ${response.status}`);
    tokens.set(sub, (await response.json()).access_token);
  }
  return tokens.get(sub);
}

let organization = null;
async function api(sub, method, path, body) {
  const headers = { Authorization: `Bearer ${await token(sub)}`, Accept: "application/json" };
  if (organization) headers["FleetOps-Organization"] = organization;
  if (method !== "GET") headers["Idempotency-Key"] = randomUUID();
  if (body !== undefined) headers["Content-Type"] = "application/json";
  const response = await fetch(`${API}${path}`, { method, headers, body: body === undefined ? undefined : JSON.stringify(body) });
  const text = await response.text();
  if (!response.ok) throw new Error(`${sub} ${method} ${path}: HTTP ${response.status} ${text.slice(0, 400)}`);
  return text ? JSON.parse(text) : null;
}

/** A local time in the organization's zone, `days` ago, at `hour`:00 (always in the past, never in the future). */
function localDaysAgo(days, hour) {
  const date = new Date(Date.now() - days * 86_400_000);
  return `${date.toISOString().slice(0, 10)}T${String(hour).padStart(2, "0")}:00`;
}

async function main() {
  const me = await api(OWNER, "GET", "/api/v1/me");
  const membership = me.memberships.find((m) => m.organizationSlug === "e2e-work");
  if (!membership) throw new Error("organization e2e-work is not provisioned for the owner");
  organization = membership.organizationId;
  const memberOf = async (sub) => (await api(sub, "GET", "/api/v1/me")).memberships.find((m) => m.organizationId === organization).membershipId;
  const accountingMember = await memberOf(ACCOUNTING);

  const existing = await api(OWNER, "GET", "/api/v1/loads");
  if (existing.some((l) => l.orderReference.startsWith("SYN-W"))) {
    console.log("seed-work: already seeded");
    return;
  }

  const customer = async (name, currency, email) => {
    const created = await api(OWNER, "POST", "/api/v1/customers", {
      legalName: name,
      billingEmail: email,
      addressLine1: "1 Synthetic Way",
      city: "Calgary",
      region: "AB",
      postalCode: "T2P 0A1",
      country: "CA",
      billingCurrency: currency,
      paymentTermsDays: 30,
      requiredDocuments: ["pod"],
    });
    if (!created?.customerId) throw new Error(`customer ${name}: no customerId in the answer`);
    return created.customerId;
  };
  const cadCustomer = await customer("Synthetic Prairie Grain Co.", "CAD", "billing@prairie-grain.example.test");
  const usdCustomer = await customer("Synthetic Summit Lumber Inc.", "USD", "ap@summit-lumber.example.test");

  // One future window per load so drivers and trucks never overlap; events are in the past (not in the future).
  let windowDay = 1;
  async function deliveredLoad(reference, customerId, daysAgo) {
    await api(DISPATCHER, "POST", "/api/v1/orders", {
      reference,
      stops: [
        { type: "pickup", locationLabel: "Synthetic yard, Calgary" },
        { type: "delivery", locationLabel: "Synthetic DC, Red Deer" },
      ],
    });
    const load = (await api(DISPATCHER, "GET", "/api/v1/loads")).find((l) => l.orderReference === reference);
    if (customerId) await api(OWNER, "PUT", `/api/v1/orders/${load.orderId}/customer`, { customerId });
    const day = String(windowDay++).padStart(2, "0");
    const start = `2027-05-${day}T06:00`;
    const end = `2027-05-${day}T18:00`;
    const free = await api(DISPATCHER, "GET", `/api/v1/resources/availability?start=${start}&end=${end}`);
    const driver = free.drivers.find((d) => d.status === "available");
    const truck = free.trucks.find((t) => t.status === "available");
    await api(DISPATCHER, "POST", `/api/v1/loads/${load.loadId}/assignment`, { driverId: driver.id, truckId: truck.id, start, end });
    await api(DISPATCHER, "POST", `/api/v1/loads/${load.loadId}/dispatch`);
    const [pickup, delivery] = [...load.stops].sort((a, b) => a.sequence - b.sequence);
    const events = [
      [pickup, "arrived", 7],
      [pickup, "departed", 8],
      [delivery, "arrived", 12],
      [delivery, "departed", 13],
    ];
    for (const [stop, type, hour] of events) {
      await api(DISPATCHER, "POST", `/api/v1/loads/${load.loadId}/stops/${stop.stopId}/events`, {
        type,
        occurredAt: localDaysAgo(daysAgo, hour),
      });
    }
    return load.loadId;
  }

  const line = (amount, currency) => ({ type: "line_haul", unitAmount: amount, currency, termsVersion: 1, taxable: false });
  const problem = (type, priority, billingImpact, summary) => ({
    type,
    priority,
    billingImpact,
    responsibleMembershipId: accountingMember,
    summary,
  });

  // POD missing (CAD), oldest.
  await deliveredLoad("SYN-W101", cadCustomer, 6);
  // A pending USD line haul proposed by dispatch (accounting approves).
  const w102 = await deliveredLoad("SYN-W102", usdCustomer, 5);
  await api(DISPATCHER, "POST", `/api/v1/loads/${w102}/charges`, line("1950.00", "USD"));
  // A billing hold on a CAD load with a pending line haul.
  const w103 = await deliveredLoad("SYN-W103", cadCustomer, 4);
  await api(DISPATCHER, "POST", `/api/v1/loads/${w103}/charges`, line("2620.00", "CAD"));
  await api(DISPATCHER, "POST", `/api/v1/loads/${w103}/problems`, problem("rate_dispute", "high", "hold", "Synthetic rate dispute"));
  // An open operational problem (no hold) on a USD load.
  const w104 = await deliveredLoad("SYN-W104", usdCustomer, 3);
  await api(DISPATCHER, "POST", `/api/v1/loads/${w104}/problems`, problem("damaged_freight", "critical", "none", "Synthetic damaged pallets"));
  await api(ACCOUNTING, "POST", `/api/v1/loads/${w104}/charges`, line("3220.00", "USD"));
  // No billing customer on the order.
  await deliveredLoad("SYN-W105", null, 2);
  // A CAD load with only the POD missing, newest.
  const w106 = await deliveredLoad("SYN-W106", cadCustomer, 1);
  await api(DISPATCHER, "POST", `/api/v1/loads/${w106}/charges`, line("1370.00", "CAD"));

  // PB-02 corrections: the largest amounts the API accepts (14 digits), so the panel is tested with long money.
  const w107 = await deliveredLoad("SYN-W107", usdCustomer, 1);
  await api(DISPATCHER, "POST", `/api/v1/loads/${w107}/charges`, line("987654321098.76", "USD"));
  await api(DISPATCHER, "POST", `/api/v1/loads/${w107}/charges`, { ...line("123456789012.34", "USD"), type: "fuel_surcharge" });

  // Claims, so "My work" and "Waiting on others" have something: accounting takes the USD approval.
  const list = await api(ACCOUNTING, "GET", "/api/v1/work/action-required?size=200");
  const pending = list.items.find((i) => i.loadReference === "SYN-W102" && i.code === "CHARGES_PENDING");
  if (pending) await api(ACCOUNTING, "POST", `/api/v1/work/items/${encodeURIComponent(pending.id)}/claim`, { expectedVersion: pending.assignmentVersion });
  console.log(`seed-work: ${list.total} action-required items for accounting; claimed ${pending ? 1 : 0}`);
}

main().catch((error) => {
  console.error(`seed-work failed: ${error.message}`);
  process.exit(1);
});
