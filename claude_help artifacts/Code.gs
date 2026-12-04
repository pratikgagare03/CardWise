// Code.gs: reads bank alert emails from your Gmail and serves the parsed spends to the app.
// Setup is in the steps below. Paste email_parser.js into the same project as a second file named Parser.gs.
//
// 1. Gmail: create a label called card-alerts. Add a filter for each bank's alert sender
//    (Settings > Filters) with "Apply the label: card-alerts". Include bankalerts@kotak.bank.in
//    for Kotak alerts. Do not tick "Delete it" on that filter.
// 2. Create a Google Sheet. Extensions > Apps Script. Paste this file as Code.gs and email_parser.js as Parser.gs.
// 3. Set ALLOWED_EMAIL and WEB_CLIENT_ID from your Google OAuth setup.
// 4. Run installTrigger() once and approve the Gmail/Sheets permissions.
// 5. Deploy > New deployment > Web app. Execute as: Me. Who has access: Anyone.
// Android exchanges a foreground Google ID token for a revocable per-device session.
// Scheduled syncs use that session so background work never needs interactive sign-in.

const ALLOWED_EMAIL = 'your-personal-account@gmail.com';
const WEB_CLIENT_ID = 'your-web-client-id.apps.googleusercontent.com';
const LABEL = 'card-alerts';
const DONE_LABEL = 'card-alerts-done';
const UNPARSED_LABEL = 'card-alerts-unparsed';
const SHEET_NAME = 'alerts';
const SESSION_PREFIX = 'cardwise_session_';
const SESSION_TTL_MS = 90 * 24 * 60 * 60 * 1000;
const COLUMNS = ['row', 'messageId', 'arrivedAt', 'source', 'bank', 'last4', 'account', 'holder', 'needsCard',
  'amount', 'date', 'time', 'merchant', 'avl', 'outstanding'];

function installTrigger() {
  ScriptApp.getProjectTriggers().forEach(function (t) { ScriptApp.deleteTrigger(t); });
  ScriptApp.newTrigger('syncEmails').timeBased().everyMinutes(5).create();
}

// Run once from the Apps Script editor and approve the external request permission.
// The live web app needs this scope to ask Google to verify Android ID tokens.
function authorizeExternalRequests() {
  const response = UrlFetchApp.fetch('https://www.google.com/generate_204', {
    muteHttpExceptions: true
  });
  Logger.log('External request permission is active; HTTP ' + response.getResponseCode());
}

function getSheet_() {
  const ss = SpreadsheetApp.getActiveSpreadsheet();
  let sh = ss.getSheetByName(SHEET_NAME);
  if (!sh) {
    sh = ss.insertSheet(SHEET_NAME);
    sh.appendRow(COLUMNS);
  }
  return sh;
}

function getLabel_(name) {
  return GmailApp.getUserLabelByName(name) || GmailApp.createLabel(name);
}

// Runs every 5 minutes. in:anywhere also finds alerts that were moved to Trash or Spam.
// Gmail empties Trash after 30 days, so a failure that lasts longer than that loses the alert.
function syncEmails() {
  // Two runs must never overlap, or both could add the same email.
  const lock = LockService.getScriptLock();
  if (!lock.tryLock(20000)) return;
  try { syncEmailsLocked_(); } finally { lock.releaseLock(); }
}

