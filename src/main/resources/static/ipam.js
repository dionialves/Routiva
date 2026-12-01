(() => {
  'use strict';

  const search = document.getElementById('ipam-search');
  const normalize = text => text.normalize('NFD').replace(/\p{M}/gu, '').toLowerCase();
  const bulkDelete = document.querySelector('[data-ipam-bulk-delete]');
  if (bulkDelete) {
    const all = document.querySelector('[data-ipam-bulk-all]');
    const body = all.closest('table').tBodies[0];
    const items = [...body.querySelectorAll('[data-ipam-bulk-item]')];
    const pageItems = () => [...body.querySelectorAll(
      'tr:not([hidden]):not([data-pagination-off-page]) [data-ipam-bulk-item]'
    )];
    let deleting = false;

    function syncSelection() {
      const visible = new Set(pageItems());
      let count = 0;
      for (const item of items) {
        if (!visible.has(item)) item.checked = false;
        if (item.checked) count++;
      }
      all.checked = count > 0 && count === visible.size;
      all.indeterminate = count > 0 && count < visible.size;
      all.disabled = deleting || !visible.size;
      bulkDelete.disabled = deleting || !count;
    }

    all.addEventListener('change', () => {
      for (const item of pageItems()) item.checked = all.checked;
      syncSelection();
    });
    body.addEventListener('change', syncSelection);
    new MutationObserver(syncSelection).observe(body, {
      childList: true, subtree: true, attributeFilter: ['hidden', 'data-pagination-off-page'],
    });
    syncSelection();

    bulkDelete.addEventListener('click', async () => {
      const ids = pageItems().filter(item => item.checked).map(item => item.value);
      if (deleting || !ids.length) return;
      const label = ids.length === 1 ? '1 registro' : `${ids.length} registros`;
      if (!window.confirm(`Confirma a exclusão de ${label}?`)) return;
      deleting = true;
      syncSelection();
      try {
        const response = await fetch(bulkDelete.dataset.ipamBulkDelete, {
          method: 'POST',
          headers: { 'Content-Type': 'application/json' },
          body: JSON.stringify(ids),
        });
        if (!response.ok) {
          const details = await response.json().catch(() => ({}));
          throw new Error(details.message || 'Não foi possível excluir os registros selecionados.');
        }
        sessionStorage.setItem('ipam-notice', ids.length === 1 ? '1 registro excluído.' : `${ids.length} registros excluídos.`);
        window.location.reload();
      } catch (error) {
        window.notify(error.message, 'error');
        deleting = false;
        syncSelection();
      }
    });
  }

  for (const body of document.querySelectorAll('#ipam-rows, #ipam-linked-rows')) {
    const rows = Array.from(body.rows);
    const pagination = document.querySelector('[data-pagination-table="' + body.id + '"]');
    search.addEventListener('input', () => {
      const query = normalize(search?.value.trim() || '');
      body.replaceChildren(...rows.filter(row => normalize(row.textContent).includes(query)));
      TablePagination.reset(pagination.id);
      TableState.done(body.id, query ? 'Nenhum registro encontrado para esta pesquisa.' : undefined);
    });
  }

  const tree = document.getElementById('ipam-tree-rows');
  const prefixPager = document.getElementById('ipam-prefix-pagination');
  if (tree && prefixPager) {
    const rows = Array.from(tree.rows);
    const filters = Array.from(document.querySelectorAll('[data-ipam-filter]'));
    const pageSize = 50;
    const byId = new Map(rows.map(row => [row.dataset.id, row]));
    const siblings = new Map();
    const expandTree = document.getElementById('ipam-tree-expand');
    const collapseTree = document.getElementById('ipam-tree-collapse');
    const filterStorageKey = 'traceone.ipam.prefix-filters';
    const controls = expandTree ? [search, ...filters] : [];
    const collapsed = new Set();
    const filteredCollapsed = new Set();
    const fields = Array.from(tree.closest('table').tHead.rows[0].cells, (_, index) => row =>
      row.cells[index].dataset.sortValue ?? row.cells[index].textContent.trim());
    let ordered = rows;
    let page = 1;

    for (const row of rows) {
      const { parent } = row.dataset;
      if (!siblings.has(parent)) siblings.set(parent, []);
      siblings.get(parent).push(row);
    }

    const branches = [...siblings.keys()].filter(parent => parent !== undefined);
    if (collapseTree) branches.forEach(id => collapsed.add(id));
    if (controls.length) {
      try {
        const saved = JSON.parse(localStorage.getItem(filterStorageKey)) ?? {};
        for (const control of controls) {
          const value = saved[control.id];
          if (typeof value === 'string' && (!control.options || [...control.options].some(option => option.value === value))) {
            control.value = value;
          }
        }
      } catch { /* Filters remain usable when browser storage is unavailable. */ }
    }
    const isFiltering = () => Boolean(search?.value.trim() || filters.some(filter => filter.value));

    function render() {
      const query = normalize(search?.value.trim() || '');
      const active = filters.filter(filter => filter.value);
      const filtering = isFiltering();
      const closed = filtering ? filteredCollapsed : collapsed;
      const matches = new Set();
      const expanded = new Set();
      if (filtering) {
        for (const row of rows) {
          const { cidr, description } = row.dataset;
          if (!normalize([cidr, description].join(' ')).includes(query)) continue;
          if (active.some(filter => filter.value !== row.dataset[filter.dataset.ipamFilter])) continue;
          for (let item = row; item && !matches.has(item); item = byId.get(item.dataset.parent)) {
            matches.add(item);
            expanded.add(item.dataset.parent);
          }
        }
      }

      const hiddenBranches = new Set();
      const visible = [];
      for (const row of ordered) {
        const { id, parent } = row.dataset;
        if ((!filtering || matches.has(row)) && !hiddenBranches.has(parent) && !closed.has(parent)) {
          visible.push(row);
        } else {
          hiddenBranches.add(id);
        }
        const toggle = row.querySelector('.ipam-tree-toggle');
        if (toggle) {
          toggle.disabled = filtering && !expanded.has(id);
          toggle.setAttribute('aria-expanded', String(!toggle.disabled && !closed.has(id)));
        }
      }
      page = Math.min(page, Math.max(1, Math.ceil(visible.length / pageSize)));
      const pageRows = visible.slice((page - 1) * pageSize, page * pageSize);
      const onPage = new Set(pageRows);
      const lastChild = new Map(visible.map(row => [row.dataset.parent, row]));
      for (const row of rows) row.hidden = !onPage.has(row);
      for (const row of pageRows) {
        const guides = row.querySelector('.ipam-tree-guides');
        const segments = [];
        let node = row;
        let level = Number(row.querySelector('.ipam-tree-entry').style.getPropertyValue('--ipam-depth'));
        if (lastChild.has(row.dataset.id)) {
          const stem = document.createElement('span');
          stem.className = 'ipam-tree-guide ipam-tree-guide-stem';
          stem.style.setProperty('--ipam-guide-depth', level);
          segments.push(stem);
        }
        for (let parent = byId.get(node.dataset.parent); parent; parent = byId.get(node.dataset.parent)) {
          level--;
          const last = lastChild.get(parent.dataset.id) === node;
          if (node === row || !last) {
            const segment = document.createElement('span');
            segment.className = 'ipam-tree-guide';
            segment.style.setProperty('--ipam-guide-depth', level);
            if (node === row) {
              segment.classList.add('ipam-tree-guide-branch');
              if (last) segment.classList.add('ipam-tree-guide-last');
            }
            segments.push(segment);
          }
          node = parent;
        }
        guides.replaceChildren(...segments);
      }
      TableState.done(tree.id, filtering ? 'Nenhum prefixo encontrado para estes filtros.' : undefined);
      TablePagination.render(prefixPager, page, pageSize, visible.length, next => {
        page = next;
        render();
      });
      TablePagination.updateCount(tree.id, filtering ? matches.size : rows.length);
    }

    function resetPage() {
      page = 1;
      render();
    }

    function filtersChanged() {
      filteredCollapsed.clear();
      if (controls.length) {
        try {
          const values = Object.fromEntries(controls.map(control => [control.id, control.value]));
          localStorage.setItem(filterStorageKey, JSON.stringify(values));
        } catch { /* Filters remain usable when browser storage is unavailable. */ }
      }
      resetPage();
    }
    search?.addEventListener('input', filtersChanged);
    for (const filter of filters) filter.addEventListener('change', filtersChanged);

    expandTree?.addEventListener('click', () => {
      (isFiltering() ? filteredCollapsed : collapsed).clear();
      resetPage();
    });
    collapseTree?.addEventListener('click', () => {
      const closed = isFiltering() ? filteredCollapsed : collapsed;
      branches.forEach(id => closed.add(id));
      resetPage();
    });
    tree.addEventListener('click', event => {
      const toggle = event.target.closest('.ipam-tree-toggle');
      if (!toggle || toggle.disabled) return;
      const { id } = toggle.closest('tr').dataset;
      const closed = isFiltering() ? filteredCollapsed : collapsed;
      if (!closed.delete(id)) closed.add(id);
      render();
    });

    TableSort.bind(tree.id, state => {
      ordered = [];
      function append(parent) {
        for (const row of TableSort.sort(siblings.get(parent) ?? [], state, fields)) {
          ordered.push(row);
          append(row.dataset.id);
        }
      }
      append(undefined);
      tree.append(...ordered);
      resetPage();
    });

    render();
  }

  const tabs = document.querySelector('.ipam-detail-tabs');
  tabs?.addEventListener('keydown', event => {
    const links = Array.from(tabs.querySelectorAll('[role="tab"]'));
    const index = links.indexOf(event.target);
    if (index < 0) return;
    if (event.key === ' ') {
      event.preventDefault();
      links[index].click();
      return;
    }
    const target = {
      ArrowLeft: (index + links.length - 1) % links.length,
      ArrowRight: (index + 1) % links.length,
      Home: 0,
      End: links.length - 1,
    }[event.key];
    if (target === undefined) return;
    event.preventDefault();
    links[target].focus();
  });

  const queryForm = document.getElementById('ipam-address-query');
  if (queryForm) {
    const fields = queryForm.elements;
    const reload = () => {
      TableState.loading('ipam-address-rows');
      queryForm.requestSubmit();
    };
    fields.status.addEventListener('change', event => {
      if (event.isTrusted) reload();
    });
    queryForm.addEventListener('query-filters-cleared', () => {
      fields.status.value = '';
      reload();
    });
    TableSort.bind('ipam-address-rows', ({ column, direction }) => {
      fields.coluna.value = column;
      fields.decrescente.value = direction === 'descending';
      reload();
    });
    for (const toggle of queryForm.querySelectorAll('[data-ipam-mode]')) {
      toggle.addEventListener('click', () => {
        if (queryForm.elements.modo.value === toggle.dataset.ipamMode) return;
        fields.modo.value = toggle.dataset.ipamMode;
        if (fields.coluna.value !== '0') {
          fields.coluna.value = '0';
          fields.decrescente.value = 'false';
        }
        reload();
      });
    }
    const showResults = () => TableState.done('ipam-address-rows', 'Nenhum endereço corresponde ao filtro selecionado.');
    showResults();
    window.addEventListener('pageshow', event => {
      if (event.persisted) showResults();
    });
    const pager = document.getElementById('ipam-address-pagination');
    const total = BigInt(queryForm.dataset.total);
    const pageSize = 50;
    TablePagination.render(pager, BigInt(queryForm.dataset.page), pageSize, total, page => {
      TableState.loading('ipam-address-rows');
      const url = new URL(window.location.href);
      url.searchParams.set('pagina', page.toString());
      window.location.assign(url);
    });
    window.HostMenu.attachTableLinks(document.getElementById('ipam-address-rows'));
  }

  const dialog = document.getElementById('ipam-dialog');
  if (!dialog) return;
  const form = document.getElementById('ipam-form');
  const title = document.getElementById('ipam-dialog-title');
  const close = document.getElementById('ipam-close');
  const cancel = document.getElementById('ipam-cancel');
  const remove = document.getElementById('ipam-delete');
  const save = form.querySelector('[type="submit"]');
  const error = document.getElementById('ipam-error');
  const host = document.getElementById('ipam-host');
  const suggestions = document.getElementById('ipam-interface-options');
  const interfaceStatus = document.getElementById('ipam-interface-status');
  const cidr = document.getElementById('ipam-cidr');
  const purpose = document.getElementById('ipam-prefix-purpose');
  const addPurpose = document.getElementById('ipam-add-purpose');
  const parentState = document.getElementById('ipam-parent-state');
  const origin = document.getElementById('ipam-address-origin');
  const paths = {
    address: '/api/ipam/prefixes/' + form.dataset.prefixId + '/addresses',
    vlan: '/api/ipam/vlans',
    prefix: '/api/ipam/prefixes',
    membership: '/api/ipam/vlans/' + form.dataset.vlanId + '/interfaces',
  };
  const titles = {
    vlan: ['Nova VLAN', 'Editar VLAN'],
    prefix: ['Novo prefixo', 'Editar prefixo'],
    membership: ['Adicionar interface', 'Editar interface'],
  };
  let kind;
  let parentId;
  let id;
  let request;
  let busy = false;
  let parentLookup;
  let parentTimer;
  let addressContext;

  function configureAddress(button) {
    const { original, locked, readOnly, state, conflict } = button.dataset;
    addressContext = { original, locked: locked === 'true', readOnly: readOnly === 'true' };
    const fields = form.elements;
    const immutable = addressContext.locked || addressContext.readOnly;
    fields.address.readOnly = immutable;
    fields.state.disabled = immutable;
    fields.state.value = state || 'USED';
    host.disabled = immutable;
    fields.interfaceName.readOnly = immutable;
    form.querySelector('[data-ipam-fields="address"] [name="description"]').readOnly = addressContext.readOnly;
    origin.hidden = !button.dataset.origin;
    origin.textContent = button.dataset.origin
      ? 'Origem: ' + button.dataset.origin + (conflict === 'true' ? ' · Conflito de associação' : '')
      : '';
    save.hidden = addressContext.readOnly;
    remove.hidden = addressContext.readOnly || !id;
  }

  function scheduleParentLookup() {
    clearTimeout(parentTimer);
    parentLookup?.abort();
    parentState.textContent = '—';
    const value = cidr.value.trim();
    if (!value.includes('/')) return;
    const lookup = new AbortController();
    parentLookup = lookup;
    const query = new URLSearchParams({ cidr: value, id: id || '0' });
    parentTimer = setTimeout(async () => {
      try {
        const response = await fetch(paths.prefix + '/parent?' + query, { signal: lookup.signal });
        if (response.status === 204 || response.status === 400) return;
        if (!response.ok) throw new Error();
        const parent = await response.json();
        if (lookup.signal.aborted) return;
        parentState.textContent = parent.cidr;
      } catch {
        if (!lookup.signal.aborted) parentState.textContent = 'Indisponível';
      }
    }, 250);
  }

  cidr?.addEventListener('input', scheduleParentLookup);
  addPurpose?.addEventListener('click', () => {
    const label = window.prompt('Nome da finalidade')?.trim();
    if (!label) return;
    if (label.length > 32) {
      showError('Informe uma finalidade com até 32 caracteres.');
      return;
    }
    const existing = Array.from(purpose.options).find(option =>
      option.label.localeCompare(label, 'pt-BR', { sensitivity: 'base' }) === 0
      || option.value.toLowerCase() === label.toLowerCase());
    if (!existing) purpose.add(new Option(label, label));
    purpose.value = existing?.value ?? label;
    showError('');
    purpose.focus();
  });

  async function loadInterfaces() {
    request?.abort();
    suggestions.replaceChildren();
    interfaceStatus.textContent = '';
    interfaceStatus.hidden = true;
    if (!host.value) return;
    interfaceStatus.hidden = false;
    const current = new AbortController();
    request = current;
    interfaceStatus.textContent = 'Carregando interfaces do Zabbix…';
    try {
      const response = await fetch('/api/ipam/interfaces/' + encodeURIComponent(host.value), {
        signal: current.signal,
      });
      if (!response.ok) throw new Error();
      const names = await response.json();
      if (current.signal.aborted) return;
      suggestions.replaceChildren(...names.map(name => new Option(name, name)));
      interfaceStatus.textContent = names.length
        ? 'Selecione uma sugestão do Zabbix ou digite o nome da interface.'
        : 'Nenhuma interface encontrada no Zabbix. Digite o nome da interface.';
    } catch {
      if (!current.signal.aborted) {
        interfaceStatus.textContent = 'Interfaces do Zabbix indisponíveis. Digite o nome da interface.';
      }
    }
  }

  if (host) {
    window.setupGroupPicker(host, 'ipam-host-label', 'Pesquisar equipamento', {
      listLabel: 'Equipamentos',
      emptyText: 'Nenhum equipamento encontrado.',
    });
    host.addEventListener('change', () => {
      if (host.disabled) return;
      form.elements.interfaceName.value = '';
      loadInterfaces();
    });
  }

  function showError(message) {
    error.textContent = message;
    error.hidden = !message;
    if (message) form.querySelector('.form-dialog-content').scrollTop = error.offsetTop;
  }

  document.addEventListener('click', event => {
    const button = event.target.closest('[data-ipam-edit]');
    if (!button || busy) return;
    kind = button.dataset.ipamEdit;
    form.classList.toggle('ipam-section-editor', kind === 'prefix' || kind === 'vlan');
    parentId = button.dataset.parentId;
    id = button.dataset.id;
    form.reset();
    for (const group of form.querySelectorAll('[data-ipam-fields]')) {
      group.hidden = group.disabled = !group.dataset.ipamFields.split(' ').includes(kind);
    }
    for (const field of form.elements) {
      const value = button.dataset[field.name];
      if (!field.name || value === undefined) continue;
      if (field.type === 'checkbox') field.checked = value === 'true';
      else field.value = value;
    }
    title.textContent = kind === 'address' ? 'Editar endereço IP' : titles[kind][id ? 1 : 0];
    save.hidden = false;
    remove.hidden = !id;
    if (kind === 'address') {
      const name = form.elements.interfaceName.value;
      host.disabled = false;
      interfaceStatus.hidden = true;
      suggestions.replaceChildren();
      configureAddress(button);
      if (addressContext.readOnly) title.textContent = 'Consultar endereço IP';
      host.dispatchEvent(new Event('change', { bubbles: true }));
      form.elements.interfaceName.value = name;
    }
    showError('');
    dialog.showModal();
    form.querySelector('.form-dialog-content').scrollTop = 0;
    if (kind === 'prefix') scheduleParentLookup();
    if (kind === 'membership') {
      // Refresh the shared picker after setting the saved host.
      const name = form.elements.interfaceName.value;
      host.dispatchEvent(new Event('change'));
      form.elements.interfaceName.value = name;
    }
  });

  close.addEventListener('click', () => dialog.close());
  cancel.addEventListener('click', () => dialog.close());
  dialog.addEventListener('close', () => {
    request?.abort();
    clearTimeout(parentTimer);
    parentLookup?.abort();
  });
  dialog.addEventListener('cancel', event => { if (busy) event.preventDefault(); });

  async function submit(url, options, action, destination, message) {
    busy = true;
    const controls = [...new Set([save, remove, close, cancel, addPurpose, action].filter(Boolean))];
    const report = dialog.open ? showError : message => window.notify(message, 'error');
    for (const button of controls) button.disabled = true;
    action.classList.add('system-button-loading');
    action.setAttribute('aria-busy', 'true');
    showError('');
    try {
      const response = await fetch(url, options);
      if (!response.ok) {
        const details = await response.json().catch(() => ({}));
        report(details.message || 'Não foi possível concluir a operação.');
        return;
      }
      sessionStorage.setItem('ipam-notice', message);
      if (dialog.open) dialog.close();
      window.location.assign(destination);
    } catch {
      report('Não foi possível concluir a operação. Verifique a conexão e atualize a página.');
    } finally {
      busy = false;
      for (const button of controls) button.disabled = false;
      action.classList.remove('system-button-loading');
      action.removeAttribute('aria-busy');
    }
  }

  form.addEventListener('submit', event => {
    event.preventDefault();
    if (busy || (kind === 'address' && addressContext.readOnly)) return;
    const data = Object.fromEntries(new FormData(form));
    if (kind === 'membership' && !data.hostId) {
      showError('Selecione um equipamento.');
      return;
    }
    if (id) data.id = id;
    if (kind === 'address') {
      const { original, locked } = addressContext;
      Object.assign(data, { original, locked, hostId: host.value, state: form.elements.state.value });
    }
    if (kind === 'prefix') {
      data.vlanId = data.vlanId || null;
    }
    const destination = new URL(window.location.href);
    if (kind === 'address' && destination.searchParams.get('aba') !== 'ips') {
      destination.searchParams.set('aba', 'ips');
    }
    const path = parentId ? paths[kind] + '?parentId=' + encodeURIComponent(parentId) : paths[kind];
    submit(path, {
      method: 'POST',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify(data),
    }, save, destination, 'Registro salvo.');
  });

  remove.addEventListener('click', () => {
    if (busy || !id || remove.hidden || !window.confirm('Confirma a exclusão deste registro?')) return;
    const destination = kind === 'prefix' ? '/ipam/redes'
      : kind === 'vlan' ? '/ipam/vlans' : window.location.pathname + window.location.search;
    submit(paths[kind] + '/' + id, { method: 'DELETE' }, remove, destination, 'Registro excluído.');
  });

  document.addEventListener('click', event => {
    const deletePrefix = event.target.closest('[data-ipam-delete-prefix]');
    if (!deletePrefix || busy || !window.confirm('Confirma a exclusão do prefixo ' + deletePrefix.dataset.cidr + '?')) return;
    submit(paths.prefix + '/' + deletePrefix.dataset.ipamDeletePrefix, { method: 'DELETE' },
      deletePrefix, '/ipam/redes', 'Prefixo excluído.');
  });

  const notice = sessionStorage.getItem('ipam-notice');
  if (notice) {
    sessionStorage.removeItem('ipam-notice');
    window.notify(notice);
  }
})();
