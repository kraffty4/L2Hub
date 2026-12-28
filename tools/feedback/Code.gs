// L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
// SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0
/**
 * Приёмник голосов «Хочу эту хронику» и отзывов из лаунчера L2Hub (docs/FEEDBACK.md, клиент — launcher/l2hub/feedback.py).
 * Google Apps Script, привязанный к таблице автора: листы «Голоса» и «Отзывы» создаёт сам, об отзыве пишет письмо
 * владельцу таблицы, отчёт (zip без паролей и ключей) и скриншот (png или jpg) кладёт в папку «L2Hub — отчёты» на его Диске,
 * доступ — только у него. Скриншот не сохранился — отзыв всё равно записан, в ответе screenshot_error.
 * Развернуть: «Начать развёртывание» → «Новое развёртывание» → «Веб-приложение», запуск от своего имени, доступ — все.
 * Ответить на отзыв — текст в колонку «Ответ» напротив него: лаунчер этой установки покажет его в окне «Отзыв».
 * Telegram — по желанию: свойства скрипта TG_TOKEN и TG_CHAT (вписывает автор сам, в код и в лаунчер они не попадают).
 */

const VOTES = 'Голоса';
const FEEDBACK = 'Отзывы';
const REPORTS = 'L2Hub — отчёты';
const MAX_TEXT = 4000;
const MAX_REPORT = 8 * 1024 * 1024;              // байт zip
const MAX_SHOT = 5 * 1024 * 1024;                // байт скриншота
const SHOT_TYPES = { 'image/png': 'png', 'image/jpeg': 'jpg' };
const LIMITS = { vote: 60, feedback: 5, replies: 30 };  // запросов в час с одной установки
const KINDS = { bug: 'Баг', idea: 'Идея' };

function doGet(e) {
  const action = (e && e.parameter && e.parameter.action) || 'votes';
  if (action === 'votes') return json_({ ok: true, votes: counts_() });
  if (action === 'ping') return json_({ ok: true });
  if (action === 'replies') return json_(replies_(String(e.parameter.install || '')));
  return json_({ ok: false, error: 'нет такого действия' });
}

// Ответы автора на отзывы одной установки: автор пишет текст в колонку «Ответ» листа «Отзывы» напротив отзыва,
// лаунчер с этим номером установки показывает его в окне. Номер установки — случайные 32 hex, чужие ответы по нему не найти.
function replies_(install) {
  if (!/^[0-9a-f]{32}$/.test(install)) return { ok: false, error: 'нет номера установки' };
  if (!limit_('replies', install)) return { ok: false, error: 'слишком часто — попробуй через час' };
  const sh = SpreadsheetApp.getActiveSpreadsheet().getSheetByName(FEEDBACK);
  if (!sh) return { ok: true, replies: [] };
  const rows = sh.getDataRange().getValues();
  const head = rows[0].map(String);
  const col = (name) => head.indexOf(name);
  const [at, kind, text, chronicle, inst, reply] = ['Время', 'Вид', 'Текст', 'Хроника', 'Установка', 'Ответ'].map(col);
  if (inst < 0 || reply < 0) return { ok: true, replies: [] };
  const out = [];
  for (let i = 1; i < rows.length; i++) {
    const r = rows[i];
    const answer = String(r[reply] || '').trim();
    if (plain_(r[inst]) !== install || !answer) continue;
    out.push({
      at: r[at] instanceof Date ? r[at].toISOString() : String(r[at] || ''), kind: String(r[kind] || ''),
      chronicle: plain_(r[chronicle]), text: String(r[text] || '').slice(0, 1000), reply: answer.slice(0, MAX_TEXT),
    });
  }
  return { ok: true, replies: out };
}

function doPost(e) {
  let req;
  try {
    req = JSON.parse(e.postData.contents);
  } catch (err) {
    return json_({ ok: false, error: 'запрос не JSON' });
  }
  const install = String(req.install || '');
  if (!/^[0-9a-f]{32}$/.test(install)) return json_({ ok: false, error: 'нет номера установки' });
  if (req.action !== 'vote' && req.action !== 'feedback') return json_({ ok: false, error: 'нет такого действия' });
  if (!limit_(req.action, install)) return json_({ ok: false, error: 'слишком часто — попробуй через час' });
  const lock = LockService.getScriptLock();
  lock.waitLock(20000);
  try {
    return json_(req.action === 'vote' ? vote_(req, install) : feedback_(req, install));
  } finally {
    lock.releaseLock();
  }
}

function vote_(req, install) {
  const chronicle = String(req.chronicle || '');
  if (!/^[a-z0-9_]{1,40}$/.test(chronicle)) return { ok: false, error: 'нет такой хроники' };
  const sh = sheet_(VOTES, ['Время', 'Хроника', 'Установка', 'Версия L2Hub']);
  const rows = sh.getDataRange().getValues();
  let found = -1;
  for (let i = 1; i < rows.length; i++) {
    if (plain_(rows[i][1]) === chronicle && plain_(rows[i][2]) === install) { found = i + 1; break; }
  }
  const on = req.on !== false;
  if (on && found < 0) sh.appendRow([new Date(), cell_(chronicle, 40), cell_(install, 32), cell_(req.version, 20)]);
  if (!on && found > 0) sh.deleteRow(found);
  CacheService.getScriptCache().remove('counts');
  return { ok: true, on: on, count: counts_()[chronicle] || 0 };
}

