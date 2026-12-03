const { install: installPagination, pager } = require('./support/table-pagination.cjs');
const test = require('node:test');
const assert = require('node:assert/strict');
const vm = require('node:vm');
const fs = require('node:fs');
const tick = () => new Promise(resolve => setImmediate(resolve));

async function surface(respond, options = {}) {
  class Element {
    constructor() { this.children = []; this.classList = { add() {}, remove() {} }; this.listeners = {}; this.dataset = {}; this.attributes = {}; this.value = ''; this.hidden = true; this.options = []; this.style = { setProperty() {} }; }
    append(...nodes) { for (const node of nodes) this.children.push(...(node.fragment ? node.children : [node])); }
    replaceChildren(...nodes) { this.children = nodes; this.options = nodes; }
    setAttribute(k, v) { this.attributes[k] = v; }
    removeAttribute(k) { delete this.attributes[k]; }
    getBoundingClientRect() { return { top:100, bottom:120, right:600, left:200, width:400, height:100 }; }
    addEventListener(k, fn) { this.listeners[k] = fn; }
    dispatchEvent(event) { this.listeners[event.type]?.(event); }
    getAttribute(k) { return this.attributes[k] ?? null; }
    removeEventListener(k, fn) { if (this.listeners[k] === fn) delete this.listeners[k]; }
    emit(k) { this.listeners[k]?.({ preventDefault() {} }); }
    focus() {}
    reset() {}
    showModal() { this.open = true; }
    close() { this.open = false; this.emit("close"); }
    closest() { return this; }
    querySelector() { return this.p ||= new Element(); }
  }
  const elements = new Proxy({}, { get: (obj, id) => obj[id] ||= Object.assign(new Element(), { id }) });
  elements['incident-pagination'] = pager('incidentes');
  elements['incident-trigger-pagination'] = pager();
  const sortHandlers = new Map();
  const sorts = ['date', 'duration'].map(key => { const el = new Element(); el.dataset.incidentSort = key; return el; });
  const fields = new Map([['groupId', 'g'], ['hostId', ''], ['severity', ''], ['q', '']]);
  const severityOptions = ['Não classificada', 'Informação', 'Atenção', 'Média', 'Alta', 'Desastre'].map((label, index) => {
    const option = new Element(); option.value = String(index); option.checked = true;
    option.nextElementSibling = { textContent: label }; return option;
  });
  const storage = new Map(options.saved ? [['routiva.incidents.filters', JSON.stringify(options.saved)]] : []);
  for (const [key, id] of [['groupId', 'incident-group'], ['hostId', 'incident-host'], ['q', 'incident-query']]) {
    Object.defineProperty(elements[id], 'value', { get: () => fields.get(key), set: value => fields.set(key, value) });
  }
  elements['incident-group'].options = [{ value: 'g', textContent: 'POP', dataset: {} }];
  elements['incident-host'].options = [{ value: '1', textContent: 'Router · 10.0.0.1', dataset: { groups: 'g' } }];
  elements['incident-group'].options.push(...(options.extraGroups || []));
  elements['incident-host'].options.push(...(options.extraHosts || []));
  elements['incident-filters'].elements = { namedItem: key => elements[{ groupId: 'incident-group', hostId: 'incident-host', q: 'incident-query' }[key]] };
  const timers = new Map(), intervals = [], requests = [], events = {}, locations = [], transports = [];
  const main = new Element(); main.dataset.timeZone = 'America/Sao_Paulo'; main.dataset.canUpdate = options.admin ? 'true' : 'false'; main.content = 'csrf';
  const context = {
    confirm: options.confirm || (() => true),
    Event: class { constructor(type) { this.type = type; } },
    innerHeight: 800,
    document: { documentElement: { clientWidth: 1200 }, getElementById: id => elements[id], createElement: () => new Element(), createElementNS: () => new Element(), createTextNode: text => ({ textContent: text }), createDocumentFragment: () => Object.assign(new Element(), { fragment: true }), querySelector: () => main, addEventListener() {}, removeEventListener() {}, querySelectorAll: selector => selector === '[data-opened-at]' ? [] : selector === '[data-incident-severity]' ? severityOptions : selector === '[data-incident-date]' ? (elements['incident-rows'].children[0]?.children ?? []).filter(row => row.dataset.severity != null).map(row => row.children[1]) : sorts },
    localStorage: { getItem: key => storage.get(key) || null, setItem: (key, value) => storage.set(key, value) },
    location: { search: options.search ?? '?groupId=g&page=2' }, history: { replaceState(state, title, url) { locations.push(url); } },
    navigator: { clipboard: { writeText: options.copy || (async () => {}) } },
    FormData: class { constructor() { return fields; } }, URLSearchParams, AbortController, AbortSignal, Intl, Date: options.Date || Date,
    setTimeout(fn, ms) { const id = timers.size + 1; timers.set(id, { fn, ms }); return id; },
    clearTimeout(id) { timers.delete(id); }, setInterval(fn) { intervals.push(fn); return intervals.length; }, clearInterval() {},
    addEventListener(key, fn) { events[key] = fn; },
    fetch: async (url, init) => { if (options.api && !url.includes('grouped-data')) return options.api(url, init); const params = init?.method === 'POST' ? new URLSearchParams(JSON.parse(init.body)) : new URL(url, 'http://localhost').searchParams; transports.push({ url, init }); requests.push(params); return respond(params); },
  };
  const tableStates = {};
  context.TableState = {
    loading(id) { tableStates[id] = ['loading']; },
    done(id) { tableStates[id] = ['done']; },
    error(id, message) { tableStates[id] = ['error', message]; },
  };
  context.window = context;
  installPagination(context);
  const tableSort = vm.runInContext('TableSort', context);
  const bindSort = tableSort.bind;
  tableSort.bind = (id, callback) => { sortHandlers.set(id, callback); bindSort(id, callback); };
  vm.runInNewContext(require('node:fs').readFileSync('src/main/resources/static/host-menu.js', 'utf8'), context);
  vm.runInNewContext(fs.readFileSync(require('node:path').join(__dirname, '../../main/resources/static/multi-picker.js'), 'utf8'), context);
  vm.runInNewContext(fs.readFileSync('src/main/resources/static/incidents.js', 'utf8'), context);
  await tick();
  return { elements, tableStates, fields, requests, sorts, sortHandlers, events, timers, intervals, severityOptions, storage, locations, transports, rows: () => elements['incident-rows'].children[0].children };
}
const row = { eventId: '1', name: '<script>original trigger</script>', severity: 4, severityLabel: 'Alta', timestamp: Date.now() - 87 * 60000, hosts: [{ name: 'Router', ip: '10.0.0.1' }] };
function response(params) { return { ok: true, json: async () => ({ rows: [row], total: 32, page: Number(params.get('page')), pages: 4, size: 10, updatedAt: Date.now(), warning: '' }) }; }

test('renders eight columns safely and calculates durations locally', async () => {
  const ui = await surface(response);
  const cells = ui.rows().find(node => node.dataset.severity != null).children;
  assert.equal(cells.length, 8);
  assert.equal(cells[7].textContent, "—");
  assert.equal(cells[3].children[0].children[0].children[0].textContent, 'Router');
  assert.equal(cells[3].children[0].children[0].children[1].children[0].children[2].href, 'winbox://10.0.0.1');
  assert.equal(cells[6].textContent, 'Não');
  assert.equal(cells[4].children[0].textContent, row.name);
  assert.equal(cells[4].children[0].title, row.name);
  assert.equal(cells[5].children[0].children[1].textContent, '1 h 27 min');
  assert.equal(ui.elements['incident-rows-count'].textContent, '32 encontrados');
  assert.equal(ui.requests[0].get('page'), null);
  ui.intervals[0](); assert.equal(ui.requests.length, 1);
});

