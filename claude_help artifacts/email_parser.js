  // email_parser.js
  // Reads one card alert (SMS text or email text) from HSBC, Axis, SBI Card or Kotak, matches the same
  // event across SMS, email and manual entries, and finds spends that no alert reported.
  // Plain JavaScript, no dependencies. Runs in Node, in Google Apps Script (as Parser.gs),
  // and ports directly to Kotlin.

  // One entry per card number. Add-on cards share the primary card's limit, statement and cashback cap,
  // so they map to the same account. A number that is missing here comes back with needsCard = true,
  // so the app can ask "which card is this?".
  const CARD_MAP = {
    '6291': { account: 'hsbc', holder: 'primary' },
    '7369': { account: 'hsbc', holder: 'add-on' },
  '9072': { account: 'hsbc', holder: 'add-on' },
  '1732': { account: 'sbi', holder: 'add-on' },
    '1738': { account: 'airtel', holder: 'primary' },
    '9180': { account: 'super', holder: 'primary' },
    '6592': { account: 'sbi', holder: 'primary' },
  };

  function pad2(n) { return String(n).padStart(2, '0'); }
  function isoDate(dd, mm, yy) {
    let y = Number(yy);
    if (y < 100) y += 2000;
    return y + '-' + pad2(Number(mm)) + '-' + pad2(Number(dd));
  }
  function toNum(s) { return Number(String(s).replace(/,/g, '')); }

  function stripHtml(html) {
    return String(html)
      .replace(/<(br|\/p|\/div|\/tr|\/li)[^>]*>/gi, '\n')
      .replace(/<style[\s\S]*?<\/style>/gi, ' ')
      .replace(/<[^>]+>/g, ' ')
      .replace(/&nbsp;/gi, ' ').replace(/&amp;/gi, '&').replace(/&lt;/gi, '<').replace(/&gt;/gi, '>')
      .replace(/&#39;|&rsquo;|&lsquo;/gi, "'");
  }

  // "ChaitanyaPetroleum" becomes "Chaitanya Petroleum"; names that already have spaces or are all caps stay as they are.
  function tidyMerchant(m) {
    let s = String(m).replace(/\s+/g, ' ').trim().replace(/[.\s]+$/, '');
    if (!/\s/.test(s) && /[a-z]/.test(s) && /[A-Z]/.test(s)) s = s.replace(/([a-z])([A-Z])/g, '$1 $2');
    return s;
  }

  const AVL_RE = /(?:(?:Avl|Available)\s+limit|Available\s+balance(?:\s+is)?)\s*:?\s*(?:INR|Rs\.?)\s*([\d,]+(?:\.\d+)?)/i;
  const OUTSTANDING_RE = /(?:Amount\s+)?due\s*:?\s*INR\s*([\d,]+(?:\.\d+)?)/i;

  // source: 'sms' or 'email'. Handles one alert at a time.
  function parseAlert(raw, source) {
    const flat = stripHtml(raw).replace(/\s+/g, ' ').trim();
    const avlM = flat.match(AVL_RE);
    const avl = avlM ? toNum(avlM[1]) : null;
    let m;

    function done(bank, last4, amount, merchant, date, time, outstanding) {
      if (!(amount > 0)) return { ok: false, error: 'Could not read the amount.' };
      const info = CARD_MAP[last4] || (bank === 'kotak' ? { account: 'kotak', holder: 'primary' } : null);
      return {
        ok: true,
        tx: {
          source: source || 'sms', bank, last4,
          account: info ? info.account : null,
          holder: info ? info.holder : null,
          needsCard: !info,
          amount, date, time: time || '', merchant: tidyMerchant(merchant),
          avl,
          // HSBC's "due" in alerts is the running balance including unbilled spends, not the statement bill.
          outstanding: outstanding == null ? null : outstanding,
        },
      };
    }

    // HSBC SMS: "HSBC Credit Card xx6291 used at MERCHANT for INR 859.00 on 30/11/26. Avl limit INR ...; due INR ..."
    m = flat.match(/HSBC\s+Credit\s+Card\s+(?:xx|XX|\*+)?(\d{4})\s+used\s+at\s+(.+?)\s+for\s+INR\s*([\d,]+(?:\.\d+)?)\s+on\s+(\d{1,2})[\/-](\d{1,2})[\/-](\d{2,4})/i);
    if (m) {
      const dueM = flat.match(OUTSTANDING_RE);
      return done('hsbc', m[1], toNum(m[3]), m[2], isoDate(m[4], m[5], m[6]), '', dueM ? toNum(dueM[1]) : null);
    }
    // HSBC email: "...HSBC Credit Card xx7369 was used for a transaction of INR 4351.00 at MERCHANT on 30/11/26."
    m = flat.match(/HSBC\s+Credit\s+Card\s+(?:xx|XX|\*+)?(\d{4})\s+was\s+used\s+for\s+a\s+transaction\s+of\s+INR\s*([\d,]+(?:\.\d+)?)\s+at\s+(.+?)\s+on\s+(\d{1,2})[\/-](\d{1,2})[\/-](\d{2,4})/i);
    if (m) {
      const dueM = flat.match(OUTSTANDING_RE);
      return done('hsbc', m[1], toNum(m[2]), m[3], isoDate(m[4], m[5], m[6]), '', dueM ? toNum(dueM[1]) : null);
    }
    // SBI Card email: "Rs.904.33 spent on your SBI Credit Card ending 1732 at MERCHANT on 29/11/26."
    m = flat.match(/(?:Rs\.?|INR)\s*([\d,]+(?:\.\d+)?)\s+spent\s+on\s+your\s+SBI\s+Credit\s+Card\s+ending\s+(\d{4})\s+at\s+(.+?)\s+on\s+(\d{1,2})[\/-](\d{1,2})[\/-](\d{2,4})/i);
    if (m) return done('sbi', m[2], toNum(m[1]), m[3], isoDate(m[4], m[5], m[6]), '', null);

    // Kotak debit email: "Your transaction of Rs.AMOUNT on MERCHANT using Kotak Bank Debit Card XX1234 on DD/MM/YYYY HH:MM:SS ... has been processed."
    m = flat.match(/Your\s+transaction\s+of\s+(?:Rs\.?|INR)\s*([\d,]+(?:\.\d+)?)\s+on\s+(.+?)\s+using\s+Kotak\s+Bank\s+Debit\s+Card\s+(?:XX|xx|\*+)?(\d{4})\s+on\s+(\d{1,2})\/(\d{1,2})\/(\d{4})\s+(\d{1,2}:\d{2}:\d{2})(?=[\s\S]*?\bhas\s+been\s+processed\b)/i);
    if (m) return done('kotak', m[3], toNum(m[1]), m[2], isoDate(m[4], m[5], m[6]), m[7], null);

    // Axis SMS (Airtel Axis and Supermoney): "Spent INR 488.82 using Axis Bank Credit Card no. XX1738 on 22-11-26 22:58:41 IST at MERCHANT."
    const am = flat.match(/Spent\s+INR\s*([\d,]+(?:\.\d+)?)/i);
    const cm = flat.match(/(?:XX|xx|\*+)(\d{4})/);
    const dm = flat.match(/(\d{1,2})[-\/](\d{1,2})[-\/](\d{2,4})\s+(\d{1,2}:\d{2}:\d{2})\s*IST/i);
    if (am && cm && dm) {
      let rest = flat.slice(dm.index + dm[0].length).split(/(?:Avl|Available)\b|Not\s+you/i)[0];
      rest = rest.replace(/^\s*(?:at\s+)?/i, '');
      return done('axis', cm[1], toNum(am[1]), rest, isoDate(dm[1], dm[2], dm[3]), dm[4], null);
    }
    return { ok: false, error: 'This alert is in a format I do not recognise yet.' };
  }

  // ---------- same event seen twice ----------
  const GENERIC_MERCHANT = /^(add-on spend|manual|manual entry|unknown|)$/i;
  function normMerchant(m) { return String(m || '').toUpperCase().replace(/[^A-Z0-9]/g, ''); }

  function merchantsAgree(a, b) {
    const ma = normMerchant(a), mb = normMerchant(b);
    if (!ma || !mb) return false;
    return ma === mb || (Math.min(ma.length, mb.length) >= 4 && (ma.indexOf(mb) >= 0 || mb.indexOf(ma) >= 0));
  }

  // stored = what the app already has, incoming = the new alert. Returns:
  //   'same'      it is the same event
  //   'maybe'     same account, amount and date as one of YOUR manual entries, but a different merchant name
  //   'different' a separate event
  // Both alerts carry the available limit after the spend, and the limit moves with every spend, so the same
  // account + limit + amount + date means one event. Alerts without a limit (SBI emails, manual entries) need the merchant to agree.
  function matchKind(stored, incoming) {
    if (!stored.account || stored.account !== incoming.account) return 'different';
    if (Math.abs(stored.amount - incoming.amount) > 0.005 || stored.date !== incoming.date) return 'different';
    if (stored.avl != null && incoming.avl != null) return Math.abs(stored.avl - incoming.avl) < 0.005 ? 'same' : 'different';
    if (GENERIC_MERCHANT.test(stored.merchant || '') || GENERIC_MERCHANT.test(incoming.merchant || '') ||
        merchantsAgree(stored.merchant, incoming.merchant)) return 'same';
    const manual = stored.source === 'manual' || (stored.sources || []).indexOf('manual') >= 0;
    return manual ? 'maybe' : 'different';
  }
  function sameTransaction(a, b) { return matchKind(a, b) === 'same'; }

  // What to do with a new alert. Nothing is ever inserted twice:
  //   skip    this exact email was already processed
  //   merge   same event as a stored one: update that row, add nothing
  //   hold    probably your manual entry under another name: keep it out of the totals until you choose
  //   insert  a new event
  function decide(existing, incoming) {
    if (incoming.messageId && existing.some(function (e) {
      return e.messageId === incoming.messageId || (e.messageIds || []).indexOf(incoming.messageId) >= 0;
    })) return { action: 'skip', reason: 'this email was already processed' };
    let maybe = null;
    for (let i = 0; i < existing.length; i++) {
      const k = matchKind(existing[i], incoming);
      if (k === 'same') return { action: 'merge', match: existing[i] };
      if (k === 'maybe' && !maybe) maybe = existing[i];
    }
    if (maybe) return { action: 'hold', match: maybe, reason: 'same account, amount and date as a manual entry' };
    return { action: 'insert' };
  }

  // Keeps what the user already set (category, paid-in channel) and fills in what the alert knows.
  function mergeTx(existing, incoming) {
    const out = Object.assign({}, existing);
    if (GENERIC_MERCHANT.test(existing.merchant || '') && incoming.merchant) {
      out.merchant = incoming.merchant;
      out.recheckCategory = true; // the old category was a guess without a merchant name
    }
    ['last4', 'holder', 'avl', 'outstanding'].forEach(function (k) { if (out[k] == null && incoming[k] != null) out[k] = incoming[k]; });
    if (!out.time && incoming.time) out.time = incoming.time;
    const srcs = [].concat(existing.sources || [existing.source || 'manual'], incoming.sources || [incoming.source]);
    out.sources = srcs.filter(function (s, i) { return s && srcs.indexOf(s) === i; });
    const ids = [].concat(existing.messageIds || (existing.messageId ? [existing.messageId] : []), incoming.messageId ? [incoming.messageId] : []);
    out.messageIds = ids.filter(function (s, i) { return ids.indexOf(s) === i; });
    return out;
  }

  // ---------- spends no alert reported ----------
  // Every HSBC and Axis alert carries the available limit after that spend. Add-on cards share it.
  // Consecutive alerts must satisfy: previous limit - next limit = next amount.
  // A positive difference is spend nobody told us about (an add-on card, a UPI payment). A negative one is a payment or refund.
  // events: de-duplicated alerts that carry avl, each with arrivedAt (SMS time or email date, ISO text).
  function findGaps(events) {
    const byAccount = {};
    events.filter(function (e) { return e.account && e.avl != null && e.arrivedAt; })
      .forEach(function (e) { (byAccount[e.account] = byAccount[e.account] || []).push(e); });
    const gaps = [];
    Object.keys(byAccount).forEach(function (acc) {
      const list = byAccount[acc].sort(function (x, y) { return String(x.arrivedAt).localeCompare(String(y.arrivedAt)); });
      for (let i = 1; i < list.length; i++) {
        const prev = list[i - 1], next = list[i];
        const delta = Math.round((prev.avl - next.avl - next.amount) * 100) / 100;
        if (Math.abs(delta) >= 1) {
          gaps.push({ account: acc, amount: Math.abs(delta), kind: delta > 0 ? 'missing spend' : 'payment or refund', after: prev, before: next });
        }
      }
    });
    return gaps;
  }

  if (typeof module !== 'undefined') module.exports = { CARD_MAP, parseAlert, tidyMerchant, stripHtml, matchKind, sameTransaction, decide, mergeTx, findGaps };
