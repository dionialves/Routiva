(() => {
  TableState.done('ipam-discovered-rows', 'Nenhum endereço descoberto.');
  window.HostMenu.attachTableLinks(document.getElementById('ipam-discovered-rows'));
  const body = document.getElementById('ipam-discovered-rows');
  let rows = [...body.rows];
  const search = document.getElementById('ipam-discovery-search');
  const hosts = document.getElementById('ipam-discovery-hosts');
  window.setupGroupPicker(hosts, 'ipam-discovery-host-label', 'Pesquisar host', {
    listLabel: 'Hosts',
    allLabel: 'Selecionar todos os hosts',
    emptyText: 'Nenhum host encontrado.',
  });
  document.getElementById('ipam-discovery-host-placeholder').remove();

  const prefix = document.getElementById('ipam-filter-linked-prefix');
  const vlan = document.getElementById('ipam-filter-linked-vlan');
  const selectPage = document.getElementById('ipam-discovered-all');
  const deleteSelected = document.getElementById('ipam-discovered-delete');
  const selector = '[data-ipam-discovered-select]';
  const pageChoices = () => [...body.querySelectorAll(`tr:not([data-pagination-off-page]) ${selector}`)];
  let deleting = false;

  function syncBulkSelection() {
    for (const choice of body.querySelectorAll(`tr[data-pagination-off-page] ${selector}:checked`)) {
      choice.checked = false;
    }
    const choices = pageChoices();
    const count = choices.filter(choice => choice.checked).length;
    selectPage.checked = count > 0 && count === choices.length;
    selectPage.indeterminate = count > 0 && count < choices.length;
    selectPage.disabled = deleting || !choices.length;
    deleteSelected.disabled = deleting || !count;
  }

  selectPage.addEventListener('change', () => {
    for (const choice of pageChoices()) choice.checked = selectPage.checked;
    syncBulkSelection();
  });
  body.addEventListener('change', syncBulkSelection);
  new MutationObserver(syncBulkSelection).observe(body, {
    childList: true, subtree: true, attributeFilter: ['data-pagination-off-page'],
  });
  syncBulkSelection();

  function filterAddresses() {
    for (const choice of body.querySelectorAll(`${selector}:checked`)) choice.checked = false;
    const query = search.value.trim().toLowerCase();
    const selected = new Set([...hosts.selectedOptions].map(option => option.value).filter(Boolean));
    const prefixLinked = prefix.querySelector('input:checked')?.value ?? '';
    const vlanLinked = vlan.querySelector('input:checked')?.value ?? '';
    const matching = rows.filter(({ dataset }) =>
      dataset.cidr.toLowerCase().includes(query) &&
      (!selected.size || selected.has(dataset.hostId)) &&
      (!prefixLinked || dataset.prefixLinked === prefixLinked) &&
      (!vlanLinked || dataset.vlanLinked === vlanLinked));
    body.replaceChildren(...matching);
    TablePagination.reset('ipam-discovered-pages');
    TableState.done(body.id, 'Nenhum endereço corresponde aos filtros selecionados.');
  }

  search.addEventListener('input', filterAddresses);
  for (const control of [hosts, prefix, vlan]) control.addEventListener('change', filterAddresses);

  const dialog = document.getElementById('ipam-scan-dialog');
  if (!dialog) return;

  const host = document.getElementById('ipam-scan-host');
  const form = document.getElementById('ipam-scan-form');
  const submit = document.getElementById('ipam-scan-submit');
  const close = document.getElementById('ipam-scan-close');
  const cancel = document.getElementById('ipam-scan-cancel');
  const include = document.getElementById('ipam-scan-include');
  const results = document.getElementById('ipam-scan-results');
  const scanRows = document.getElementById('ipam-scan-rows');
  const all = document.getElementById('ipam-scan-all');
  const error = document.getElementById('ipam-scan-error');
  const ipv6 = document.getElementById('ipam-scan-ipv6');
  const vlanNotice = document.getElementById('ipam-scan-vlan');
  const zabbix = document.getElementById('ipam-scan-zabbix');
  const choices = () => [...scanRows.querySelectorAll('input[type=checkbox]')];
  let token;
  let busy = false;

  document.getElementById('ipam-scan-open').addEventListener('click', () => dialog.showModal());
  close.addEventListener('click', () => dialog.close());
  cancel.addEventListener('click', () => dialog.close());
  dialog.addEventListener('cancel', event => {
    if (busy) event.preventDefault();
  });
  if (!host) {
    form.addEventListener('submit', event => event.preventDefault());
    return;
  }

  const picker = window.setupGroupPicker(host, 'ipam-scan-host-label', 'Pesquisar equipamento', {
    listLabel: 'Equipamentos',
    emptyText: 'Nenhum equipamento encontrado.',
  });

  function syncSelection() {
    const controls = choices();
    const count = controls.filter(control => control.checked).length;
    all.checked = count > 0 && count === controls.length;
    all.indeterminate = count > 0 && count < controls.length;
    all.disabled = busy || !controls.length;
    include.disabled = busy || !count;
  }

  function clearResults() {
    token = null;
    results.hidden = ipv6.hidden = vlanNotice.hidden = zabbix.hidden = error.hidden = true;
    scanRows.replaceChildren();
    syncSelection();
  }

  host.addEventListener('change', () => {
    clearResults();
    submit.disabled = !host.value;
  });
  dialog.addEventListener('close', clearResults);
  all.addEventListener('change', () => {
    for (const control of choices()) control.checked = all.checked;
    syncSelection();
  });
  scanRows.addEventListener('change', syncSelection);

  function setBusy(active, button, label) {
    busy = active;
    host.disabled = close.disabled = cancel.disabled = active;
    submit.disabled = active || !host.value;
    for (const control of choices()) control.disabled = active;
    // Keep sorting controls locked along with the selection during import.
    for (const sort of results.querySelectorAll('thead button')) sort.disabled = active;
    picker.sync();
    syncSelection();
    button.classList.toggle('system-button-loading', active);
    if (active) button.setAttribute('aria-busy', 'true');
    else button.removeAttribute('aria-busy');
    button.querySelector('span').textContent = label;
  }

  async function postJson(url, options, fallback) {
    const response = await fetch(url, { method: 'POST', ...options });
    const type = response.headers.get('content-type') ?? '';
    if (!response.ok || !type.startsWith('application/json')) {
      throw new Error(type.startsWith('text/plain') ? await response.text() || fallback : fallback);
    }
    return response.json();
  }

  form.addEventListener('submit', async event => {
    event.preventDefault();
    if (busy || !host.value) return;
    const params = new URLSearchParams({ hostId: host.value });
    clearResults();
    setBusy(true, submit, 'Escaneando...');
    try {
      const preview = await postJson(form.action, { body: params }, 'Não foi possível escanear o host.');
      token = preview.token;
      preview.rows.forEach(({ cidr, interfaceName, vid }, index) => {
        const row = scanRows.insertRow();
        const choice = document.createElement('input');
        choice.type = 'checkbox';
        choice.value = index;
        choice.checked = true;
        choice.setAttribute('aria-label', `Selecionar ${cidr} na interface ${interfaceName}`);
        row.insertCell().append(choice);
        row.insertCell().textContent = cidr;
        row.insertCell().textContent = interfaceName;
        row.insertCell().textContent = vid ?? '—';
      });
      ipv6.hidden = preview.ipv6Read || preview.zabbixFallback;
      vlanNotice.hidden = preview.vlanRead !== false;
      zabbix.hidden = !preview.zabbixFallback;
      results.hidden = false;
      TableState.done(scanRows.id, 'Nenhum endereço IP foi encontrado.');
    } catch (failure) {
      error.textContent = failure.message;
      error.hidden = false;
    } finally {
      setBusy(false, submit, 'Escanear');
    }
  });

  async function refreshAddresses() {
    const response = await fetch(form.dataset.rowsUrl, { cache: 'no-store' });
    if (!response.ok) throw new Error();
    const html = await response.text();
    const parsed = new DOMParser().parseFromString(`<table>${html}</table>`, 'text/html');
    const updated = parsed.getElementById(body.id);
    if (!updated) throw new Error();
    rows = [...updated.rows];
    filterAddresses();
    for (const row of rows) window.HostMenu.attachTableLinks(row);
  }

  deleteSelected.addEventListener('click', async () => {
    const choices = pageChoices().filter(choice => choice.checked);
    if (deleting || !choices.length) return;
    const count = choices.length;
    const label = count === 1 ? '1 endereço IP' : `${count} endereços IP`;
    if (!window.confirm(`Confirma a exclusão de ${label}?`)) return;
    const selected = choices.map(choice => {
      const { id, cidr, hostId, interfaceName } = choice.closest('tr')
        .querySelector('[data-ipam-address-record]').dataset;
      const [address, prefixLength] = cidr.split('/');
      return id ? { manualId: id } : { hostId, interfaceName, address, prefixLength: Number(prefixLength) };
    });
    deleting = true;
    syncBulkSelection();
    try {
      const response = await fetch(deleteSelected.dataset.url, {
        method: 'POST',
        headers: { 'Content-Type': 'application/json' },
        body: JSON.stringify(selected),
      });
      if (response.status !== 204) throw new Error('Não foi possível excluir os endereços selecionados.');
      for (const choice of choices) choice.checked = false;
      try {
        await refreshAddresses();
      } catch {
        window.notify('A exclusão foi concluída, mas a tabela não pôde ser atualizada.', 'error');
        return;
      }
      window.notify(count === 1 ? '1 endereço IP excluído.' : `${count} endereços IP excluídos.`);
    } catch (failure) {
      window.notify(failure.message, 'error');
    } finally {
      deleting = false;
      syncBulkSelection();
    }
  });

  include.addEventListener('click', async () => {
    if (busy || include.disabled || !token) return;
    const selected = choices().filter(control => control.checked).map(control => Number(control.value));
    error.hidden = true;
    setBusy(true, include, 'Incluindo...');
    let result;
    try {
      result = await postJson(form.dataset.includeUrl, {
        headers: { 'Content-Type': 'application/json' },
        body: JSON.stringify({ token, selected }),
      }, 'Não foi possível incluir os endereços no IPAM.');
    } catch (failure) {
      error.textContent = failure.message;
      error.hidden = false;
    } finally {
      setBusy(false, include, 'Incluir');
    }
    if (!result) return;
    dialog.close();
    try {
      await refreshAddresses();
    } catch {
      window.notify('A importação foi concluída, mas a tabela não pôde ser atualizada.', 'error');
      return;
    }
    window.notify(result.inserted === 0 ? 'Nenhum endereço novo incluído. A tabela foi atualizada.'
      : result.inserted === 1 ? '1 endereço IP incluído.' : `${result.inserted} endereços IP incluídos.`);
  });
})();
