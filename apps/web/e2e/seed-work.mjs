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
const SOLO = "auth0|e2e-solo-owner";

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

/** A synthetic document upload (multipart), as the web app sends it. Synthetic bytes only. */
async function upload(sub, loadId, documentType, fileName, endpoint = "documents") {
  const headers = { Authorization: `Bearer ${await token(sub)}`, "FleetOps-Organization": organization, "Idempotency-Key": randomUUID() };
  const body = new FormData();
  body.set("documentType", documentType);
  body.set("file", new Blob([`%PDF-1.4\n% FleetOps synthetic ${documentType}\n%%EOF\n`], { type: "application/pdf" }), fileName);
  const response = await fetch(`${API}/api/v1/loads/${loadId}/${endpoint}`, { method: "POST", headers, body });
  if (!response.ok) throw new Error(`${sub} upload ${documentType}: HTTP ${response.status} ${(await response.text()).slice(0, 300)}`);
}

async function selectOrganization(sub, slug) {
  organization = null;
  const membership = (await api(sub, "GET", "/api/v1/me")).memberships.find((m) => m.organizationSlug === slug);
  if (!membership) throw new Error(`organization ${slug} is not provisioned for ${sub}`);
  organization = membership.organizationId;
}

async function customer(sub, name, currency, email) {
  const created = await api(sub, "POST", "/api/v1/customers", {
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
}

// One future window per load so drivers and trucks never overlap; events are in the past (not in the future).
let windowDay = 1;
/** A delivered load: the order, its customer, an assignment, dispatch and all four stop events. Returns the load. */
async function deliveredLoad(sub, owner, reference, customerId, daysAgo) {
  await api(sub, "POST", "/api/v1/orders", {
    reference,
    stops: [
      { type: "pickup", locationLabel: "Synthetic yard, Calgary" },
      { type: "delivery", locationLabel: "Synthetic DC, Red Deer" },
    ],
  });
  const load = (await api(sub, "GET", "/api/v1/loads")).find((l) => l.orderReference === reference);
  if (customerId)
    await api(owner, "PUT", `/api/v1/orders/${load.orderId}/customer`, {
      customerId,
    });
  const day = String(windowDay++).padStart(2, "0");
  const start = `2027-05-${day}T06:00`;
  const end = `2027-05-${day}T18:00`;
  const free = await api(sub, "GET", `/api/v1/resources/availability?start=${start}&end=${end}`);
  const driver = free.drivers.find((d) => d.status === "available");
  const truck = free.trucks.find((t) => t.status === "available");
  await api(sub, "POST", `/api/v1/loads/${load.loadId}/assignment`, {
    driverId: driver.id,
    truckId: truck.id,
    start,
    end,
  });
  await api(sub, "POST", `/api/v1/loads/${load.loadId}/dispatch`);
  const [pickup, delivery] = [...load.stops].sort((a, b) => a.sequence - b.sequence);
  const events = [
    [pickup, "arrived", 7],
    [pickup, "departed", 8],
    [delivery, "arrived", 12],
    [delivery, "departed", 13],
  ];
  for (const [stop, type, hour] of events) {
    await api(sub, "POST", `/api/v1/loads/${load.loadId}/stops/${stop.stopId}/events`, { type, occurredAt: localDaysAgo(daysAgo, hour) });
  }
  return { loadId: load.loadId, delivery: delivery.stopId };
}

const line = (amount, currency) => ({
  type: "line_haul",
  unitAmount: amount,
  currency,
  termsVersion: 1,
  taxable: false,
});
const toll = (amount, currency, description) => ({
  ...line(amount, currency),
  type: "toll",
  description,
});

async function main() {
  await selectOrganization(OWNER, "e2e-work");
  const memberOf = async (sub) => (await api(sub, "GET", "/api/v1/me")).memberships.find((m) => m.organizationId === organization).membershipId;
  const accountingMember = await memberOf(ACCOUNTING);

  const existing = await api(OWNER, "GET", "/api/v1/loads");
  if (existing.some((l) => l.orderReference.startsWith("SYN-W"))) {
    console.log("seed-work: already seeded");
    return;
  }

  const cadCustomer = await customer(OWNER, "Synthetic Prairie Grain Co.", "CAD", "billing@prairie-grain.example.test");
  const usdCustomer = await customer(OWNER, "Synthetic Summit Lumber Inc.", "USD", "ap@summit-lumber.example.test");

  const work = async (reference, customerId, daysAgo) => (await deliveredLoad(DISPATCHER, OWNER, reference, customerId, daysAgo)).loadId;
  const problem = (type, priority, billingImpact, summary) => ({
    type,
    priority,
    billingImpact,
    responsibleMembershipId: accountingMember,
    summary,
  });

  // POD missing (CAD), oldest.
  await work("SYN-W101", cadCustomer, 6);
  // A pending USD line haul proposed by dispatch (accounting approves).
  const w102 = await work("SYN-W102", usdCustomer, 5);
  await api(DISPATCHER, "POST", `/api/v1/loads/${w102}/charges`, line("1950.00", "USD"));
  // A billing hold on a CAD load with a pending line haul.
  const w103 = await work("SYN-W103", cadCustomer, 4);
  await api(DISPATCHER, "POST", `/api/v1/loads/${w103}/charges`, line("2620.00", "CAD"));
  await api(DISPATCHER, "POST", `/api/v1/loads/${w103}/problems`, problem("rate_dispute", "high", "hold", "Synthetic rate dispute"));
  // An open operational problem (no hold) on a USD load.
  const w104 = await work("SYN-W104", usdCustomer, 3);
  await api(DISPATCHER, "POST", `/api/v1/loads/${w104}/problems`, problem("damaged_freight", "critical", "none", "Synthetic damaged pallets"));
  await api(ACCOUNTING, "POST", `/api/v1/loads/${w104}/charges`, line("3220.00", "USD"));
  // No billing customer on the order.
  await work("SYN-W105", null, 2);
  // A CAD load with only the POD missing, newest.
  const w106 = await work("SYN-W106", cadCustomer, 1);
  await api(DISPATCHER, "POST", `/api/v1/loads/${w106}/charges`, line("1370.00", "CAD"));

  // PB-02 corrections: the largest amounts the API accepts (14 digits), so the panel is tested with long money.
  const w107 = await work("SYN-W107", usdCustomer, 1);
  await api(DISPATCHER, "POST", `/api/v1/loads/${w107}/charges`, line("987654321098.76", "USD"));
  await api(DISPATCHER, "POST", `/api/v1/loads/${w107}/charges`, {
    ...line("123456789012.34", "USD"),
    type: "fuel_surcharge",
  });

  // PB-02b.1 corrections (#190): loads with 9, 20 and 50 pending tolls, so no charge is ever silently dropped from
  // view. References start SYN-W2 so the older tests' "SYN-W10" searches never match them. No evidence on a toll,
  // so none is a possible duplicate of another.
  for (const [reference, count] of [
    ["SYN-W201", 9],
    ["SYN-W202", 20],
    ["SYN-W203", 50],
  ]) {
    const loadId = await work(reference, usdCustomer, 2);
    for (let n = 1; n <= count; n++) {
      await api(DISPATCHER, "POST", `/api/v1/loads/${loadId}/charges`, toll(`${10 + n}.00`, "USD", `Synthetic toll ${n} of ${count}`));
    }
  }
  // Rejected-charge recovery: an approved line haul and a proposed detention at delivery (accounting rejects it in
  // the browser test, then finds it again from the load and revises it).
  // Its own customer, so the browser test can update that customer's profile (and then the order's terms) without
  // touching the terms of any other seeded order.
  const recoveryCustomer = await customer(OWNER, "Synthetic Recovery Freight Ltd.", "USD", "ap@recovery-freight.example.test");
  const w211 = await deliveredLoad(DISPATCHER, OWNER, "SYN-W211", recoveryCustomer, 2);
  const haul = await api(DISPATCHER, "POST", `/api/v1/loads/${w211.loadId}/charges`, line("2100.00", "USD"));
  await api(ACCOUNTING, "POST", `/api/v1/loads/${w211.loadId}/charges/${haul.id}/approve`, { expectedVersion: haul.version });
  const detentionStart = new Date(Date.now() - 2 * 86_400_000);
  detentionStart.setUTCHours(18, 0, 0, 0);
  await api(DISPATCHER, "POST", `/api/v1/loads/${w211.loadId}/charges`, {
    type: "detention",
    quantity: "2",
    unitAmount: "75.00",
    currency: "USD",
    termsVersion: 1,
    taxable: false,
    evidence: {
      stopId: w211.delivery,
      start: detentionStart.toISOString(),
      end: new Date(detentionStart.getTime() + 2 * 3_600_000).toISOString(),
    },
  });
  // Withdraw, change amount and void: two pending tolls by dispatch and an approved line haul.
  const w212 = await work("SYN-W212", usdCustomer, 2);
  const haul212 = await api(DISPATCHER, "POST", `/api/v1/loads/${w212}/charges`, line("1800.00", "USD"));
  await api(ACCOUNTING, "POST", `/api/v1/loads/${w212}/charges/${haul212.id}/approve`, { expectedVersion: haul212.version });
  await api(DISPATCHER, "POST", `/api/v1/loads/${w212}/charges`, toll("41.00", "USD", "Synthetic toll to change"));
  await api(DISPATCHER, "POST", `/api/v1/loads/${w212}/charges`, toll("42.00", "USD", "Synthetic toll to withdraw"));

  // Charge management (#94): a delivered load with recorded stop times, a POD and a lumper receipt, and no charges
  // yet, for entering new charges, choosing evidence and the possible-duplicate check.
  const w213 = await work("SYN-W213", usdCustomer, 2);
  await upload(DISPATCHER, w213, "pod", "syn-w213-pod.pdf");
  // Accounting uploads receipts through /receipts (documents.upload_receipts), as in the product.
  await upload(ACCOUNTING, w213, "lumper_receipt", "syn-w213-lumper.pdf", "receipts");

  // PB-02b.2 problems and billing holds: SYN-W214 has a billing hold the owner set (so the owner may not release it)
  // and a delay dispatch reported; SYN-W215 has no problem yet (empty state, reporting one).
  const membershipOf = async (sub) => (await api(sub, "GET", "/api/v1/me")).memberships.find((m) => m.organizationId === organization).membershipId;
  const w214 = await work("SYN-W214", usdCustomer, 2);
  await api(OWNER, "POST", `/api/v1/loads/${w214}/problems`, {
    type: "rate_dispute",
    priority: "high",
    billingImpact: "hold",
    responsibleMembershipId: await membershipOf(OWNER),
    summary: "Synthetic: the customer disputes the agreed rate",
    evidenceDocumentId: null,
  });
  await api(DISPATCHER, "POST", `/api/v1/loads/${w214}/problems`, {
    type: "delay",
    priority: "normal",
    billingImpact: "none",
    responsibleMembershipId: await membershipOf(DISPATCHER),
    summary: "Synthetic: two hours late at delivery",
    evidenceDocumentId: null,
  });
  await work("SYN-W215", usdCustomer, 2);
  // PB-02b.3 documents and evidence: a delivered load with no documents yet (uploads, versions, refusals).
  await work("SYN-W216", usdCustomer, 2);
  // Edit conflicts during an upload (#202): a pending toll and an open delay that someone else changes meanwhile.
  const w218 = await work("SYN-W218", usdCustomer, 2);
  await api(DISPATCHER, "POST", `/api/v1/loads/${w218}/charges`, toll("41.00", "USD", "Synthetic toll two people change"));
  await api(DISPATCHER, "POST", `/api/v1/loads/${w218}/problems`, problem("delay", "normal", "none", "Synthetic: one hour late at delivery"));

  // Claims, so "My work" and "Waiting on others" have something: accounting takes the USD approval.
  const list = await api(ACCOUNTING, "GET", "/api/v1/work/action-required?size=200&q=SYN-W102");
  const pending = list.items.find((i) => i.loadReference === "SYN-W102" && i.code === "CHARGES_PENDING");
  if (pending)
    await api(ACCOUNTING, "POST", `/api/v1/work/items/${encodeURIComponent(pending.id)}/claim`, { expectedVersion: pending.assignmentVersion });
  console.log(`seed-work: ${list.total} action-required items for accounting; claimed ${pending ? 1 : 0}`);
}

// The sole-approver exception (#121): a carrier whose owner is the only person who can approve. The owner enters a
// line haul; the browser test turns the exception off and on through the API and approves it with a reason.
async function solo() {
  await selectOrganization(SOLO, "e2e-solo");
  if ((await api(SOLO, "GET", "/api/v1/loads")).some((l) => l.orderReference === "SYN-S301")) return;
  const usd = await customer(SOLO, "Synthetic Lone Pine Freight Buyer", "USD", "ap@lone-pine.example.test");
  const { loadId } = await deliveredLoad(SOLO, SOLO, "SYN-S301", usd, 2);
  await api(SOLO, "POST", `/api/v1/loads/${loadId}/charges`, line("1500.00", "USD"));
  console.log("seed-work: sole-approver carrier seeded");
}

main()
  .then(solo)
  .catch((error) => {
    console.error(`seed-work failed: ${error.message}`);
    process.exit(1);
  });
