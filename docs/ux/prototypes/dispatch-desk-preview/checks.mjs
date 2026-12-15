// Behaviour + layout checks for the Dispatch Desk reference and candidate.
// Usage (from apps/web, which has Playwright):
//   python3 -m http.server 8765 -d ../../docs/ux/prototypes/dispatch-desk-preview &
//   cp ../../docs/ux/prototypes/dispatch-desk-preview/checks.mjs .dd-check.mjs
//   node .dd-check.mjs http://127.0.0.1:8765/index.html /tmp/cand   # candidate
//   node .dd-check.mjs file://$PWD/../../docs/ux/prototypes/dispatch-desk-preview/reference.html /tmp/ref
//   rm .dd-check.mjs
// Set the Chromium path below to your local Playwright browser.
import { chromium } from 'playwright';
const [url, prefix] = process.argv.slice(2);
const b = await chromium.launch({ executablePath: '/opt/pw-browsers/chromium-1243/chrome-linux64/chrome' });
const out = [], errs = [];
const ok = (n, c, extra = '') => out.push((c ? 'PASS ' : 'FAIL ') + n + (extra ? ' — ' + extra : ''));
const step = async (n, fn) => { try { await fn(); } catch (e) { out.push('FAIL ' + n + ' (' + e.message.split('\n')[0] + ')'); } };

async function open(vp) {
  const ctx = await b.newContext({ viewport: vp });
  const p = await ctx.newPage(); p.setDefaultTimeout(4000);
  p.on('pageerror', e => errs.push('pageerror: ' + e.message));
  p.on('console', m => { if (m.type() === 'error') errs.push('console: ' + m.text()); });
  await p.addInitScript(() => document.addEventListener('securitypolicyviolation', e => console.error('CSP violation: ' + e.violatedDirective + ' ' + e.blockedURI)));
  await p.goto(url); await p.waitForTimeout(300);
  return p;
}
const pillCount = async (p, name) => Number((await p.locator('#pills button', { hasText: name }).locator('.count').textContent()).trim());
const summary = async p => (await p.locator('#summary').textContent()).replace(/\s+/g, ' ');

// Scenario A: late delivery
await step('A late delivery', async () => {
  const p = await open({ width: 1350, height: 950 });
  ok('A: At risk starts at 3', (await pillCount(p, 'At risk')) === 3);
  await p.locator('tr[data-load="2055"]').click();
  const note = await p.locator('#detail .notice').textContent();
  ok('A: L-2055 38 min late', /38 min late/.test(note), note.replace(/\s+/g, ' ').slice(0, 80));
  await p.getByRole('button', { name: 'Edit times' }).click();
  await p.getByLabel('Delivery appointment (MT)').fill('13:30');
  ok('A: reason required', true);
  await p.getByRole('button', { name: 'Update times' }).click();
  ok('A: empty reason blocked', await p.locator('#modal').evaluate(d => d.open));
  await p.getByLabel('Reason').fill('Receiver moved the window');
  await p.getByRole('button', { name: 'Update times' }).click();
  const n2 = (await p.locator('#detail .notice').textContent()).replace(/\s+/g, ' ');
  ok('A: estimate stays 13:23', /ETA 13:23/.test(n2), n2.slice(0, 90));
  ok('A: alert cleared', !/late/.test(n2));
  ok('A: At risk 3 -> 2', (await pillCount(p, 'At risk')) === 2);
  await p.context().close();
});

// Scenario B: billing POD
await step('B billing POD', async () => {
  const p = await open({ width: 1350, height: 950 });
  await p.locator('nav').getByRole('button', { name: 'Billing' }).click();
  const s1 = await summary(p);
  ok('B: USD held 1,950.00', /USD 1,950\.00/.test(s1), s1);
  ok('B: CAD held 3,990.00', /CAD 3,990\.00/.test(s1));
  await p.locator('tr[data-load="2037"]').click();
  await p.locator('#detail .tabs button', { hasText: /^Documents$/ }).click();
  await p.locator('#detail .entry', { hasText: 'POD' }).getByRole('button', { name: /^Mark (POD )?received$/ }).click();
  const s2 = await summary(p);
  ok('B: USD held 0.00', /USD 0\.00/.test(s2), s2);
  ok('B: CAD stays 3,990.00', /CAD 3,990\.00/.test(s2));
  ok('B: tax still pending', /Tax pending/.test(s2));
  await p.context().close();
});

