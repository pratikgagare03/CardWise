// ENGINE START
const CARDS = [
  { id: 'airtel', name: 'Airtel Axis', short: 'Airtel Axis', last4: '1738', stmtDay: 11, fee: 589, waiver: 200000 },
  { id: 'hsbc', name: 'HSBC Live+', short: 'HSBC Live+', last4: '6291', stmtDay: 9, fee: 1180, waiver: 200000 },
  { id: 'super', name: 'Axis Supermoney', short: 'Supermoney', last4: '9180', stmtDay: 15, fee: 0, waiver: null },
];
const CAT_LABELS = {
  dining: 'Dining and food delivery',
  grocery: 'Grocery',
  shopping: 'Shopping',
  utility: 'Utility bill',
  airtel: 'Airtel bill',
  fuel: 'Fuel',
  other: 'Other spend',
  noreward: 'No-reward spend (rent, insurance, education, wallet load, EMI)',
  unsorted: 'Not sorted yet',
};
const CHANNEL_LABELS = { normal: 'Normal payment', thanks: 'Airtel Thanks App', superapp: 'super.money app' };
const DEFAULT_CFG = {
  hsbcNewFrom: '2026-07-26',
  airtelBillEarnsBase: false,
  anniversary: { airtel: '', hsbc: '' },
  yearOffset: { airtel: 0, hsbc: 0 },
};

function pad(n) { return String(n).padStart(2, '0'); }
function iso(y, m, d) { return y + '-' + pad(m) + '-' + pad(d); }
function parseISO(s) { const a = s.split('-').map(Number); return { y: a[0], m: a[1], d: a[2] }; }
function addDays(s, n) {
  const p = parseISO(s);
  const t = new Date(Date.UTC(p.y, p.m - 1, p.d + n));
  return iso(t.getUTCFullYear(), t.getUTCMonth() + 1, t.getUTCDate());
}
function diffDays(a, b) {
  const A = parseISO(a), B = parseISO(b);
  return Math.round((Date.UTC(B.y, B.m - 1, B.d) - Date.UTC(A.y, A.m - 1, A.d)) / 864e5);
}
function cardById(id) { return CARDS.find(c => c.id === id); }

// A statement cycle runs from the day after one statement date to the next statement date.
function cycleOf(dateISO, stmtDay) {
  const p = parseISO(dateISO);
  let ey = p.y, em = p.m;
  if (p.d > stmtDay) { em += 1; if (em > 12) { em = 1; ey += 1; } }
  const end = iso(ey, em, stmtDay);
  let sy = ey, sm = em - 1;
  if (sm < 1) { sm = 12; sy -= 1; }
  return { start: addDays(iso(sy, sm, stmtDay), 1), end };
}

// ---------- SMS parsing ----------
function normYear(y) { y = Number(y); return y < 100 ? 2000 + y : y; }
function toIso(dd, mm, yy) { return iso(normYear(yy), Number(mm), Number(dd)); }
function money(s) { return Number(String(s).replace(/,/g, '')); }
function cleanMerchant(s) {
  return String(s).replace(/\s+/g, ' ').trim().replace(/[.\s]+$/, '');
}
function splitSms(text) {
  const re = /HSBC\s+Credit\s+Card|Spent\s+INR/gi;
  const idx = [];
  let m;
  while ((m = re.exec(text))) idx.push(m.index);
  return idx.map((s, i) => text.slice(s, i + 1 < idx.length ? idx[i + 1] : text.length));
}
function buildTx(last4, merchant, amount, date, time) {
  const card = CARDS.find(c => c.last4 === last4);
  if (!card) return { ok: false, error: 'No card set up for the digits ending ' + last4 + '.' };
  if (!(amount > 0)) return { ok: false, error: 'Could not read the amount.' };
  return { ok: true, tx: { card: card.id, amount, date, time: time || '', merchant: cleanMerchant(merchant) } };
}
function parseOne(seg) {
  const s = seg.replace(/\r/g, '');
  let m;
  if (/^\s*HSBC/i.test(s)) {
    m = s.match(/HSBC\s+Credit\s+Card\s+(?:xx|XX|\*+)?(\d{4})\s+used\s+at\s+(.+?)\s+for\s+INR\s*([\d,]+(?:\.\d+)?)\s+on\s+(\d{1,2})[\/-](\d{1,2})[\/-](\d{2,4})/is);
    if (!m) return { ok: false, error: 'This HSBC message is in a format I do not recognise yet.' };
    return buildTx(m[1], m[2], money(m[3]), toIso(m[4], m[5], m[6]), '');
  }
  const am = s.match(/Spent\s+INR\s*([\d,]+(?:\.\d+)?)/i);
  const cm = s.match(/(?:XX|xx|\*+)(\d{4})/);
  const dm = s.match(/(\d{1,2})[-\/](\d{1,2})[-\/](\d{2,4})\s+(\d{1,2}:\d{2}:\d{2})\s*IST/i);
  if (!am || !cm || !dm) return { ok: false, error: 'This Axis message is in a format I do not recognise yet.' };
  let rest = s.slice(dm.index + dm[0].length).split(/Avl\b|Not\s+you/i)[0];
  rest = rest.replace(/^\s*(?:at\s+)?/i, '');
  return buildTx(cm[1], rest, money(am[1]), toIso(dm[1], dm[2], dm[3]), dm[4]);
}
function parseSmsText(text) {
  const segs = splitSms(text);
  if (!segs.length) return [{ ok: false, error: 'I could not find a card spend message in that text.' }];
  return segs.map(parseOne);
}

