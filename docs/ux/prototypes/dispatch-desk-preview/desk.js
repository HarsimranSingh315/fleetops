// FleetOps Dispatch Desk — design preview (synthetic data only).
//
// Ported from the reference (source snapshot a6f637d9) so it runs under a strict CSP: no inline event
// handlers, no inline style attributes, one external script. The code is split into the components named in
// docs/ux/dispatch-desk-component-map.md so the mapping can be checked against something that runs.
//
// NOT production code. Everything marked DEMO below (sample loads, lateness, missing documents, held amounts,
// border review, route positions, client-side checks) is simulated here and must come from the API in
// production, which decides permissions and permitted actions. Do not port it.
'use strict';
(() => {
  const $ = id => document.getElementById(id);
  const esc = s => String(s ?? '').replaceAll('&', '&amp;').replaceAll('<', '&lt;').replaceAll('>', '&gt;').replaceAll('"', '&quot;').replaceAll("'", '&#39;');
  const paths = {
    truck: 'M2 5h12v12H8m-4 0H2V5m12 4h5l3 5v3h-2m-6 0h2M8 18a2 2 0 1 1-4 0 2 2 0 0 1 4 0m12 0a2 2 0 1 1-4 0 2 2 0 0 1 4 0',
    alert: 'M12 3 2 21h20L12 3zm0 6v5m0 3v.2', bill: 'M4 3h16v18l-4-2-4 2-4-2-4 2zM8 8h8M8 13h6',
    log: 'M5 5h14v16H5zM9 3h6v4H9zM9 12h6m-6 4h4', search: 'M17 10a7 7 0 1 1-14 0 7 7 0 1 1 14 0m-2 5 6 6',
    filter: 'M3 7h5m4 0h9M3 17h10m4 0h4M8 5h4v4H8zM13 15h4v4h-4z', rows: 'M3 5h18M3 10h18M3 15h18M3 20h18',
    download: 'M12 3v12m-5-5 5 5 5-5M4 16v5h16v-5', plus: 'M12 4v16M4 12h16', reset: 'M4 5v6h6M4 11a8 8 0 1 1 2 7',
    x: 'M5 5l14 14M19 5 5 19', note: 'M4 4h16v12l-5 5H4zM8 9h8M8 13h5M15 21v-5h5', sort: 'M8 5v14m-4-4 4 4 4-4M16 19V5m-4 4 4-4 4 4'
  };
  const icon = n => '<svg class="i" viewBox="0 0 24 24" aria-hidden="true"><path d="' + paths[n] + '"/></svg>';

  // ---- DEMO data: fictional, identical to the reference -------------------------------------------------
  const city = ['Calgary', 'Edmonton', 'Red Deer', 'Lethbridge', 'Medicine Hat', 'Banff', 'Airdrie', 'Brooks', 'Lloydminster', 'Great Falls', 'Saskatoon', 'Leduc', 'Coutts', 'Canmore'];
  const drivers = ['Luis Ortega', 'Nina Patel', 'Alex Chen', 'Gurpreet Gill', 'Maya Torres', 'Ben Wilson', 'Eli Davis', 'Sam Roy', 'Noor Ali', 'Terry Brooks', 'Dalia Khan', 'Ravi Bains', 'Jon Tran', 'Alma Reyes'];
  const states = ['Planned', 'Dispatched', 'At pickup', 'In transit', 'At delivery', 'Delivered'];
  const seed = [
    [2055, 'Peace Country Grain', 0, 1, 3, 765, 803, 2620, 'CAD', .58], [2048, 'Summit Lumber', 2, 9, 3, 960, 936, 3220, 'USD', .36],
    [2052, 'Bow River Brewing', 5, 0, 2, 680, 660, 1180, 'CAD', 0], [2063, 'Alpine Distribution', 1, 10, 0, 810, 790, 2380, 'CAD', 0],
    [2044, 'Medicine Hat Glass', 4, 2, 4, 615, 610, 1860, 'CAD', 1], [2037, 'Northline Retail', 9, 0, 5, 540, 532, 1950, 'USD', 1],
    [2041, 'Prairie Foods', 3, 1, 5, 525, 508, 2340, 'CAD', 1], [2058, 'Foothills Steel', 1, 8, 3, 780, 792, 1850, 'CAD', .61],
    [2060, 'Red Deer Steel', 2, 0, 5, 595, 580, 1650, 'CAD', 1], [2056, 'Aspen Industrial', 0, 3, 1, 750, 730, 1340, 'CAD', 0],
    [2030, 'Cascade Paper', 1, 0, 5, 540, 535, 2210, 'CAD', 1], [2051, 'Prairie Milling', 7, 6, 3, 760, 721, 1260, 'CAD', .45],
    [2064, 'Mountain Supply', 13, 11, 0, 960, 930, 1890, 'CAD', 0], [2059, 'Ridgeway Ag', 3, 9, 3, 850, 820, 1320, 'USD', .4]];
  // Times are minutes after midnight MT on the sample day (no overnight loads in the demo). Each stop keeps four
  // separate timestamps: appointment, estimated arrival, actual arrival, actual departure. A seed's second time is
  // the delivery estimate while the truck is on the way, and the recorded arrival once it has reached delivery.
  // Pickup times are invented for the demo and kept before the 10:30 sample clock.
  const NOW = 630;
  const stopTimes = (s, due, eta) => {
    const puDep = s >= 3 ? Math.min(due - 215, NOW - 20) : null;
    const puArr = s >= 3 ? puDep - 35 : s === 2 ? Math.min(due - 250, NOW - 15) : null;
    return {
      pickup: { appt: Math.max(0, due - 240), eta: null, arr: puArr, dep: puDep },
      delivery: { appt: due, eta: s < 4 ? eta : null, arr: s >= 4 ? eta : null, dep: s === 5 ? eta + 40 : null }
    };
  };
  const fresh = () => seed.map(([id, customer, a, b, s, due, eta, rate, cur, pos], i) => ({
    id, customer, a, b, s, stops: stopTimes(s, due, eta), rate, cur, pos, driver: s ? i : -1,
    docs: ['BOL', ...(s === 5 && ![2037, 2060].includes(id) ? ['POD'] : []), ...(id === 2041 ? [] : ['Rate confirmation'])],
    hold: id === 2044 ? 'Damaged cases · inspect with receiver' : '', assigned: '',
    notes: id === 2055 ? ['Driver reports slow traffic near Red Deer. Confirm the receiving window.'] : [],
    events: [states[s] + ' · ' + city[s >= 4 ? b : a]], border: [a, b].includes(9), checked: id === 2037
  }));

  // ---- State -----------------------------------------------------------------------------------------------
  const st = { data: fresh(), view: 0, tab: 0, selected: 2055, section: 0, sortKey: '', asc: 1, compact: false,
    currency: '', border: false, meOnly: false, show: false, rows: [] };
  const narrow = matchMedia('(max-width:1050px)');
  const current = () => st.data.find(d => d.id === st.selected);
  const driver = d => d.driver < 0 ? 'Unassigned' : drivers[d.driver];
  const unit = d => d.driver < 0 ? 'No truck' : 'Unit ' + (412 + d.driver * 3);
  const time = m => m == null ? '' : String(Math.floor(m / 60)).padStart(2, '0') + ':' + String(m % 60).padStart(2, '0');
  const mins = t => Number(t.slice(0, 2)) * 60 + Number(t.slice(-2));
  const money = n => n.toLocaleString('en-CA', { minimumFractionDigits: 2, maximumFractionDigits: 2 });

  // ---- DEMO rules (production: from the API — billing readiness, action-required, problems) ----------------
  const missing = d => ['BOL', 'Rate confirmation', ...(d.s === 5 ? ['POD'] : [])].filter(k => !d.docs.includes(k));
  const due = d => d.stops.delivery.appt, eta = d => d.stops.delivery.eta;
  const late = d => d.s > 0 && d.s < 4 && eta(d) > due(d);
  const issues = d => [d.hold ? 'Billing hold' : '', late(d) ? 'Late by ' + (eta(d) - due(d)) + ' min' : '', !d.s ? 'Needs driver' : '',
    d.border && !d.checked ? 'Border review' : '', ...missing(d).map(m => 'Missing ' + m)].filter(Boolean);
  const red = d => late(d) || d.hold;
  // Lifecycle: Planned and Dispatched → pickup next; At pickup → at pickup; In transit → delivery next;
  // At delivery → at delivery; Delivered → no next stop, show the actual completion (departure) time.
  function nextStop(d) {
    const p = d.stops.pickup, q = d.stops.delivery;
    if (d.s < 2) return { text: 'Pickup · ' + time(p.appt), sub: 'Appointment · not arrived', at: p.appt };
    if (d.s === 2) return { text: 'Pickup · on site', sub: 'Arrived ' + time(p.arr), at: p.arr };
    if (d.s === 3) return { text: 'Delivery · ' + time(q.appt), sub: 'ETA ' + time(q.eta), at: q.appt };
    if (d.s === 4) return { text: 'Delivery · on site', sub: 'Arrived ' + time(q.arr), at: q.arr };
    return { text: 'Delivered · ' + time(q.dep), sub: 'Docs received', at: q.dep };
  }
  const tag = d => '<span class="tag ' + (d.s === 5 ? 'green' : d.s === 0 ? 'grey' : d.s === 2 || d.s === 4 ? 'amber' : '') + '">' + states[d.s] + '</span>';

  // ---- AppShell: navigation, page heading, page commands ---------------------------------------------------
  const labels = ['Dispatch', 'Exceptions', 'Billing', 'Shift log'], headings = ['Dispatch board', 'Exceptions', 'Billing review', 'Shift handoff'], icons = ['truck', 'alert', 'bill', 'log'];
  function AppShell() {
    $('nav').innerHTML = labels.map((n, i) => '<button type="button" data-action="go" data-view="' + i + '" class="' + (st.view === i ? 'on' : '') + '"' + (st.view === i ? ' aria-current="page"' : '') + '>' + icon(icons[i]) + n + '</button>').join('');
    $('heading').textContent = headings[st.view];
    $('commands').innerHTML = '<button type="button" data-action="handoff">' + icon('note') + 'Shift summary</button>' + (st.view === 0 ? '<button type="button" class="primary" data-action="new-load">' + icon('plus') + 'New load</button>' : '');
    $('workspace').hidden = st.view === 3; $('log').hidden = st.view !== 3;
  }

  // ---- Tab sets: DispatchBoard, ExceptionQueue, BillingReview ----------------------------------------------
  function tabSet() {
    if (st.view === 0) return [['All loads', () => true], ['At risk', red], ['Unassigned', d => !d.s], ['In transit', d => d.s === 3], ['Delivered', d => d.s === 5]];
    if (st.view === 1) return [['All issues', () => true], ['Timing', late], ['Documents', d => missing(d).length], ['Border', d => d.border && !d.checked], ['Holds', d => d.hold]];
    return [['Delivered', () => true], ['Blocked', d => issues(d).length], ['Clear of known issues', d => !issues(d).length]];
  }
  const baseRows = () => st.data.filter(d => st.view === 0 || st.view === 1 && issues(d).length || st.view === 2 && d.s === 5);

  // BillingReview: held amounts per currency, never added across currencies. DEMO: line haul only.
  function BillingReview(rows) {
    if (st.view !== 2) return '';
    return '<div class="summary">Held for review ' + ['CAD', 'USD'].map(c => '<strong>' + c + ' ' + money(rows.filter(d => issues(d).length && d.cur === c).reduce((a, b) => a + b.rate, 0)) + '</strong>').join('') + '<small>Sample line haul only · Tax pending</small></div>';
  }

  // LoadTable: one row per load; roving tabindex; ↑/↓ moves selection and focus.
  function LoadTable(rows) {
    if (!rows.length) return '<div class="empty">No matching loads.<br><br><button type="button" data-action="go" data-view="' + st.view + '">Clear filters</button></div>';
    const sortAttr = k => st.sortKey === k ? ' aria-sort="' + (st.asc > 0 ? 'ascending' : 'descending') + '"' : '';
    const head = '<thead><tr role="row"><th role="columnheader"' + sortAttr('id') + '><button type="button" data-action="sort" data-key="id">Load / Customer ' + icon('sort') + '</button></th><th role="columnheader">Origin / Destination</th><th role="columnheader">Driver / Truck</th><th role="columnheader">' + (st.view === 2 ? 'Line haul' : 'Status') + '</th><th role="columnheader"' + sortAttr('due') + '><button type="button" data-action="sort" data-key="due">' + (st.view === 2 ? 'Review' : st.view === 1 ? 'Issue' : 'Next stop') + ' ' + icon('sort') + '</button></th></tr></thead>';
    const body = rows.map(d => {
      const issue = issues(d)[0], next = nextStop(d);
      const msg = st.view === 0 ? next.text : issue || 'No known issues';
      const sub = st.view === 0 ? issue || next.sub : d.assigned || (!issue ? 'Tax pending' : 'Unclaimed');
      const sel = d.id === st.selected;
      return '<tr role="row" tabindex="' + (sel ? 0 : -1) + '" aria-selected="' + sel + '" data-load="' + d.id + '" class="' + (sel ? 'sel' : '') + '">'
        + '<td role="gridcell"><span class="id">L-' + d.id + '</span><small>' + esc(d.customer) + '</small></td>'
        + '<td role="gridcell"><div class="lane"><i></i><i></i><span class="sr-only">From </span>' + city[d.a] + '<small><span class="sr-only">to </span>' + city[d.b] + '</small></div></td>'
        + '<td role="gridcell"><span class="' + (d.s ? '' : 'warn') + '">' + driver(d) + '</span><small>' + unit(d) + '</small></td>'
        + '<td role="gridcell">' + (st.view === 2 ? '<b class="money">' + d.cur + ' ' + money(d.rate) + '</b>' : tag(d)) + '</td>'
        + '<td role="gridcell">' + msg + '<small class="' + (issue ? 'warn' : 'good') + '">' + (issue && st.view === 0 ? icon('alert') + ' ' : '') + sub + '</small></td></tr>';
    }).join('');
    return '<table role="grid" aria-readonly="true" aria-label="' + headings[st.view] + ' loads" class="' + (st.compact ? 'compact' : '') + '">' + head + '<tbody>' + body + '</tbody></table>';
  }

  // DispatchBoard: tabs, summary, tools, LoadTable, footer. Shared by Dispatch, Exceptions and Billing.
  function DispatchBoard() {
    const base = baseRows(), tabs = tabSet();
    $('pills').innerHTML = tabs.map(([t, f], i) => '<button type="button" data-action="pick" data-tab="' + i + '" aria-pressed="' + (st.tab === i) + '" class="' + (st.tab === i ? 'on' : '') + '">' + t + ' <span class="count">' + base.filter(f).length + '</span></button>').join('');
    const q = $('query').value.trim().toLowerCase();
    const rows = base.filter(tabs[st.tab][1]).filter(d => (!st.currency || st.currency === d.cur) && (!st.border || d.border) && (!st.meOnly || d.assigned)
      && ['L-' + d.id, d.customer, driver(d), unit(d), city[d.a], city[d.b], ...issues(d)].join(' ').toLowerCase().includes(q));
    if (st.sortKey) rows.sort((a, b) => st.asc * (st.sortKey === 'id' ? a.id - b.id : st.view === 0 ? nextStop(a).at - nextStop(b).at : due(a) - due(b)));
    st.rows = rows;
    if (!rows.some(d => d.id === st.selected)) { st.selected = rows[0]?.id; st.section = 0; st.show = false; }
    $('summary').innerHTML = BillingReview(rows);
    const n = [st.currency, st.border, st.meOnly].filter(Boolean).length;
    $('filter').innerHTML = icon('filter') + 'Filters' + (n ? ' (' + n + ')' : ''); $('filter').className = n ? 'on' : '';
    $('density').innerHTML = icon('rows') + (st.compact ? 'Comfortable' : 'Compact');
    $('count').textContent = rows.length + ' of ' + base.length + ' loads  ·  All times Mountain';
    const scroll = $('list').scrollTop;
    $('list').innerHTML = LoadTable(rows);
    $('list').scrollTop = scroll;
  }

  // ShiftHandoff (log view): notes by load.
  function ShiftLog() {
    $('log').innerHTML = '<div class="line row"><h2>Notes by load</h2><span class="muted">Sample shift · MT</span></div>'
      + (st.data.filter(d => d.notes.length).map(d => '<div class="entry"><div class="row"><b>L-' + d.id + ' · ' + esc(d.customer) + '</b><button type="button" data-action="jump" data-load="' + d.id + '">Open load</button></div>' + d.notes.map(n => '<p>' + esc(n) + '</p>').join('') + '</div>').join('') || '<div class="empty">No notes yet.</div>');
  }

  // ---- LoadDetail and its parts ----------------------------------------------------------------------------
  // RouteSketch: DEMO positions only. Production needs a real location source (INT-01/INT-02) or no map.
  function RouteSketch(d) {
    const p = d.pos, x = 62 + 266 * p, y = 150 - 98 * p + 11 * Math.sin(2 * Math.PI * p);
    const points = Array.from({ length: 51 }, (_, i) => [62 + i * 5.32, 150 - i * 1.96 + 11 * Math.sin(Math.PI * i / 25)].join(',')).join(' ');
    return `<div class="map"><svg viewBox="0 0 400 200" role="img" aria-label="Illustrative route from ${city[d.a]} to ${city[d.b]}, not a live position">
<defs><pattern id="grid" width="46" height="33" patternUnits="userSpaceOnUse" patternTransform="rotate(-12)"><path d="M0 33V0H46" fill="none" stroke="#fff" stroke-width="2"/></pattern></defs>
<rect width="400" height="200" fill="#e8ecdf"/><path fill="#cfdfbf" d="M0 0H169L148 18 123 21 115 42 75 51 82 63 50 88 0 116ZM400 123l-51 11-6 19-25 4-17 43h99"/><rect width="400" height="200" fill="url(#grid)"/>
<g fill="none" stroke-linejoin="round"><path d="M-10 47Q51 30 68 66T135 89C166 58 199 153 230 138S302 171 313 166 367 137 411 157" stroke="#a3d1df" stroke-width="5"/>
<path d="M0 178L72 146 91 109 173 108 250 72 400 83M98 0L134 47 142 81 197 108 221 200M10 0L41 113 73 201M284 0L326 54 359 200M0 79L144 56 214 28 400 11" stroke="white" stroke-width="5"/>
<polyline points="${points}" stroke="white" stroke-width="9"/><polyline points="${points}" stroke="#286ea7" stroke-width="5"/><polyline points="${points}" pathLength="100" stroke="#087661" stroke-dasharray="${100 * p} 101" stroke-width="5"/></g>
<g stroke="white" stroke-width="3"><circle cx="62" cy="150" r="7" fill="#087661"/><rect x="321" y="45" width="14" height="14" rx="3" fill="#194f82"/></g>
<g font-size="14" fill="#263c4b" font-weight="650" stroke="white" stroke-width="3" paint-order="stroke"><text x="22" y="177">${city[d.a]}</text><text x="351" y="32" text-anchor="end">${city[d.b]}</text></g>
${d.s === 3 ? `<g transform="translate(${x} ${y})"><circle r="21" fill="#12508b26"/><circle r="14" fill="#153e62" stroke="white" stroke-width="2"/><path d="M-6-3L8-7 2 7 0 0Z" fill="white"/></g>` : ''}
<text x="390" y="190" text-anchor="end" fill="#475e62" font-size="12">Route sketch · Demo</text></svg></div>`;
  }

  // StopTimeline: status notice, pickup and delivery, driver and truck, border, next action.
  const stopTimesHtml = t => '<small class="times">' + [['Appointment', t.appt], ['Estimated', t.eta], ['Arrived', t.arr], ['Departed', t.dep]]
    .filter(([, v]) => v != null).map(([k, v]) => k + ' ' + time(v)).join(' · ') + ' MT</small>';
  function StopTimeline(d) {
    const s = d.s, buttons = ['Assign & dispatch', 'Arrive at pickup', 'Leave pickup', 'Arrive at delivery', 'Finish delivery', 'Review documents'];
    const title = late(d) ? `Estimated ${eta(d) - due(d)} min late` : d.hold ? 'Billing hold' : s === 5 ? 'Delivery complete' : !s ? 'Driver needed' : s === 4 ? 'At receiver' : 'On schedule';
    const detail = d.hold || (s === 5 ? (missing(d).join(', ') + ' missing').replace(/^ missing$/, 'Documents received · Tax pending') : s === 4 ? `Arrived ${time(d.stops.delivery.arr)} MT · appointment ${time(due(d))} MT` : `Delivery window ${time(due(d))} MT · ETA ${time(eta(d))} MT`);
    return `<div class="notice ${late(d) || d.hold ? '' : 'ok'}" role="status"><b>${title}</b><small>${esc(detail)}</small></div>
<div class="stop first ${s >= 2 ? 'done' : ''}" data-stop="pickup"><b>${city[d.a]}</b><small>Pickup · ${s >= 3 ? 'Departed' : s === 2 ? 'On site' : 'Upcoming'}</small>${stopTimesHtml(d.stops.pickup)}</div>
<div class="stop ${s >= 4 ? 'done' : ''}" data-stop="delivery"><b>${city[d.b]}</b><small>Delivery · ${s === 5 ? 'Completed' : s === 4 ? 'On site' : 'Upcoming'}</small>${stopTimesHtml(d.stops.delivery)}</div>
<div class="unit row"><b>${driver(d)}</b>${unit(d)}</div>
${d.border ? `<div class="entry row">Border paperwork ${d.checked ? 'reviewed' : '<button type="button" data-action="review">Mark reviewed</button>'}</div>` : ''}
<div class="actions">${s < 4 ? '<button type="button" data-action="timing">Edit times</button>' : ''}<button type="button" class="primary" data-action="advance">${buttons[s]}</button></div>`;
  }
  // Documents: DEMO receipt toggles. Production: real upload and virus-scanned files.
  const Documents = d => ['BOL', 'Rate confirmation', 'POD'].map((k, i) => `<div class="entry row"><b>${k}</b>${d.docs.includes(k) ? '<span class="good">Received</span>' : i === 2 && d.s < 5 ? 'After delivery' : `<button type="button" data-action="receive" data-doc="${i}" aria-label="Mark ${k} received">Mark received</button>`}</div>`).join('') + '<p class="legend">Simulated receipt only. No files are uploaded.</p>';
  const Activity = d => d.events.map(e => `<div class="entry">${esc(e)}</div>`).join('');

  function LoadDetail() {
    const d = current(), el = $('detail');
    const overlay = narrow.matches && st.show && !!d;
    el.className = overlay ? 'show' : '';
    // Slide-over at ≤1050px is a modal dialog: the rest of the page is inert while it is open.
    if (overlay) { el.setAttribute('role', 'dialog'); el.setAttribute('aria-modal', 'true'); el.setAttribute('aria-labelledby', 'detail-title'); }
    else { el.removeAttribute('role'); el.removeAttribute('aria-modal'); el.removeAttribute('aria-labelledby'); }
    $('appshell').inert = overlay; $('board').inert = overlay; document.querySelector('.heading').inert = overlay;
    if (!d) { el.innerHTML = '<div class="empty">Select a load to see its details.</div>'; return; }
    const names = ['Stops', 'Documents', 'Activity'], parts = [StopTimeline, Documents, Activity];
    el.innerHTML = `<div class="sidehead row"><div><div class="flex"><h2 id="detail-title" tabindex="-1">L-${d.id}</h2>${tag(d)}</div><small>${esc(d.customer)}</small></div><button type="button" class="mobile" data-action="close" aria-label="Close load">${icon('x')}</button></div>
${st.section === 0 ? RouteSketch(d) : ''}
<div class="pills tabs" role="tablist" aria-label="Load details">${names.map((n, i) => `<button type="button" role="tab" id="dtab-${i}" aria-controls="dpanel" aria-selected="${st.section === i}" tabindex="${st.section === i ? 0 : -1}" class="${st.section === i ? 'on' : ''}" data-action="section" data-section="${i}">${n}</button>`).join('')}</div>
<div class="pad" id="dpanel" role="tabpanel" aria-labelledby="dtab-${st.section}">${parts[st.section](d)}
${issues(d).length ? `<div class="entry row followup"><div><b>Follow-up</b><small>${esc(issues(d).join(' · '))}</small></div><button type="button" data-action="claim">${d.assigned ? 'Give back' : 'Claim'}</button></div>` : ''}
<div class="entry row"><b>Shift notes</b><button type="button" data-action="note">Add note</button></div>${d.notes.map(n => `<small class="note-text">${esc(n)}</small>`).join('') || '<small>No notes yet</small>'}</div>`;
  }

  // ---- Render with focus kept where the user was ----------------------------------------------------------
  function render(focus) {
    const before = document.activeElement;
    const wasRow = before?.dataset?.load && before.closest('#list'), wasTab = before?.dataset?.action === 'section';
    AppShell();
    if (st.view === 3) { ShiftLog(); LoadDetail(); return; }
    DispatchBoard(); LoadDetail();
    if (focus === 'panel') $('detail-title')?.focus();
    else if (focus === 'row' || wasRow) $('list').querySelector('tr.sel')?.focus({ preventScroll: focus !== 'row' });
    else if (wasTab) $('dtab-' + st.section)?.focus();
  }
  function go(n) { st.view = n; st.currency = ''; st.border = st.meOnly = st.show = false; $('query').value = ''; st.sortKey = ''; pick(0); }
  function pick(i) { st.tab = i; st.section = 0; $('list').scrollTop = 0; render(); }
  function choose(id, focus) { st.selected = id; st.show = true; st.section = 0; render(focus || (narrow.matches ? 'panel' : undefined)); }
  function jump(id) { st.selected = id; go(0); choose(id); document.querySelector('.sel')?.scrollIntoView({ block: 'nearest' }); }
  function closeSide() { if (!st.show) return; st.show = false; render('row'); }

  let timer;
  function toast(t) { $('toast').textContent = t; $('toast').hidden = false; clearTimeout(timer); timer = setTimeout(() => { $('toast').hidden = true; }, 3200); }

  let opener = null;
  function dialog(title, html, ok, fn) {
    const m = $('modal'); opener = document.activeElement;
    m.innerHTML = `<form novalidate><h2 id="modal-title">${esc(title)}</h2>${html}<p role="alert" class="warn" id="error"></p><footer><button type="button" data-action="close-modal">Cancel</button><button class="primary">${ok}</button></footer></form>`;
    m.querySelector('form').addEventListener('submit', e => {
      e.preventDefault();
      const err = fn(); if (err) { $('error').textContent = err; return; }
      m.close();
    });
    m.showModal();
  }
  $('modal').addEventListener('close', () => {
    // Return focus to what opened the dialog, or to the selected load if that was re-rendered.
    if (opener && document.contains(opener)) opener.focus();
    else (st.show && narrow.matches ? $('detail-title') : $('list').querySelector('tr.sel'))?.focus();
  });

  function change(d, e) { d.events.unshift(e); if (!issues(d).length) d.assigned = ''; render(); toast('L-' + d.id + ' · ' + e); }
  const actions = {
    go: t => go(+t.dataset.view), pick: t => pick(+t.dataset.tab), jump: t => jump(+t.dataset.load),
    sort: t => { const k = t.dataset.key; st.asc = st.sortKey === k ? -st.asc : 1; st.sortKey = k; render(); },
    density: () => { st.compact = !st.compact; render(); },
    section: t => { st.section = +t.dataset.section; LoadDetail(); $('dtab-' + st.section)?.focus(); },
    close: closeSide, 'close-modal': () => $('modal').close(),
    claim: () => { const d = current(); d.assigned = d.assigned ? '' : 'You'; change(d, d.assigned ? 'Follow-up claimed' : 'Returned to team'); },
    review: () => { const d = current(); d.checked = true; change(d, 'Paperwork reviewed in demo'); },
    receive: t => { const d = current(), k = ['BOL', 'Rate confirmation', 'POD'][+t.dataset.doc]; d.docs.push(k); change(d, k + ' received'); },
    note: () => { const d = current(); dialog('Handoff · L-' + d.id, '<label for="n">What should the next shift do?</label><textarea required maxlength="300" rows="4" id="n" placeholder="Use sample details only"></textarea>', 'Save note', () => { const v = $('n').value.trim(); if (!v) return 'Enter a note'; d.notes.unshift(v); change(d, 'Shift note added'); }); },
    timing: () => {
      const d = current();
      dialog('Delivery timing · L-' + d.id, times(d.stops.delivery) + '<label>Reason<input required id="reason" maxlength="75"></label>', 'Update times', () => {
        if (!$('reason').value.trim()) return 'Enter a reason';
        if (!$('due').value || !$('eta').value) return 'Enter both times';
        const q = d.stops.delivery, old = time(q.appt) + ' / ' + time(q.eta); q.appt = mins($('due').value); q.eta = mins($('eta').value);
        change(d, `Appointment / ETA ${old} → ${time(q.appt)} / ${time(q.eta)} · ${$('reason').value.trim()}`);
      });
    },
    advance: () => {
      const d = current(); if (d.s === 5) { st.section = 1; LoadDetail(); $('dtab-1')?.focus(); return; }
      const choices = drivers.map((n, i) => st.data.some(l => l.driver === i && l.s < 5) ? '' : `<option value="${i}">${n} · Unit ${412 + 3 * i}</option>`).join('');
      const ev = [null, ['pickup', 'arr'], ['pickup', 'dep'], ['delivery', 'arr'], ['delivery', 'dep']][d.s];
      const prev = [null, null, ['pickup', 'arr'], ['pickup', 'dep'], ['delivery', 'arr']][d.s];
      dialog('L-' + d.id + ' · ' + states[d.s + 1], d.s ? `<p>Record this sample stop event.</p><label>Actual ${ev[1] === 'arr' ? 'arrival' : 'departure'} time (MT)<input type="time" id="at" required value="${time(NOW)}"></label>` : '<label>Available driver and truck<select required id="who">' + choices + '</select></label>', 'Confirm', () => {
        if (!d.s) { if (!$('who').value) return 'No driver is available'; d.driver = +$('who').value; d.s++; d.pos = 0; change(d, states[d.s]); return; }
        if (!$('at').value) return 'Enter the actual time';
        const at = mins($('at').value), before = prev && d.stops[prev[0]][prev[1]];
        if (before != null && at < before) return 'This time is before the ' + (prev[1] === 'arr' ? 'arrival' : 'departure') + ' at ' + time(before) + ' MT.';
        d.stops[ev[0]][ev[1]] = at; if (ev[1] === 'arr') d.stops[ev[0]].eta = null;
        d.s++; d.pos = d.s >= 4 ? 1 : 0; change(d, states[d.s] + ' · ' + city[ev[0] === 'pickup' ? d.a : d.b] + ' · ' + time(at) + ' MT');
      });
    },
    'new-load': () => {
      dialog('New sample load', `<p>Use fictional details. Refreshing clears all edits.</p><label>Customer<input id="c" maxlength="35" required></label><label>Pickup<select id="a">${options(city)}</select></label><label>Delivery<select id="b">${options(city)}</select></label>${times({ appt: 960, eta: 930 })}<label>Line haul<input type="number" id="rate" min="1" max="999999" step=".01" required></label><label>Currency<select id="cur"><option>CAD</option><option>USD</option></select></label>`, 'Create load', () => {
        const a = +$('a').value, b = +$('b').value, customer = $('c').value.trim(), rate = +$('rate').value, id = Math.max(...st.data.map(d => d.id)) + 1;
        if (a === b || !customer) return 'Enter a customer and choose two different cities.';
        if (!(rate >= 1 && rate <= 999999)) return 'Enter a line haul between 1 and 999,999.';
        st.data.unshift({ id, a, b, customer, s: 0, stops: { pickup: { appt: Math.max(0, mins($('due').value) - 240), eta: null, arr: null, dep: null }, delivery: { appt: mins($('due').value), eta: mins($('eta').value), arr: null, dep: null } }, driver: -1, rate, cur: $('cur').value, docs: [], notes: [], events: ['Load created'], pos: 0, border: [a, b].includes(9), assigned: '' });
        opener = null; jump(id);
      });
      $('b').value = 1;
    },
    filters: () => {
      dialog('Filter loads', `<label>Currency<select id="fcur"><option value="">Both currencies</option><option>CAD</option><option>USD</option></select></label><label><input id="us" type="checkbox" ${st.border ? 'checked' : ''}> Cross-border only</label><label><input id="mine" type="checkbox" ${st.meOnly ? 'checked' : ''}> My claimed loads only</label><button type="button" data-action="reset-filters">Reset filters</button>`, 'Apply', () => { st.currency = $('fcur').value; st.border = $('us').checked; st.meOnly = $('mine').checked; render(); });
      $('fcur').value = st.currency;
    },
    'reset-filters': () => { $('fcur').value = ''; $('mine').checked = $('us').checked = false; },
    handoff: ShiftHandoff, export: exportList,
    reset: () => dialog('Reset sample shift?', '<p>This clears all your edits, new loads and notes.</p>', 'Reset', () => { st.data = fresh(); st.compact = false; opener = null; jump(2055); st.show = false; render(); })
  };
  const times = d => `<label>Delivery appointment (MT)<input type="time" id="due" required value="${time(d.appt)}"></label><label>Estimated arrival (MT)<input type="time" id="eta" required value="${time(d.eta)}"></label>`;
  const options = list => list.map((n, i) => `<option value="${i}">${n}</option>`).join('');

  function saveFile(name, content) { const a = document.createElement('a'); a.href = URL.createObjectURL(new Blob([content], { type: 'text/plain;charset=utf-8' })); a.download = name; a.click(); setTimeout(() => URL.revokeObjectURL(a.href), 5000); }
  // ShiftHandoff: every unresolved load, whatever the filters; timing risks and holds first.
  function ShiftHandoff() {
    const pending = st.data.filter(d => issues(d).length).sort((a, b) => Number(!!red(b)) - Number(!!red(a)) || due(a) - due(b));
    const report = 'FleetOps · Sample shift · Dec 15 · MT\n' + pending.length + ' open loads\n\n' + pending.map(d => `L-${d.id} · ${d.customer} · ${city[d.a]} → ${city[d.b]}\n${issues(d).join(' / ')} · ${d.assigned ? 'Claimed by PN' : 'Unclaimed'}\n${d.notes.join('\n')}`).join('\n\n');
    dialog('Shift summary', '<p>All unresolved loads, including those outside your filters. Timing risks and holds come first.</p><textarea aria-label="Shift summary" rows="12" readonly>' + esc(report) + '</textarea>', 'Download text', () => saveFile('FleetOps-shift.txt', report));
  }
  function exportList() {
    const list = [['Load', 'Customer', 'From', 'To', 'Driver', 'Status', 'Next stop', 'Delivery appointment MT', 'Delivery ETA MT', 'Delivery arrived MT', 'Delivery departed MT', 'Issues'],
      ...st.rows.map(d => { const q = d.stops.delivery; return ['L-' + d.id, d.customer, city[d.a], city[d.b], driver(d), states[d.s], nextStop(d).text, time(q.appt), time(q.eta), time(q.arr), time(q.dep), issues(d).join(' / ')]; })];
    saveFile('FleetOps-loads.csv', list.map(r => r.map(v => '"' + (/^\s*[+=@-]/.test(v) ? "'" : '') + String(v).replaceAll('"', '""') + '"').join(',')).join('\r\n'));
  }

  // ---- Events: one delegated listener each, no inline handlers -------------------------------------------
  document.addEventListener('click', e => {
    const t = e.target.closest('[data-action]');
    if (t && actions[t.dataset.action]) { actions[t.dataset.action](t); return; }
    const row = e.target.closest('#list tr[data-load]');
    if (row) choose(+row.dataset.load);
  });
  $('query').addEventListener('input', () => render());
  narrow.addEventListener('change', () => render());
  document.addEventListener('keydown', e => {
    if ($('modal').open || e.metaKey || e.ctrlKey || e.altKey) return;
    if (e.key === 'Escape') { if (st.show && narrow.matches) closeSide(); else $('query').blur(); return; }
    if (st.view === 3 || e.target.tagName === 'INPUT' || e.target.tagName === 'TEXTAREA' || e.target.tagName === 'SELECT') return;
    if (e.key === '/') { e.preventDefault(); $('query').focus(); return; }
    // Detail tabs: ←/→ move between Stops, Documents and Activity.
    if (e.target.getAttribute('role') === 'tab' && (e.key === 'ArrowLeft' || e.key === 'ArrowRight')) {
      e.preventDefault(); st.section = (st.section + (e.key === 'ArrowRight' ? 1 : 2)) % 3; LoadDetail(); $('dtab-' + st.section)?.focus(); return;
    }
    const inList = e.target === document.body || e.target.closest?.('#list');
    if (e.key === 'Enter' && e.target.dataset?.load && inList) { e.preventDefault(); choose(+e.target.dataset.load, narrow.matches ? 'panel' : 'row'); return; }
    if ((e.key === 'ArrowUp' || e.key === 'ArrowDown') && inList && st.rows.length) {
      e.preventDefault();
      const r = st.rows, i = r.indexOf(current());
      st.selected = r[Math.max(0, Math.min(r.length - 1, i + (e.key === 'ArrowUp' ? -1 : 1)))].id; st.section = 0;
      render('row'); document.querySelector('.sel')?.scrollIntoView({ block: 'nearest' });
    }
  });

  $('searchBox').insertAdjacentHTML('afterbegin', icon('search'));
  $('reset').innerHTML = icon('reset'); $('export').innerHTML = icon('download');
  render();
})();