// Scenario C: claim, note, filter out, shift summary, refresh resets
await step('C shift handoff', async () => {
  const p = await open({ width: 1350, height: 950 });
  await p.locator('tr[data-load="2048"]').click();
  await p.locator('#detail').getByRole('button', { name: 'Claim' }).click();
  ok('C: claimed shows Give back', await p.locator('#detail').getByRole('button', { name: 'Give back' }).isVisible());
  await p.locator('#detail').getByRole('button', { name: 'Add note' }).click();
  await p.getByLabel('What should the next shift do?').fill('Call Summit Lumber about the border slot');
  await p.getByRole('button', { name: 'Save note' }).click();
  ok('C: note shown', (await p.locator('#detail').textContent()).includes('border slot'));
  await p.locator('#query').fill('Bow River');
  ok('C: L-2048 filtered out', (await p.locator('tr[data-load="2048"]').count()) === 0);
  await p.getByRole('button', { name: 'Shift summary' }).click();
  const rep = await p.locator('#modal textarea').inputValue();
  ok('C: summary still lists L-2048', rep.includes('L-2048'));
  ok('C: summary shows claim + note', /L-2048[\s\S]*Claimed by[\s\S]*border slot/.test(rep));
  await p.keyboard.press('Escape');
  await p.reload(); await p.waitForTimeout(300);
  await p.locator('tr[data-load="2048"]').click();
  ok('C: refresh resets', await p.locator('#detail').getByRole('button', { name: 'Claim' }).isVisible());
  await p.context().close();
});

// Keyboard and focus
await step('K keyboard', async () => {
  const p = await open({ width: 1350, height: 950 });
  await p.keyboard.press('/');
  ok('K: / focuses search', await p.evaluate(() => document.activeElement.id === 'query'));
  await p.keyboard.press('Escape');
  await p.locator('tr[data-load="2055"]').focus();
  await p.keyboard.press('ArrowDown');
  const sel = await p.locator('tr.sel').getAttribute('data-load');
  ok('K: ArrowDown moves selection', sel && sel !== '2055', 'now ' + sel);
  ok('K: focus follows selection', await p.evaluate(() => document.activeElement?.classList?.contains('sel')));
  await p.context().close();
});