test('refresh retains applied filters and submit applies current filters', async () => {
  const ui = await surface(response);
  ui.fields.set('q', 'unsubmitted text');
  [...ui.timers.values()].find(timer => timer.ms === 60000).fn(); await tick();
  assert.equal(ui.requests.at(-1).get('page'), null);
  assert.equal(ui.requests.at(-1).get('q'), null);
  ui.elements['incident-filters'].emit('submit'); await tick();
  assert.equal(ui.requests.at(-1).get('q'), null);
  assert.equal(ui.requests.at(-1).get('page'), null);

});

test('errors keep successful rows and timestamp; retry recovers', async () => {
  let fail = false;
  const ui = await surface(params => fail ? { ok: false } : response(params));
  const rows = ui.rows(), updated = ui.elements['incident-updated'].textContent;
  fail = true; ui.elements['incident-retry'].emit('click'); await tick();
  assert.equal(ui.rows(), rows);
  assert.equal(ui.elements['incident-updated'].textContent, updated);
  assert.equal(ui.elements['incident-error'].hidden, false);
  fail = false; ui.elements['incident-retry'].emit('click'); await tick();
  assert.equal(ui.elements['incident-error'].hidden, true);
});

test('rapid clicks cannot create concurrent requests', async () => {
  let finish;
  const ui = await surface(params => new Promise(resolve => { finish = () => resolve(response(params)); }));
  ui.elements['incident-filters'].emit('submit');
  ui.elements['incident-retry'].emit('click');
  assert.equal(ui.requests.length, 1);
  finish(); await tick();
});

test('distinguishes an empty filtered result and displays partial-data warnings', async () => {
  const ui = await surface(() => ({ ok: true, json: async () => ({ rows: [], total: 0, page: 1, pages: 1, size: 10, updatedAt: Date.now(), warning: '' }) }));
  assert.equal(incidents(ui).length, 0);
  assert.deepEqual(ui.tableStates['incident-rows'], ['done']);
  assert.equal(ui.elements['incident-warning'].hidden, true);
  const partial = await surface(params => ({ ok: true, json: async () => ({ ...(await response(params).json()), warning: 'Dados parciais' }) }));
  assert.equal(partial.elements['incident-warning'].hidden, false);
  assert.equal(partial.rows()[0].className, 'incident-period');
});

test('changing groups removes a host outside the selected group', async () => {
  const ui = await surface(response);
  const outside = { value: '1', selected: true, dataset: { groups: 'other' } };
  const inside = { value: '2', selected: false, dataset: { groups: 'g' } };
  ui.elements['incident-host'].options = [outside, inside];
  ui.elements['incident-host'].value = '1';
  ui.elements['incident-group'].options[0].selected = true;
  ui.elements['incident-group'].emit('change');
  assert.equal(outside.disabled, true);
  assert.equal(inside.disabled, false);
  assert.equal(outside.selected, false);
});

test('severities start all selected and each click independently toggles the filter', async () => {
  const ui = await surface(response);
  assert.ok(ui.severityOptions.every(option => option.checked));
  assert.equal(ui.requests[0].get('severity'), '');
  ui.severityOptions[2].checked = false; ui.severityOptions[2].emit('change');
  assert.equal(ui.elements['incident-severity-summary'].textContent, '5 severidades selecionadas');
  ui.elements['incident-filters'].emit('submit'); await tick();
  assert.equal(ui.requests.at(-1).get('severity'), '0,1,3,4,5');
  ui.severityOptions.forEach(option => { option.checked = false; });
  ui.elements['incident-filters'].emit('submit'); await tick();
  assert.equal(ui.requests.at(-1).get('severity'), 'none');
});

test('restores browser filters while explicit diagnostic links override saved choices', async () => {
  const saved = { groupId: 'g', hostId: '', severity: '2,4', q: 'router' };
  const ui = await surface(response, { saved, search: '' });
  assert.equal(ui.requests[0].get('q'), null);
  assert.equal(ui.requests[0].get('severity'), '2,4');
  assert.deepEqual(ui.severityOptions.filter(option => option.checked).map(option => option.value), ['2', '4']);
  ui.fields.set('q', 'new filter'); ui.elements['incident-filters'].emit('input');
  assert.equal(JSON.parse(ui.storage.get('routiva.incidents.filters')).q, undefined);
  const linked = await surface(response, { saved, search: '?groupId=g&severity=5' });
  assert.equal(linked.requests[0].get('q'), null);
  assert.equal(linked.requests[0].get('severity'), '5');
  const empty = await surface(response, { saved: { severity: 'none' }, search: '' });
  assert.ok(empty.severityOptions.every(option => !option.checked));
});

test('severity changes automatically apply filters and reset pagination', async () => {
  const ui = await surface(response);
  ui.severityOptions[2].checked = false; ui.severityOptions[2].emit('change');
  [...ui.timers.values()].find(timer => timer.ms === 300).fn(); await tick();
  assert.equal(ui.requests.at(-1).get('severity'), '0,1,3,4,5');
  assert.equal(ui.requests.at(-1).get('page'), null);
});

test('filter changes during an active request queue the latest selection', async () => {
  const completions = [];
  const ui = await surface(params => new Promise(resolve => completions.push(() => resolve(response(params)))));
  ui.severityOptions[2].checked = false; ui.severityOptions[2].emit('change');
  [...ui.timers.values()].find(timer => timer.ms === 300).fn();
  assert.equal(ui.requests.length, 1);
  completions.shift()(); await tick();
  assert.equal(ui.requests.length, 2);
  assert.equal(ui.requests[1].get('severity'), '0,1,3,4,5');
  completions.shift()(); await tick();
  assert.equal(ui.elements['incident-error'].hidden, true);
});

test('searchable pickers allow multiple groups and hosts and persist selections', async () => {
  const ui = await surface(response, {
    extraGroups: [{ value: 'other', textContent: 'Other group', dataset: {} }],
    extraHosts: [{ value: '2', textContent: 'Other router · 10.0.0.2', dataset: { groups: 'other' } }],
  });
  const groupLabels = ui.elements['incident-group-options'].children.slice(1);
  groupLabels[1].children[0].checked = true; groupLabels[1].children[0].emit('change');
  assert.equal(ui.elements['incident-group-summary'].textContent, '2 grupos selecionados');
  const hostLabels = ui.elements['incident-host-options'].children.slice(1);
  for (const label of hostLabels) { label.children[0].checked = true; label.children[0].emit('change'); }
  assert.equal(ui.elements['incident-host-summary'].textContent, '2 hosts selecionados');
  ui.elements['incident-host-search'].value = '10.0.0.2'; ui.elements['incident-host-search'].emit('input');
  assert.equal(hostLabels[0].hidden, true);
  assert.equal(hostLabels[1].hidden, false);
  ui.elements['incident-filters'].emit('submit'); await tick();
  assert.equal(ui.requests.at(-1).get('groupId'), 'g,other');
  assert.equal(ui.requests.at(-1).get('hostId'), '1,2');
  const saved = JSON.parse(ui.storage.get('routiva.incidents.filters'));
  assert.equal(saved.hostId, '1,2');
  groupLabels[1].children[0].checked = false; groupLabels[1].children[0].emit('change');
  assert.equal(ui.elements['incident-host'].options[1].selected, false);
  assert.equal(JSON.parse(ui.storage.get('routiva.incidents.filters')).hostId, '1');
});

