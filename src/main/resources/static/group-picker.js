/* Search the already loaded inventory; only a confirmed selection changes the dashboard. */
(() => {
  window.setupGroupPicker = function(select, labelId = 'group-label', searchLabel = 'Pesquisar grupo de hosts', labels = {}) {
    const multiple = select.multiple;
    const wrapper = select.parentElement;
    wrapper.classList.add('group-picker');
    const trigger = document.createElement('button');
    trigger.type = 'button'; trigger.className = 'group-picker-trigger';
    trigger.setAttribute('aria-haspopup', 'listbox'); trigger.setAttribute('aria-expanded', 'false');
    trigger.setAttribute('aria-labelledby', labelId + ' ' + select.id + '-selection');
    const selection = document.createElement('span'); selection.id = select.id + '-selection';
    const arrow = document.createElementNS('http://www.w3.org/2000/svg', 'svg');
    for (const [name, value] of Object.entries({class: 'ui-icon', viewBox: '0 0 24 24',
      width: 15, height: 15, fill: 'none', stroke: 'currentColor', 'stroke-width': 1.8,
      'stroke-linecap': 'round', 'stroke-linejoin': 'round', 'aria-hidden': 'true'})) {
      arrow.setAttribute(name, value);
    }
    const arrowShape = document.createElementNS('http://www.w3.org/2000/svg', 'use');
    arrowShape.setAttribute('href', '/icons.svg#chevron-down');
    arrow.append(arrowShape);
    trigger.append(selection, arrow);
    const panel = document.createElement('div'); panel.className = 'group-picker-panel'; panel.hidden = true;
    const input = document.createElement('input'); input.type = 'search'; input.placeholder = searchLabel; input.autocomplete = 'off';
    input.setAttribute('role', 'combobox'); input.setAttribute('aria-label', searchLabel);
    input.setAttribute('aria-autocomplete', 'list'); input.setAttribute('aria-controls', select.id + '-results'); input.setAttribute('aria-expanded', 'false');
    const list = document.createElement('div'); list.id = select.id + '-results'; list.className = 'group-picker-results'; list.setAttribute('role', 'listbox'); list.setAttribute('aria-label', labels.listLabel || 'Grupos de hosts');
    if (multiple) list.setAttribute('aria-multiselectable', 'true');
    const empty = document.createElement('p'); empty.textContent = labels.emptyText || 'Nenhum grupo encontrado.'; empty.setAttribute('role', 'status'); empty.hidden = true;
    panel.append(input, list, empty); wrapper.append(trigger, panel); select.hidden = true;
    const dialog = select.closest?.('dialog');
    window.addEventListener('resize', positionPanel);
    if (dialog) {
      panel.popover = 'manual';
      document.addEventListener('scroll', event => {
        if (!panel.contains(event.target)) positionPanel();
      }, true);
      dialog.addEventListener('close', () => close());
    }
    function positionPanel() {
      if (panel.hidden) return;
      const field = trigger.getBoundingClientRect();
      if (!field) return;
      if (!dialog) {
        const width = panel.getBoundingClientRect().width;
        panel.style.left = Math.max(8 - field.left, Math.min(0, window.innerWidth - 8 - field.left - width)) + 'px';
        return;
      }
      const gap = 6;
      const below = window.innerHeight - field.bottom - gap;
      const above = field.top - gap;
      const width = Math.min(field.width, Math.max(0, window.innerWidth - 2 * gap));
      panel.style.width = width + 'px';
      const upwards = panel.scrollHeight > below && above > below;
      panel.style.left = Math.max(gap, Math.min(field.left, window.innerWidth - width - gap)) + 'px';
      panel.style.top = upwards ? 'auto' : field.bottom + gap + 'px';
      panel.style.bottom = upwards ? window.innerHeight - field.top + gap + 'px' : 'auto';
      panel.style.maxHeight = Math.max(0, (upwards ? above : below) - gap) + 'px';
    }
    let matches = [], active = -1, signature = '';
    const normalize = text => text.normalize('NFD').replace(/\p{M}/gu, '').toLocaleLowerCase('pt-BR');
    function close(returnFocus = false) {
      if (dialog && panel.matches(':popover-open')) panel.hidePopover();
      panel.hidden = true; trigger.setAttribute('aria-expanded', 'false'); input.setAttribute('aria-expanded', 'false'); input.removeAttribute('aria-activedescendant');
      if (returnFocus) trigger.focus();
    }
    function highlight(index) {
      active = index;
      Array.from(list.children).forEach((el, i) => el.classList.toggle('is-active', i === index));
      const option = list.children[index];
      if (option) { input.setAttribute('aria-activedescendant', option.id); option.scrollIntoView({block: 'nearest'}); }
      else input.removeAttribute('aria-activedescendant');
    }
    const visibleGroups = () => matches.filter(option => option.value && !option.disabled);
    function choose(index) {
      if (select.disabled || !matches[index] || matches[index].disabled) return;
      if (multiple) {
        const option = matches[index];
        if (!option.value) {
          const groups = visibleGroups();
          if (!groups.length) return;
          const all = groups.every(item => item.selected);
          groups.forEach(item => item.selected = !all);
        } else option.selected = !option.selected;
        sync(); render(); highlight(matches.indexOf(option));
        select.dispatchEvent(new Event('change', {bubbles: true}));
        return;
      }
      const previous = select.value;
      select.value = matches[index].value; sync(); close(true);
      if (select.value !== previous) select.dispatchEvent(new Event('change', {bubbles: true}));
    }
    function render() {
      const query = normalize(input.value.trim());
      matches = Array.from(select.options).filter(option =>
        (multiple && !option.value) || normalize(option.textContent).includes(query));
      if (multiple) {
        matches.sort((a, b) => {
          if (!a.value || !b.value) return Number(!!a.value) - Number(!!b.value);
          return Number(!!b.selected) - Number(!!a.selected);
        });
      }
      const visible = multiple ? visibleGroups() : matches;
      list.replaceChildren();
      matches.forEach((option, index) => {
        const result = document.createElement('button'); result.type = 'button'; result.tabIndex = -1;
        result.disabled = option.disabled || (multiple && !option.value && !visible.length);
        result.id = select.id + '-result-' + index; result.setAttribute('role', 'option'); result.setAttribute('aria-selected', String(multiple ? (option.value ? option.selected : visible.length > 0 && visible.every(item => item.selected)) : option.value === select.value));
        if (multiple) {
          const check = document.createElement('span'); check.className = 'group-picker-check'; check.setAttribute('aria-hidden', 'true');
          check.textContent = result.getAttribute('aria-selected') === 'true' ? '✓' : '';
          result.append(check, document.createTextNode(option.value ? option.textContent : (query ? 'Selecionar resultados da busca' : (labels.allLabel || 'Selecionar todos os grupos de hosts'))));
        } else result.textContent = option.textContent; result.addEventListener('click', () => choose(index)); list.append(result);
      });
      empty.hidden = visible.length !== 0; highlight(-1);
      if (!dialog) positionPanel();
    }
    function open() {
      if (select.disabled) return;
      panel.hidden = false; trigger.setAttribute('aria-expanded', 'true'); input.setAttribute('aria-expanded', 'true'); input.value = ''; render();
      if (dialog) { panel.showPopover(); positionPanel(); }
      input.focus();
    }
    function sync() {
      trigger.disabled = select.disabled;
      trigger.setAttribute('aria-busy', select.getAttribute('aria-busy') || 'false');
      const selected = Array.from(select.options).filter(option => option.value && option.selected);
      selection.textContent = multiple ? (!selected.length ? 'Todos os hosts' : selected.length === 1 ? selected[0].textContent : `${selected.length} grupos selecionados`) : select.selectedOptions[0]?.textContent || 'Todos os hosts';
      const next = JSON.stringify(Array.from(select.options, option => [option.value, option.textContent, option.disabled, option.selected]));
      if (next !== signature && !panel.hidden) render();
      signature = next;
    }
    trigger.addEventListener('click', () => panel.hidden ? open() : close());
    trigger.addEventListener('keydown', event => { if (event.key === 'ArrowDown' || event.key === 'ArrowUp') { event.preventDefault(); open(); } });
    input.addEventListener('input', render);
    input.addEventListener('keydown', event => {
      if (event.key === 'Escape') { event.preventDefault(); event.stopPropagation(); close(true); }
      else if (event.key === 'ArrowDown' || event.key === 'ArrowUp') {
        event.preventDefault(); highlight(Math.max(0, Math.min(matches.length - 1, active + (event.key === 'ArrowDown' ? 1 : -1))));
      } else if (event.key === 'Enter' && !event.isComposing) {
        event.preventDefault(); event.stopPropagation();
        if (multiple && input.value.trim() && active < 0) {
          const found = visibleGroups();
          if (!found.length) return;
          let changed = false;
          for (const option of select.options) {
            const selected = found.includes(option);
            if (!!option.selected !== selected) { option.selected = selected; changed = true; }
          }
          sync(); render();
          if (changed) select.dispatchEvent(new Event('change', {bubbles: true}));
        } else choose(active < 0 ? 0 : active);
      }
    });
    wrapper.addEventListener('focusout', event => { if (!wrapper.contains(event.relatedTarget)) close(); });
    document.addEventListener('click', event => { if (!wrapper.contains(event.target)) close(); });
    select.addEventListener('change', sync);
    sync(); return {sync};
  };
  const select = document.getElementById('group');
  if (select) window.availabilityGroupPicker = window.setupGroupPicker(select);
})();