function syncEmailsLocked_() {
  const done = getLabel_(DONE_LABEL);
  const unparsed = getLabel_(UNPARSED_LABEL);
  const sh = getSheet_();
  // Every email already in the sheet. This guards against the case where a row was written but the
  // "done" label was not applied (a timeout, for example), so the next run would add the email again.
  const seen = {};
  const last = sh.getLastRow();
  if (last >= 2) sh.getRange(2, 2, last - 1, 1).getValues().forEach(function (r) { seen[r[0]] = true; });
  // Labels are thread-level. Keep the unprocessed search for backfill, and also inspect
  // recently updated labeled threads so a new message in a DONE thread is still discovered.
  const byId = {};
  GmailApp.search('label:' + LABEL + ' -label:' + DONE_LABEL + ' in:anywhere', 0, 50)
    .concat(GmailApp.search('label:' + LABEL + ' in:anywhere newer_than:2d', 0, 50))
    .forEach(function (thread) { byId[thread.getId()] = thread; });
  const threads = Object.keys(byId).map(function (id) { return byId[id]; });
  threads.forEach(function (thread) {
    let allParsed = true;
    thread.getMessages().forEach(function (msg) {
      if (seen[msg.getId()]) return;
      const text = msg.getPlainBody() || stripHtml(msg.getBody());
      const r = parseAlert(text, 'email');
      if (!r.ok) { allParsed = false; return; }
      seen[msg.getId()] = true;
      const t = r.tx;
      const row = sh.getLastRow(); // header is row 1, so the first data row gets number 1
      sh.appendRow([row, msg.getId(), msg.getDate().toISOString(), t.source, t.bank, t.last4, t.account || '',
        t.holder || '', t.needsCard, t.amount, t.date, t.time, t.merchant,
        t.avl == null ? '' : t.avl, t.outstanding == null ? '' : t.outstanding]);
    });
    if (allParsed) {
      thread.addLabel(done);
      thread.removeLabel(unparsed);
    } else {
      // Keep this thread eligible for a future pass after parser support is updated.
      thread.addLabel(unparsed);
      Logger.log('Unparsed alert: ' + thread.getFirstMessageSubject());
    }
  });
}

// Verify the caller before reading the spreadsheet or returning transaction information.
function doPost(e) {
  let body;
  try {
    body = JSON.parse(e && e.postData && e.postData.contents || '{}');
  } catch (_) {
    return json_({ error: 'invalid_request', statusCode: 400 });
  }

  if (body.createSession === true) {
    let email;
    try {
      email = verifiedEmailFromIdToken_(body.idToken);
    } catch (err) {
      return json_({ error: 'authentication_failed', statusCode: err.statusCode || 401 });
    }
    const token = createSession_(email);
    return json_({ ok: true, email: email, sessionToken: token });
  }
  if (body.revokeSession === true) {
    revokeSession_(String(body.sessionToken || ''));
    return json_({ ok: true });
  }

  const sessionToken = String(body.sessionToken || '');
  if (sessionToken) {
    try {
      verifySession_(sessionToken);
    } catch (err) {
      return json_({ error: 'authentication_failed', statusCode: err.statusCode || 401 });
    }
  } else {
    // Keep the original ID-token protocol working for clients not yet updated.
    let email;
    try {
      email = verifiedEmailFromIdToken_(body.idToken);
    } catch (err) {
      return json_({ error: 'authentication_failed', statusCode: err.statusCode || 401 });
    }
    if (body.validateOnly === true) return json_({ ok: true, email: email });
  }

  const after = Number(body.after || 0);
  if (!Number.isFinite(after) || after < 0) return json_({ error: 'invalid_request', statusCode: 400 });
  try {
    return json_({ rows: getTransactionsAfter_(after) });
  } catch (_) {
    return json_({ error: 'backend_error', statusCode: 500 });
  }
}

function verifiedEmailFromIdToken_(idToken) {
  if (!idToken) throw authError_(401);
  return verifyGoogleIdToken_(String(idToken));
}

function createSession_(email) {
  // UUIDs are generated server-side; only their hash is persisted.
  const token = Utilities.getUuid().replace(/-/g, '') + Utilities.getUuid().replace(/-/g, '');
  const properties = PropertiesService.getScriptProperties();
  removeExpiredSessions_(properties);
  properties.setProperty(SESSION_PREFIX + digestSessionToken_(token), JSON.stringify({
    email: email,
    expiresAt: Date.now() + SESSION_TTL_MS
  }));
  return token;
}

function verifySession_(token) {
  if (!/^[a-f0-9]{64}$/i.test(token)) throw authError_(401);
  const properties = PropertiesService.getScriptProperties();
  const key = SESSION_PREFIX + digestSessionToken_(token);
  let session;
  try { session = JSON.parse(properties.getProperty(key) || '{}'); } catch (_) { session = {}; }
  if (!session.expiresAt || session.expiresAt <= Date.now() ||
      String(session.email || '').toLowerCase() !== ALLOWED_EMAIL.trim().toLowerCase()) {
    properties.deleteProperty(key);
    throw authError_(401);
  }
  session.expiresAt = Date.now() + SESSION_TTL_MS;
  properties.setProperty(key, JSON.stringify(session));
}