test('first picker option acts on filtered groups and hosts, or on all options when the search is empty', async () => {
  const ui = await surface(response, {
    extraGroups: [{ value: 'other', textContent: 'Other group', dataset: {} }],
    extraHosts: [{ value: '2', textContent: 'Other router', dataset: { groups: 'other' } }],
  });
  const groupAll = ui.elements['incident-group-options'].children[0];
  assert.equal(groupAll.children[1].textContent, 'Selecionar todos os grupos de hosts');
  assert.equal(groupAll.children[0].indeterminate, true);
  ui.elements['incident-group-search'].value = 'POP'; ui.elements['incident-group-search'].emit('input');
  assert.equal(groupAll.children[1].textContent, 'Selecionar resultados da busca');
  groupAll.children[0].checked = true; groupAll.children[0].emit('change');
  assert.equal(ui.elements['incident-group'].options.find(option => option.value === 'other').selected, false);
  ui.elements['incident-group-search'].value = ''; ui.elements['incident-group-search'].emit('input');
  groupAll.children[0].checked = true; groupAll.children[0].emit('change');
  assert.ok(ui.elements['incident-group'].options.every(option => option.selected));
  assert.equal(groupAll.children[0].indeterminate, false);
  const hostAll = ui.elements['incident-host-options'].children[0];
  assert.equal(hostAll.children[1].textContent, 'Selecionar todos os hosts');
  hostAll.children[0].checked = true; hostAll.children[0].emit('change');
  assert.ok(ui.elements['incident-host'].options.every(option => option.selected));
  assert.equal(JSON.parse(ui.storage.get('routiva.incidents.filters')).hostId, '1,2');
  ui.elements['incident-host-search'].value = 'Other'; ui.elements['incident-host-search'].emit('input');
  assert.equal(hostAll.children[0].checked, true);
  hostAll.children[0].checked = false; hostAll.children[0].emit('change');
  assert.equal(JSON.parse(ui.storage.get('routiva.incidents.filters')).hostId, '1');
});

test('shows acknowledged incidents in the recognition column', async () => {
  const ui = await surface(params => ({ ok: true, json: async () => ({ rows: [{ ...row, acknowledged: true }], total: 1, page: 1, pages: 1, updatedAt: Date.now(), warning: '' }) }));
  const cells = ui.rows().find(node => node.dataset.severity != null).children;
  assert.equal(cells[6].children[0].textContent, 'Sim');
  assert.equal(cells[6].children[0].className, 'incident-acknowledged');
  assert.equal(cells[6].title, 'Incidente reconhecido');
});

function fixedClock(iso) {
  let now = new Date(iso).getTime();
  class Clock extends Date { static now() { return now; } }
  return { Date: Clock, advance: value => { now = new Date(value).getTime(); } };
}
function snapshotResponse(rows) {
  return { ok: true, json: async () => ({ rows, total: rows.length, updatedAt: Date.now(), warning: '' }) };
}
function headers(ui) { return ui.rows().filter(node => node.className === 'incident-period'); }
function incidents(ui) { return ui.rows().flatMap(node => node.fragment ? node.children : [node]).filter(node => node.dataset.severity != null); }

test('paginates the complete result before grouping, with no extra query on page or view changes', async () => {
  const clock = fixedClock('2026-01-01T15:00:00Z');
  const makeRows = (count, period, date) => Array.from({ length: count }, (_, i) => ({
    ...row, eventId: period + i, timestamp: Date.parse(date) + i,
  }));
  const ui = await surface(() => snapshotResponse([
    ...makeRows(30, 'today', '2026-01-01T04:00:00Z'),
    ...makeRows(40, 'yesterday', '2025-12-31T04:00:00Z'),
    ...makeRows(31, 'older', '2025-12-01T04:00:00Z'),
  ]), clock);
  const pagination = ui.elements['incident-pagination'];
  const counts = () => headers(ui).map(h => h.children[0].children[0].children[2].textContent);
  assert.equal(pagination.children[0].textContent, 'Exibindo 1–50 de 101 incidentes');
  assert.deepEqual(counts(), ['30 incidentes', '20 incidentes']);
  assert.equal(incidents(ui).length, 50);
  const today = headers(ui)[0].children[0].children[0];
  assert.equal(today.getAttribute('aria-expanded'), 'true');
  today.emit('click');
  assert.equal(today.getAttribute('aria-expanded'), 'false');
  assert.equal(incidents(ui).filter(tr => !tr.hidden).length, 20);
  today.emit('click');
  assert.equal(incidents(ui).filter(tr => !tr.hidden).length, 50);
  pagination.children[8].emit('click');
  assert.deepEqual(counts(), ['20 incidentes', '30 incidentes']);
  assert.equal(incidents(ui).length, 50);
  assert.equal(ui.elements['incident-range'].textContent, 'Exibindo 50 de 101 incidentes');
  const all = ui.elements['incident-select-all'];
  all.checked = true; all.emit('change');
  assert.ok(incidents(ui).every(tr => tr.children[0].children[0].checked));
  ui.elements['incident-view-list'].emit('click');
  assert.equal(headers(ui).length, 0);
  assert.equal(incidents(ui).length, 50);
  assert.equal(incidents(ui)[0].children[1].textContent, '31/12/2025 01:00:00');
  assert.equal(ui.storage.get('routiva.incidents.view'), 'list');
  assert.equal(ui.elements['incident-view-list'].getAttribute('aria-pressed'), 'true');
  ui.elements['incident-view-grouped'].emit('click');
  assert.equal(ui.elements['incident-view-grouped'].getAttribute('aria-pressed'), 'true');
  assert.deepEqual(counts(), ['20 incidentes', '30 incidentes']);
  pagination.children[8].emit('click');
  assert.equal(incidents(ui).length, 1);
  assert.equal(incidents(ui)[0].children[0].children[0].checked, false);
  assert.equal(ui.requests.length, 1);
});

test('sorts the full snapshot before pagination using the shifted date column', async () => {
  const clock = fixedClock('2026-01-01T15:00:00Z');
  const rows = Array.from({ length: 51 }, (_, index) => ({
    ...row, eventId: String(index), timestamp: Date.parse('2026-01-01T04:00:00Z') + index * 1000,
  }));
  const ui = await surface(() => snapshotResponse(rows), clock);
  const firstId = () => incidents(ui)[0].children[0].children[0].value;
  assert.equal(firstId(), '50');
  ui.sortHandlers.get('incident-rows')({ column: 1, direction: 'ascending' });
  assert.equal(firstId(), '0');
  ui.elements['incident-view-list'].emit('click');
  assert.equal(firstId(), '0');
  assert.equal(ui.requests.length, 1);
});

test('selects all groups on the page, preserves selection across views and clears on filtering', async () => {
  const clock = fixedClock('2026-01-01T15:00:00Z');
  const rows = [
    { ...row, timestamp: Date.parse('2026-01-01T04:00:00Z') },
    { ...row, eventId: '2', timestamp: Date.parse('2025-12-01T04:00:00Z') },
  ];
  const ui = await surface(() => snapshotResponse(rows), { ...clock, admin: true });
  const all = ui.elements['incident-select-all'];
  all.checked = true; all.emit('change');
  assert.equal(ui.elements['incident-bulk-open'].disabled, false);
  ui.elements['incident-view-list'].emit('click');
  assert.equal(all.checked, true);
  assert.deepEqual(incidents(ui).map(tr => tr.children[0].children[0].checked), [true, true]);
  const checkbox = incidents(ui)[1].children[0].children[0];
  checkbox.checked = false; checkbox.emit('change');
  assert.equal(all.indeterminate, true);
  ui.severityOptions[0].checked = false; ui.severityOptions[0].emit('change');
  assert.equal(all.indeterminate, false);
  assert.equal(ui.elements['incident-bulk-open'].disabled, true);
});

