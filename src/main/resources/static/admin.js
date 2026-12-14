'use strict';

// ResearchDesk admin page: customers and usage through /admin/v1, with the admin key kept in sessionStorage.
// Every value from the server is written with textContent, never as HTML.
(() => {
  const KEY_STORAGE = 'researchdesk.adminKey';
  const $ = (id) => document.getElementById(id);

  // ---- API -------------------------------------------------------------------------------------------------
  const adminKey = () => sessionStorage.getItem(KEY_STORAGE) || '';

  async function api(method, path, body) {
    const headers = { 'X-Admin-Key': adminKey() };
    if (body !== undefined) headers['Content-Type'] = 'application/json';
    let response;
    try {
      response = await fetch('/admin/v1' + path, {
        method, headers, body: body === undefined ? undefined : JSON.stringify(body), cache: 'no-store',
      });
    } catch (e) {
      return { ok: false, status: 0, detail: 'The service could not be reached. Check your connection.' };
    }
    if (response.status === 401) {
      lock('The admin key was not accepted.');
      return { ok: false, status: 401, detail: 'The admin key was not accepted.' };
    }
    const type = response.headers.get('Content-Type') || '';
    let data = null;
    if (response.status !== 204) {
      if (type.includes('json')) data = await response.json().catch(() => null);
      else data = await response.text();
    }
    if (!response.ok) {
      const detail = (data && data.detail) || (response.status === 404
        ? 'The admin API is turned off on this server, or the item was not found.'
        : 'The request failed (HTTP ' + response.status + ').');
      return { ok: false, status: response.status, detail };
    }
    return { ok: true, status: response.status, data };
  }

  function say(id, text, bad) {
    const el = $(id);
    el.textContent = text || '';
    el.classList.toggle('bad', !!bad);
  }

  // ---- Lock and unlock -------------------------------------------------------------------------------------
  function lock(message) {
    sessionStorage.removeItem(KEY_STORAGE);
    $('admin-area').hidden = true;
    $('lock').hidden = true;
    $('unlock-card').hidden = false;
    closeConfirmDialog();
    closeKeyDialog();
    $('clients-body').replaceChildren();
    say('unlock-message', message || '', !!message);
  }

  async function unlock() {
    const result = await api('GET', '/clients');
    if (!result.ok) {
      if (result.status !== 401) lock(result.detail);
      return;
    }
    $('unlock-card').hidden = true;
    $('admin-area').hidden = false;
    $('lock').hidden = false;
    say('unlock-message', '');
    renderClients(result.data);
    loadUsage();
  }

  $('unlock-form').addEventListener('submit', (event) => {
    event.preventDefault();
    const key = $('admin-key').value.trim();
    if (!key) return;
    sessionStorage.setItem(KEY_STORAGE, key);
    $('admin-key').value = '';
    say('unlock-message', 'Checking…');
    unlock();
  });
  $('lock').addEventListener('click', () => lock());

  // ---- Questions before an action (in a dialog on the page, not a browser dialog) ---------------------------
  const confirmDialog = $('confirm-dialog');
  let pendingAction = null;
  let confirmBusy = false;

  function ask(title, text, confirmText, danger, onConfirm) {
    pendingAction = onConfirm;
    confirmBusy = false;
    $('confirm-dialog-title').textContent = title;
    $('confirm-dialog-text').textContent = text;
    const yes = $('confirm-dialog-yes');
    yes.textContent = confirmText;
    yes.className = danger ? 'danger-solid' : '';
    setConfirmButtons(false);
    say('confirm-dialog-message', '');
    if (!confirmDialog.open) confirmDialog.showModal();
    $('confirm-dialog-cancel').focus();
  }

  function setConfirmButtons(disabled) {
    for (const id of ['confirm-dialog-yes', 'confirm-dialog-cancel', 'confirm-dialog-x']) $(id).disabled = disabled;
  }

  function closeConfirmDialog() {
    if (confirmDialog.open) confirmDialog.close();
  }

  confirmDialog.addEventListener('close', () => {
    pendingAction = null;
    confirmBusy = false;
  });
  // While the action runs, Escape does not close the dialog.
  confirmDialog.addEventListener('cancel', (event) => {
    if (confirmBusy) event.preventDefault();
  });
  $('confirm-dialog-x').addEventListener('click', closeConfirmDialog);
  $('confirm-dialog-cancel').addEventListener('click', closeConfirmDialog);
  $('confirm-dialog-yes').addEventListener('click', async () => {
    // Ignore a second click while the first one is still running.
    if (confirmBusy || !pendingAction) return;
    confirmBusy = true;
    setConfirmButtons(true);
    say('confirm-dialog-message', 'Working…');
    try {
      await pendingAction();
    } finally {
      closeConfirmDialog();
    }
  });

  // ---- New key (shown once, in a dialog) -------------------------------------------------------------------
  const keyDialog = $('key-dialog');

  function showKeyDialog(id, key, replaced) {
    closeConfirmDialog();
    $('key-dialog-client').textContent = id;
    $('key-dialog-old').hidden = !replaced;
    $('key-dialog-value').value = key;
    say('key-dialog-message', '');
    if (!keyDialog.open) keyDialog.showModal();
    $('key-dialog-value').focus();
    $('key-dialog-value').select();
  }

  function closeKeyDialog() {
    if (keyDialog.open) keyDialog.close();
  }

  // However it closes (Close, the X, Escape), the key leaves the page.
  keyDialog.addEventListener('close', () => {
    $('key-dialog-value').value = '';
    say('key-dialog-message', '');
  });
  $('key-dialog-x').addEventListener('click', closeKeyDialog);
  $('key-dialog-close').addEventListener('click', closeKeyDialog);
  $('key-dialog-copy').addEventListener('click', async () => {
    try {
      await navigator.clipboard.writeText($('key-dialog-value').value);
      say('key-dialog-message', 'Copied.');
    } catch (e) {
      $('key-dialog-value').select();
      say('key-dialog-message', 'Copy did not work here: the key is selected, press Ctrl+C.');
    }
  });

  // ---- Add a customer --------------------------------------------------------------------------------------
  const numberOrUndefined = (value) => (value.trim() === '' ? undefined : Number(value));

  $('add-form').addEventListener('submit', async (event) => {
    event.preventDefault();
    const body = {
      id: $('add-id').value.trim(),
      requestsPerMinute: numberOrUndefined($('add-rpm').value),
      maxConcurrent: numberOrUndefined($('add-concurrent').value),
      dailyBudgetUsd: numberOrUndefined($('add-budget').value),
    };
    say('add-message', 'Adding…');
    const result = await api('POST', '/clients', body);
    if (!result.ok) {
      say('add-message', result.status === 409 ? 'A customer named "' + body.id + '" already exists.' : result.detail,
        true);
      return;
    }
    $('add-form').reset();
    say('add-message', 'Added ' + result.data.client.id + '.');
    showKeyDialog(result.data.client.id, result.data.apiKey, false);
    loadClients();
  });

  // ---- Customers -------------------------------------------------------------------------------------------
  async function loadClients() {
    const result = await api('GET', '/clients');
    if (!result.ok) {
      say('clients-message', result.detail, true);
      return;
    }
    renderClients(result.data);
  }

  function cell(row, child) {
    const td = document.createElement('td');
    if (typeof child === 'string') td.textContent = child;
    else if (child) td.appendChild(child);
    row.appendChild(td);
    return td;
  }

  function numberInput(value, min, step, label) {
    const input = document.createElement('input');
    input.type = 'number';
    input.min = String(min);
    input.step = String(step);
    input.value = String(value);
    input.setAttribute('aria-label', label);
    return input;
  }

  function button(text, kind, onClick) {
    const b = document.createElement('button');
    b.type = 'button';
    b.textContent = text;
    if (kind) b.className = kind;
    b.addEventListener('click', () => onClick(b));
    return b;
  }

  function renderClients(list) {
    const body = $('clients-body');
    body.replaceChildren();
    const clients = Array.isArray(list) ? list : [];
    $('clients-empty').hidden = clients.length > 0;
    clients.sort((a, b) => (a.active === b.active ? a.id.localeCompare(b.id) : a.active ? -1 : 1));
    for (const client of clients) {
      const row = document.createElement('tr');
      if (!client.active) row.className = 'inactive';
      cell(row, client.id).className = 'name';
      const rpm = numberInput(client.requestsPerMinute, 1, 1, 'Requests per minute for ' + client.id);
      const concurrent = numberInput(client.maxConcurrent, 1, 1, 'Jobs at once for ' + client.id);
      const budget = numberInput(Number(client.dailyBudgetUsd).toFixed(2), 0.01, 0.01, 'Daily budget for ' + client.id);
      cell(row, rpm);
      cell(row, concurrent);
      cell(row, budget);
      const status = document.createElement('span');
      status.className = 'badge ' + (client.active ? 'SUCCEEDED' : 'FAILED');
      status.textContent = client.active ? 'Active' : 'Off';
      cell(row, status);
      cell(row, client.createdAt ? new Date(client.createdAt).toLocaleDateString() : '').className = 'muted';

      const newKey = async () => {
        const result = await api('POST', '/clients/' + encodeURIComponent(client.id) + '/key');
        if (!result.ok) {
          say('clients-message', result.detail, true);
          return;
        }
        say('clients-message', client.active
          ? 'Replaced the key of ' + client.id + '.'
          : 'Turned ' + client.id + ' on with a new key.');
        showKeyDialog(client.id, result.data.apiKey, true);
        await loadClients();
      };

      const actions = document.createElement('div');
      actions.className = 'actions';
      actions.appendChild(button('Save', '', async (b) => {
        b.disabled = true;
        const result = await api('PATCH', '/clients/' + encodeURIComponent(client.id), {
          requestsPerMinute: Number(rpm.value), maxConcurrent: Number(concurrent.value),
          dailyBudgetUsd: Number(budget.value),
        });
        b.disabled = false;
        say('clients-message', result.ok ? 'Saved the limits of ' + client.id + '.' : result.detail, !result.ok);
        if (result.ok) loadClients();
      }));
      if (client.active) {
        actions.appendChild(button('New key', 'secondary', () => ask('Give ' + client.id + ' a new key?',
          'Their current key stops working at once. The new key is shown once.', 'Yes, new key', true, newKey)));
        actions.appendChild(button('Switch off', 'secondary', () => ask('Switch ' + client.id + ' off?',
          'Their key stops working at once. Their history is kept.', 'Yes, switch off', true,
          async () => {
            const result = await api('DELETE', '/clients/' + encodeURIComponent(client.id));
            say('clients-message', result.ok ? 'Switched off ' + client.id + '.' : result.detail, !result.ok);
            await loadClients();
          })));
      } else {
        actions.appendChild(button('Turn on', 'secondary', () => ask('Turn ' + client.id + ' on?',
          'They get a new key, shown once.', 'Yes, turn on', false, newKey)));
      }
      cell(row, actions);
      body.appendChild(row);
    }
  }

  $('clients-refresh').addEventListener('click', () => {
    say('clients-message', '');
    loadClients();
  });

  // ---- Usage -----------------------------------------------------------------------------------------------
  const isoDay = (date) => date.toISOString().slice(0, 10);
  (() => {
    const now = new Date();
    $('usage-to').value = isoDay(now);
    $('usage-from').value = isoDay(new Date(Date.UTC(now.getUTCFullYear(), now.getUTCMonth(), 1)));
  })();

  const usageQuery = () => '?from=' + encodeURIComponent($('usage-from').value)
    + '&to=' + encodeURIComponent($('usage-to').value);

  async function loadUsage() {
    say('usage-message', 'Loading…');
    const result = await api('GET', '/usage' + usageQuery());
    if (!result.ok) {
      say('usage-message', result.detail, true);
      return;
    }
    const totals = new Map();
    for (const row of result.data || []) {
      const id = row.clientId || '(no customer)';
      const t = totals.get(id) || { requests: 0, cost: 0 };
      t.requests += Number(row.requests) || 0;
      t.cost += Number(row.costUsd) || 0;
      totals.set(id, t);
    }
    const body = $('usage-body');
    const foot = $('usage-foot');
    body.replaceChildren();
    foot.replaceChildren();
    const rows = [...totals.entries()].sort((a, b) => b[1].cost - a[1].cost);
    let requests = 0;
    let cost = 0;
    for (const [id, t] of rows) {
      const tr = document.createElement('tr');
      cell(tr, id);
      cell(tr, String(t.requests)).className = 'num';
      cell(tr, t.cost.toFixed(2)).className = 'num';
      body.appendChild(tr);
      requests += t.requests;
      cost += t.cost;
    }
    if (rows.length) {
      const tr = document.createElement('tr');
      cell(tr, 'Total');
      cell(tr, String(requests)).className = 'num';
      cell(tr, cost.toFixed(2)).className = 'num';
      foot.appendChild(tr);
    }
    say('usage-message', rows.length ? '' : 'No usage in this period.');
  }

  $('usage-form').addEventListener('submit', (event) => {
    event.preventDefault();
    loadUsage();
  });

  $('usage-csv').addEventListener('click', async () => {
    const result = await api('GET', '/usage' + usageQuery() + '&format=csv');
    if (!result.ok) {
      say('usage-message', result.detail, true);
      return;
    }
    const url = URL.createObjectURL(new Blob([result.data], { type: 'text/csv' }));
    const link = document.createElement('a');
    link.href = url;
    link.download = 'researchdesk-usage-' + $('usage-from').value + '-to-' + $('usage-to').value + '.csv';
    document.body.appendChild(link);
    link.click();
    link.remove();
    setTimeout(() => URL.revokeObjectURL(url), 1000);
  });

  // ---- Start -----------------------------------------------------------------------------------------------
  if (adminKey()) unlock();
})();
