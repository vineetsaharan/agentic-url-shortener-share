// The whole page: shorten a link, sign in, and list your links with their click counts. No libraries and no build step.
//
// Two rules keep it safe. Everything that came from a person or from the server is put on the page with textContent, never as HTML, so
// nothing a user types can become markup. And the page's Content-Security-Policy (set by the gateway) allows scripts and styles from
// this origin only, so there is no inline code anywhere.
(() => {
  'use strict';

  const TOKEN_KEY = 'shortener.token';
  const USER_KEY = 'shortener.user';
  const DEVICE_KEY = 'shortener.device';

  const $ = (id) => document.getElementById(id);

  // Browsers can refuse storage (private windows, blocked site data); the page must still work, it just forgets sooner.
  const memory = new Map();
  function store(area, key, value) {
    try { area.setItem(key, value); } catch { /* keep going without it */ }
    memory.set(key, value);
  }
  function load(area, key) {
    try { const value = area.getItem(key); if (value !== null) return value; } catch { /* fall through to memory */ }
    return memory.has(key) ? memory.get(key) : null;
  }
  function forget(area, key) {
    try { area.removeItem(key); } catch { /* nothing to do */ }
    memory.delete(key);
  }

  // The access token lives for this browser tab only (sessionStorage); the device id stays, so that the next sign-in is recognised.
  let token = load(window.sessionStorage, TOKEN_KEY);
  let username = load(window.sessionStorage, USER_KEY);
  let pendingChallenge = null;

  function deviceId() {
    let id = load(window.localStorage, DEVICE_KEY);
    if (!id || !/^[A-Za-z0-9._-]{8,64}$/.test(id)) {
      const bytes = new Uint8Array(16);
      crypto.getRandomValues(bytes);
      id = Array.from(bytes, (b) => b.toString(16).padStart(2, '0')).join('');
      store(window.localStorage, DEVICE_KEY, id);
    }
    return id;
  }

  // ------------------------------------------------------------------------------------------------------------ small helpers

  function show(element, text) {
    if (text !== undefined) element.textContent = text;
    element.hidden = false;
  }
  function hide(element) {
    element.hidden = true;
  }
  function clearMessages() {
    ['shorten-error', 'auth-error', 'auth-info', 'links-error'].forEach((id) => hide($(id)));
  }

  /** Only http and https links are made clickable; anything else is shown as text and not linked. */
  function safeHttpUrl(value) {
    try {
      const url = new URL(value, window.location.origin);
      return url.protocol === 'http:' || url.protocol === 'https:' ? url.href : null;
    } catch {
      return null;
    }
  }

  function shortLinkFor(code) {
    return window.location.origin + '/' + code;
  }

  function formatTime(value) {
    const date = new Date(value);
    return Number.isNaN(date.getTime()) ? String(value) : date.toLocaleString();
  }

  // ---------------------------------------------------------------------------------------------------------------------- the API

  async function api(path, { method = 'GET', body, authenticated = false, device = false } = {}) {
    const headers = {};
    if (body !== undefined) headers['Content-Type'] = 'application/json';
    if (authenticated && token) headers.Authorization = 'Bearer ' + token;
    if (device) headers['X-Device-Id'] = deviceId();
    let response;
    try {
      response = await fetch(path, { method, headers, body: body === undefined ? undefined : JSON.stringify(body), credentials: 'omit' });
    } catch {
      return { status: 0, data: null, retryAfter: null };
    }
    let data = null;
    if ((response.headers.get('Content-Type') || '').includes('json')) {
      try { data = await response.json(); } catch { data = null; }
    }
    return { status: response.status, data, retryAfter: response.headers.get('Retry-After') };
  }

  /** A sentence a person can act on, from whatever the server said. */
  function describe(result, fallback) {
    if (result.status === 0) return 'Could not reach the server. Check that it is running, then try again.';
    if (result.status === 429) return 'Too many requests. Try again in ' + (result.retryAfter || 'a few') + ' seconds.';
    if (result.data && Array.isArray(result.data.errors) && result.data.errors.length > 0) return result.data.errors.join(' ');
    if (result.data && typeof result.data.detail === 'string' && result.data.detail) return result.data.detail;
    return fallback;
  }

  // ------------------------------------------------------------------------------------------------------ signed in or signed out

  function renderSession() {
    const signedIn = Boolean(token);
    $('signed-in').hidden = !signedIn;
    $('signed-out').hidden = signedIn;
    $('who').hidden = !signedIn;
    if (signedIn) $('who-name').textContent = username || '';
    $('code-form').hidden = pendingChallenge === null;
    $('auth-form').hidden = pendingChallenge !== null;
  }

  function endSession(message) {
    token = null;
    username = null;
    pendingChallenge = null;
    forget(window.sessionStorage, TOKEN_KEY);
    forget(window.sessionStorage, USER_KEY);
    clearMessages();
    renderSession();
    if (message) show($('auth-error'), message);
  }

  function beginSession(accessToken, name) {
    token = accessToken;
    username = name;
    pendingChallenge = null;
    store(window.sessionStorage, TOKEN_KEY, token);
    store(window.sessionStorage, USER_KEY, username);
    clearMessages();
    $('password').value = '';
    $('code').value = '';
    renderSession();
    loadLinks();
  }

  async function signIn() {
    clearMessages();
    const name = $('username').value.trim();
    const password = $('password').value;
    if (!name || !password) {
      show($('auth-error'), 'Enter your username and password.');
      return;
    }
    const result = await api('/auth/login', { method: 'POST', body: { username: name, password }, device: true });
    if (result.status === 200 && result.data && result.data.access_token) {
      beginSession(result.data.access_token, name);
    } else if (result.status === 202 && result.data && result.data.challenge_id) {
      pendingChallenge = result.data.challenge_id;
      $('password').value = '';
      renderSession();
      $('code').focus();
    } else {
      $('password').value = '';
      show($('auth-error'), describe(result, 'Could not sign in. Check your username and password.'));
    }
  }

  async function register() {
    clearMessages();
    const name = $('username').value.trim();
    const password = $('password').value;
    if (!name || !password) {
      show($('auth-error'), 'Choose a username and a password.');
      return;
    }
    const result = await api('/auth/register', { method: 'POST', body: { username: name, password } });
    if (result.status === 201) {
      show($('auth-info'), 'Account created. Signing you in.');
      await signIn();
    } else {
      show($('auth-error'), describe(result, 'Could not create the account.'));
    }
  }

  async function confirmCode() {
    clearMessages();
    const code = $('code').value.trim();
    if (!code) {
      show($('auth-error'), 'Enter the one-time code.');
      return;
    }
    const result = await api('/auth/login/verify', { method: 'POST', body: { challenge_id: pendingChallenge, code }, device: true });
    if (result.status === 200 && result.data && result.data.access_token) {
      beginSession(result.data.access_token, $('username').value.trim());
    } else {
      $('code').value = '';
      show($('auth-error'), describe(result, 'That code was not accepted.'));
    }
  }

  // --------------------------------------------------------------------------------------------------------------- shorten a link

  async function shorten(event) {
    event.preventDefault();
    clearMessages();
    hide($('result'));
    $('copy-state').textContent = '';

    const longUrl = $('long-url').value.trim();
    if (!longUrl) {
      show($('shorten-error'), 'Enter the web address you want to shorten.');
      $('long-url').focus();
      return;
    }
    const body = { long_url: longUrl };
    const alias = $('alias').value.trim();
    if (alias) {
      if (!/^[A-Za-z0-9_-]{3,30}$/.test(alias)) {
        show($('shorten-error'), 'The custom name must be 3 to 30 letters, digits, - or _.');
        $('alias').focus();
        return;
      }
      body.custom_alias = alias;
    }
    const expires = $('expires').value;
    if (expires) {
      const date = new Date(expires);
      if (Number.isNaN(date.getTime()) || date.getTime() <= Date.now()) {
        show($('shorten-error'), 'The expiry time must be in the future.');
        $('expires').focus();
        return;
      }
      body.expiration_date = date.toISOString();
    }

    const button = $('shorten-button');
    button.disabled = true;
    const result = await api('/urls', { method: 'POST', body, authenticated: true });
    button.disabled = false;

    if (result.status === 201 && result.data && result.data.short_url) {
      const href = safeHttpUrl(result.data.short_url);
      const link = $('result-link');
      link.textContent = result.data.short_url;
      if (href) link.setAttribute('href', href); else link.removeAttribute('href');
      show($('result'));
      $('shorten-form').reset();
      if (token) loadLinks();
    } else if (result.status === 401 && token) {
      endSession('Your session ended, so that link was not made. Sign in again and retry.');
    } else if (result.status === 409) {
      show($('shorten-error'), 'That custom name is already taken. Pick another one.');
      $('alias').focus();
    } else {
      show($('shorten-error'), describe(result, 'Could not shorten that link.'));
    }
  }

  async function copyResult() {
    const text = $('result-link').textContent;
    try {
      await navigator.clipboard.writeText(text);
      $('copy-state').textContent = 'Copied.';
    } catch {
      $('copy-state').textContent = 'Could not copy automatically. Select the link and copy it.';
    }
  }

  // ------------------------------------------------------------------------------------------------------------------ your links

  function cell(text, className) {
    const td = document.createElement('td');
    if (className) td.className = className;
    td.textContent = text;
    return td;
  }

  function renderLinks(links) {
    const body = $('links-body');
    body.replaceChildren();
    $('links-empty').hidden = links.length !== 0;
    $('links-table').hidden = links.length === 0;
    for (const item of links) {
      const row = document.createElement('tr');

      const linkCell = document.createElement('td');
      const anchor = document.createElement('a');
      const shortLink = shortLinkFor(item.short_code);
      anchor.textContent = shortLink;
      anchor.setAttribute('href', shortLink);
      anchor.setAttribute('rel', 'noopener');
      linkCell.appendChild(anchor);
      row.appendChild(linkCell);

      row.appendChild(cell(item.long_url, 'original'));
      row.appendChild(cell(String(item.click_count), 'num'));
      row.appendChild(cell(formatTime(item.created_at)));
      let expires = '—';
      if (item.expiration_date) {
        expires = formatTime(item.expiration_date) + (new Date(item.expiration_date).getTime() <= Date.now() ? ' (expired)' : '');
      }
      row.appendChild(cell(expires));
      body.appendChild(row);
    }
  }

  async function loadLinks() {
    hide($('links-error'));
    const result = await api('/urls', { authenticated: true });
    if (result.status === 200 && Array.isArray(result.data)) {
      renderLinks(result.data);
      $('refreshed').textContent = 'Updated ' + new Date().toLocaleTimeString() + '.';
    } else if (result.status === 401) {
      endSession('Your session ended. Please sign in again.');
    } else {
      show($('links-error'), describe(result, 'Could not load your links.'));
    }
  }

  // --------------------------------------------------------------------------------------------------------------------- wiring

  $('shorten-form').addEventListener('submit', shorten);
  $('copy-result').addEventListener('click', copyResult);
  $('auth-form').addEventListener('submit', (event) => { event.preventDefault(); signIn(); });
  $('register').addEventListener('click', register);
  $('code-form').addEventListener('submit', (event) => { event.preventDefault(); confirmCode(); });
  $('code-cancel').addEventListener('click', () => { pendingChallenge = null; clearMessages(); renderSession(); });
  $('sign-out').addEventListener('click', () => endSession(null));
  $('refresh').addEventListener('click', loadLinks);

  renderSession();
  if (token) loadLinks();

  // Click counts change while the page is open, so the list refreshes itself, but only while the tab is on screen and you are signed in.
  const REFRESH_EVERY_MS = 20000;
  setInterval(() => {
    if (token && document.visibilityState === 'visible') loadLinks();
  }, REFRESH_EVERY_MS);
})();