test('confirms a bulk update, reports uncertain events and refreshes once', async () => {
  const rows = [row, { ...row, eventId: '2' }];
  let confirmed = false;
  const updates = [];
  const ui = await surface(() => snapshotResponse(rows), {
    admin: true, confirm: () => confirmed,
    api: async (url, request) => {
      updates.push({ url, changes: JSON.parse(request.body) });
      return { ok: updates.length === 1, status: updates.length === 1 ? 200 : 502 };
    },
  });
  const all = ui.elements['incident-select-all'];
  all.checked = true; all.emit('change');
  ui.elements['incident-bulk-open'].emit('click');
  ui.elements['incident-bulk-message'].value = 'Investigando';
  ui.elements['incident-bulk-form'].emit('input');
  assert.equal(ui.elements['incident-bulk-message-count'].textContent, '12 / 1.800');
  const submit = () => ui.elements['incident-bulk-form'].listeners.submit({ preventDefault() {} });
  await submit();
  assert.equal(updates.length, 0);
  confirmed = true;
  await submit();
  assert.equal(updates.length, 2);
  assert.ok(updates.every(update => update.changes.message === 'Investigando'));
  assert.match(ui.elements['incident-bulk-result'].textContent, /1 de 2.*ID 2.*sem confirmação/);
  assert.equal(ui.elements['incident-bulk-open'].disabled, true);
  assert.equal(ui.requests.length, 2);
});

test('bulk dialog can request closing selected incidents without a message', async () => {
  const updates = [];
  const ui = await surface(() => snapshotResponse([row, { ...row, eventId: '2' }]), {
    admin: true,
    confirm: message => {
      assert.match(message, /fechamento de 2 incidentes selecionados/);
      return true;
    },
    api: async (url, request) => {
      updates.push(JSON.parse(request.body));
      return { ok: true };
    },
  });
  const all = ui.elements['incident-select-all'];
  all.checked = true;
  all.emit('change');
  ui.elements['incident-bulk-open'].emit('click');
  assert.equal(ui.elements['incident-bulk-save'].disabled, true);
  ui.elements['incident-bulk-finalize'].checked = true;
  ui.elements['incident-bulk-form'].emit('change');
  assert.equal(ui.elements['incident-bulk-save'].disabled, false);
  await ui.elements['incident-bulk-form'].listeners.submit({ preventDefault() {} });
  assert.equal(updates.length, 2);
  assert.ok(updates.every(update => update.close && update.message === ''));
});

test('bulk dialog gates severity changes and sends only the selected acknowledgement action', async () => {
  const updates = [];
  const ui = await surface(() => snapshotResponse([row]), {
    admin: true,
    api: async (url, request) => {
      updates.push(JSON.parse(request.body));
      return { ok: true };
    },
  });
  const el = id => ui.elements[`incident-bulk-${id}`];
  const all = ui.elements['incident-select-all'];
  all.checked = true; all.emit('change');
  el('open').emit('click');
  assert.equal(el('save').disabled, true);
  assert.equal(el('severity-0').disabled, true);
  el('change-severity').checked = true; el('change-severity').emit('change');
  assert.equal(el('severity-0').disabled, false);
  assert.equal(el('severity-0').checked, true);
  assert.equal(el('save').disabled, false);
  el('change-severity').checked = false; el('change-severity').emit('change');
  assert.equal(el('severity-0').checked, false);
  assert.equal(el('save').disabled, true);
  el('change-severity').checked = true; el('change-severity').emit('change');
  assert.equal(el('severity-0').checked, true);
  el('severity-0').checked = false;
  el('severity-5').checked = true;
  el('ack').checked = true; el('ack').emit('change');
  el('unack').checked = true; el('unack').emit('change');
  assert.equal(el('ack').checked, false);
  await el('form').listeners.submit({ preventDefault() {} });
  assert.deepEqual(updates, [{
    message: '', severity: 5, acknowledge: false, unacknowledge: true, allowNoop: true,
  }]);
  assert.equal(el('dialog').open, false);
});

test('regroups locally at midnight across year boundary without querying Zabbix', async () => {
  const clock = fixedClock('2026-01-01T02:59:59Z');
  const ui = await surface(() => snapshotResponse([{ ...row, timestamp: Date.parse('2025-12-31T15:00:00Z') }]), clock);
  assert.equal(headers(ui)[0].dataset.period, 'today');
  clock.advance('2026-01-01T03:00:00Z'); ui.intervals[0]();
  assert.equal(headers(ui)[0].dataset.period, 'yesterday');
  assert.equal(ui.requests.length, 1);
});

test('shows only the time until the incident reaches 24 hours in either view', async () => {
  const clock = fixedClock('2026-01-01T14:59:59Z');
  const ui = await surface(() => snapshotResponse([{ ...row, timestamp: Date.parse('2025-12-31T15:00:00Z') }]), clock);
  const date = () => incidents(ui)[0].children[1].textContent;
  assert.equal(headers(ui)[0].dataset.period, 'yesterday');
  assert.equal(date(), '12:00:00');
  ui.elements['incident-view-list'].emit('click');
  assert.equal(date(), '12:00:00');
  clock.advance('2026-01-01T15:00:00Z'); ui.intervals[0]();
  assert.equal(date(), '31/12/2025 12:00:00');
  ui.elements['incident-view-grouped'].emit('click');
  assert.equal(date(), '31/12/2025 12:00:00');
  assert.equal(ui.requests.length, 1);
});

test('calendar boundaries respect the configured timezone at a daylight saving transition', async () => {
  const clock = fixedClock('2018-11-05T02:30:00Z');
  const ui = await surface(() => snapshotResponse([
    { ...row, eventId: 'today', timestamp: Date.parse('2018-11-05T02:00:00Z') },
    { ...row, eventId: 'yesterday', timestamp: Date.parse('2018-11-04T03:00:00Z') },
    { ...row, eventId: 'week', timestamp: Date.parse('2018-11-04T02:59:59Z') },
  ]), clock);
  assert.deepEqual(headers(ui).map(h => h.dataset.period), ['today', 'yesterday', 'week']);
});

test('incident name picker supports multiple exact names and updates counts locally', async () => {
  const rows = [row, { ...row, eventId: '2', name: 'Link indisponível' },
    { ...row, eventId: '3', name: 'Latência alta' }];
  const ui = await surface(() => ({ ok: true, json: async () => ({ rows, total: 3, updatedAt: Date.now(), warning: '' }) }));
  const options = ui.elements['incident-name-options'].children;
  options[1].children[0].checked = true;
  options[1].children[0].emit('change');
  options[2].children[0].checked = true;
  options[2].children[0].emit('change');
  assert.equal(ui.elements['incident-name-summary'].textContent, '2 incidentes selecionados');
  assert.equal(ui.elements['incident-rows-count'].textContent, '2 encontrados');
  assert.equal(ui.rows().filter(node => node.dataset.severity != null).length, 2);
  assert.equal(ui.requests.length, 1);
  const saved = JSON.parse(ui.storage.get('routiva.incidents.filters'));
  assert.equal(JSON.parse(saved.incidentNames).length, 2);
});

test('restores incident names with commas and preserves selection through refresh', async () => {
  const name = 'Perda alta, enlace São Paulo';
  const ui = await surface(() => ({ ok: true, json: async () => ({ rows: [{ ...row, name }, row], total: 2, updatedAt: Date.now(), warning: '' }) }),
    { search: '', saved: { incidentNames: JSON.stringify([name]) } });
  assert.equal(ui.elements['incident-name-summary'].textContent, name);
  assert.equal(ui.elements['incident-rows-count'].textContent, '1 encontrado');
  [...ui.timers.values()].find(timer => timer.ms === 60000).fn(); await tick();
  assert.equal(ui.elements['incident-name-summary'].textContent, name);
  assert.equal(ui.elements['incident-rows-count'].textContent, '1 encontrado');
});

const details = { eventId: '1', name: 'Link', severity: 4, acknowledged: false, closed: false,
  closing: false, writable: true, manualClose: true,
  history: [{ timestamp: Date.now(), user: 'Operador', action: 6, message: '<script>mensagem</script>' }] };