// ---------- categories ----------
const KEYS = [
  ['noreward', ['INSURANCE', 'LIC ', 'SCHOOL', 'COLLEGE', 'TUITION', 'FASTAG', 'NHAI', 'RENT']],
  ['airtel', ['AIRTEL']],
  ['utility', ['UTILIT', 'ELECTRIC', 'MSEDCL', 'MAHADISCOM', 'BESCOM', 'TORRENT', 'GAS ', 'WATER', 'BROADBAND', 'BBPS']],
  ['dining', ['ZOMATO', 'SWIGGY', 'RESTAURANT', 'CAFE', 'STARBUCKS', 'MCDONALD', 'DOMINO', 'PIZZA', 'KFC', 'BURGER', 'BAKERY', 'DINE']],
  ['grocery', ['BLINKIT', 'ZEPTO', 'BIGBASKET', 'BB DAILY', 'INSTAMART', 'DMART', 'AVENUE SUPERMARTS', 'GROCER', 'SUPERMARKET', 'JIOMART', 'FRESH']],
  ['fuel', ['PETROL', 'FUEL', 'HPCL', 'BPCL', 'IOCL', 'INDIAN OIL', 'SHELL', 'NAYARA']],
  ['shopping', ['AMAZON', 'FLIPKART', 'MYNTRA', 'AJIO', 'NYKAA', 'MEESHO', 'TATA CLIQ', 'RELIANCE']],
];
function merchantKey(m) { return String(m).toUpperCase().replace(/[.\/$#\[\]]/g, '_').replace(/\s+/g, ' ').trim(); }
function guessCategory(merchant, memory) {
  const key = merchantKey(merchant);
  if (memory && memory[key]) return { category: memory[key], guessed: false };
  const padded = key + ' ';
  for (const [cat, words] of KEYS) for (const w of words) if (padded.includes(w)) return { category: cat, guessed: true };
  return { category: 'unsorted', guessed: true };
}
function defaultChannel(cardId, category) {
  if (cardId === 'airtel' && category === 'airtel') return 'thanks';
  if (cardId === 'super') return 'superapp';
  return 'normal';
}

// ---------- rules ----------
function treat(tx, cfg) {
  const c = tx.category, a = tx.amount;
  if (tx.card === 'hsbc') {
    if (c === 'noreward' || c === 'fuel') return 'none';
    const widened = tx.date >= cfg.hsbcNewFrom;
    if (c === 'dining' || c === 'grocery' || ((c === 'shopping' || c === 'utility') && widened)) return 'accel';
    return 'base';
  }
  if (tx.card === 'airtel') {
    if (c === 'noreward' || c === 'fuel') return 'none';
    if (c === 'airtel' && tx.channel === 'thanks') return 'a25';
    if (c === 'utility' && tx.channel === 'thanks') return 'u10';
    if (c === 'airtel' || c === 'utility') return 'none';
    return 'base';
  }
  if (tx.card === 'super') {
    if (a < 100) return 'none';
    if (c === 'noreward' || c === 'fuel' || c === 'utility' || c === 'airtel') return 'none';
    if (tx.channel === 'superapp') return 's3';
    return 'base';
  }
  return 'none';
}
function sumBy(list, pred) { return list.reduce((t, x) => t + (pred(x) ? x.amount : 0), 0); }
function inCycle(tx, cyc) { return tx.date >= cyc.start && tx.date <= cyc.end; }

function summarize(cardId, txs, asOf, cfg) {
  const card = cardById(cardId);
  const cyc = cycleOf(asOf, card.stmtDay);
  const list = txs.filter(t => t.card === cardId && inCycle(t, cyc)).map(t => ({ ...t, kind: treat(t, cfg) }));
  const total = list.reduce((t, x) => t + x.amount, 0);
  const out = { card: cardId, cycle: cyc, daysLeft: diffDays(asOf, cyc.end), count: list.length, spend: total, none: sumBy(list, t => t.kind === 'none') };
  if (cardId === 'hsbc') {
    const accel = sumBy(list, t => t.kind === 'accel');
    const base = sumBy(list, t => t.kind === 'base');
    const cap = 1200;
    const raw = 0.10 * accel;
    const earned = Math.min(cap, raw);
    const overflow = Math.max(0, accel - cap / 0.10);
    const baseCb = 0.015 * (base + overflow);
    Object.assign(out, { accel, base, cap, earned, room: cap - earned, spendLeft: (cap - earned) / 0.10, baseCb, cashback: earned + baseCb });
  } else if (cardId === 'airtel') {
    const base = sumBy(list, t => t.kind === 'base');
    const a = sumBy(list, t => t.kind === 'a25');
    const u = sumBy(list, t => t.kind === 'u10');
    const baseEff = base + (cfg.airtelBillEarnsBase ? a + u : 0);
    const B = 0.01 * baseEff;
    const cap25 = 2 * B, raw25 = 0.25 * a, earned25 = Math.min(raw25, cap25);
    const cap10 = B, raw10 = 0.10 * u, earned10 = Math.min(raw10, cap10);
    const need = Math.max(0, Math.max(12.5 * a, 10 * u) - baseEff);
    Object.assign(out, {
      base, a, u, baseEff, B, cap25, raw25, earned25, cap10, raw10, earned10,
      room25: Math.max(0, cap25 - raw25), spendLeft25: Math.max(0, cap25 - raw25) / 0.25,
      room10: Math.max(0, cap10 - raw10), spendLeft10: Math.max(0, cap10 - raw10) / 0.10,
      lost: (raw25 - earned25) + (raw10 - earned10), needBase: need,
      cashback: B + earned25 + earned10,
    });
  } else if (cardId === 'super') {
    const s3 = sumBy(list, t => t.kind === 's3');
    const base = sumBy(list, t => t.kind === 'base');
    const other1 = 0.01 * base;
    const cap3 = Math.max(100, other1);
    const raw3 = 0.03 * s3;
    const earned3 = Math.min(raw3, cap3);
    Object.assign(out, {
      s3, base, other1, cap3, raw3, earned3, room3: cap3 - earned3, spendLeft3: (cap3 - earned3) / 0.03,
      surplus: raw3 - earned3, cashback: other1 + earned3,
    });
  }
  return out;
}

function yearProgress(cardId, txs, asOf, cfg) {
  const card = cardById(cardId);
  const ann = cfg.anniversary && cfg.anniversary[cardId];
  if (!card.waiver || !ann) return null;
  const p = parseISO(ann), a = parseISO(asOf);
  let sy = a.y;
  if (iso(sy, p.m, p.d) > asOf) sy -= 1;
  const start = iso(sy, p.m, p.d), end = addDays(iso(sy + 1, p.m, p.d), -1);
  const tracked = txs.filter(t => t.card === cardId && t.date >= start && t.date <= end).reduce((s, t) => s + t.amount, 0);
  const offset = Number((cfg.yearOffset && cfg.yearOffset[cardId]) || 0);
  const spent = tracked + offset;
  const daysLeft = diffDays(asOf, end) + 1;
  const toGo = Math.max(0, card.waiver - spent);
  return { start, end, spent, target: card.waiver, toGo, daysLeft, perMonth: toGo > 0 ? toGo / Math.max(daysLeft / 30.4, 0.1) : 0, fee: card.fee };
}

// ---------- which card ----------
const PAY_TYPES = [
  { id: 'dining', label: 'Dining or food delivery' },
  { id: 'grocery', label: 'Grocery' },
  { id: 'shopping', label: 'Shopping' },
  { id: 'utility', label: 'Utility bill (not in Airtel Thanks App)' },
  { id: 'utility_thanks', label: 'Other utility bill in Airtel Thanks App' },
  { id: 'airtel_thanks', label: 'Airtel bill in Airtel Thanks App' },
  { id: 'upi', label: 'UPI or QR payment in super.money app' },
  { id: 'other', label: 'Anything else' },
];
function compare(type, amount, txs, asOf, cfg) {
  const H = summarize('hsbc', txs, asOf, cfg), A = summarize('airtel', txs, asOf, cfg), S = summarize('super', txs, asOf, cfg);
  const res = [];
  // HSBC
  {
    let r = { card: 'hsbc', value: 0, note: '' };
    if (type === 'upi') r.note = 'Cannot pay by UPI.';
    else {
      const widened = asOf >= cfg.hsbcNewFrom;
      const isAccel = type === 'dining' || type === 'grocery' || ((type === 'shopping' || type === 'utility') && widened);
      if (isAccel) {
        const inCap = Math.min(0.10 * amount, H.room);
        const spendInCap = inCap / 0.10;
        r.value = inCap + 0.015 * (amount - spendInCap);
        r.note = H.room <= 0 ? 'Cap used up, base 1.5% only.' : '10% while ₹' + Math.round(H.room).toLocaleString('en-IN') + ' of cap room lasts.';
      } else { r.value = 0.015 * amount; r.note = 'Base 1.5%.'; }
    }
    res.push(r);
  }
  // Airtel
  {
    let r = { card: 'airtel', value: 0, note: '' };
    if (type === 'upi') r.note = 'UPI cashback on this card is unconfirmed.';
    else if (type === 'airtel_thanks') {
      r.value = Math.min(0.25 * amount, A.room25);
      const need = Math.max(0, 12.5 * (A.a + amount) - A.baseEff);
      r.need = need;
      r.note = need > 0
        ? 'Earns ₹' + r.value.toFixed(2) + ' now. The full 25% needs ₹' + Math.ceil(need).toLocaleString('en-IN') + ' more base spend on this card.'
        : '25% fully covered by your base spend.';
    } else if (type === 'utility_thanks') {
      r.value = Math.min(0.10 * amount, A.room10);
      const need = Math.max(0, 10 * (A.u + amount) - A.baseEff);
      r.need = need;
      r.note = need > 0
        ? 'Earns ₹' + r.value.toFixed(2) + ' now. The full 10% needs ₹' + Math.ceil(need).toLocaleString('en-IN') + ' more base spend on this card.'
        : '10% fully covered by your base spend.';
    } else if (type === 'utility') { r.note = 'No cashback outside Airtel Thanks App.'; }
    else {
      const d = 0.01 * amount;
      const un25 = Math.min(2 * d, Math.max(0, A.raw25 - A.earned25));
      const un10 = Math.min(d, Math.max(0, A.raw10 - A.earned10));
      r.value = d + un25 + un10;
      r.note = '1% base' + (un25 + un10 > 0 ? ' plus ₹' + (un25 + un10).toFixed(2) + ' unlocked on your Airtel bills.' : '.');
    }
    res.push(r);
  }
  // Supermoney
  {
    let r = { card: 'super', value: 0, note: '' };
    if (amount < 100) r.note = 'Payments under ₹100 earn nothing.';
    else if (type === 'utility' || type === 'utility_thanks' || type === 'airtel_thanks') r.note = 'Utility and telecom are excluded.';
    else if (type === 'upi') {
      r.value = Math.min(0.03 * amount, S.room3);
      r.note = S.room3 <= 0 ? 'Cap is full this cycle.' : '3%, limited by ₹' + S.room3.toFixed(2) + ' cap room.';
    } else {
      const d = 0.01 * amount;
      const newCap = Math.max(100, S.other1 + d);
      const unlock = Math.min(newCap - S.cap3, S.surplus);
      r.value = d + Math.max(0, unlock);
      r.note = '1% base' + (unlock > 0 ? ' plus ₹' + unlock.toFixed(2) + ' of capped cashback released.' : '.');
    }
    res.push(r);
  }
  return res.sort((x, y) => y.value - x.value);
}
// ENGINE END
if (typeof module !== 'undefined') module.exports = { CARDS, CAT_LABELS, DEFAULT_CFG, merchantKey, cycleOf, parseSmsText, guessCategory, defaultChannel, treat, summarize, yearProgress, compare, PAY_TYPES, addDays, diffDays };