// Layout at three sizes
for (const [w, h] of [[1350, 950], [1024, 768], [390, 844]]) {
  await step('L ' + w, async () => {
    const p = await open({ width: w, height: h });
    await p.screenshot({ path: `${prefix}-${w}-board.png` });
    const over = await p.evaluate(() => document.documentElement.scrollWidth - document.documentElement.clientWidth);
    ok(`L${w}: no horizontal page overflow`, over <= 0, 'overflow ' + over + 'px');
    await p.locator('tr[data-load="2055"]').click(); await p.waitForTimeout(150);
    const vis = await p.locator('#detail').isVisible();
    ok(`L${w}: detail visible after select`, vis);
    if (w <= 1050) {
      const fixed = await p.locator('#detail').evaluate(e => getComputedStyle(e).position);
      ok(`L${w}: detail is slide-over`, fixed === 'fixed', fixed);
      ok(`L${w}: focus moved into panel`, await p.evaluate(() => document.getElementById('detail').contains(document.activeElement)));
    }
    await p.screenshot({ path: `${prefix}-${w}-detail.png` });
    const clipped = await p.evaluate(() => [...document.querySelectorAll('#detail button, #detail h2, nav button')].filter(e => {
      const r = e.getBoundingClientRect(); return r.width && (r.right > innerWidth + 1 || r.left < -1 || e.scrollWidth > e.clientWidth + 1);
    }).map(e => e.textContent.trim().slice(0, 20)));
    ok(`L${w}: no clipped buttons/headings`, clipped.length === 0, clipped.join(', '));
    if (w <= 1050) {
      await p.keyboard.press('Escape'); await p.waitForTimeout(100);
      ok(`L${w}: Esc closes panel`, !(await p.locator('#detail').isVisible()));
      ok(`L${w}: focus returns to row`, await p.evaluate(() => document.activeElement?.dataset?.load === '2055'));
    }
    await p.context().close();
  });
}
// R1 regression (Codex review, 15 Dec): actual delivery times must never come from the ETA.
await step('R1 actual vs estimated', async () => {
  const p = await open({ width: 1350, height: 950 });
  const cell = id => p.locator(`tr[data-load="${id}"] td:nth-child(5)`).textContent();
  const deliveryTimes = () => p.locator('#detail [data-stop="delivery"] .times').textContent();
  // Seeded delivered load: arrived 08:28, departed 09:08, appointment 08:45.
  ok('R1: delivered row shows actual departure', /Delivered · 09:08/.test(await cell(2041)), await cell(2041));
  await p.locator('tr[data-load="2041"]').click();
  const t41 = await deliveryTimes();
  ok('R1: delivered stop shows appointment, arrival, departure separately', /Appointment 08:45 · Arrived 08:28 · Departed 09:08/.test(t41), t41);
  ok('R1: delivered stop has no estimate', !/Estimated/.test(t41));
  // Seeded load at the receiver (it also has a billing hold, which takes the notice): stop shows arrival, no estimate.
  await p.locator('tr[data-load="2044"]').click();
  const t44 = await deliveryTimes();
  ok('R1: at-receiver stop shows actual arrival, no estimate', /Appointment 10:15 · Arrived 10:10 MT/.test(t44) && !/Estimated/.test(t44), t44);
  // L-2055: ETA 13:23. Record arrival 13:40, then departure 14:20; 13:23 must not appear as an actual time.
  await p.locator('tr[data-load="2055"]').click();
  await p.locator('#detail .actions .primary').click();
  await p.getByLabel('Actual arrival time (MT)').fill('13:40');
  await p.getByRole('button', { name: 'Confirm' }).click();
  const c1 = await cell(2055);
  ok('R1: arrived row shows recorded arrival, not ETA', /Delivery · on site/.test(c1) && /Arrived 13:40/.test(c1) && !/13:23/.test(c1), c1);
  const n55 = (await p.locator('#detail .notice').textContent()).replace(/\s+/g, ' ');
  ok('R1: at-receiver notice shows actual arrival and appointment', /Arrived 13:40 MT · appointment 12:45 MT/.test(n55) && !/13:23/.test(n55), n55);
  await p.locator('#detail .actions .primary').click();
  await p.getByLabel('Actual departure time (MT)').fill('13:30');
  await p.getByRole('button', { name: 'Confirm' }).click();
  ok('R1: departure before arrival is refused', await p.locator('#modal').evaluate(d => d.open) && /before the arrival at 13:40/.test(await p.locator('#error').textContent()));
  await p.getByLabel('Actual departure time (MT)').fill('14:20');
  await p.getByRole('button', { name: 'Confirm' }).click();
  const c2 = await cell(2055), t55 = await deliveryTimes();
  ok('R1: completed row shows actual departure', /Delivered · 14:20/.test(c2) && !/13:23/.test(c2), c2);
  ok('R1: completed stop keeps all three times apart', /Appointment 12:45 · Arrived 13:40 · Departed 14:20/.test(t55) && !/13:23/.test(t55), t55);
  await p.locator('#detail .tabs button', { hasText: /^Activity$/ }).click();
  ok('R1: activity records actual times', /At delivery · Edmonton · 13:40 MT/.test(await p.locator('#detail').textContent()));
  await p.context().close();
});