test('incident link opens modal with safely rendered history and date remains plain text', async () => {
  const ui = await surface(() => ({ ok: true, json: async () => ({ rows: [{ ...row, hasMessages: true, messageCount: 3 }], total: 1, updatedAt: Date.now(), warning: '' }) }), {
    admin: true, api: async () => ({ ok: true, json: async () => details }),
  });
  const cells = ui.rows().find(node => node.dataset.severity != null).children;
  assert.equal(cells[4].children.length, 1);
  assert.equal(cells[7].children[0].children[1].textContent, "3");
  assert.equal(cells[7].children[0].attributes["aria-label"], "Ver 3 mensagens do incidente");
  assert.equal(cells[1].children.length, 0);
  assert.equal(cells[4].children[0].className, 'incident-description incident-link');
  cells[4].children[0].emit('click'); await tick();
  assert.equal(ui.elements['incident-dialog'].open, true);
  assert.equal(ui.elements['incident-history'].children[0].children[3].children[0].textContent, '<script>mensagem</script>');
  assert.equal(ui.elements['incident-update-save'].disabled, true);
});

test('modal disables manual close and severity without Zabbix write permissions', async () => {
  const ui = await surface(response, { admin: true,
    api: async () => ({ ok: true, json: async () => ({ ...details, writable: false }) }),
  });
  ui.rows().find(node => node.dataset.severity != null).children[4].children[0].emit('click'); await tick();
  assert.equal(ui.elements['incident-close'].disabled, true);
  assert.equal(ui.elements['incident-update-severity-4'].disabled, true);
  assert.equal(ui.elements['incident-update-save'].disabled, true);
});

test('uncertain update preserves message and prevents duplicate submission', async () => {
  let posts = 0;
  const ui = await surface(response, { admin: true, api: async (url, init) => {
    if (init.method === 'POST') { posts++; return { ok: false, status: 502 }; }
    return { ok: true, json: async () => details };
  } });
  ui.rows().find(node => node.dataset.severity != null).children[4].children[0].emit('click'); await tick();
  ui.elements['incident-message'].value = 'Investigando';
  await ui.elements['incident-update-form'].listeners.submit({ preventDefault() {} });
  assert.equal(posts, 1);
  assert.equal(ui.requests.length, 2);
  assert.equal(ui.elements['incident-message'].value, 'Investigando');
  assert.equal(ui.elements['incident-update-save'].disabled, true);
  await ui.elements['incident-update-form'].listeners.submit({ preventDefault() {} });
  assert.equal(posts, 1);
});


test('large saved selections use a short POST URL and never copy incident names into headers', async () => {
  const names = Array.from({ length: 300 }, (_, i) => `Incidente São Paulo ${i} ${'x'.repeat(100)}`);
  const hosts = Array.from({ length: 800 }, (_, i) => ({ value: String(i + 2), textContent: `Host ${i}`, dataset: { groups: 'g' } }));
  const ui = await surface(response, { search: '', extraHosts: hosts,
    saved: { incidentNames: JSON.stringify(names), hostId: hosts.map(host => host.value).join(',') } });
  const request = ui.transports[0];
  assert.equal(request.url, '/api/incidents/grouped-data');
  assert.equal(request.init.method, 'POST');
  assert.equal(ui.requests[0].has('incidentNames'), false);
  assert.equal(ui.requests[0].get('hostId'), hosts.map(host => host.value).join(','));
  assert.equal(ui.locations[0], '/incidentes');
  assert.ok(ui.locations.every(url => url.length < 1600 && !url.includes('incidentNames')));
  assert.equal(ui.elements['incident-name-summary'].textContent, '300 incidentes selecionados');
});


test('only changed severity is sent and confirmed update refreshes the open modal', async () => {
  const sent = [];
  const ui = await surface(response, { admin: true, api: async (url, init) => {
    if (init.method === 'POST') { sent.push(JSON.parse(init.body)); return { ok: true }; }
    return { ok: true, json: async () => details };
  } });
  ui.rows().find(node => node.dataset.severity != null).children[4].children[0].emit('click'); await tick();
  assert.equal(ui.elements['incident-update-save'].disabled, true);
  ui.elements['incident-update-severity-4'].checked = false; ui.elements['incident-update-severity-2'].checked = true; ui.elements['incident-update-severity-2'].emit('change');
  assert.equal(ui.elements['incident-update-save'].disabled, false);
  ui.elements['incident-update-severity-2'].checked = false; ui.elements['incident-update-severity-4'].checked = true; ui.elements['incident-update-severity-4'].emit('change');
  assert.equal(ui.elements['incident-update-save'].disabled, true);
  ui.elements['incident-message'].value = 'Observação'; ui.elements['incident-message'].emit('input');
  assert.equal(ui.elements['incident-message-count'].textContent, '10 / 1.800');
  await ui.elements['incident-update-form'].listeners.submit({ preventDefault() {} });
  assert.equal(sent.length, 1);
  assert.equal(sent[0].severity, null);
  assert.equal(ui.elements['incident-dialog'].open, true);
});

test('history disclosure expands action details and a long message in place', async () => {
  const message = 'Linha longa '.repeat(200) + '\nOutra linha';
  const incidentDetails = { eventId: '1', name: 'Link', severity: 4, acknowledged: true,
    closed: false, closing: false, writable: true, manualClose: true,
    history: [{ timestamp: Date.now(), user: 'Operador', action: 6, message }] };
  const ui = await surface(response, { api: async url => url.startsWith('/api/incidents/1')
    ? ({ ok: true, json: async () => incidentDetails })
    : response(new URL(url, 'http://localhost').searchParams) });
  ui.rows().find(node => node.dataset.severity != null).children[4].children[0].emit('click'); await tick();
  const rows = ui.elements['incident-history'].children;
  const disclosure = rows[0].children[0].children[0];
  assert.equal(disclosure.attributes['aria-expanded'], 'false');
  assert.equal(rows[1].hidden, true);
  disclosure.emit('click');
  assert.equal(disclosure.attributes['aria-expanded'], 'true');
  assert.equal(rows[1].hidden, false);
  const details = rows[1].children[0].children[0];
  const detailLines = details.children[0].children;
  assert.equal(detailLines[0].children[0].textContent, 'Data: ');
  assert.equal(detailLines[0].children[1].textContent, `${new Intl.DateTimeFormat('pt-BR', {
    timeZone: 'America/Sao_Paulo', day: '2-digit', month: '2-digit', year: 'numeric',
  }).format(incidentDetails.history[0].timestamp)} ${new Intl.DateTimeFormat('pt-BR', {
    timeZone: 'America/Sao_Paulo', hour: '2-digit', minute: '2-digit', hourCycle: 'h23',
  }).format(incidentDetails.history[0].timestamp)}`);
  assert.equal(detailLines[1].children[0].textContent, 'Usuário: ');
  assert.equal(detailLines[1].children[1].textContent, 'Operador');
  assert.equal(detailLines[2].children[0].textContent, 'Ações realizadas: ');
  assert.equal(detailLines[3].children[0].textContent, 'Mensagem: ');
  assert.equal(detailLines[3].children[1].textContent, message);
  disclosure.emit('click');
  assert.equal(disclosure.attributes['aria-expanded'], 'false');
  assert.equal(rows[1].hidden, true);
});


test('Zabbix manual close restriction disables closing while keeping comments available', async () => {
  const sent = [];
  const ui = await surface(response, { admin: true, api: async (url, init) => {
    if (init.method === 'POST') { sent.push(JSON.parse(init.body)); return { ok: true }; }
    return { ok: true, json: async () => ({ ...details, manualClose: false }) };
  } });
  ui.rows().find(node => node.dataset.severity != null).children[4].children[0].emit('click'); await tick();
  assert.equal(ui.elements['incident-close'].disabled, true);
  assert.equal(ui.elements['incident-close'].checked, false);
  assert.match(ui.elements['incident-close-help'].textContent, /não permite o fechamento manual/);
  assert.equal(ui.elements['incident-close-option'].tabIndex, 0);
  assert.equal(ui.elements['incident-close-option'].attributes['aria-describedby'], 'incident-close-help');
  assert.equal(ui.elements['incident-update-severity-4'].disabled, false);
  assert.equal(ui.elements['incident-update-fields'].disabled, false);
  ui.elements['incident-message'].value = 'Investigando';
  ui.elements['incident-close'].checked = true;
  await ui.elements['incident-update-form'].listeners.submit({ preventDefault() {} });
  assert.equal(sent[0].close, false);
});

