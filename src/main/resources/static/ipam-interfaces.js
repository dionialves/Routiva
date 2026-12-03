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
  const { scanUrl, rulesUrl, includeUrl, rowsUrl } = document.getElementById('ipam-scan-fields').dataset;
  const submit = document.getElementById('ipam-scan-submit');
  const close = document.getElementById('ipam-scan-close');
  const cancel = document.getElementById('ipam-scan-cancel');
  const include = document.getElementById('ipam-scan-include');
  const results = document.getElementById('ipam-scan-results');
  const scanRows = document.getElementById('ipam-scan-rows');
  const all = document.getElementById('ipam-scan-all');
  const error = document.getElementById('ipam-scan-error');
  const physicalPorts = document.getElementById('ipam-scan-ports');
  const ipv6 = document.getElementById('ipam-scan-ipv6');
  const vlanNotice = document.getElementById('ipam-scan-vlan');
  const zabbix = document.getElementById('ipam-scan-zabbix');
  const choices = () => [...scanRows.querySelectorAll('input[type=checkbox]')];
  let token;
  let cleanupOnly = false;
  let busy = false;

  const tabs = [...form.querySelectorAll('[role=tab]')];
  const [scanTab, configTab] = tabs;
  const field = document.getElementById('ipam-scan-rule-field');
  const operator = document.getElementById('ipam-scan-rule-operator');
  const value = document.getElementById('ipam-scan-rule-value');
  const addRule = document.getElementById('ipam-scan-rule-add');
  const ruleList = document.getElementById('ipam-scan-rule-list');
  const ruleRow = document.getElementById('ipam-scan-rule-row');
  const rulesError = document.getElementById('ipam-scan-rules-error');
  const saveRules = document.getElementById('ipam-scan-rules-save');
  const cancelEdit = document.getElementById('ipam-scan-rule-edit-cancel');
  const editorTitle = document.getElementById('ipam-rule-editor-title');
  const ruleHelp = document.getElementById('ipam-scan-rule-help');
  const fieldLabels = new Map([...field.options].map(option => [option.value, option.text]));
  const operatorLabels = new Map([...operator.options].map(option => [option.value, option.text]));
  const operatorHelp = {
    NOT_EQUALS: 'Use com cuidado. Esta regra pode excluir muitas interfaces, pois ignora todos os nomes diferentes do valor informado.',
    NOT_CONTAINS: 'Use com cuidado. Esta regra pode excluir muitas interfaces, pois ignora todos os nomes que não contêm o valor informado.',
  };
  let originalRules;
  let draftRules = [];
  let editingRule;
  let opening = 0;
  let activeTab = scanTab;
  let loadingRules = false;
  let savingRules = false;

  function selectTab(tab) {
    if (busy || savingRules || tab === activeTab) return;
    activeTab = tab;
    for (const item of tabs) {
      const selected = item === tab;
      item.setAttribute('aria-selected', selected);
      item.tabIndex = selected ? 0 : -1;
      document.getElementById(item.getAttribute('aria-controls')).hidden = !selected;
    }
    submit.hidden = include.hidden = tab === configTab;
    saveRules.hidden = tab !== configTab;
    if (tab === configTab && !originalRules) loadRules();
  }

  for (const tab of tabs) {
    tab.addEventListener('click', () => selectTab(tab));
    tab.addEventListener('keydown', event => {
      if (!['ArrowLeft', 'ArrowRight', 'Home', 'End'].includes(event.key)) return;
      event.preventDefault();
      const next = event.key === 'Home' ? scanTab : event.key === 'End' ? configTab
        : tab === scanTab ? configTab : scanTab;
      selectTab(next);
      activeTab.focus();
    });
  }

  function showRulesError(message) {
    rulesError.textContent = message;
    rulesError.hidden = false;
  }

  function syncRulesControls() {
    const locked = !originalRules || savingRules;
    const ipRule = field.value === 'IP_ADDRESS';
    for (const option of operator.options) {
      option.disabled = option.hidden = ipRule && !['EQUALS', 'NOT_EQUALS'].includes(option.value);
    }
    if (operator.selectedOptions[0]?.disabled) operator.value = 'EQUALS';
    value.placeholder = ipRule ? '10.20.8.11/24' : '<pppoe-*';
    field.disabled = operator.disabled = value.disabled = cancelEdit.disabled = locked;
    addRule.disabled = locked || !operator.value || !value.value.trim();
    saveRules.disabled = locked || editingRule !== undefined ||
      JSON.stringify(draftRules) === JSON.stringify(originalRules.rules);
    close.disabled = cancel.disabled = savingRules;
    for (const button of ruleList.querySelectorAll('button')) button.disabled = locked;
    cancelEdit.hidden = editingRule === undefined;
    editorTitle.textContent = addRule.querySelector('span').textContent =
      editingRule === undefined ? 'Adicionar regra' : 'Atualizar regra';
    ruleHelp.textContent = ipRule
      ? (operator.value === 'NOT_EQUALS' ? 'Esta regra exclui os endereços com IP ou máscara diferentes do valor informado.' : '')
      : operatorHelp[operator.value] ?? '';
    ruleHelp.hidden = !ruleHelp.textContent;
  }

  function resetRuleEditor() {
    editingRule = undefined;
    value.value = '';
    rulesError.hidden = true;
    syncRulesControls();
  }

  function renderRules() {
    const rows = draftRules.map((rule, index) => {
      const row = ruleRow.content.firstElementChild.cloneNode(true);
      row.cells[0].textContent = index + 1;
      const [fieldText, operatorText, valueText] = row.querySelectorAll('.ipam-rule-text');
      fieldText.textContent = fieldLabels.get(rule.field);
      operatorText.title = operatorText.textContent = operatorLabels.get(rule.operator);
      valueText.title = valueText.textContent = rule.value;
      const [edit, remove] = row.querySelectorAll('button');
      edit.setAttribute('aria-label', `Editar regra ${index + 1}`);
      remove.setAttribute('aria-label', `Excluir regra ${index + 1}`);
      edit.addEventListener('click', () => {
        editingRule = rule;
        field.value = rule.field;
        operator.value = rule.operator;
        value.value = rule.value;
        rulesError.hidden = true;
        syncRulesControls();
        value.focus();
      });
      remove.addEventListener('click', () => {
        if (!window.confirm(`Confirma a exclusão da regra ${index + 1}?`)) return;
        draftRules.splice(index, 1);
        if (editingRule === rule) resetRuleEditor();
        renderRules();
        operator.focus();
      });
      return row;
    });
    ruleList.replaceChildren(...rows);
    TableState.done(ruleList.id, 'Nenhuma regra cadastrada.');
    syncRulesControls();
  }

  async function loadRules() {
    if (loadingRules) return;
    const currentOpening = opening;
    loadingRules = true;
    TableState.loading(ruleList.id);
    try {
      const response = await fetch(rulesUrl, { cache: 'no-store' });
      if (!response.ok) throw new Error();
      const configuration = await response.json();
      if (opening !== currentOpening || !dialog.open) return;
      originalRules = configuration;
      draftRules = [...configuration.rules];
      renderRules();
    } catch {
      if (opening === currentOpening && dialog.open) {
        TableState.error(ruleList.id, 'Não foi possível carregar as regras.');
      }
    } finally {
      if (opening === currentOpening) loadingRules = false;
    }
  }

  saveRules.addEventListener('click', async () => {
    if (saveRules.disabled) return;
    savingRules = true;
    rulesError.hidden = true;
    syncRulesControls();
    saveRules.classList.add('system-button-loading');
    saveRules.setAttribute('aria-busy', 'true');
    try {
      const response = await fetch(rulesUrl, {
        method: 'PUT',
        headers: { 'Content-Type': 'application/json' },
        body: JSON.stringify({
          revision: originalRules.revision,
          rules: draftRules,
        }),
      });
      if (response.status !== 204) {
        const type = response.headers.get('content-type') ?? '';
        throw new Error(type.startsWith('text/plain') ? await response.text() : '');
      }
      dialog.close();
    } catch (failure) {
      showRulesError(failure.message || 'Não foi possível salvar as regras.');
    } finally {
      savingRules = false;
      saveRules.classList.remove('system-button-loading');
      saveRules.removeAttribute('aria-busy');
      syncRulesControls();
    }
  });

  addRule.addEventListener('click', () => {
    const rule = { field: field.value, operator: operator.value, value: value.value.trim() };
    if (draftRules.some(item => item !== editingRule &&
      item.field === rule.field && item.operator === rule.operator && item.value === rule.value)) {
      showRulesError('Esta regra já está cadastrada.');
      value.focus();
      return;
    }
    if (editingRule) draftRules[draftRules.indexOf(editingRule)] = rule;
    else draftRules.push(rule);
    resetRuleEditor();
    renderRules();
    value.focus();
  });

  cancelEdit.addEventListener('click', () => {
    resetRuleEditor();
    value.focus();
  });
  field.addEventListener('change', syncRulesControls);
  operator.addEventListener('change', syncRulesControls);
  value.addEventListener('input', syncRulesControls);
  value.addEventListener('keydown', event => {
    if (event.key !== 'Enter') return;
    event.preventDefault();
    addRule.click();
  });

  document.getElementById('ipam-scan-open').addEventListener('click', () => {
    opening++;
    loadingRules = false;
    originalRules = undefined;
    draftRules = [];
    field.selectedIndex = 0;
    operator.selectedIndex = 0;
    ruleList.replaceChildren();
    resetRuleEditor();
    dialog.showModal();
    if (activeTab === configTab) loadRules();
  });
  close.addEventListener('click', () => dialog.close());
  cancel.addEventListener('click', () => dialog.close());
  dialog.addEventListener('cancel', event => {
    if (busy || savingRules) event.preventDefault();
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
    include.disabled = busy || (!count && !cleanupOnly);
  }

  function clearResults() {
    token = null;
    cleanupOnly = false;
    include.querySelector('span').textContent = 'Incluir';
    results.hidden = ipv6.hidden = vlanNotice.hidden = zabbix.hidden = error.hidden = true;
    if (physicalPorts) physicalPorts.hidden = true;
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
    if (busy || activeTab === configTab || !host.value) return;
    const params = new URLSearchParams({ hostId: host.value });
    clearResults();
    setBusy(true, submit, 'Escaneando...');
    try {
      const preview = await postJson(scanUrl, { body: params }, 'Não foi possível escanear o host.');
      token = preview.token;
      cleanupOnly = preview.cleanupOnly;
      if (cleanupOnly) include.querySelector('span').textContent = 'Aplicar exclusões';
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
      const ports = preview.physicalPorts ?? [];
      if (ports.length && physicalPorts) {
        physicalPorts.textContent = `Portas físicas (${ports.length}): ${ports.join(', ')}`;
        physicalPorts.hidden = false;
      }
      ipv6.hidden = preview.ipv6Read || preview.zabbixFallback || ports.length > 0;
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
    const response = await fetch(rowsUrl, { cache: 'no-store' });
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
    setBusy(true, include, cleanupOnly ? 'Aplicando...' : 'Incluindo...');
    let result;
    try {
      result = await postJson(includeUrl, {
        headers: { 'Content-Type': 'application/json' },
        body: JSON.stringify({ token, selected }),
      }, 'Não foi possível incluir os endereços no IPAM.');
    } catch (failure) {
      error.textContent = failure.message;
      error.hidden = false;
    } finally {
      setBusy(false, include, cleanupOnly ? 'Aplicar exclusões' : 'Incluir');
    }
    if (!result) return;
    dialog.close();
    try {
      await refreshAddresses();
    } catch {
      window.notify('A importação foi concluída, mas a tabela não pôde ser atualizada.', 'error');
      return;
    }
    if (result.removed > 0) {
      window.notify(`${result.inserted} IPs incluídos e ${result.removed} removidos do IPAM.`);
      return;
    }
    window.notify(result.inserted === 0 ? 'Nenhum endereço novo incluído. A tabela foi atualizada.'
      : result.inserted === 1 ? '1 endereço IP incluído.' : `${result.inserted} endereços IP incluídos.`);
  });
})();