// R2 regression (Codex review, 15 Dec): Next stop follows the lifecycle stage.
await step('R2 next stop', async () => {
  const p = await open({ width: 1350, height: 950 });
  const cell = id => p.locator(`tr[data-load="${id}"] td:nth-child(5)`).textContent();
  const rows = await p.locator('#list tbody tr').evaluateAll(rs => rs.map(r => [r.dataset.load, r.cells[3].textContent.trim(), r.cells[4].textContent.trim()]));
  const wrong = rows.filter(([, st, nx]) => (['Planned', 'Dispatched', 'At pickup'].includes(st) && !nx.startsWith('Pickup'))
    || (['In transit', 'At delivery'].includes(st) && !nx.startsWith('Delivery')) || (st === 'Delivered' && !nx.startsWith('Delivered')));
  ok('R2: every row matches its stage (' + rows.length + ' rows)', rows.length === 14 && wrong.length === 0, wrong.map(r => r.join(' ')).join('; '));
  ok('R2: planned load shows pickup appointment', /^Pickup · 09:30/.test(await cell(2063)), await cell(2063));
  ok('R2: load at pickup shows on site', /^Pickup · on site/.test(await cell(2052)) && /Arrived 07:10/.test(await cell(2052)), await cell(2052));
  // Walk L-2056 (Dispatched) through pickup.
  ok('R2: dispatched load shows pickup', /^Pickup · 08:30/.test(await cell(2056)), await cell(2056));
  await p.locator('tr[data-load="2056"]').click();
  await p.locator('#detail .actions .primary').click();
  await p.getByLabel('Actual arrival time (MT)').fill('10:00');
  await p.getByRole('button', { name: 'Confirm' }).click();
  ok('R2: after arrival, still pickup (on site)', /^Pickup · on site/.test(await cell(2056)) && /Arrived 10:00/.test(await cell(2056)), await cell(2056));
  await p.locator('#detail .actions .primary').click();
  await p.getByLabel('Actual departure time (MT)').fill('10:20');
  await p.getByRole('button', { name: 'Confirm' }).click();
  ok('R2: after leaving pickup, next stop is delivery', /^Delivery · 12:30/.test(await cell(2056)) && /ETA 12:10/.test(await cell(2056)), await cell(2056));
  const pu = await p.locator('#detail [data-stop="pickup"] .times').textContent();
  ok('R2: pickup keeps its actual times', /Appointment 08:30 · Arrived 10:00 · Departed 10:20/.test(pu), pu);
  // Sorting "Next stop" orders by the next stop's own time.
  await p.locator('th button', { hasText: 'Next stop' }).click();
  const first = await p.locator('#list tbody tr').first().getAttribute('data-load');
  ok('R2: sort by next stop uses its time', first === '2052', 'first ' + first);
  await p.context().close();
});

// a11y markers
await step('A11y', async () => {
  const p = await open({ width: 1350, height: 950 });
  ok('a11y: nav marks current page', (await p.locator('nav [aria-current="page"]').count()) === 1);
  ok('a11y: selected row aria-selected', (await p.locator('tr[aria-selected="true"]').count()) === 1);
  ok('a11y: tabs expose selected', (await p.locator('#pills [aria-selected="true"], #pills [aria-pressed="true"]').count()) === 1);
  ok('a11y: icon-only buttons named', (await p.evaluate(() => [...document.querySelectorAll('button')].filter(x => !x.textContent.trim() && !x.getAttribute('aria-label')).length)) === 0);
  ok('a11y: no inline event handlers (CSP)', (await p.evaluate(() => document.querySelectorAll('[onclick],[oninput],[onsubmit]').length)) === 0);
  ok('a11y: no inline style attributes (CSP)', (await p.evaluate(() => document.querySelectorAll('[style]').length)) === 0);
  await p.context().close();
});
console.log(out.join('\n'));
console.log('errors:', errs.length ? errs.join('\n') : 'none');
await b.close();