test('closed and closing events explicitly disable the closing checkbox with a reason', async () => {
  for (const state of ['closed', 'closing']) {
    const ui = await surface(response, { admin: true,
      api: async () => ({ ok: true, json: async () => ({ ...details, [state]: true }) }),
    });
    ui.rows().find(node => node.dataset.severity != null).children[4].children[0].emit('click'); await tick();
    assert.equal(ui.elements['incident-close'].disabled, true);
    assert.equal(ui.elements['incident-close'].checked, false);
    assert.equal(ui.elements['incident-update-fields'].disabled, true);
    assert.equal(ui.elements['incident-update-save'].disabled, true);
    assert.match(ui.elements['incident-close-help'].textContent, state === 'closed' ? /já está encerrado/ : /já foi solicitado/);
  }
});


test('map event links show only the exact ID, ignore saved filters and survive refresh', async () => {
  const ui = await surface(() => ({ ok: true, json: async () => ({
    rows: [row, { ...row, eventId: '2' }], total: 2, updatedAt: Date.now(), warning: ''
  }) }), { search: '?eventId=2', saved: { groupId: 'g', severity: 'none', incidentNames: '["other"]' } });
  assert.equal(ui.requests[0].get('groupId'), '');
  assert.equal(ui.requests[0].get('severity'), '');
  assert.equal(ui.rows().filter(node => node.dataset.severity != null).length, 1);
  assert.equal(ui.elements['incident-rows-count'].textContent, '1 encontrado');
  assert.ok(ui.locations.every(url => url === '/incidentes?eventId=2'));
  [...ui.timers.values()].find(timer => timer.ms === 60000).fn(); await tick();
  assert.equal(ui.rows().filter(node => node.dataset.severity != null).length, 1);
  assert.equal(JSON.parse(ui.storage.get('routiva.incidents.filters')).severity, 'none');
});

test('a missing linked event shows an empty result instead of unrelated incidents', async () => {
  const ui = await surface(response, { search: '?eventId=missing' });
  assert.equal(incidents(ui).length, 0);
  assert.deepEqual(ui.tableStates['incident-rows'], ['done']);
  assert.equal(ui.elements['incident-rows-count'].textContent, '0 encontrados');
});


test('saving an incident waits for a fresh Zabbix list and keeps the modal open', async () => {
  let updated = false, release;
  const ui = await surface(params => {
    if (!updated) return response(params);
    return new Promise(resolve => { release = () => resolve({ ok: true, json: async () => ({
      rows: [{ ...row, acknowledged: true, hasMessages: true, messageCount: 1 }],
      total: 1, updatedAt: Date.now(), warning: '',
    }) }); });
  }, { admin: true, api: async (url, init) => {
    if (init.method === 'POST') { updated = true; return { ok: true }; }
    return { ok: true, json: async () => details };
  } });
  ui.rows().find(node => node.dataset.severity != null).children[4].children[0].emit('click');
  await tick();
  ui.elements['incident-message'].value = 'Investigando';
  const saving = ui.elements['incident-update-form'].listeners.submit({ preventDefault() {} });
  await tick();
  assert.equal(ui.requests.length, 2);
  assert.equal(ui.elements['incident-dialog'].open, true);
  release();
  await saving;
  assert.equal(ui.elements['incident-dialog'].open, true);
  const cells = ui.rows().find(node => node.dataset.severity != null).children;
  assert.equal(cells[6].children[0].textContent, 'Sim');
  assert.equal(cells[7].children[0].children[1].textContent, '1');
});


test('modal preserves pending changes across tabs and paginates cached trigger events', async () => {
  let occurrenceRequests = 0;
  const occurrences = Array.from({ length: 20 }, (_, i) => ({ eventId: String(i),
    timestamp: Date.now() - (i + 1) * 60000, recoveredAt: i ? Date.now() - i * 60000 : null,
    resolved: i > 0, acknowledged: i % 2 === 0 }));
  const ui = await surface(response, { admin: true, api: async url => {
    if (url.endsWith('/occurrences')) {
      occurrenceRequests++;
      return { ok: true, json: async () => occurrences };
    }
    return { ok: true, json: async () => details };
  } });
  ui.rows().find(node => node.dataset.severity != null).children[4].children[0].emit('click'); await tick();
  assert.equal(ui.elements['incident-panel-summary'].hidden, false);
  assert.equal(occurrenceRequests, 0);
  ui.elements['incident-tab-update'].emit('click');
  ui.elements['incident-message'].value = 'Análise em andamento'; ui.elements['incident-message'].emit('input');
  ui.elements['incident-update-severity-4'].checked = false; ui.elements['incident-update-severity-2'].checked = true;
  ui.elements['incident-tab-trigger'].emit('click'); await tick();
  assert.equal(occurrenceRequests, 1);
  assert.equal(ui.elements['incident-trigger-rows'].children.length, 10);
  assert.doesNotMatch(ui.elements['incident-trigger-rows'].children[0].children[4].textContent, /Em andamento/);
  ui.elements['incident-trigger-pagination'].children[8].emit('click');
  assert.equal(ui.elements['incident-trigger-rows'].children.length, 10);
  assert.equal(ui.elements['incident-trigger-pagination'].children[0].textContent, 'Exibindo 11–20 de 20 registros');
  assert.equal(ui.elements['incident-trigger-pagination'].children[8].disabled, true);
  assert.equal(ui.elements['incident-trigger-pagination'].children[2].disabled, false);
  ui.elements['incident-tab-update'].emit('click');
  assert.equal(ui.elements['incident-message'].value, 'Análise em andamento');
  assert.equal(ui.elements['incident-update-severity-2'].checked, true);
  assert.equal(ui.elements['incident-update-save'].disabled, false);
  ui.elements['incident-tab-trigger'].emit('click'); await tick();
  assert.equal(occurrenceRequests, 1);
});

test('trigger history retries a failed request and shows its empty state', async () => {
  let attempts = 0;
  const ui = await surface(response, { api: async url => {
    if (url.endsWith('/occurrences')) return ++attempts === 1 ? { ok: false }
      : { ok: true, json: async () => [] };
    return { ok: true, json: async () => details };
  } });
  ui.rows().find(node => node.dataset.severity != null).children[4].children[0].emit('click'); await tick();
  ui.elements['incident-tab-trigger'].emit('click'); await tick();
  assert.equal(ui.elements['incident-trigger-retry'].hidden, false);
  ui.elements['incident-trigger-retry'].emit('click'); await tick();
  assert.deepEqual(ui.tableStates['incident-trigger-rows'], ['done']);
  assert.equal(ui.elements['incident-trigger-rows'].children.length, 0);
  assert.equal(ui.elements['incident-trigger-retry'].hidden, true);
});


test('summary renders event fields, tags and the complete expression as text', async () => {
  const expression = 'max(/045-077_A/mikrotik.wl.peer.rxsignal[100.209.84.244.87],5m)<-72';
  const ui = await surface(response, { api: async () => ({
    ok: true, json: async () => ({ ...details, expression, operationalData: '-79 dBm',
      latestReading: { value: '0', units: '!dBm', collectedAt: 200000 },
      tags: [{ tag: 'scope', value: 'availability' }] }),
  }) });
  ui.rows().find(node => node.dataset.severity != null).children[4].children[0].emit('click'); await tick();
  const properties = ui.elements['incident-event-properties'].children;
  assert.deepEqual(properties.filter((_, i) => i % 2 === 0).map(node => node.textContent),
    ['Data de início', 'Severidade', 'Status', 'Reconhecido', 'Dados operacionais do evento', 'Tags']);
  assert.equal(properties[9].textContent, '-79 dBm');
  assert.equal(properties[11].children[0].textContent, 'scope: availability');
  assert.equal(ui.elements['incident-latest-value'].textContent, '0 dBm');
  const expressionCell = ui.elements['incident-trigger-expression'];
  assert.equal(expressionCell.textContent, expression);
  assert.equal(expressionCell.children.length, 0);
});