function feedback_(req, install) {
  const kind = KINDS[req.kind] ? req.kind : 'idea';
  const text = String(req.text || '').trim().slice(0, MAX_TEXT);
  if (!text) return { ok: false, error: 'пустой отзыв' };
  const chronicle = String(req.chronicle == null ? '' : req.chronicle).slice(0, 40);  // в письмо — как есть, в лист — через cell_
  let link = '';
  if (req.report && req.report.data) {
    const bytes = Utilities.base64Decode(String(req.report.data));
    if (bytes.length > MAX_REPORT) return { ok: false, error: 'отчёт больше 8 МБ' };
    const name = String(req.report.name || 'report.zip').replace(/[^\w.-]/g, '_').slice(0, 80);
    link = folder_().createFile(Utilities.newBlob(bytes, 'application/zip', name)).getUrl();
  }
  const shot = screenshot_(req.screenshot, install);
  const sh = sheet_(FEEDBACK, ['Время', 'Вид', 'Текст', 'Контакт', 'Хроника', 'Версия L2Hub', 'Установка', 'Отчёт', 'Скриншот', 'Ответ']);
  sh.appendRow([new Date(), KINDS[kind], cell_(text, MAX_TEXT), cell_(req.contact, 200), cell_(chronicle, 40), cell_(req.version, 20), cell_(install, 32), link, shot.link || shot.error || '']);
  const subject = `L2Hub: ${KINDS[kind].toLowerCase()}${chronicle ? ' — ' + chronicle : ''}`;
  const body = `${text}\n\nКонтакт: ${req.contact || '—'}\nХроника: ${chronicle || '—'}\nL2Hub ${req.version || '?'}\n`
    + (link ? `Отчёт: ${link}\n` : '') + (shot.link ? `Скриншот: ${shot.link}\n` : '') + (shot.error ? `Скриншот не сохранился: ${shot.error}\n` : '')
    + `Таблица: ${SpreadsheetApp.getActiveSpreadsheet().getUrl()}`;
  MailApp.sendEmail(Session.getEffectiveUser().getEmail(), subject, body);
  telegram_(`${subject}\n\n${body}`);
  return shot.error ? { ok: true, screenshot_error: shot.error } : { ok: true, screenshot: shot.link || '' };
}

// Скриншот к отзыву — в ту же папку, что отчёты. Ошибка не роняет отзыв: он записывается, окно скажет, что скрин не дошёл.
function screenshot_(s, install) {
  if (!s || !s.data) return {};
  try {
    const ext = SHOT_TYPES[s.mime];
    if (!ext) return { error: 'скриншот не png и не jpg' };
    const bytes = Utilities.base64Decode(String(s.data));
    if (bytes.length > MAX_SHOT) return { error: 'скриншот больше 5 МБ' };
    const name = `${Utilities.formatDate(new Date(), 'UTC', 'yyyy-MM-dd_HH-mm-ss')}_${install.slice(0, 8)}_screenshot.${ext}`;
    return { link: folder_().createFile(Utilities.newBlob(bytes, s.mime, name)).getUrl() };
  } catch (err) {
    return { error: 'не сохранился на Диске: ' + err };
  }
}

function counts_() {
  const cache = CacheService.getScriptCache();
  const hit = cache.get('counts');
  if (hit) return JSON.parse(hit);
  const out = {};
  const rows = sheet_(VOTES, ['Время', 'Хроника', 'Установка', 'Версия L2Hub']).getDataRange().getValues();
  for (let i = 1; i < rows.length; i++) {
    const chronicle = plain_(rows[i][1]);
    out[chronicle] = (out[chronicle] || 0) + 1;
  }
  cache.put('counts', JSON.stringify(out), 60);
  return out;
}

function limit_(kind, install) {
  const cache = CacheService.getScriptCache();
  const key = `${kind}:${install}`;
  const n = Number(cache.get(key) || 0);
  if (n >= LIMITS[kind]) return false;
  cache.put(key, String(n + 1), 3600);
  return true;
}

function sheet_(name, head) {
  const book = SpreadsheetApp.getActiveSpreadsheet();
  let sh = book.getSheetByName(name);
  if (!sh) {
    sh = book.insertSheet(name);
    sh.appendRow(head);
    sh.setFrozenRows(1);
  } else if (sh.getLastColumn() < head.length) {
    // Новая колонка у старого листа (так появился «Скриншот»): дописать заголовок, старые строки не трогать.
    sh.getRange(1, 1, 1, head.length).setValues([head]);
  }
  return sh;
}

function folder_() {
  const it = DriveApp.getFoldersByName(REPORTS);
  return it.hasNext() ? it.next() : DriveApp.createFolder(REPORTS);
}

// Текст в ячейку: обрезка и апостроф перед любым непустым значением — таблица хранит его строкой, сам апостроф в ячейке
// не виден. Без него она разбирает ввод: «=…» — формула, «1.3.6» — дата (в листе оказывалось «1.3.2006»), номер
// установки из одних цифр — число. До 1.3.8 апостроф ставился только перед =, +, -, @.
function cell_(value, max) {
  const s = String(value == null ? '' : value).slice(0, max);
  return s ? "'" + s : s;
}

// Значение из ячейки для сравнения с номером установки или id хроники: строкой и без апострофа, если таблица его вернула.
function plain_(value) {
  return String(value == null ? '' : value).replace(/^'/, '');
}

function telegram_(text) {
  const props = PropertiesService.getScriptProperties();
  const token = props.getProperty('TG_TOKEN');
  const chat = props.getProperty('TG_CHAT');
  if (!token || !chat) return;
  try {
    UrlFetchApp.fetch(`https://api.telegram.org/bot${token}/sendMessage`, {
      method: 'post', payload: { chat_id: chat, text: text.slice(0, 4000) }, muteHttpExceptions: true,
    });
  } catch (err) {
    // письмо уже ушло — Telegram не обязателен
  }
}

function json_(o) {
  return ContentService.createTextOutput(JSON.stringify(o)).setMimeType(ContentService.MimeType.JSON);
}
