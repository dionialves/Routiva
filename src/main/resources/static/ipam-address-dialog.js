(() => {
  const dialog = document.getElementById('ipam-manual-dialog');
  if (!dialog) return;
  const form = document.getElementById('ipam-manual-form');
  const { id, cidr, hostId, interfaceName, vid } = form.elements;
  const { saveUrl, deleteDiscoveredUrl } = document.getElementById('ipam-manual-fields').dataset;
  const title = document.getElementById('ipam-manual-dialog-title');
  const error = document.getElementById('ipam-manual-error');
  const close = document.getElementById('ipam-manual-close');
  const cancel = document.getElementById('ipam-manual-cancel');
  const save = document.getElementById('ipam-manual-save');
  const remove = document.getElementById('ipam-manual-delete');
  let deleteUrl;
  const picker = window.setupGroupPicker(hostId, 'ipam-manual-host-label', 'Pesquisar host', {
    listLabel: 'Hosts',
    emptyText: 'Nenhum host encontrado.',
  });

  function open(record, suggestedAddress = '') {
    const readOnly = Boolean(record && !record.id);
    id.value = record?.id ?? '';
    deleteUrl = id.value ? saveUrl + '/' + encodeURIComponent(id.value) : null;
    if (readOnly) {
      const [address, prefixLength] = record.cidr.split('/');
      const params = new URLSearchParams({
        hostId: record.hostId, interfaceName: record.interfaceName, address, prefixLength,
      });
      deleteUrl = deleteDiscoveredUrl + '?' + params;
    }
    cidr.value = record?.cidr ?? suggestedAddress;
    hostId.value = record?.hostId ?? '';
    interfaceName.value = record?.interfaceName ?? '';
    vid.value = record?.vid ?? '';
    for (const field of [cidr, hostId, interfaceName, vid]) field.disabled = readOnly;
    picker.sync();
    save.disabled = readOnly;
    remove.disabled = remove.hidden = !deleteUrl;
    title.textContent = readOnly ? record.cidr : record ? 'Editar IP Address' : 'Add IP Address';
    error.hidden = true;
    dialog.showModal();
  }

  document.addEventListener('click', event => {
    const opener = event.target.closest('[data-ipam-add-address]');
    if (opener && !opener.disabled) open(null, opener.dataset.address);
  });
  document.getElementById('ipam-discovered-rows')?.addEventListener('click', event => {
    const link = event.target.closest('[data-ipam-address-record]');
    if (link) open(link.dataset);
  });
  close.addEventListener('click', () => dialog.close());
  cancel.addEventListener('click', () => dialog.close());
  dialog.addEventListener('cancel', event => {
    if (close.disabled) event.preventDefault();
  });

  form.addEventListener('submit', event => {
    event.preventDefault();
    if (save.disabled) return;
    if (!hostId.value) {
      error.textContent = 'Selecione um host.';
      error.hidden = false;
      hostId.parentElement.querySelector('.group-picker-trigger').focus();
      return;
    }
    submitAddress(saveUrl, { method: 'POST', body: new URLSearchParams(new FormData(form)) },
      save, 'Não foi possível salvar o endereço IP.');
  });

  remove.addEventListener('click', () => {
    if (!deleteUrl || remove.disabled || !window.confirm('Confirma a exclusão deste endereço IP?')) return;
    submitAddress(deleteUrl, { method: 'DELETE' },
      remove, 'Não foi possível excluir o endereço IP.');
  });

  async function submitAddress(url, options, button, fallbackError) {
    const saveWasDisabled = save.disabled;
    save.disabled = remove.disabled = close.disabled = cancel.disabled = true;
    button.classList.add('system-button-loading');
    button.setAttribute('aria-busy', 'true');
    error.hidden = true;
    try {
      const response = await fetch(url, options);
      if (response.status !== 204) {
        const message = response.headers.get('content-type')?.startsWith('text/plain') ? await response.text() : '';
        throw new Error(message || fallbackError);
      }
      window.location.reload();
    } catch (failure) {
      error.textContent = failure.message;
      error.hidden = false;
      save.disabled = saveWasDisabled;
      remove.disabled = !deleteUrl;
      close.disabled = cancel.disabled = false;
      button.classList.remove('system-button-loading');
      button.removeAttribute('aria-busy');
    }
  }
})();