test('summary leaves missing item data unavailable without substituting the event opening', async () => {
  const ui = await surface(response, { api: async () => ({ ok: true, json: async () => ({
    ...details, timestamp: 100000, latestReading: null, tags: [],
  }) }) });
  ui.rows().find(node => node.dataset.severity != null).children[4].children[0].emit('click'); await tick();
  assert.equal(ui.elements['incident-latest-value'].textContent, '—');
  assert.equal(ui.elements['incident-latest-collection'].textContent, '—');
  assert.equal(ui.elements['incident-event-properties'].children.length, 10);
});


test('trigger history resets its viewport, formats dates to minutes and separates age from duration', async () => {
  const now = Date.now();
  const occurrences = [
    { eventId: details.eventId, timestamp: now - 53 * 60000, resolved: false, acknowledged: false },
    { eventId: 'older', timestamp: now - 97 * 60000,
      recoveredAt: now - 89 * 60000, resolved: true, acknowledged: true },
    { eventId: 'seconds', timestamp: now - 120000,
      recoveredAt: now - 36600, resolved: true, acknowledged: false },
    ...Array.from({ length: 17 }, (_, i) => ({ eventId: `old-${i}`,
      timestamp: now - (i + 100) * 60000, resolved: false, acknowledged: false })),
  ];
  let requests = 0;
  const ui = await surface(response, { api: async url => {
    if (url.endsWith('/occurrences')) {
      requests++;
      return { ok: true, json: async () => occurrences };
    }
    return { ok: true, json: async () => details };
  } });
  ui.rows().find(node => node.dataset.severity != null).children[4].children[0].emit('click'); await tick();
  const viewport = ui.elements['incident-trigger-scroll'];
  viewport.scrollTop = 200; viewport.scrollLeft = 100;
  ui.elements['incident-modal-scroll'].scrollTop = 100;
  ui.elements['incident-tab-trigger'].emit('click'); await tick();
  assert.equal(viewport.scrollTop, 0);
  assert.equal(viewport.scrollLeft, 0);
  assert.equal(ui.elements['incident-modal-scroll'].scrollTop, 0);
  const rows = ui.elements['incident-trigger-rows'].children;
  assert.match(rows[0].children[0].textContent, /^\d{2}\/\d{2}\/\d{4} \d{2}:\d{2}$/);
  assert.equal(rows[0].children[1].textContent, '—');
  assert.equal(rows[0].children[2].children[0].textContent, 'Incidente');
  assert.equal(rows[0].children[3].textContent, '53 min');
  assert.match(rows[0].children[4].textContent, /^53 min(?: \d+ s)?$/);
  assert.equal(rows[1].children[3].textContent, '1 h 37 min');
  assert.equal(rows[1].children[4].textContent, '8 min');
  assert.equal(rows[1].children[5].textContent, 'Sim');
  assert.equal(rows[2].children[4].textContent, '1 min 23 s');
  const pagination = ui.elements['incident-trigger-pagination'];
  assert.equal(pagination.children[2].disabled, true);
  assert.equal(pagination.children[0].textContent, 'Exibindo 1–10 de 20 registros');
  assert.equal(pagination.children[8].disabled, false);
  viewport.scrollTop = 250;
  pagination.children[8].emit('click');
  assert.equal(viewport.scrollTop, 0);
  assert.equal(ui.elements['incident-trigger-pagination'].children[8].disabled, true);
  ui.elements['incident-tab-summary'].emit('click');
  viewport.scrollTop = 150;
  ui.elements['incident-tab-trigger'].emit('click'); await tick();
  assert.equal(viewport.scrollTop, 0);
  assert.equal(requests, 1);
});


test('latest item reading formats latency, percentages and text without changing source values', async () => {
  const samples = [
    [{ value: '0.009529999999999999', units: 's' }, '9,53 ms'],
    [{ value: '0', units: 's' }, '0 ms'],
    [{ value: '9.529999999999999', units: 'ms' }, '9,53 ms'],
    [{ value: '2.3456', units: '%' }, '2,35 %'],
    [{ value: '-72.123', units: '!dBm' }, '-72,12 dBm'],
    [{ value: 'Down (0)', units: '' }, 'Down (0)'],
    [{ value: 'Value: 9.53ms', units: 's' }, 'Value: 9.53ms'],
    [{ value: '<script>0</script>', units: '' }, '<script>0</script>'],
    [{ value: '9.53e-3', units: 's' }, '9,53 ms'],
    [{ value: '42', units: '' }, '42'],
    [{ value: '', units: 's' }, '—'],
    [null, '—'],
  ];
  for (const [reading, expected] of samples) {
    const original = JSON.stringify(reading);
    const ui = await surface(response, { api: async () => ({ ok: true, json: async () => ({
      ...details, latestReading: reading,
    }) }) });
    ui.rows().find(node => node.dataset.severity != null).children[4].children[0].emit('click'); await tick();
    assert.equal(ui.elements['incident-latest-value'].textContent, expected);
    assert.equal(JSON.stringify(reading), original);
  }
});


test('active trigger duration refreshes locally without resetting scroll or resolved durations', async () => {
  let now = Date.parse('2026-11-13T12:00:00Z');
  class Clock extends Date { static now() { return now; } }
  let requests = 0;
  const rows = [
    { eventId: '1', timestamp: now - 68000, resolved: false, acknowledged: false },
    { eventId: '2', timestamp: now - 600000, recoveredAt: now - 120000,
      resolved: true, acknowledged: true },
  ];
  const ui = await surface(response, { Date: Clock, api: async url => {
    if (url.endsWith('/occurrences')) {
      requests++;
      return { ok: true, json: async () => rows };
    }
    return { ok: true, json: async () => details };
  } });
  ui.rows().find(node => node.dataset.severity != null).children[4].children[0].emit('click'); await tick();
  ui.elements['incident-tab-trigger'].emit('click'); await tick();
  const body = ui.elements['incident-trigger-rows'];
  const active = body.children[0], resolved = body.children[1];
  assert.equal(active.children[4].textContent, '1 min 8 s');
  assert.equal(resolved.children[4].textContent, '8 min');
  ui.elements['incident-trigger-scroll'].scrollTop = 75;
  now += 60000;
  ui.intervals[0]();
  assert.equal(body.children[0], active);
  assert.equal(active.children[4].textContent, '2 min 8 s');
  assert.equal(resolved.children[4].textContent, '8 min');
  assert.equal(ui.elements['incident-trigger-scroll'].scrollTop, 75);
  assert.equal(requests, 1);
});


test('update history retains the table heading when empty and shows newest updates with message-first columns', async () => {
  let history = [];
  const ui = await surface(response, { api: async () => ({ ok: true, json: async () => ({
    ...details, history,
  }) }) });
  const link = ui.rows().find(node => node.dataset.severity != null).children[4].children[0];
  link.emit('click'); await tick();
  assert.equal(ui.elements['incident-history-scroll'].hidden, false);
  assert.deepEqual(ui.tableStates['incident-history'], ['done']);
  history = [
    { timestamp: Date.parse('2026-11-13T12:00:35Z'), user: 'ana', action: 4, message: 'Primeira mensagem' },
    { timestamp: Date.parse('2026-11-13T12:04:59Z'), user: 'carlos', action: 2, message: 'Reconhecido' },
  ];
  ui.elements['incident-details-retry'].emit('click'); await tick();
  assert.equal(ui.elements['incident-history-scroll'].hidden, false);
  assert.equal(ui.elements['incident-history-empty'].hidden, true);
  const rows = ui.elements['incident-history'].children;
  assert.equal(rows[0].children[1].textContent, '13/11/2026');
  assert.equal(rows[0].children[2].textContent, 'carlos');
  assert.equal(rows[0].children[3].children[0].textContent, 'Reconhecido');
  const detailContent = rows[1].children[0].children[0];
  assert.equal(detailContent.children[0].children[0].children[1].textContent, '13/11/2026 09:04');
  assert.equal(detailContent.children[0].children[1].children[1].textContent, 'carlos');
  assert.equal(rows[1].hidden, true);
});