function revokeSession_(token) {
  if (!/^[a-f0-9]{64}$/i.test(token)) return;
  PropertiesService.getScriptProperties().deleteProperty(SESSION_PREFIX + digestSessionToken_(token));
}

function removeExpiredSessions_(properties) {
  const now = Date.now();
  const all = properties.getProperties();
  Object.keys(all).forEach(function (key) {
    if (key.indexOf(SESSION_PREFIX) !== 0) return;
    let session;
    try { session = JSON.parse(all[key]); } catch (_) { session = {}; }
    if (!session.expiresAt || Number(session.expiresAt) <= now) properties.deleteProperty(key);
  });
}

function digestSessionToken_(token) {
  return Utilities.computeDigest(Utilities.DigestAlgorithm.SHA_256, token, Utilities.Charset.UTF_8)
    .map(function (value) { return ('0' + (value & 0xff).toString(16)).slice(-2); })
    .join('');
}

// Google verifies the signature and claims. Never trust a decoded token or a client-supplied email.
function verifyGoogleIdToken_(idToken) {
  if (ALLOWED_EMAIL.indexOf('SET_') === 0 || WEB_CLIENT_ID.indexOf('SET_') === 0) {
    throw authError_(500);
  }
  let response;
  try {
    response = UrlFetchApp.fetch('https://oauth2.googleapis.com/tokeninfo', {
      method: 'post',
      contentType: 'application/x-www-form-urlencoded',
      payload: { id_token: idToken },
      muteHttpExceptions: true
    });
  } catch (_) {
    throw authError_(503);
  }
  const verificationCode = response.getResponseCode();
  if (verificationCode !== 200) throw authError_(verificationCode >= 500 || verificationCode === 429 ? 503 : 401);
  let claims;
  try { claims = JSON.parse(response.getContentText()); } catch (_) { throw authError_(503); }
  const now = Math.floor(Date.now() / 1000);
  const issuerOk = claims.iss === 'https://accounts.google.com' || claims.iss === 'accounts.google.com';
  const verified = claims.email_verified === true || String(claims.email_verified).toLowerCase() === 'true';
  if (claims.aud !== WEB_CLIENT_ID || !issuerOk || !Number(claims.exp) || Number(claims.exp) <= now || !verified) {
    throw authError_(401);
  }
  const email = String(claims.email || '').trim().toLowerCase();
  if (email !== ALLOWED_EMAIL.trim().toLowerCase()) throw authError_(403);
  return email;
}

function authError_(statusCode) {
  const err = new Error('Authentication rejected');
  err.statusCode = statusCode;
  return err;
}

// Rows are never edited or removed; after is the last row number persisted by Android.
function getTransactionsAfter_(after) {
  const sh = getSheet_();
  const last = sh.getLastRow();
  const spreadsheetTimeZone = SpreadsheetApp.getActiveSpreadsheet().getSpreadsheetTimeZone();
  let rows = [];
  if (last >= 2) {
    const all = sh.getRange(2, 1, last - 1, COLUMNS.length).getValues();
    rows = all.filter(function (r) { return Number(r[0]) > after; }).map(function (r) {
      const o = {};
      COLUMNS.forEach(function (c, i) {
        let value = r[i];
        // Sheets may coerce yyyy-MM-dd into a Date. Serialize the transaction date in the
        // spreadsheet timezone so the Android client never truncates a UTC timestamp to yesterday.
        if (c === 'date' && value instanceof Date) {
          value = Utilities.formatDate(value, spreadsheetTimeZone, 'yyyy-MM-dd');
        }
        o[c] = value;
      });
      // Repair add-on metadata for rows written before an add-on last-4 was added to Parser.gs.
      const last4 = String(o.last4 || '').trim();
      if (last4 === '7369' || last4 === '9072') {
        o.account = 'hsbc';
        o.holder = 'add-on';
        o.needsCard = false;
      } else if (last4 === '1732') {
        o.account = 'sbi';
        o.holder = 'add-on';
        o.needsCard = false;
      } else if (String(o.bank || '').toLowerCase() === 'kotak') {
        o.account = 'kotak';
        o.holder = 'primary';
        o.needsCard = false;
      }
      return o;
    });
  }
  return rows;
}

function json_(obj) {
  return ContentService.createTextOutput(JSON.stringify(obj)).setMimeType(ContentService.MimeType.JSON);
}