test('comment icon previews real comments on hover and focus without opening the incident dialog', async () => {
  let requests = 0;
  const history = [
    { timestamp: 100000, user: 'ana', message: '<script>comentário</script>', action: 4 },
    { timestamp: 200000, user: 'carlos', message: 'Acompanhando\nSegunda linha', action: 6 },
    { timestamp: 300000, user: 'ana', message: '', action: 2 },
  ];
  const ui = await surface(() => ({ ok: true, json: async () => ({ rows: [{ ...row, messageCount: 2 }],
    total: 1, updatedAt: Date.now(), warning: '' }) }), { api: async () => {
    requests++; return { ok: true, json: async () => ({ ...details, history }) };
  } });
  const anchor = ui.rows().find(node => node.dataset.severity != null).children[7].children[0];
  anchor.emit('mouseenter');
  assert.equal(requests, 0);
  [...ui.timers.values()].find(timer => timer.ms === 150).fn(); await tick();
  assert.equal(requests, 1);
  assert.notEqual(ui.elements['incident-dialog'].open, true);
  assert.equal(ui.elements['incident-comments-tooltip'].hidden, false);
  const comments = ui.elements['incident-comments-rows'].children;
  assert.equal(comments.length, 2);
  assert.equal(comments[0].children[1].textContent, 'carlos');
  assert.equal(comments[0].children[2].textContent, 'Acompanhando\nSegunda linha');
  assert.equal(comments[1].children[2].textContent, '<script>comentário</script>');
  anchor.emit('click'); await tick();
  assert.equal(requests, 1);
  assert.notEqual(ui.elements['incident-dialog'].open, true);
  anchor.emit('mouseleave');
  [...ui.timers.values()].find(timer => timer.ms === 200).fn();
  assert.equal(ui.elements['incident-comments-tooltip'].hidden, true);
  anchor.emit('focus'); await tick();
  assert.equal(ui.elements['incident-comments-tooltip'].hidden, false);
  assert.equal(requests, 1);
});

test('comment preview retries failed reads and displays an empty state', async () => {
  let requests = 0;
  const ui = await surface(() => ({ ok: true, json: async () => ({ rows: [{ ...row, messageCount: 1 }],
    total: 1, updatedAt: Date.now(), warning: '' }) }), { api: async () => {
    requests++; return requests === 1 ? { ok: false } : { ok: true, json: async () => ({ history: [] }) };
  } });
  const anchor = ui.rows().find(node => node.dataset.severity != null).children[7].children[0];
  anchor.emit('focus'); await tick();
  assert.equal(ui.tableStates['incident-comments-rows'][0], 'error');
  assert.match(ui.tableStates['incident-comments-rows'][1], /Não foi possível/);
  assert.equal(ui.elements['incident-comments-table'].hidden, false);
  anchor.emit('focus'); await tick();
  assert.equal(requests, 2);
  assert.deepEqual(ui.tableStates['incident-comments-rows'], ['done']);
  assert.equal(ui.elements['incident-comments-rows'].children.length, 0);
  assert.notEqual(ui.elements['incident-dialog'].open, true);
});


test('trigger history comment icons load only the selected occurrence including resolved events', async () => {
  const requests = [];
  const occurrences = [
    { eventId: '1', timestamp: 100000, resolved: false, messageCount: 1 },
    { eventId: '98', timestamp: 50000, recoveredAt: 80000, resolved: true, messageCount: 2 },
    { eventId: '97', timestamp: 10000, resolved: true, messageCount: 0 },
  ];
  const ui = await surface(response, { api: async url => {
    requests.push(url);
    if (url.endsWith('/occurrences')) return { ok: true, json: async () => occurrences };
    if (url.endsWith('/98')) return { ok: true, json: async () => ({ history: [
      { timestamp: 60000, user: 'ana', message: 'Comentário da ativação anterior', action: 4 },
    ] }) };
    return { ok: true, json: async () => details };
  } });
  ui.rows().find(node => node.dataset.severity != null).children[4].children[0].emit('click'); await tick();
  ui.elements['incident-tab-trigger'].emit('click'); await tick();
  const rows = ui.elements['incident-trigger-rows'].children;
  assert.equal(rows[0].children.length, 7);
  assert.equal(rows[0].children[6].children[0].children[1].textContent, '1');
  assert.equal(rows[1].children[6].children[0].children[1].textContent, '2');
  assert.equal(rows[2].children[6].textContent, '—');
  rows[1].children[6].children[0].emit('focus'); await tick();
  assert.equal(requests.at(-1), '/api/incidents/98');
  assert.equal(ui.elements['incident-comments-rows'].children[0].children[2].textContent,
    'Comentário da ativação anterior');
  assert.ok(ui.elements['incident-dialog'].children.includes(ui.elements['incident-comments-tooltip']));
  rows[1].children[6].children[0].emit('click'); await tick();
  assert.equal(requests.filter(url => url.endsWith('/98')).length, 1);
  assert.equal(ui.elements['incident-panel-trigger'].hidden, false);
  ui.elements['incident-tab-summary'].emit('click');
  assert.equal(ui.elements['incident-comments-tooltip'].hidden, true);
});


test('Messages has its own panel and participates in keyboard tab navigation', async () => {
  const ui = await surface(response, { admin: true, api: async () => ({ ok: true, json: async () => details }) });
  ui.rows().find(node => node.dataset.severity != null).children[4].children[0].emit('click');
  await tick();
  ui.elements['incident-tab-messages'].emit('click');
  assert.equal(ui.elements['incident-panel-messages'].hidden, false);
  assert.equal(ui.elements['incident-panel-update'].hidden, true);
  ui.elements['incident-tab-messages'].listeners.keydown({ key: 'ArrowRight', preventDefault() {} });
  assert.equal(ui.elements['incident-panel-update'].hidden, false);
  ui.elements['incident-tab-update'].listeners.keydown({ key: 'ArrowLeft', preventDefault() {} });
  assert.equal(ui.elements['incident-panel-messages'].hidden, false);
});

test('individual updates recognize and unrecognize the same incident', async () => {
  let acknowledged = false;
  const updates = [];
  const ui = await surface(response, { admin: true, api: async (url, init) => {
    if (init.method === 'POST') {
      const update = JSON.parse(init.body);
      updates.push(update);
      acknowledged = update.acknowledge;
      return { ok: true };
    }
    return { ok: true, json: async () => ({ ...details, acknowledged }) };
  } });
  ui.rows().find(node => node.dataset.severity != null).children[4].children[0].emit('click');
  await tick();
  const action = ui.elements['incident-recognize'];
  const label = ui.elements['incident-recognize-label'];
  const save = ui.elements['incident-update-save'];
  const submit = () => ui.elements['incident-update-form'].listeners.submit({ preventDefault() {} });

  for (const name of ['Reconhecer incidente', 'Desconhecer incidente']) {
    assert.equal(label.textContent, name);
    assert.equal(action.checked, false);
    assert.equal(save.disabled, true);
    action.checked = true;
    action.emit('change');
    assert.equal(save.disabled, false);
    await submit();
  }

  assert.deepEqual(updates.map(({ acknowledge, unacknowledge }) => [acknowledge, unacknowledge]),
    [[true, false], [false, true]]);
  assert.equal(label.textContent, 'Reconhecer incidente');
});
