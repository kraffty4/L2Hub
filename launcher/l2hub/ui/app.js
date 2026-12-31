// L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
// SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0
'use strict';

// ---------- Мост к Python ----------
// В окне лаунчера — window.pywebview.api; с ?dev — тот же Api через l2hub.devserver.
const DEV = new URLSearchParams(location.search).has('dev');
const apiReady = DEV ? Promise.resolve() : new Promise((resolve) => {
  if (window.pywebview && window.pywebview.api) return resolve();
  window.addEventListener('pywebviewready', () => resolve(), { once: true });
});
const api = new Proxy({}, {
  get: (_, name) => async (...args) => {
    await apiReady;
    if (DEV) {
      const r = await fetch('/api/' + name, { method: 'POST', headers: { 'Content-Type': 'application/json' }, body: JSON.stringify(args) });
      const j = await r.json();
      if ('error' in j && !('result' in j)) throw new Error(j.error);
      return j.result;
    }
    return window.pywebview.api[name](...args);
  },
});

// ---------- Общее ----------
const $ = (id) => document.getElementById(id);
const esc = (s) => String(s ?? '').replace(/[&<>"']/g, (c) => ({ '&': '&amp;', '<': '&lt;', '>': '&gt;', '"': '&quot;', "'": '&#39;' })[c]);
let toastTimer;
function toast(text, err = false) {
  const t = $('toast');
  t.textContent = text;
  t.classList.toggle('err', err);
  t.classList.add('on');
  clearTimeout(toastTimer);
  // Ошибку — столько, сколько её читать (около 15 знаков в секунду): отказ запуска из-за чужой базы на порту 3306 — абзац, за 6 с не прочесть.
  toastTimer = setTimeout(() => t.classList.remove('on'), err ? Math.min(45000, Math.max(6000, text.length * 70)) : 3800);
}
function store(key, value) { try { localStorage.setItem('l2hub.' + key, value); } catch (e) { /* без хранилища тоже работаем */ } }
function load(key) { try { return localStorage.getItem('l2hub.' + key); } catch (e) { return null; } }
function fmtUptime(s) { if (s == null) return ''; const m = Math.floor(s / 60); return m < 60 ? `${m} мин` : `${Math.floor(m / 60)} ч ${m % 60} мин`; }
const onlineParts = (w) => `живых ${w.live}, пешек ${w.hunters}, фантомов ${w.phantoms}`; // L2HubOnline.json, health.py

const ICON = {
  play: '<svg viewBox="0 0 24 24" fill="currentColor"><path d="M7 4.5v15l12.5-7.5z"/></svg>',
  stop: '<svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2"><rect x="6" y="6" width="12" height="12" rx="1.5"/></svg>',
  get: '<svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2"><path d="M12 4v11M7 10l5 5 5-5M5 20h14"/></svg>',
  server: '<svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2"><rect x="3" y="4" width="18" height="7" rx="1.5"/><rect x="3" y="13" width="18" height="7" rx="1.5"/></svg>',
  find: '<svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2"><circle cx="11" cy="11" r="6"/><path d="M20 20l-4.5-4.5"/></svg>',
};

// ---------- Состояние интерфейса ----------
let catalog = [];
let selected = load('selected') || 'ct26_highfive';
let filter = 'all';
let query = '';
const collapsed = new Set(['Goddess of Destruction', 'После GoD', 'Classic', 'Essence']);
const profiles = {};
let last = { components: null, job: null, running: null };
// Итог операции показываем один раз: после перезагрузки страницы (смена языка) ядро отдаёт ту же законченную задачу.
let lastJobKey = '';
try { lastJobKey = sessionStorage.getItem('l2hub.job') || ''; } catch (e) { /* без хранилища тоже работаем */ }
// Настройки самого L2Hub (data/launcher.json, l2hub.appsettings) — крестик и трей, список хроник.
let appSet = { closeRunning: 'ask', closeIdle: 'exit', notifyCrash: true, rememberWindow: true, showUnplanned: true, checkUpdates: true, language: 'auto' };
// Без «вне плана» в списке только семь хроник плана 1.0 ("plan": true в chronicles.json) и запущенная, если она не из плана.
const visibleChron = (c) => appSet.showUnplanned || c.plan || c.id === last.running;
// Раздел L2Hub (Хроники, Мой мир, Друзья, L2Hub) и вкладка страницы хроники — переживают перезапуск окна.
let section = load('section') || 'chron';
let ctab = load('ctab') || 'over';
// Что запускает главная кнопка: последний выбор в меню — «Только сервер» или «Играть с клиентом» (просьба
// сопровождающего Эпилога 2026-11-05: не раскрывать меню каждый раз). Тоже переживает перезапуск окна.
let playMode = load('playMode') === 'server' ? 'server' : 'play';
let lastRun = null; // state() запущенной хроники, когда выбрана другая: панель сеанса и «Мой мир»
let tick = 0;
// «Мой мир» — раздел: чей мир смотреть, решает world.js (window.worldId), состояние берёт отсюда.
window.compsOf = (id) => (id === selected ? last.components : id === last.running && lastRun ? lastRun.components : null);

const byId = (id) => catalog.find((c) => c.id === id);
const stOf = (c) => (c.installed ? 'ready' : c.server);
const busy = () => last.job && !last.job.done;

// ---------- Список хроник ----------
// Подпись в списке: у C4 полное имя хроники игроку незнакомо — после него короткое (просьба автора 2026-10-20).
// Имя в chronicles.json не трогаем: по нему подписи в других местах и имя хроники у мозгов фейков.
const LIST_SUFFIX = { c4: 'C4' };
const listName = (c) => (c.variant ? `${c.name} · ${c.variant}` : LIST_SUFFIX[c.id] ? `${c.name} (${LIST_SUFFIX[c.id]})` : c.name);
// В окнах подтверждения вариант хроники назван полностью: «High Five» и «High Five · своя сборка» — разные миры.
const nameOf = (id) => (byId(id) ? listName(byId(id)) : id);
function renderList() {
  const box = $('chronList');
  box.innerHTML = '';
  const full = appSet.showUnplanned;
  const q = full ? query.trim().toLowerCase() : '';
  const f = full ? filter : 'all';
  const shown = catalog.filter(visibleChron);
  const hidden = catalog.length - shown.length;
  document.querySelector('.sidebar').classList.toggle('unplanned', full);
  $('unplannedCount').textContent = `${catalog.filter((c) => !c.plan).length} хроник: Prelude, C1–C3, C5, Kamael, Hellbound, Freya, ветка GoD…`;
  $('hiddenNote').innerHTML = hidden ? `${hidden} хроник вне плана скрыто · <a id="showHidden">показать</a>` : '';
  if (hidden) $('showHidden').onclick = (e) => { e.stopPropagation(); openListPop(); };
  const eras = [...new Set(shown.map((c) => c.era))];
  for (const era of eras) {
    const all = shown.filter((c) => c.era === era);
    const items = all.filter((c) => (f === 'all' || stOf(c) === f || (f === 'mobius' && ['own', 'l2solo'].includes(c.server) && !c.installed)) && (!q || `${c.name} ${c.short}`.toLowerCase().includes(q)));
    if (!items.length) continue;
    const ready = all.filter((c) => c.installed).length;
    const isCol = full && collapsed.has(era) && !q && f === 'all';
    const h = document.createElement('button');
    h.className = 'era' + (isCol ? ' collapsed' : '');
    h.innerHTML = `<svg class="chev" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2.5"><path d="M6 9l6 6 6-6"/></svg>${esc(era)}<span class="cnt">${ready ? ready + ' из ' : ''}${all.length}</span>`;
    h.onclick = () => { collapsed.has(era) ? collapsed.delete(era) : collapsed.add(era); renderList(); };
    box.appendChild(h);
    if (isCol) continue;
    for (const c of items) {
      const b = document.createElement('button');
      b.className = `chron st-${stOf(c)}` + (c.id === selected ? ' sel' : '');
      b.title = listName(c); // в узком окне на вкладке настроек от строки остаётся миниатюра
      const thumb = c.cover ? `<span class="thumb" style="background-image:url(assets/cover_${c.cover}.jpg)"></span>` : `<span class="thumb">${esc(c.short)}</span>`;
      const runningHere = last.running === c.id;
      const metaText = c.installed ? (runningHere ? 'работает' : 'готова') : c.server === 'own' ? 'своя сборка' : c.server === 'mobius' ? 'есть сервер Mobius' : c.server === 'l2solo' ? 'есть сервер L2Solo' : 'сервера пока нет';
      b.innerHTML = `${thumb}<span class="t"><span class="n" title="${esc(listName(c))}">${esc(listName(c))}</span><span class="m">${metaText}</span></span><i class="sdot ${runningHere ? 'run' : stOf(c)}"></i>`;
      b.onclick = () => select(c.id);
      box.appendChild(b);
    }
  }
  if (!box.children.length) box.innerHTML = '<div class="empty">Ничего не нашлось.</div>';
}

async function select(id) {
  if (id !== selected && Object.keys(edits).length) {
    const n = Object.keys(edits).length;
    const ok = await askModal({ title: 'Несохранённые правки', ok: 'Отменить правки',
      body: `<p>В настройках ${esc(nameOf(selected))} несохранённых правок: ${n}. Отменить их и перейти к другой хронике?</p>` });
    if (!ok) return;
    edits = {};
  }
  // Страница настроек ещё от прежнего мира, а писать стала бы уже в новый: закрыта, пока не нарисуется своя (settingsDrawn).
  if (id !== selected) $('viewSettings').inert = true;
  selected = id;
  store('selected', id);
  closeMenu();
  const c = byId(id);
  if (c && c.installed && !profiles[id]) profiles[id] = await api.profile(id);
  renderList();
  renderMain();
  await poll();
  showCtab(ctab);
}

// ---------- Главный экран ----------
function renderMain() {
  const c = byId(selected);
  if (!c) return;
  const p = profiles[c.id];
  const ban = $('banner');
  ban.style.backgroundImage = c.cover ? `url(assets/cover_${c.cover}.jpg)` : 'none';
  ban.style.filter = c.installed ? 'none' : 'saturate(.55) brightness(.75)';
  ban.querySelector('.ph')?.remove();
  if (!c.cover) {
    const ph = document.createElement('div');
    ph.className = 'ph';
    ph.innerHTML = `<b>${esc(c.name)}</b><span>Обложка появится при наполнении хроники</span>`;
    ban.prepend(ph);
  }
  $('eraLabel').textContent = c.era;
  $('title').textContent = c.name;
  $('title').classList.toggle('long', c.name.length > 14);  // «Scions of Destiny» не режется кнопками справа
  const chips = [];
  if (p) {
    chips.push(p.build.replace('L2J_Mobius_', 'Mobius ').replaceAll('_', ' '));
    if (p.client.protocol) chips.push(`Протокол ${p.client.protocol}`);
    if (p.progression) chips.push(`Рейты ${p.progression}`); // L2Solo: пресет x1 / x10 / x50
    const geo = last.components?.game?.geo_regions;
    if (geo) chips.push(`Геодата ${geo} регионов`);
    $('subline').innerHTML = `Сервер <b>${esc(p.build)}</b> · клиент ` + (p.client.path ? `<b>${esc(p.client.path)}</b>`
      : '<b>не указан</b> <button class="linkbtn" id="pickClient">указать папку</button>');
    $('pickClient')?.addEventListener('click', () => pickClient(c.id));
  } else if (c.server === 'own') {
    $('subline').innerHTML = 'Публичного сервера нет — <b>своя сборка</b>: «Подключить» сделает копию твоей и запустит её без её лаунчера (например, La2offline)';
  } else if (c.server === 'mobius') {
    $('subline').innerHTML = `Сборка <b>${esc(c.build)}</b> есть в L2J Mobius — «Установить» скачает и соберёт её с модами L2Hub`;
  } else if (c.server === 'l2solo') {
    $('subline').innerHTML = 'Сервер — <b>L2Solo</b> (Node.js, 1700 ботов с LLM): «Установить» скачает и поставит его, клиент — их';
  } else {
    $('subline').innerHTML = 'Публичного сервера нет — можно <b>подключить свою сборку</b>: «Подключить» сделает её копию и запустит без её лаунчера';
  }
  $('chips').innerHTML = chips.map((t) => `<span class="chip">${esc(t)}</span>`).join('');
  renderPlay();
  renderHealth();
}

// «Пульт и карта» на главной: мир хроники в «Мой мир» — пульт L2Solo у C4, охотники и разум у хроник с фантомами.
function openPanel(screen) {
  const first = window.worldEntry?.(selected);
  if (!first) return toast('У этой хроники пока нет пульта.');
  window.openWorldFor(selected, screen || first);
  showSection('world');
}
$('panelBtn').onclick = () => openPanel();

function renderPlay() {
  const c = byId(selected);
  if (!c) return;
  $('panelBtn').hidden = !(c?.installed && window.worldEntry?.(c.id));
  // Хроники нет, а база работает — пункт меню гасит базу (Api.stop_db). Текст меняем только при смене: его переводит i18n.js.
  const dbOnly = String(!last.running && !!last.dbAlone);
  if ($('menuStopText').dataset.db !== dbOnly) {
    $('menuStopText').dataset.db = dbOnly;
    $('menuStopText').textContent = dbOnly === 'true' ? 'Остановить базу' : 'Остановить сервер';
    $('menuStopHint').textContent = dbOnly === 'true' ? 'сервер не запущен' : 'мир сохранится';
  }
  $('menu').querySelector('[data-act="db"]').hidden = !!last.components?.db?.foreign; // порт у чужой базы: свою не поднять
  $('menu').querySelector('[data-act="server"]').hidden = playMode === 'server';
  $('menu').querySelector('[data-act="play"]').hidden = playMode !== 'server';
  const split = $('split');
  split.className = 'split' + (busy() ? ' busy' : '');
  if (!c.installed) {
    split.classList.add('ghost');
    $('play').innerHTML = ICON.get + (['mobius', 'l2solo'].includes(c.server) ? 'Установить' : 'Подключить');
  } else if (last.running === c.id && last.components?.client?.state === 'on') {
    split.classList.add('ingame');
    $('play').innerHTML = ICON.play + 'В игре';
  } else if (last.running === c.id) {
    $('play').innerHTML = ICON.play + 'Запустить клиент';
  } else if (playMode === 'server') {
    $('play').innerHTML = ICON.server + 'Только сервер';
  } else {
    $('play').innerHTML = ICON.play + 'Играть';
  }
}

const LABEL = { off: 'выключен', starting: 'запускается…', on: 'работает', bad: 'порт занят', other: 'порт у другой хроники', nokey: 'нет ключа API' };
// Где слушает часть: адреса из сокетов процесса (state → listen), пока не запущена — порт.
function listenAt(c) {
  const addrs = [...new Set((c.listen || []).map(a => (a === '0.0.0.0' || a === '::' ? 'все сети' : a)))];
  if (!addrs.length) return `порт ${c.port}`;
  return addrs.map(a => (a === 'все сети' ? `все сети · ${c.port}` : `${a}:${c.port}`)).join(', ');
}

function tile(name, s, lines) {
  return `<div class="tile"><div class="top"><span class="dot ${s === 'off' ? '' : s}"></span>${name}</div><div class="st">${LABEL[s] || s}</div>${lines.filter(Boolean).map((l) => `<div class="det" title="${esc(l)}">${esc(l)}</div>`).join('')}</div>`;
}

function renderHealth() {
  const c = byId(selected);
  if (!c) return renderDock();
  const job = last.job && last.job.chronicle === selected ? last.job : null;
  $('bar').style.width = job && !job.done ? Math.round(job.progress * 100) + '%' : '0';
  $('dbNote').hidden = true;
  $('gameNote').hidden = true;
  if (!c.installed || !last.components) {
    // Идёт установка (мастер) — шаг задачи вместо «не установлена»; упала — её ошибка до следующей попытки (Api.install_failure).
    const going = job && !job.done;
    const fail = !going && !c.installed ? last.installFail : null;
    $('hDot').className = going ? 'dot starting' : fail ? 'dot bad' : 'dot';
    $('hSum').textContent = going ? job.step : fail ? 'Установка не удалась' : c.server === 'none' ? 'Сервера для этой хроники пока нет' : 'Хроника не установлена';
    $('hSub').textContent = going ? `· установка, сделано ${Math.round(job.progress * 100)} %` : fail ? `· ${fail.at.slice(11)}, подробности ниже` : '';
    $('tiles').innerHTML = ['База данных', 'Логин-сервер', 'Гейм-сервер', 'Клиент'].map((n) => tile(n, 'off', ['—'])).join('');
    renderDock();
    return;
  }
  const k = last.components;
  const db = k.db, lg = k.login, gm = k.game, cl = k.client;
  // Порт у другой запущенной хроники (порты общие) — для этой хроники сервер просто выключен.
  const core = [db.state, lg.state, gm.state].map((s) => (s === 'other' ? 'off' : s));
  let sum, dot;
  const other = last.running && last.running !== selected; // база общая, порты логина и гейма держит другая хроника
  if (job && !job.done) { sum = job.step; dot = 'starting'; }
  else if (gm.crash) { sum = 'Гейм-сервер неожиданно остановился'; dot = 'bad'; }
  else if (other && [lg.state, gm.state].every((s) => s === 'other' || s === 'off')) { sum = 'Сервер выключен'; dot = ''; }
  else if (core.every((s) => s === 'on')) { sum = 'Всё работает'; dot = 'on'; }
  else if (db.foreign) { sum = 'Порт базы занят чужой базой'; dot = 'bad'; } // health.state: чья — под плитками
  else if (core.some((s) => s === 'bad')) { sum = 'Есть проблема — открой «Проверить всё»'; dot = 'bad'; }
  else if (core.some((s) => s === 'starting')) { sum = 'Запуск…'; dot = 'starting'; }
  else if (core.every((s) => s === 'off')) { sum = 'Сервер выключен'; dot = ''; }
  else if (db.state === 'on' && core[1] === 'off' && core[2] === 'off') { sum = 'Работает только база'; dot = 'starting'; }
  else { sum = 'Работает частично'; dot = 'starting'; }
  $('hDot').className = 'dot ' + dot;
  $('hSum').textContent = sum;
  const sub = [];
  if (gm.state === 'on') sub.push(gm.world ? `онлайн ${gm.world.total}: ${onlineParts(gm.world)}` : gm.online != null ? `онлайн ${gm.online}` : '', gm.registered ? `на логине как ${gm.registered}` : '',
    gm.bots != null ? `ботов ${gm.bots}` : '', gm.rates ? `рейты ${gm.rates}` : '');
  if (gm.state === 'on' && cl.state !== 'on') sub.push('клиент не запущен');
  if (other && !(job && !job.done)) sub.push(`сейчас работает ${byId(last.running)?.name || last.running}`);
  if (sum === 'Работает только база') sub.push('погасить — «Стоп» внизу');
  if (sum === 'Порт базы занят чужой базой') sub.push('сервер не запустится, пока она работает');
  $('hSub').textContent = sub.filter(Boolean).length ? '· ' + sub.filter(Boolean).join(' · ') : '';
  $('tiles').innerHTML = [
    tile('База данных', db.state, [db.foreign ? `порт ${db.port}` : db.where || `${db.engine || 'MariaDB'} · 127.0.0.1:${db.port}`]), // where — у L2Solo: SQLite внутри сервера
    tile('Логин-сервер', lg.state, [listenAt(lg), lg.pid ? `PID ${lg.pid} · ${fmtUptime(lg.uptime_s)}` : '']),
    tile('Гейм-сервер', gm.state, [listenAt(gm) + (gm.geo_regions ? ` · мир ${gm.geo_regions} регионов` : ''), gm.pid ? `${gm.heapState ? `после сборки ${gm.heapState.afterGcMb} из ${gm.heapState.maxMb} МБ` : `куча ${gm.heap || '—'}`} · ${fmtUptime(gm.uptime_s)}` : '']),
    tile('Клиент', cl.state, [`протокол ${cl.protocol ?? '—'}`, cl.pid ? `PID ${cl.pid} · ${fmtUptime(cl.uptime_s)}` : '']),
    k.brain ? tile('Мозги фейков', k.brain.state === 'on' && !k.brain.key ? 'nokey' : k.brain.state, [
      k.brain.state === 'on' ? `${k.brain.model} · характеров ${k.brain.personas ?? 0}` : `127.0.0.1:${k.brain.port}`,
      k.brain.state !== 'on' ? '' : !k.brain.key ? 'фейки отвечают заготовками' : `ответов ${k.brain.replies ?? 0}` + (k.brain.lastError ? ' · была ошибка' : ''),
    ]) : '',
  ].join('');
  if (gm.crash) {
    $('gameNote').hidden = false;
    $('gameNote').textContent = [`Обнаружено ${gm.crash.at}`, gm.crash.reason || 'Причина сбоя неизвестна', 'Подробнее в «Проверить всё»'].join(' · ');
  }
  $('dbNote').hidden = !db.foreign;
  $('dbNote').innerHTML = db.foreign ? `<b>Порт базы ${db.port}</b> · <span>${esc(db.foreign)}</span>` : '';
  renderDock();
}

// Панель сеанса: одна хроника на всех (порты общие), поэтому и состояние одно — видно из любого раздела.
let restartToldFor = null;
function renderDock() {
  const job = last.job && !last.job.done ? last.job : null;
  const run = last.running;
  const dbOnly = !run && !job && last.dbAlone; // «Только база» или упавшая установка: хроники нет, а база работает
  const comps = run ? window.compsOf(run) : null;
  const gm = comps?.game || {};
  const name = (id) => byId(id)?.name || id;
  $('dockRun').classList.toggle('idle', !run && !job && !dbOnly);
  $('dockDot').className = 'dot ' + (job || dbOnly ? 'starting' : run ? (gm.state === 'on' ? 'on' : 'starting') : '');
  $('dockName').textContent = job ? name(job.chronicle) || 'L2Hub' : run ? name(run) : dbOnly ? 'Работает только база' : 'Ничего не запущено';
  const meta = [];
  if (!job && run) {
    meta.push(gm.state === 'on' ? 'работает' : gm.state === 'starting' ? 'гейм запускается' : 'без гейма');
    if (gm.uptime_s) meta.push(fmtUptime(gm.uptime_s));
    if (gm.world) meta.push(`онлайн ${gm.world.total}`);
    else if (gm.online != null) meta.push(`в игре ${gm.online}`);
    if (gm.heapState?.level === 'now') meta.push('пора перезапустить');
  }
  // Напоминание о перезапуске (machine.heap_state, docs/PHANTOMS.md, раздел 4.132): один раз за запуск сервера, дальше — панель сеанса и «Обзор».
  if (!job && run && gm.heapState?.level === 'now' && restartToldFor !== gm.pid) {
    restartToldFor = gm.pid;
    toast(gm.heapState.text, true);
  }
  if (dbOnly) meta.push(`${last.dbAlone.engine} · порт ${last.dbAlone.port}`);
  $('dockMeta').textContent = meta.length ? '· ' + meta.join(' · ') : '';
  if (job) $('footLog').textContent = job.step;
  else if (dbOnly) $('footLog').textContent = 'База работает без сервера — «Стоп» на панели сеанса её погасит.';
  else if (run) {
    const pr = profiles[run];
    // Общая цифра слева, а тут честно, из кого она: решение автора 2026-10-31. Порты — после неё, их и обрежет, если узко.
    $('footLog').textContent = [gm.world && onlineParts(gm.world), pr && `логин ${pr.ports.login} · гейм ${pr.ports.game}`].filter(Boolean).join(' · ');
  } else if (last.components?.db?.foreign) $('footLog').textContent = 'Порт базы занят чужой базой: останови её, иначе сервер не запустится.';
  else $('footLog').textContent = 'Выбери хронику и жми «Играть».';
  $('dockBar').style.width = job ? Math.round(job.progress * 100) + '%' : '0';
  $('railPip').classList.toggle('on', !!run);
  $('dockClient').hidden = !run || !!job || comps?.client?.state === 'on';
  $('dockLog').hidden = !run;
  $('dockStop').hidden = !(run || dbOnly) || !!job;
}
$('dockClient').onclick = () => last.running && launchClient(last.running);
$('dockLog').onclick = async () => {
  showSection('chron');
  if (last.running && last.running !== selected) await select(last.running);
  showCtab('log');
};
// Остановить запущенное: хронику целиком, а если хроники нет, но работает база, — базу.
const stopAny = () => (last.running ? call(api.stop(last.running)) : last.dbAlone ? call(api.stop_db(selected)) : toast('Сервер не запущен.'));
$('dockStop').onclick = stopAny;

async function poll() {
  const wasStarting = geoPage.starting();
  try {
    last = await api.state(selected);
    // Запущена другая хроника — её состояние для панели сеанса и «Мой мир»: раз в 3 с хватит.
    if (last.running && last.running !== selected) { if (!lastRun || lastRun.id !== last.running || tick % 3 === 0) lastRun = { id: last.running, ...(await api.state(last.running)) }; }
    else lastRun = null;
    tick++;
  } catch (e) {
    $('footLog').textContent = 'Ядро не отвечает: ' + e.message;
    return;
  }
  const job = last.job;
  if (job && job.done) {
    const key = `${job.id}|${job.chronicle}|${job.action}|${job.step}|${job.error}`;
    if (key !== lastJobKey) {
      lastJobKey = key;
      try { sessionStorage.setItem('l2hub.job', key); } catch (e) { /* без хранилища тоже работаем */ }
      if (job.error) toast(job.cancelled ? job.error : `Не получилось: ${job.error}`, !job.cancelled);
      else if (job.action === 'start') toast(`${byId(job.chronicle)?.name}: запущено.${job.warning ? ` ${job.warning}` : ''}`, !!job.warning);
      else if (job.action === 'stop') toast(`${byId(job.chronicle)?.name}: остановлено, мир сохранён.`);
      else if (job.action === 'stopdb') toast('База остановлена.');
      else if (job.action === 'restart') toast('Гейм-сервер перезапущен.');
      else if (job.action === 'backup') toast(`${byId(job.chronicle)?.name}: бэкап базы готов.`);
      else if (job.action === 'restore') toast(job.warning ? `${byId(job.chronicle)?.name}: база откатана. ${job.warning}` : `${byId(job.chronicle)?.name}: база откатана, прежняя сохранена бэкапом «перед откатом».`);
      else if (job.action === 'wipeworld') toast(`${byId(job.chronicle)?.name}: мир начнётся с нуля. Старый — в бэкапе «перед вайпом», откат — в «Бэкапах».`);
      else if (job.action === 'wipeundo') toast(`${byId(job.chronicle)?.name}: вайп откатан, новый мир — в бэкапе «перед откатом».`);
      else if (job.action === 'trash') toast(`${byId(job.chronicle)?.name}: убрано в Корзину.`);
      else if (job.action === 'reinstalldb') toast(`${byId(job.chronicle)?.name}: база поставлена заново. Прежняя — в бэкапе «перед переустановкой базы».`);
      else if (job.action === 'remove') toast(`${byId(job.chronicle)?.name}: хроника удалена, всё в Корзине. Поставить заново — «Установить».`);
      else if (job.action === 'pack') toast(`${byId(job.chronicle)?.name}: клиент для друзей собран — «Друзья» → «Открыть папку».`);
      else if (job.action === 'build') toast(`${byId(job.chronicle)?.name}: сервер собран с модулем фантомов.`);
      else if (job.action === 'install') toast(`${byId(job.chronicle)?.name}: сервер установлен. Осталось указать папку клиента.`);
      else if (job.action === 'geodata') toast(job.warning || geoPage.done(job), !!job.warning);
      else if (job.action === 'l2solo_update') toast(`${byId(job.chronicle)?.name}: L2Solo обновлён. Новый код заработает со следующего запуска сервера, базу L2Solo перенесёт сам.`);
      else if (job.action === 'update') { toast('Установщик запущен — L2Hub закрывается, откроется уже новым.'); if (!DEV) setTimeout(() => api.close(), 1500); }
      else if (job.action === 'maps') { toast('Подложка карты готова.'); window.worldMapReload?.(); }
      else if (job.action === 'client' && !job.clientImport) toast(`${byId(job.chronicle)?.name}: язык клиента переключён — со следующего запуска клиента.`);
      if (job.clientImport) showClientImport(job.clientImport, job.error);
      // После ошибки подготовки ini русская папка уже может быть на месте, а профиль ещё прежний.
      if (job.action === 'client') refreshClient(job.chronicle);
      if (job.action === 'install' && !job.error) afterInstall(job.chronicle);
      if (job.action === 'install' && job.error && job.chronicle === selected && ctab === 'over') renderOverviewCards(); // ошибка — карточкой с логом
      if (['backup', 'restore', 'start', 'wipeworld', 'wipeundo', 'trash', 'reinstalldb'].includes(job.action) && ctab === 'backups') renderBackups();
      if (job.action === 'remove' && !job.error) afterRemove(job.chronicle);
      if (job.action === 'pack' && section === 'friends') renderFriends();
      if (job.action === 'geodata' && job.chronicle === selected && ctab === 'over') renderOverviewCards();
    }
  }
  renderList();
  renderPlay();
  renderHealth();
  if (byId(selected)?.installed) renderMain();
  if (ctab === 'over' && (tick % 15 === 1 || wasStarting !== geoPage.starting())) renderOverviewCards();
  if (ctab === 'geo') geoPage.tick();
  if (window.worldTick) window.worldTick(); // «Мой мир»: шапка, свежесть, смена хроники и сервера
}

// ---------- Действия ----------
async function call(promise) {
  const r = await promise;
  if (r && r.ok === false) toast(r.error, true);
  await poll();
  return r;
}

$('play').onclick = () => {
  const c = byId(selected);
  if (busy() || !c) return;
  if (!c.installed) {
    return installFlow(c);
  }
  if (last.running === c.id) {
    if (!profiles[c.id]?.client?.path) return pickClient(c.id);
    if (last.components?.client?.state === 'on') return toast('Клиент уже запущен.');
    return launchClient(c.id);
  }
  return playMode === 'server' ? startServer(c) : startPlay(c);
};
function startPlay(c) {
  if (!profiles[c.id]?.client?.path) return pickClient(c.id);
  return withClientCheck(c.id, () => {
    warnMachine(c.id);
    return call(api.play(c.id, true));
  });
}
function startServer(c) {
  warnMachine(c.id);
  return call(api.play(c.id, false));
}
// Перед стартом: хватит ли машины и места (machine.py, docs/PHANTOMS.md, раздел 4.132). Только совет, запуск идёт своим чередом.
function warnMachine(id) {
  api.machine_check(id).then((r) => { if (r?.warnings?.length) toast(r.warnings.join(' '), true); }).catch(() => {});
}
// Мастер установки (Api.install_plan / install): сервер Mobius — рантаймы, исходники на коммите, сборка, база; own —
// «Подключить свою сборку»: копия сборки-комбайна по описанию вида из bundles.json, для любой хроники.
async function installFlow(c, wantOwn = false) {
  const plan = await api.install_plan(c.id, wantOwn);
  if (!plan.ok) return toast(plan.error, true);
  const gb = (n) => `${(n / 2 ** 30).toFixed(1).replace('.', ',')} ГБ`;
  const own = plan.folder === 'bundle';
  const intro = own ? (c.installed ? `<p class="note">${esc(c.name)} уже стоит — своя сборка встанет рядом вторым сервером, отдельной строкой в списке.</p>` : '') + `<p>Своя сборка сервера ${esc(c.name)} — укажи её папку: L2Hub сделает копию и запустит её сам, без лаунчера сборки. Сейчас узнаёт:</p>
      <ul class="plan-steps">${plan.kinds.map((k) => `<li>${esc(k)}</li>`).join('')}</ul>
      <div class="row2"><input id="instFolder" class="field" style="flex:1" placeholder="папка сборки, например D:\\Games\\Server"><button class="sbtn" id="instPick">Выбрать…</button></div>
      <p class="note">Другие семейства L2J (свои jar на нашей Java и MariaDB) — следующими шагами. Дальше по шагам:</p>`
    // Каждый вариант — целой фразой: кусок с краевым тире или точкой после подстановки переводчик окна не сопоставит.
    : c.server === 'l2solo' ? `<p>Поставим сервер <b>${esc(plan.build)}</b> с оверлеем L2Hub поверх их кода (русский у ботов, учёт расхода LLM). По шагам:</p>`
      : plan.mods ? `<p>Поставим сервер <b>${esc(plan.build)}</b> с модами L2Hub. По шагам:</p>`
        : `<p>Поставим сервер <b>${esc(plan.build)}</b> — как есть в L2J Mobius, без модов L2Hub (они пока только у хроник плана 1.0). По шагам:</p>`;
  // C4 (L2Solo): их клиент протокола 656 и client mod не раздаём — ссылки на их раздачу, качаешь сам.
  // Пункты — отдельными узлами: в названиях запятые, шаблон с ними переводчик окна (i18n.js) делит не там.
  const cl = plan.client ? `<p class="note">Клиент и мод — их, мы их не раздаём: качаешь сам с их Google Drive.</p>
      <ul class="plan-steps"><li>${esc(plan.client.client.title)} — ${esc(plan.client.client.file)}, ${gb(plan.client.client.size)}</li><li>${esc(plan.client.mod.title)} — ${esc(plan.client.mod.file)}, ${mb(plan.client.mod.size)}</li></ul>
      ${L2SOLO_CLIENT_BTNS}<p class="note">${L2SOLO_MOD_HOWTO} Скачать можно и пока ставится сервер.</p>` : '';
  const body = intro + `<ul class="plan-steps">${plan.steps.map((s) => `<li>${esc(s)}</li>`).join('')}</ul>${cl}
    <p class="note">${plan.download ? `Скачать — около ${mb(plan.download)}; всё ляжет в ${esc(plan.home)} (свободно ${gb(plan.free)}).` : `Всё ляжет в ${esc(plan.home)} (свободно ${gb(plan.free)}).`} <span>${plan.client ? 'Папку клиента укажешь после установки.' : 'Клиент игры — твой: папку укажешь после установки.'}</span></p>`
    + (plan.homeBad ? `<p class="note bad-text">${esc(plan.homeBad)}</p>` : '')
    // Проверки мастера (docs/RELEASE.md): память — серверу Mobius 4–6 ГБ и клиенту 2–4; место — сервер с базой 3–6 ГБ.
    // L2Solo (C4) — код, npm и геодата около 1,3 ГБ, их клиент распакованный — 4,8 ГБ; память ему Mobius-овая не нужна.
    + (!plan.client && plan.ramGB && plan.ramGB < 14 ? `<p class="note bad-text">Памяти ${plan.ramGB} ГБ: серверу нужно 4–6 ГБ и клиенту ещё 2–4 — меньше 16 ГБ будет тесно, на время игры закрой лишнее.</p>` : '')
    + (plan.client && plan.free && plan.free < 7 * 2 ** 30 ? `<p class="note bad-text">Свободно меньше 7 ГБ: L2Solo с геодатой займёт около 1,3 ГБ, их клиент — ещё 4,8 ГБ, если ляжет на этот же диск.</p>` : '')
    + (!plan.client && plan.free && plan.free < 10 * 2 ** 30 ? `<p class="note bad-text">Свободно меньше 10 ГБ: сервер с базой и бэкапами займёт 3–6 ГБ, геодата — ещё до 2 ГБ.</p>` : '');
  const asked = askModal({ title: own ? `Подключить ${esc(c.name)}` : `Установить ${esc(c.name)}`, body, ok: own ? 'Подключить' : 'Установить' });
  if (own) $('instPick').onclick = async () => { const r = await api.pick_folder(); if (r.ok) $('instFolder').value = r.path; else if (!r.cancelled) toast(r.error, true); };
  l2soloClientButtons($('uiModalBox'));
  if (!(await asked)) return;
  call(own ? api.install(c.id, $('instFolder').value.trim()) : api.install(c.id));
}
async function afterInstall(id) {
  catalog = await api.catalog();
  profiles[id] = await api.profile(id);
  if (selected === id) { renderList(); renderMain(); }
}
// Клиент C4 для L2Solo — только их (протокол 656) с их client mod; раздача — их Google Drive (Api.l2solo_client_open).
// Архив мода повторяет клиент: system и systextures — поверх, оригиналы заменяемых файлов мод не бережёт.
const L2SOLO_CLIENT_BTNS = '<div class="row2"><button class="sbtn" data-l2s="client">Клиент C4 от L2Solo</button><button class="sbtn" data-l2s="mod">Client mod</button></div>';
const L2SOLO_MOD_HOWTO = 'Клиент распакуй куда удобно, архив мода — в корень клиента с заменой файлов (в нём папки system и systextures).';
const l2soloClientButtons = (box) => box.querySelectorAll('[data-l2s]').forEach((b) => (b.onclick = () => call(api.l2solo_client_open(b.dataset.l2s))));
async function refreshClient(id) {
  profiles[id] = await api.profile(id);
  if (selected !== id) return;
  renderMain();
  if (schemaFor === id) renderNet();
}

async function switchClientSystem(id, lang) {
  const r = await api.set_client_language(id, lang);
  if (!r.ok) return toast(r.error, true);
  await poll();
}

// Папка клиента: сначала — клиенты, найденные на дисках (Api.find_clients, clients.py), выбор системы щелчком;
// «Другая папка…» — окно выбора папки Windows. В профиль пишется папка клиента и exe выбранной системы.
async function pickClient(id) {
  const box = $('uiModalBox');
  box.className = 'modal';
  const close = () => $('uiModal').classList.remove('on');
  const done = async (r) => {
    if (r.cancelled) return;
    if (!r.ok) return toast(r.error, true);
    close();
    await refreshClient(id);
    toast(r.warn ? `Клиент: ${r.path} — ${r.warn}` : `Клиент: ${r.path}`, Boolean(r.warn));  // warn — у C4: не их клиент или нет client mod
    const lang = await api.client_language(id).catch(() => null);
    if (id !== selected || !lang?.supported || lang.current !== 'en') return;
    if (!lang.ruReady) return chooseRussianClient(id, lang.ruTextsSupported);
    // Готовая папка не отменяет явный выбор пользователя.
    const use = await askModal({ title: 'Найдена system_ru', ok: 'Использовать system_ru', no: 'Оставить как есть',
      body: '<p>Рядом есть готовая папка system_ru. Запускать клиент из неё?</p>' });
    if (use && id === selected) await switchClientSystem(id, 'ru');
  };
  const draw = async (refresh) => {
    box.innerHTML = `<h2>Клиент ${esc(nameOf(id))}</h2><p class="note">Ищу клиенты на дисках — до 25 секунд…</p>`;
    $('uiModal').classList.add('on');
    const r = await api.find_clients(refresh);
    const rows = r.items.map((c) => `<div class="client-row"><div class="client-path">${esc(c.path)}${c.used.length ? `<small>уже у: ${esc(c.used.join(', '))}</small>` : ''}</div>
        <div class="row2">${c.systems.map((s) => `<button class="sbtn" data-dir="${esc(c.path + '\\' + s)}">${esc(s)}</button>`).join('')}</div></div>`).join('');
    const l2s = profiles[id]?.type === 'l2solo';
    box.innerHTML = `<h2>Клиент ${esc(nameOf(id))}</h2>
      ${l2s ? `<p class="note">L2Solo пускает только свой клиент C4 (протокол 656) — с их client mod. Другой клиент C4 или Interlude не войдёт. Нет его — скачай с их Google Drive:</p>${L2SOLO_CLIENT_BTNS}<p class="note">${L2SOLO_MOD_HOWTO}</p>` : ''}
      <p class="note">${r.timeout ? `Найдено на дисках за ${String(r.seconds).replace('.', ',')} с (не всё — вышло время).` : `Найдено на дисках за ${String(r.seconds).replace('.', ',')} с.`}
        ${l2s ? '<span>Выбери систему клиента — папку с L2.exe, у клиента L2Solo это <b>system</b>.</span>' : '<span>Выбери папку с L2.exe или L2.bin. Обычно это <b>system</b>, для русского ввода — <b>system_ru</b>.</span>'}</p>
      ${rows ? `<div class="client-list">${rows}</div>` : '<p class="note">Клиентов не нашлось — укажи папку сам.</p>'}
      <div class="row2" style="margin-top:12px"><button class="sbtn" data-a="other">Другая папка…</button><button class="sbtn" data-a="again">Искать заново</button><span class="spacer" style="flex:1"></span><button class="sbtn" data-a="no">Отмена</button></div>`;
    l2soloClientButtons(box);
    box.querySelectorAll('[data-dir]').forEach((b) => (b.onclick = async () => done(await api.set_client_path(id, b.dataset.dir))));
    box.querySelector('[data-a="other"]').onclick = async () => done(await api.pick_client(id));
    box.querySelector('[data-a="again"]').onclick = () => draw(true);
    box.querySelector('[data-a="no"]').onclick = close;
  };
  draw(false);
}
$('more').onclick = (e) => {
  e.stopPropagation();
  if ($('menu').classList.toggle('on')) placeMenu();
};
// Меню вниз, если влезает в окно; иначе вверх, куда больше места; не влезает и туда — прокрутка.
function placeMenu() {
  const m = $('menu');
  m.classList.remove('up');
  m.style.maxHeight = '';
  const area = document.querySelector('.body').getBoundingClientRect();
  const split = $('split').getBoundingClientRect();
  const need = m.getBoundingClientRect().height;
  const below = area.bottom - split.bottom - 12;
  const above = split.top - area.top - 12;
  if (need <= below) return;
  if (above > below) m.classList.add('up');
  if (need > Math.max(above, below)) m.style.maxHeight = Math.max(above, below) + 'px';
}
function closeMenu() { $('menu').classList.remove('on'); }
document.addEventListener('click', closeMenu);
window.addEventListener('resize', closeMenu);
$('menu').querySelectorAll('button').forEach((b) => (b.onclick = async (e) => {
  e.stopPropagation();
  closeMenu();
  const c = byId(selected);
  const a = b.dataset.act;
  if (a === 'own') return installFlow(c, true);  // у установленной — второй сервер рядом (вариант)
  if (a === 'stop') return stopAny();  // и у неустановленной: после упавшей установки могла остаться база
  if (!c.installed) return toast('Сначала установи хронику.');
  if (a === 'server' || a === 'play') {
    playMode = a;
    store('playMode', a);
    renderPlay();
    if (last.running === c.id) return toast(a === 'server' ? 'Запомнил: главная кнопка запускает только сервер.' : 'Запомнил: главная кнопка запускает сервер и клиент.');
    if (busy()) return;
    return a === 'server' ? startServer(c) : startPlay(c);
  }
  if (a === 'db') return call(api.play(c.id, false, true));
  if (a === 'client') return launchClient(c.id);
  if (a === 'restart') return call(api.restart_game(c.id));
  if (a === 'logs') return showCtab('log');
  if (a === 'kill') {
    const r = await api.kill(c.id);
    toast(r.killed.length ? `Жёстко завершено: ${r.killed.join(', ')}` : 'Наших процессов не было.');
    return poll();
  }
}));

// ---------- Выдвижные панели ----------
let drawer = null;
let logTimer = null;
let logPart = 'game';
function openDrawer(name) {
  closeDrawer();
  drawer = $('drawer-' + name);
  drawer.classList.add('on');
  $('scrim').classList.add('on');
  if (name === 'diag') renderDiag();
}
function closeDrawer() {
  if (drawer) drawer.classList.remove('on');
  drawer = null;
  $('scrim').classList.remove('on');
}
// «Проверить всё» есть и у неустановленной хроники: что мешает установке (Api.diagnostics → _install_checks).
document.querySelectorAll('[data-open]').forEach((b) => (b.onclick = () => {
  if (!byId(selected).installed && b.dataset.open !== 'diag') return toast('Сначала установи хронику.');
  openDrawer(b.dataset.open);
}));
document.querySelectorAll('[data-close]').forEach((b) => (b.onclick = closeDrawer));
$('scrim').onclick = closeDrawer;
document.addEventListener('keydown', (e) => { if (e.key === 'Escape') { closeDrawer(); closeListPop(); closeMenu(); } });

// ---------- Разделы L2Hub ----------
function showSection(name) {
  if (!['chron', 'world', 'friends', 'app'].includes(name)) name = 'chron';
  section = name;
  store('section', name);
  document.querySelectorAll('#rail [data-sec]').forEach((b) => b.classList.toggle('on', b.dataset.sec === name));
  $('sec-friends').classList.toggle('on', name === 'friends');
  $('sec-app').classList.toggle('on', name === 'app');
  closeDrawer(); closeMenu(); closeListPop();
  if (name === 'world') window.openWorld(); else window.closeWorld?.();
  if (name === 'friends') renderFriends();
  if (name === 'app') renderAppPage();
}
document.querySelectorAll('[data-sec]').forEach((b) => (b.onclick = () => showSection(b.dataset.sec)));

// ---------- Вкладки страницы хроники ----------
// Обложка во всю высоту — только на «Обзоре» и в высоком окне. При масштабе Ctrl+колесом окно в CSS-пикселях
// становится низким, и большая обложка съедала бы всё место под вкладки.
function applyCompact() {
  $('main').classList.toggle('compact', ctab !== 'over' || window.innerHeight < 640);
}
window.addEventListener('resize', applyCompact);
function showCtab(name) {
  const c = byId(selected);
  if (name !== 'over' && !c?.installed) name = 'over';
  if (name === 'geo' && profiles[selected]?.type !== 'mobius') name = 'over';
  if (name === 'set' && profiles[selected]?.type === 'l2solo') { // их ini не правим из окна: настройки L2Solo — в его пульте
    openPanel('panel');
    return;
  }
  ctab = name;
  store('ctab', name);
  document.querySelectorAll('.ctab').forEach((t) => t.classList.toggle('on', t.dataset.ctab === (name === 'geo' ? 'over' : name)));
  document.querySelectorAll('.cpane').forEach((x) => x.classList.toggle('on', x.id === 'cpane-' + name));
  applyCompact();
  $('sec-chron').classList.toggle('in-set', name === 'set');
  clearInterval(logTimer);
  if (name === 'over') renderOverviewCards();
  if (name === 'geo') geoPage.open();
  if (name === 'set') loadSchema();
  if (name === 'chars') renderChars();
  if (name === 'backups') renderBackups();
  if (name === 'log') { refreshLogs(); logTimer = setInterval(refreshLogs, 2000); }
}
document.querySelectorAll('.ctab').forEach((t) => (t.onclick = () => {
  if (!byId(selected)?.installed) return toast('Сначала установи хронику.');
  showCtab(t.dataset.ctab);
}));

// Карточки «Обзора»: живой мир, сеть, бэкап — по клику ведут в свой раздел или вкладку.
let cardsFor = null;
async function renderOverviewCards() {
  const box = $('ocards');
  const c = byId(selected);
  const id = selected;
  if (!c) { box.innerHTML = ''; return; }
  const votes = () => (c.plan || !fbEnabled ? null : api.votes().catch(() => null));
  if (!c.installed) {
    cardsFor = null;
    const [fail, v] = await Promise.all([api.install_failure(id, 40).catch(() => null), c.plan || !fbEnabled ? null : votes()]);
    if (id !== selected || byId(id)?.installed) return;
    box.innerHTML = failCard(fail) + wantCard(c, v);
    bindFail(c);
    bindWant();
    return;
  }
  if (cardsFor !== id) box.innerHTML = '';
  const [set, h, net, bk, st, v, g, mc] = await Promise.all([profiles[id]?.type === 'l2solo' ? null : api.overview_settings(id).catch(() => null),
    api.hunters(id).catch(() => null), api.network_state(id).catch(() => null), api.backup_list(id).catch(() => null),
    api.selftest(id).catch(() => null), votes(), api.geodata_status(id).catch(() => null), api.machine_check(id).catch(() => null)]);
  if (id !== selected) return;
  cardsFor = id;
  const card = (key, title, dot, big, m) => `<button class="ocard" data-go="${key}"><h3><span class="dot ${dot}"></span>${title}</h3><div class="big">${big}</div><div class="m">${m}</div><span class="go">${{ world: 'Мой мир →', friends: 'Друзья →', backups: 'Бэкапы →', diag: 'Проверить всё →', mode: 'Режимы →', 'my-changes': 'Мои изменения →' }[key]}</span></button>`;
  const cards = [wantCard(c, v)];
  if (h && h.ok) {
    const n = h.items?.filter((x) => !x.secret).length || 0;  // секретного (Танатос) в счёте нет
    cards.push(card('world', 'Живой мир', last.running === id ? 'on' : '', `<b>${n}</b>пешек`, last.running === id ? 'мир живёт, пока сервер работает' : 'мир стоит — сервер выключен'));
  } else {
    cards.push(card('world', 'Живой мир', '', 'Без фантомов', esc(h?.error || 'модуль фантомов в этой сборке не стоит')));
  }
  // Режим, свои правки и ближайшее событие — рядом с миром; сеть, бэкап и проверки — ниже (docs/design/PULT.md, «Первый экран»).
  if (set?.ok && set.mode) {
    cards.push(set.mode.title ? card('mode', 'Режим', 'on', esc(set.mode.title), esc(set.mode.short)) : card('mode', 'Режим', '', 'Свой', 'рейты и моды настроены вручную'));
  }
  if (set?.ok && set.changes !== null) {
    cards.push(set.changes ? card('my-changes', 'Мои изменения', 'on', `<b>${set.changes}</b>`, 'столько настроек отличается от сборки') : card('my-changes', 'Мои изменения', '', '<b>0</b>', 'все настройки как в сборке'));
  }
  const soon = last.running === id && h?.world ? window.nextWorldEvent(h.world) : null;
  if (soon) cards.push(card('world', 'Ближайшее событие', 'on', esc(soon.name), esc(soon.when)));
  cards.push('<h4 class="ocards-h">Состояние</h4>');
  if (net && !net.unsupported) {
    const mode = net.mode === 'local' ? 'Только этот ПК' : net.mode === 'friends' ? esc(net.label) : 'Настроено вручную';
    const sub = net.mode === 'friends' ? `адрес для друзей ${esc(net.address || '—')}` : net.mode === 'local' ? 'логин и гейм — 127.0.0.1' : 'проверь в «Друзьях»';
    cards.push(card('friends', 'Сеть', net.mode === 'friends' && !net.addressOk ? 'bad' : 'on', mode, sub + (net.restartNeeded ? ' · нужен перезапуск' : '')));
  } else {
    cards.push(card('friends', 'Сеть', '', 'Только этот ПК', esc(net?.unsupported || '')));
  }
  const b0 = bk?.items?.[0];
  cards.push(card('backups', 'Бэкап базы', b0 ? 'on' : '', b0 ? esc(b0.when) : 'Бэкапов нет', b0 ? `${esc(b0.labelText)} · всего ${bk.items.length}` : esc(bk?.blocker || 'снимется сам перед запуском')));
  // Самопроверка модов L2Hub (health.selftest): сервер пишет её через минуту после старта; сезонные события — оттуда же.
  if (st) {
    const season = st.seasonal ? `<br>события: ${esc(st.seasonal)}` : '';
    if (!st.checks) cards.push(card('diag', 'Моды L2Hub', 'starting', 'Проверяю…', 'самопроверка через минуту после старта'));
    else {
      // Имя и пояснение — своими узлами: в пояснениях свои тире, склейку «имя — пояснение; …» переводчик окна не разберёт.
      const bad = st.bad.length ? `<span class="bad-text">${st.bad.map((c) => `<span>${esc(c.name)}</span> — <span>${esc(c.detail)}</span>`).join('; ')}</span>`
        : `в порядке · ${st.running ? 'сейчас' : 'прошлый запуск'}, ${esc((st.time || '').slice(11, 16))}`;
      cards.push(card('diag', 'Моды L2Hub', st.bad.length ? 'bad' : 'on', `<b>${st.okCount}</b>из ${st.checks.length}`, bad + season));
    }
  }
  // Хватит ли машины и память сервера (machine.py, docs/PHANTOMS.md, раздел 4.132): карточки появляются, только когда есть что сказать.
  if (mc?.warnings?.length) cards.push(card('diag', 'Хватит ли машины', 'bad', mc.recommended ? `<b>${mc.recommended}</b>рекомендуем` : 'Мало места', esc(mc.warnings.join(' '))));
  const hs = last.running === id ? last.components?.game?.heapState : null;
  if (hs && hs.level !== 'ok') cards.push(card('diag', 'Память сервера', hs.level === 'now' ? 'bad' : 'starting', `<b>${hs.percent}</b>% после сборки`, esc(hs.text)));
  cards.push(geoCard(id, g));
  box.innerHTML = cards.join('');
  box.querySelectorAll('[data-go]').forEach((b) => (b.onclick = () => (b.dataset.go === 'backups' ? showCtab('backups')
    : b.dataset.go === 'diag' ? openDrawer('diag')
    : ['mode', 'my-changes'].includes(b.dataset.go) ? openSettingsPage(b.dataset.go) : showSection(b.dataset.go))));
  bindWant();
  bindGeo(id);
}

// Геодата (geodata.py, geodata.json): скачать у источника или построить из карт клиента. Сборка из клиента — часы,
// поэтому у задачи есть «Остановить»: готовые регионы остаются, следующий запуск продолжит с места.
const fmtMin = (n) => (n >= 90 ? `${Math.round(n / 60)} ч` : `${n} мин`);
function geoCard(id, g) {
  if (!g?.ok || (!g.source && !g.files && !g.warning)) return '';
  const job = last.job && last.job.chronicle === id && last.job.action === 'geodata' && !last.job.done ? last.job : null;
  const src = g.source;
  let dot = 'on', big = `<b>${g.files}</b>регионов`, m = 'мобы обходят стены и ходят по рельефу', btn = '';
  if (job) {
    dot = 'starting';
    big = 'Идёт работа…';
    m = esc(job.step);
    if (job.geo?.op !== 'switch') btn = `<button class="sbtn" id="geoStop" data-job="${job.id}"${job.cancelled ? ' disabled' : ''}>${job.cancelled ? 'Останавливаю…' : 'Остановить'}</button>`;
  } else if (g.restore) {
    dot = 'bad';
    big = '<span style="color:var(--bad)">Смена геодаты прервалась. Верни прежний набор до запуска сервера.</span>';
    m = esc(g.restore);
    btn = `<button class="sbtn primary" id="geoRecover" data-name="${esc(g.restore)}">Вернуть набор</button>`;
  } else if (g.available && geoPage.starting()) {
    dot = 'starting';
    big = 'Сервер запускается';
    m = `Регионов ${g.files}`;
  } else if (src?.kind === 'recipe') {
    if (g.files !== g.expected || g.outdated) {
      dot = 'bad';
      m = g.outdated ? 'Рецепт изменился. Верни штатный набор и собери исправленный заново.'
        : 'Состав набора отличается от рецепта. Верни штатный набор и проверь файлы.';
    } else if (g.skipped?.length) {
      dot = 'nokey';
      m = '<span>' + 'Часть исправлений пропущена. Сохранены штатные регионы.' + '</span> ' + esc(g.skipped.join(', '));
    }
  } else if (src && g.files < (g.expected || 1)) {
    dot = 'bad';
    big = g.files ? `<b>${g.files}</b>из ${g.expected}` : 'Нет';
    if (src.kind === 'download') {
      // Название источника — своим узлом: в нём тире и запятые (geodata.json), переводчик окна берёт его целиком.
      m = g.size ? `Без неё мобы ходят сквозь стены. Источник — <span>${esc(src.title)}</span>, ${Math.round(g.size / 2 ** 20)} МБ.`
        : `Без неё мобы ходят сквозь стены. Источник — <span>${esc(src.title)}</span>.`;
      btn = `<button class="sbtn primary" id="geoGet">${g.files ? 'Докачать' : 'Скачать'}</button>`;
    } else if (!g.client) {
      m = 'Без неё мобы ходят сквозь стены. Строится из карт твоего клиента — сначала укажи его папку.';
    } else {
      m = `Без неё мобы ходят сквозь стены. Строится из карт твоего клиента: около ${fmtMin(g.minutes)} в ${g.jobs} процессах, по 2 ГБ памяти на каждый. Можно остановить — продолжит с места.`;
      btn = `<button class="sbtn primary" id="geoGet">${g.files ? 'Достроить' : 'Построить'}</button>`;
    }
  }
  if (g.warning) {
    dot = 'bad';
    m += `<div role="alert" style="color:var(--warn);overflow-wrap:anywhere">${esc(g.warning)}</div>`;
  }
  if (profiles[id]?.type === 'mobius' && g.available) {
    const locked = !job && (busy() || last.running === id);
    const action = btn && !locked ? `<div class="want-row">${btn}</div>` : '';
    return `<div class="ocard geo"><button class="geo-open"><h3><span class="dot ${dot}"></span>Геодата</h3>
      <div class="big">${big}</div><div class="m">${m}</div><span class="go">Наборы геодаты →</span></button>${action}</div>`;
  }
  return `<div class="ocard geo"><h3><span class="dot ${dot}"></span>Геодата</h3><div class="big">${big}</div><div class="m">${m}</div>${btn ? `<div class="want-row">${btn}</div>` : ''}</div>`;
}
function bindGeo(id) {
  const open = document.querySelector('.geo-open');
  if (open) open.onclick = () => { if (selected === id) showCtab('geo'); };
  const recover = $('geoRecover');
  if (recover) recover.onclick = () => geoPage.recover(id, recover.dataset.name);
  const get = $('geoGet');
  if (get) get.onclick = async () => {
    get.disabled = true;
    const r = await api.geodata_get(id);
    if (!r.ok) { get.disabled = false; return toast(r.error, true); }
    toast('Геодата пошла — прогресс в строке состояния хроники и здесь.');
    await poll();
    renderOverviewCards();
  };
  const stop = $('geoStop');
  if (stop) stop.onclick = async () => {
    stop.disabled = true;
    const r = await api.cancel_job(Number(stop.dataset.job));
    if (!r.ok) return toast(r.error, true);
    toast('Останавливаю…');
  };
}

// ---------- Голоса и отзывы (feedback.py, docs/FEEDBACK.md) ----------
// Приёмник настроен (feedback.json) — есть карточка «Хочу эту хронику» и кнопка «Отзыв»; узнаём при старте, без сети.
let fbEnabled = false;

// Упавшая установка (Api.install_failure): ошибка, хвост лога и что делать — держится до следующей попытки.
function failCard(f) {
  if (!f) return '';
  const tail = f.tail?.length ? `<pre class="logs">${esc(f.tail.join('\n'))}</pre>` : '';
  return `<div class="ocard fail"><h3><span class="dot bad"></span>Установка не удалась · ${esc(f.at)}</h3>
    <div class="big">Этап «${esc(f.step.replace(/…$/, ''))}»</div><div class="m bad-text">${esc(f.error)}</div>${tail}
    <div class="m">Лог: ${esc(f.log)}</div>
    <div class="row2"><button class="sbtn primary" data-fail="again">Установить ещё раз</button><button class="sbtn" data-fail="diag">Проверить всё</button><button class="sbtn" data-fail="log">Открыть лог</button></div></div>`;
}
function bindFail(c) {
  $('ocards').querySelectorAll('.ocard.fail pre.logs').forEach((p) => (p.scrollTop = p.scrollHeight)); // причина — в конце лога
  $('ocards').querySelectorAll('[data-fail]').forEach((b) => (b.onclick = async () => {
    if (b.dataset.fail === 'again') return busy() ? toast('Подожди: сервер ещё меняет состояние.') : installFlow(c);
    if (b.dataset.fail === 'diag') return openDrawer('diag');
    const r = await api.install_log_open(c.id);
    if (!r.ok) toast(r.error, true);
  }));
}

// «Хочу эту хронику» у хроник вне плана: голос за то, чтобы её довели до ума — охотники, моды, наши настройки.
// Голый сервер любой поставит и сам (автор, 2026-10-21). Голос — за хронику, у вариантов — за их основную.
function wantCard(c, v) {
  if (c.plan || !v?.enabled) return '';
  const base = c.base || c.id;
  const mine = v.mine.includes(base);
  const n = v.votes[base] || 0;
  const what = c.server === 'none'
    ? 'Сервера для неё пока нет. Если хронику хотят многие — найдём сборку и доведём до ума: пешки, моды, наши настройки.'
    : 'Сервер ставится и сейчас, но голый: без пешек, модов и наших настроек. До ума доведём первой ту, которую хотят больше.';
  const count = n ? `уже хотят: <b>${n}</b>${mine ? ', и ты тоже' : ''}` : 'пока никто — будь первым';
  return `<div class="ocard want"><h3><span class="dot ${mine ? 'on' : ''}"></span>Хочу эту хронику</h3><div class="m">${what}</div>
    <div class="want-row"><button class="sbtn${mine ? '' : ' primary'}" id="wantBtn" data-id="${esc(base)}" data-on="${mine ? 0 : 1}">${mine ? 'Отозвать голос' : 'Хочу эту хронику'}</button><span class="m">${count}</span></div>
    ${v.error ? `<div class="m bad-text">Счётчик не обновился: ${esc(v.error)}</div>` : ''}</div>`;
}
function bindWant() {
  const b = $('wantBtn');
  if (!b) return;
  b.onclick = async () => {
    b.disabled = true;
    const on = b.dataset.on === '1';
    const r = await api.vote(b.dataset.id, on);
    if (!r.ok) { b.disabled = false; return toast(r.error, true); }
    toast(on ? `Голос учтён — хотят уже ${r.count}. Спасибо!` : 'Голос отозван.');
    renderOverviewCards();
  };
}

// Отзыв автору: баг или идея, контакт, отчёт и скриншот — по желанию. Черновик живёт до удачной отправки.
// Скриншот (отчёт автора 2026-11-06: в баг или идею не прикрепить скрин) — файлом или Ctrl+V, png или jpg до 5 МБ.
const FB_SHOT_MAX = 5 * 1024 * 1024;
let fbDraft = { kind: 'bug', text: '', contact: '', shot: '' };

// Ответы автора на отзывы (Api.feedback_replies: колонка «Ответ» в таблице приёмника, по номеру установки) — над формой
// отзыва; новые подсвечены, а точка на «Отзыв» горит, пока их не открыли. Сеть — только при старте и в открытом окне.
let fbReplies = [];
function fbRepliesHtml(list) {
  if (!list.length) return '';
  const when = (s) => { const d = new Date(s); return isNaN(d) ? s : d.toLocaleString(L2I18N.locale, { day: '2-digit', month: '2-digit', year: 'numeric', hour: '2-digit', minute: '2-digit' }); };
  const cut = (s) => (s.length > 220 ? `${s.slice(0, 220)}…` : s);
  return `<div class="fb-replies-h">Ответы автора</div>${list.map((r) => `<div class="fb-reply${r.new ? ' new' : ''}">
    <div class="m">${esc(when(r.at))}${r.kind ? ` · ${esc(r.kind)}` : ''}${r.chronicle ? ` · ${esc(byId(r.chronicle) ? listName(byId(r.chronicle)) : r.chronicle)}` : ''}${r.new ? ' · <b>новый</b>' : ''}</div>
    <div class="fb-q">${esc(cut(r.text))}</div><div class="fb-a">${esc(r.reply)}</div></div>`).join('')}`;
}
function fbPip() {
  $('fbPip').classList.toggle('on', fbReplies.some((r) => r.new));
}
function fbShowReplies() {
  const box = $('fbReplies');
  if (!box) return;
  box.innerHTML = fbRepliesHtml(fbReplies);
  box.hidden = !fbReplies.length;
  const fresh = fbReplies.filter((r) => r.new).map((r) => r.key);
  if (!fresh.length) return;
  api.feedback_replies_seen(fresh);
  fbReplies = fbReplies.map((r) => ({ ...r, new: false })); // в открытом окне подсветка остаётся до закрытия
  fbPip();
}
async function fbLoadReplies(refresh) {
  const r = await api.feedback_replies(refresh).catch(() => null);
  if (!r?.enabled) return false;
  fbReplies = r.replies || [];
  fbPip();
  return true;
}

// Проблемы пешек по местам (Api.pawn_trouble): с компьютера уходят, только если сказать «Да». Нет данных — не спрашиваем.
async function askPawnTrouble() {
  const t = await api.pawn_trouble().catch(() => null);
  if (!t || !t.ok || !t.places) return false;
  return askModal({ title: 'Приложить проблемы пешек?', ok: 'Да, приложить', no: 'Нет, без них', body: `
    <p>Сервер записывает места, где пешки застревают, застывают, не находят дорогу и часто гибнут. По этим данным автор L2Hub чинит карты и поведение пешек.</p>
    <p class="fb-trouble">${t.kinds.map((k) => `<span>${esc(k.title)}</span> <b>${k.count}</b>`).join('<br>')}</p>
    <details class="fb-inside"><summary>Что внутри</summary><p class="note">Координаты, название спота, уровни пешек, номер моба, счётчики, время первого и последнего случая, хроника, версия L2Hub и метка геодаты. Имён, разговоров и данных о живых игроках там нет.</p><div class="fb-places">${t.sample.map((x) => `<div><span>${esc(x.title)}</span> ×${x.count} · ${esc(x.at)}${x.spot ? ` · ${esc(x.spot)}` : ''}</div>`).join('')}</div></details>
    <p class="note">Если нажать «Нет», отзыв уйдёт как обычно, без этих данных.</p>` });
}
async function feedbackFlow() {
  if (!fbEnabled) return toast('Приём отзывов в этой версии L2Hub не настроен.', true);
  const c = byId(selected);
  const ask = askModal({ title: 'Баг или идея', ok: 'Отправить', body: `
    <div class="fb-replies" id="fbReplies" hidden></div>
    <div class="seg fb-kind" id="fbKind"><button data-v="bug">Баг</button><button data-v="idea">Идея</button></div>
    <textarea class="field fb-text" id="fbText" maxlength="4000"></textarea>
    <input class="field fb-contact" id="fbContact" maxlength="200" placeholder="Как ответить: Telegram, Discord, почта — не обязательно">
    <label class="fb-check"><input type="checkbox" id="fbReport"><span>Приложить отчёт с версией, результатами проверок, записями журналов и сведениями о сбоях Java. Без паролей и ключей.</span></label>
    <div class="fb-shot"><button class="sbtn" id="fbShotPick" type="button">Прикрепить скриншот</button><button class="sbtn" id="fbShotDel" type="button" hidden>Убрать</button>
      <input type="file" id="fbShotFile" accept="image/png,image/jpeg" hidden><span class="m" id="fbShotInfo"></span></div>
    <img class="fb-shot-img" id="fbShotImg" alt="" hidden>
    <p class="note">Уйдёт автору L2Hub: текст, контакт, хроника (${c ? esc(listName(c)) : '—'}), версия L2Hub и случайный номер установки, с галкой — ещё отчёт, со скриншотом — картинка. Ответ автора появится здесь же, в «Отзыв».</p>` });
  const kinds = $('fbKind').querySelectorAll('button');
  const yes = $('uiModalBox').querySelector('[data-a="yes"]');
  const setKind = (k) => {
    fbDraft.kind = k;
    kinds.forEach((b) => b.classList.toggle('on', b.dataset.v === k));
    $('fbText').placeholder = k === 'bug' ? 'Что делал и что пошло не так: хроника, кнопка, текст ошибки — всё пригодится.' : 'Что добавить или сделать иначе.';
    $('fbReport').checked = k === 'bug';
  };
  const sync = () => { fbDraft.text = $('fbText').value; fbDraft.contact = $('fbContact').value; yes.disabled = !fbDraft.text.trim(); };
  kinds.forEach((b) => (b.onclick = () => setKind(b.dataset.v)));
  const showShot = () => {
    const on = Boolean(fbDraft.shot);
    $('fbShotImg').hidden = !on;
    $('fbShotDel').hidden = !on;
    if (on) $('fbShotImg').src = fbDraft.shot;
    $('fbShotInfo').textContent = on ? `скриншот: ${Math.ceil((fbDraft.shot.length * 3) / 4 / 1024)} КБ` : 'png или jpg до 5 МБ, можно вставить из буфера: Ctrl+V';
  };
  const takeShot = (file) => {
    if (!file) return;
    if (!/^image\/(png|jpeg)$/.test(file.type)) return toast('Скриншот — только png или jpg.', true);
    if (file.size > FB_SHOT_MAX) return toast(`Скриншот ${(file.size / 1048576).toFixed(1)} МБ — больше 5 МБ. Сожми его или вырежи нужный кусок.`, true);
    const rd = new FileReader();
    rd.onload = () => { fbDraft.shot = String(rd.result); showShot(); };
    rd.onerror = () => toast('Скриншот не прочитался — выбери файл ещё раз.', true);
    rd.readAsDataURL(file);
  };
  $('fbShotPick').onclick = () => $('fbShotFile').click();
  $('fbShotFile').onchange = (e) => { takeShot(e.target.files[0]); e.target.value = ''; };
  $('fbShotDel').onclick = () => { fbDraft.shot = ''; showShot(); };
  $('uiModalBox').onpaste = (e) => {
    const item = [...(e.clipboardData?.items || [])].find((i) => i.kind === 'file' && i.type.startsWith('image/'));
    if (!item) return; // текст вставляется как обычно
    e.preventDefault();
    takeShot(item.getAsFile());
  };
  showShot();
  setKind(fbDraft.kind);
  $('fbText').value = fbDraft.text;
  $('fbContact').value = fbDraft.contact;
  $('fbText').oninput = sync;
  $('fbContact').oninput = sync;
  sync();
  $('fbText').focus();
  fbShowReplies();
  fbLoadReplies(false).then((ok) => ok && fbShowReplies()); // кэш на 10 минут: сеть — только если он устарел
  const answered = await ask;
  $('uiModalBox').onpaste = null;
  if (!answered) return;
  const attach = $('fbReport').checked;
  const pawns = await askPawnTrouble();
  toast(attach || pawns ? 'Собираю отчёт и отправляю…' : 'Отправляю…');
  const r = await api.send_feedback(fbDraft.kind, fbDraft.text, fbDraft.contact, c ? c.id : '', attach, fbDraft.shot, pawns);
  if (!r.ok) return toast(`${r.error}. Текст сохранён — нажми «Отзыв» ещё раз.`, true);
  fbDraft = { kind: fbDraft.kind, text: '', contact: fbDraft.contact, shot: '' };
  if (r.screenshot === 'lost') return toast(`Отзыв ушёл, а скриншот не дошёл: ${r.screenshot_error}. Пришли его автору другим путём.`, true);
  const shot = r.screenshot === 'saved';  // каждый вариант — целой строкой (английский переводчик окна)
  toast(r.report ? (shot ? 'Отправлено, спасибо! Отчёт ушёл вместе с отзывом. Скриншот тоже.' : 'Отправлено, спасибо! Отчёт ушёл вместе с отзывом.')
    : shot ? 'Отправлено, спасибо! Скриншот тоже.' : 'Отправлено, спасибо!');
}
$('railFeedback').onclick = feedbackFlow;
$('fbOpen').onclick = feedbackFlow;

// Свой диалог вместо confirm() — как в «Мой мир».
function askModal({ title, body, ok, cancel = true, no = 'Отмена' }) {
  return new Promise((resolve) => {
    const box = $('uiModalBox');
    box.className = 'modal';
    box.innerHTML = `<h2>${title}</h2>${body}<div class="row2">${cancel ? `<button class="sbtn" data-a="no">${no}</button>` : ''}<button class="sbtn primary" data-a="yes">${ok}</button></div>`;
    $('uiModal').classList.add('on');
    const done = (v) => { $('uiModal').classList.remove('on'); resolve(v); };
    if (cancel) box.querySelector('[data-a="no"]').onclick = () => done(false);
    box.querySelector('[data-a="yes"]').onclick = () => done(true);
  });
}

$('makeReport').onclick = async (e) => {
  const b = e.currentTarget;
  b.disabled = true;
  b.textContent = 'Собираю…';
  const r = await api.make_report();
  b.disabled = false;
  b.textContent = 'Собрать';
  if (!r.ok) return toast(r.error, true);
  toast(`Отчёт готов: ${r.name}`);
};

// ---------- Настройки L2Hub (версия в шапке, шестерёнка над списком) ----------
// Обновления L2Hub (Api.update_check / update_install, updates.py): GitHub Releases, установщик со сверкой SHA-256.
let upd = null;
function renderUpdate(r) {
  upd = r;
  if (!$('updText')) return;
  $('versionTag').classList.toggle('upd', Boolean(r?.newer));
  const b = $('updBtn');
  if (!r?.enabled) { $('updText').textContent = 'проверка выключена: репозиторий не задан (updates.json)'; b.textContent = 'Проверить'; return; }
  if (r.error) { $('updText').textContent = r.error; b.textContent = 'Проверить'; return; }
  if (!r.newer) { $('updText').textContent = `у тебя последняя — ${r.current}`; b.textContent = 'Проверить'; return; }
  // Портативному: данные в подпапке home, её в zip нет — новый архив распаковывается поверх без потерь.
  // Размер — установщика. Каждый вариант — целой строкой (английский переводчик окна).
  $('updText').textContent = r.canInstall ? (r.size ? `вышла ${r.latest} · ${mb(r.size)}` : `вышла ${r.latest}`)
    : r.portable ? `вышла ${r.latest} — скачай portable.zip со страницы релиза, останови сервер, закрой L2Hub и распакуй архив туда же, где лежит папка L2Hub, с заменой файлов: серверы, база и настройки в её подпапке home останутся`
      : `вышла ${r.latest} — скачай со страницы релиза`;
  b.textContent = r.canInstall ? 'Обновить' : 'Страница релиза';
}
// Рамка остаётся по центру. Тянем одну сторону на N пикселей — противоположная сдвигается на столько же.
// Ограничения в CSS: в маленьком окне сохранённый размер временно ужимается без перезаписи.
function resizeUpdateNotes(box) {
  box.classList.add('update-notes');
  for (const axis of ['width', 'height']) {
    const key = `notes-${axis}`;
    const saved = Number(load(key));
    if (Number.isSafeInteger(saved) && saved > 0) box.style.setProperty(`--${key}`, `${saved}px`);
  }
  for (const side of ['n', 's', 'w', 'e', 'nw', 'ne', 'sw', 'se']) {
    const edge = document.createElement('span');
    edge.className = `rz ${side}`;
    edge.onpointerdown = (start) => {
      if (start.button !== 0 || !start.isPrimary) return;
      start.preventDefault();
      const dx = side.includes('e') ? 2 : side.includes('w') ? -2 : 0;
      const dy = side.includes('s') ? 2 : side.includes('n') ? -2 : 0;
      const { width, height } = box.getBoundingClientRect();
      edge.setPointerCapture(start.pointerId);
      edge.onpointermove = (e) => {
        if (e.pointerId !== start.pointerId) return;
        if (dx) box.style.setProperty('--notes-width', `${Math.max(0, width + dx * (e.clientX - start.clientX))}px`);
        if (dy) box.style.setProperty('--notes-height', `${Math.max(0, height + dy * (e.clientY - start.clientY))}px`);
      };
      edge.onlostpointercapture = () => {
        edge.onpointermove = null;
        if (dx && box.offsetWidth !== Math.round(width)) store('notes-width', box.offsetWidth);
        if (dy && box.offsetHeight !== Math.round(height)) store('notes-height', box.offsetHeight);
      };
    };
    box.appendChild(edge);
  }
  box.querySelector('.note').focus();
}
$('updBtn').onclick = async () => {
  if (upd?.newer && upd.canInstall) {
    const answer = askModal({ title: `Обновить до ${esc(upd.latest)}`, ok: 'Обновить',
      body: `<p>Скачаю установщик, сверю SHA-256 с релизом и запущу его: L2Hub закроется и откроется уже новым. Папка данных — серверы, базы, бэкапы — не трогается.</p>${upd.notes ? `<p class="note" translate="no" tabindex="0">${esc(upd.notes)}</p>` : ''}` });
    if (upd.notes) resizeUpdateNotes($('uiModalBox'));
    if (!(await answer)) return;
    const r = await api.update_install();
    return r.ok ? toast('Качаю обновление — прогресс в строке состояния.') : toast(r.error, true);
  }
  if (upd?.newer && upd.page) return call(api.update_page());
  $('updText').textContent = 'проверяю…';
  renderUpdate(await api.update_check(true));
};

async function renderAppPage() {
  renderAppSettings();
  api.update_check(false).then(renderUpdate);
  const r = await api.about();
  $('aboutVer').textContent = `L2Hub ${r.version}`;
  $('aboutAuthors').innerHTML = (r.authors || []).map((a) => `<button data-url="${esc(a.url)}" title="${esc(a.url)}">${esc(a.name)}</button>`).join('<i>·</i>');
  $('aboutAuthors').querySelectorAll('button').forEach((b) => { b.onclick = () => call(api.author_page(b.dataset.url)); });
  // Подсказка — статус из docs/CHRONICLES.md (русская проза); английскому окну — короткий статус, его переводчик знает.
  const planTip = (x) => (L2I18N.lang !== 'en' ? x.status : x.ready ? 'готова' : x.playable ? 'играбельна' : 'в плане');
  $('aboutPlan').innerHTML = r.plan.map((x) => `<span class="${x.ready ? 'ready' : x.playable ? 'play' : ''}" title="${esc(planTip(x))}">${x.ready ? '✓ ' : ''}${esc(x.name)}</span>`).join('')
    + `<span style="border:0">готово ${r.plan.filter((x) => x.ready).length} из ${r.plan.length}</span>`;
  // Список версий: по-русски — строки CHANGELOG.md, в английском окне — английские заметки релизов (api.release_news):
  // CHANGELOG ведётся только по-русски, и переводчик окна такие тексты не берёт.
  const english = L2I18N.lang === 'en';
  const items = english ? (await api.release_news(6, 'en'))?.items || [] : r.news;
  $('aboutNewsNote').hidden = !english || items.length > 0;
  // Сам список исключён из автоперевода. В старом английском кэше есть только выдержка.
  $('aboutNews').innerHTML = items.map((x) => {
    const action = !x.notes ? 'Страница релиза' : x.truncated ? 'Читать полностью' : '';
    return `<li><button type="button"><b>${esc(x.version)}</b><span>${x.title ? `<em>${esc(x.title)}.</em> ` : ''}${esc(x.text)}${action ? ` <strong>${esc(L2I18N.tr(action))} ›</strong>` : ''}</span></button></li>`;
  }).join('');
  $('aboutNews').querySelectorAll('button').forEach((button, i) => {
    const item = items[i];
    button.onclick = async () => {
      if (!item.notes) return call(api.update_page(item.version));
      const closed = askModal({ title: `L2Hub ${esc(item.version)}`, ok: 'Закрыть', cancel: false,
        body: `<p class="note" translate="no" tabindex="0">${esc(item.notes)}</p>` });
      const box = $('uiModalBox');
      // В CHANGELOG есть промежуточные версии без отдельной публикации на GitHub.
      if (english || upd?.latest === item.version) {
        const link = document.createElement('button');
        link.className = 'sbtn';
        link.textContent = 'Страница релиза';
        link.onclick = () => call(api.update_page(item.version));
        box.querySelector('.row2').prepend(link);
      }
      resizeUpdateNotes(box);
      await closed;
      button.focus();
    };
  });
}
function renderAppSettings() {
  document.querySelectorAll('[data-set]').forEach((b) => b.setAttribute('aria-checked', String(!!appSet[b.dataset.set])));
  document.querySelectorAll('[data-seg]').forEach((s) => s.querySelectorAll('button').forEach((b) => b.classList.toggle('on', appSet[s.dataset.seg] === b.dataset.v)));
}
// Тема окна (ui/themes.css, раритетные — ui/retro.css): настройка — в data/launcher.json, копия в localStorage нужна для первого кадра (index.html).
function applyTheme(id) { document.documentElement.dataset.theme = id; store('theme', id); }
async function saveApp(patch) {
  const r = await api.save_app_settings(patch);
  if (!r.ok) return toast(r.error, true);
  appSet = r.settings;
  if ('language' in patch) return L2I18N.use(appSet.language); // окно перегружается на новом языке (ui/i18n.js)
  if ('theme' in patch) applyTheme(appSet.theme);
  renderAppSettings();
  renderList();
  if (!visibleChron(byId(selected))) select(catalog.find((c) => c.id === 'ct26_highfive') ? 'ct26_highfive' : catalog.find(visibleChron).id);
}
document.querySelectorAll('[data-set]').forEach((b) => (b.onclick = (e) => { e.stopPropagation(); saveApp({ [b.dataset.set]: !appSet[b.dataset.set] }); }));
document.querySelectorAll('[data-seg]').forEach((s) => s.querySelectorAll('button').forEach((b) => (b.onclick = () => saveApp({ [s.dataset.seg]: b.dataset.v }))));
function openListPop() { $('listPop').classList.add('on'); $('listOpts').classList.add('on'); }
function closeListPop() { $('listPop').classList.remove('on'); $('listOpts').classList.remove('on'); }
$('listOpts').onclick = (e) => { e.stopPropagation(); $('listPop').classList.contains('on') ? closeListPop() : openListPop(); };
$('listPop').onclick = (e) => e.stopPropagation();
document.addEventListener('click', closeListPop);

// Клиент использует 32-разрядный XML. Перед игрой проверяем заново, даже если вчера всё работало.
let xmlBusy = false;
function launchClient(id) {
  return withClientCheck(id, () => call(api.launch_client(id)));
}
async function withClientCheck(id, start) {
  if (xmlBusy) return;
  xmlBusy = true;
  const current = selected;
  try {
    const r = await api.client_xml(id, true);
    if (current !== selected || busy() || $('uiModal').classList.contains('on')) return;
    if (r && r.status !== 'ok' && !(await xmlDialog(id, r, true))) return;
    if (current === selected && !busy()) return await start();
  } catch (e) {
    toast(String(e), true);
  } finally {
    xmlBusy = false;
  }
}
function xmlActions(r) {
  if (!r.xml || (r.status === 'ok' && !r.undo)) return '';
  return `<div class="row2"><button class="sbtn" data-xml>${r.undo ? 'Вернуть как было' : r.repair ? 'Починить' : 'Что делать?'}</button></div>`;
}

async function xmlDialog(id, r, play) {
  const current = selected;
  const action = r.undo ? 'undo' : r.repair ? 'repair' : '';
  const label = r.undo ? 'Вернуть как было' : 'Починить';
  const box = $('uiModalBox');
  const path = (s) => `<code class="xml-path" translate="no">${esc(s)}</code>`;
  const warning = !r.unknown && r.status !== 'ok' ? '<p>Клиент может закрыться при нажатии «ОК», например при удалении вещи или выходе из игры.</p>' : '';
  let body = `${warning}<p>${esc(r.detail)}</p>${r.hint ? `<p>${esc(r.hint)}</p>` : ''}`;
  if (r.repair) {
    body += `<p>Скопирую msxml4.dll и msxml4r.dll из этой папки</p>${path(r.source)}
      <p>Сохраню копию и прежние настройки здесь</p>${path(r.target)}
      <p>В реестре Windows изменятся записи трёх классов MSXML 4.0 в HKCU\\Software\\Classes. Это затрагивает и другие программы твоей учётной записи.</p>
      <p>Отменить можно в «Проверить всё» кнопкой «Вернуть как было».</p>`;
  } else if (r.undo) {
    body += '<p>Верну прежние настройки MSXML 4.0 для твоей учётной записи. Если раньше компонент не работал, проблема может повториться.</p>';
  }
  if (r.file) {
    body += path(r.file) + '<p>Бери файлы из исходного дистрибутива игры. В Центре загрузки Microsoft есть обновление KB2758694 для установленного MSXML 4.0 SP3. Поддержка этой версии завершена.</p>';
  }
  if (r.command) {
    body += '<p>Если игра должна работать от администратора, команду для всех пользователей можно выполнить вручную в PowerShell с правами администратора. Используй только доверенный комплект.</p>' + path(r.command);
  }
  box.className = 'modal xml-check';
  box.innerHTML = `<h2>${esc(r.title)}</h2>${body}
    ${play && r.notice ? '<div class="mfoot"><label><input type="checkbox" data-xml-skip> Больше не напоминать</label></div>' : ''}
    <div class="row2">
      <button class="sbtn" data-xml-choice="cancel">${play || action ? 'Отмена' : 'Закрыть'}</button>
      ${play ? '<button class="sbtn" data-xml-choice="play">Всё равно запустить</button>' : ''}
      ${action ? `<button class="sbtn primary" data-xml-choice="apply">${label}</button>` : ''}
    </div>`;
  $('uiModal').classList.add('on');
  const choice = await new Promise((resolve) => {
    box.querySelectorAll('[data-xml-choice]').forEach((b) => (b.onclick = () => resolve(b.dataset.xmlChoice)));
    box.querySelector('[data-xml-choice="cancel"]').focus();
  });
  if (choice !== 'apply') {
    $('uiModal').classList.remove('on');
    if (choice === 'play' && current === selected && r.notice && box.querySelector('[data-xml-skip]')?.checked) {
      try {
        await saveApp({ xmlDismissed: { ...appSet.xmlDismissed, [id]: r.notice } });
      } catch (e) {
        toast(String(e), true);
      }
    }
    return choice === 'play';
  }
  box.querySelectorAll('button').forEach((b) => { b.disabled = true; });
  box.querySelector('[data-xml-choice="apply"]').textContent = 'Проверяю…';
  let result;
  try {
    result = await api.change_client_xml(id, action);
  } finally {
    $('uiModal').classList.remove('on');
  }
  const launch = play && result.ok && action === 'repair';
  const after = result.check ? `<p>${esc(result.check.detail)}</p>` : '';
  const approved = await askModal({ title: esc(r.title), body: `<p>${esc(result.message || result.error)}</p>${after}`,
    ok: launch ? 'Играть' : 'Закрыть', cancel: launch });
  return launch && approved;
}

async function renderDiag() {
  $('diagList').innerHTML = '<h3>Проверяю…</h3>';
  const id = selected;
  const rows = await api.diagnostics(id);
  if (selected !== id) return;
  const mark = { ok: '✓', warn: '!', bad: '✕', na: '–' };
  // parts (health.py, «Моды L2Hub») — тот же detail кусками, каждый своим узлом для переводчика окна.
  const detail = (r) => (r.parts ? r.parts.map((x) => `<span>${esc(x)}</span>`).join('') : esc(r.detail));
  $('diagList').innerHTML = '<h3>Результат</h3>' + rows.map((r) =>
    `<div class="check"><span class="ic ${r.status}">${mark[r.status]}</span><div>${esc(r.title)}${r.detail ? `<small>${detail(r)}</small>` : ''}${r.hint ? `<em>${esc(r.hint)}</em>` : ''}${xmlActions(r)}</div></div>`).join('');
  const xml = $('diagList').querySelector('[data-xml]');
  if (xml) xml.onclick = async () => {
    if (xmlBusy || selected !== id) return;
    xmlBusy = true;
    xml.disabled = true;
    try {
      const r = await api.client_xml(id);
      if (r && selected === id && !$('uiModal').classList.contains('on')) await xmlDialog(id, r, false);
      if (selected === id) await renderDiag();
    } catch (e) {
      toast(String(e), true);
    } finally {
      xmlBusy = false;
      xml.disabled = false;
    }
  };
}
$('diagRefresh').onclick = renderDiag;

async function refreshLogs() {
  const lines = await api.log_tail(selected, logPart, 120);
  const pre = $('logs');
  const atBottom = pre.scrollTop + pre.clientHeight >= pre.scrollHeight - 20;
  pre.textContent = lines.join('\n') || 'Лог пуст.';
  if (atBottom) pre.scrollTop = pre.scrollHeight;
}
$('logSeg').querySelectorAll('button').forEach((b) => (b.onclick = () => {
  logPart = b.dataset.part;
  $('logSeg').querySelectorAll('button').forEach((x) => x.classList.toggle('on', x === b));
  refreshLogs();
}));
document.querySelectorAll('[data-path]').forEach((b) => (b.onclick = () => call(api.open_path(selected, b.dataset.path))));

// ---------- Герои под ИИ (l2hub/alts.py) ----------
const ALT_FIELDS = [['live', 'Живёт в мире сам'], ['summon', 'Можно позвать в группу'], ['hunt', 'Охота'], ['party', 'Группы'],
  ['trade', 'Торговля'], ['craft', 'Крафт'], ['upgrade', 'Улучшения'], ['events', 'События']];
let altOpen = null; // что раскрыто: «a:аккаунт» или «c:номер»
async function renderAlts() {
  const box = $('alts');
  const id = selected;
  const r = await api.alts(id);
  if (id !== selected) return;
  if (!r.ok || !r.supported) { box.innerHTML = ''; return; } // база выключена — об этом уже сказал список персонажей
  const pick = (scope, target, own, up, noSummon = false) => '<div class="alt-fields">' + ALT_FIELDS.map(([f, title]) => {
    const blocked = noSummon && f === 'summon';
    const yes = (v) => (v ? (blocked ? 'Да (не действует)' : 'Да') : 'Нет');
    const opts = scope === 'server' ? '' : `<option value="">${up[f] ? 'как выше: да' : 'как выше: нет'}</option>`;
    const v = scope === 'server' ? own[f] : own[f] ?? null;
    return `<label><span>${blocked ? 'Аккаунт запрещает призыв' : title}</span><select data-scope="${scope}" data-target="${esc(target)}" data-field="${f}">${opts}`
      + [true, false].map((x) => `<option value="${+x}"${blocked && x ? ' disabled' : ''}${v === x ? ' selected' : ''}>${yes(x)}</option>`).join('') + '</select></label>';
  }).join('') + '</div>';
  const own = (set) => (Object.keys(set).length ? '<small>свои настройки</small>' : '');
  const row = (key, name, about, set, cls = '') => `<div class="list-row${cls}"><span><span translate="no">${esc(name)}</span> ${about}</span>${own(set)}<button class="sbtn" data-alt="${esc(key)}">${altOpen === key ? 'Скрыть настройки' : 'Настроить'}</button></div>`;
  let html = '<h3>Герои под ИИ</h3>';
  if (!r.enabled) html += '<div class="note">Сейчас выключено: «Настройки сервера» → «Поведение пешек» → «Свои герои под ИИ». Настройки ниже можно задать заранее.</div>';
  html += '<div class="note">В игре открой .alts, чтобы позвать героев и запомнить состав. Запрет призыва для аккаунта действует на всех его персонажей. В остальных случаях важнее настройка самого героя. Торговлю, крафт, улучшения и события ИИ пока не умеет, выбор сохранится на будущее.</div>'
    + '<div class="list-row"><span>Все персонажи всех аккаунтов</span></div>' + pick('server', '', r.server);
  for (const a of r.accounts) {
    const key = `a:${a.name}`;
    const all = { ...r.server, ...a.set };
    html += row(key, a.name, `<small>(${a.chars.length})</small>`, a.set);
    if (altOpen === key) html += pick('account', a.name, a.set, r.server);
    for (const c of a.chars) {
      const ck = `c:${c.id}`;
      html += row(ck, c.name, `<small>${c.level} ур. · <span>${esc(c.class)}</span></small>`, c.set, ' alt-char');
      if (altOpen === ck) html += pick('char', String(c.id), c.set, all, a.set.summon === false);
    }
  }
  box.innerHTML = html;
  box.querySelectorAll('[data-alt]').forEach((b) => (b.onclick = () => { altOpen = altOpen === b.dataset.alt ? null : b.dataset.alt; renderAlts(); }));
  box.querySelectorAll('select').forEach((s) => (s.onchange = async () => {
    const res = await api.set_alts(id, s.dataset.scope, s.dataset.target, s.dataset.field, s.value === '' ? null : s.value === '1');
    if (!res.ok) toast(res.error, true);
    renderAlts();
  }));
}

async function renderChars() {
  renderAlts();
  const box = $('chars');
  box.innerHTML = '<div class="empty">Загружаю…</div>';
  const r = await api.characters(selected);
  if (!r.ok) { box.innerHTML = `<div class="note">${esc(r.error)}</div>`; return; }
  if (!r.items.length) { box.innerHTML = `<div class="note">Персонажей пока нет.${r.note ? ' ' + esc(r.note) : ''}</div>`; return; }
  box.innerHTML = r.note ? `<div class="note">${esc(r.note)}</div>` : '';
  for (const ch of r.items) {
    const row = document.createElement('div');
    row.className = 'list-row';
    row.innerHTML = `<span><span translate="no">${esc(ch.name)}</span> <small>${ch.online ? `· ${esc(ch.account)} · ${ch.level} ур. · в игре` : `· ${esc(ch.account)} · ${ch.level} ур.`}</small></span>`;
    if (r.readonly) { box.appendChild(row); continue; } // L2Solo: права не меняются, .admin открыт всем
    const sel = document.createElement('select');
    sel.innerHTML = Object.entries(r.levels).map(([lvl, n]) => `<option value="${lvl}"${+lvl === ch.access ? ' selected' : ''}>${esc(n)} (${lvl})</option>`).join('');
    sel.onchange = async () => {
      const res = await api.set_access(selected, ch.name, +sel.value);
      if (res.ok) toast(`${ch.name}: права обновлены.`); else { toast(res.error, true); renderChars(); }
    };
    row.appendChild(sel);
    box.appendChild(row);
  }
}

// ---------- Друзья: способы игры по сети (один на все хроники) ----------
// Способы — network.KINDS; «Выделенный сервер» — в планах: L2Hub поднимает сервер только на этом ПК.
const WAYS = [
  { kind: 'local', name: 'Только этот ПК', text: 'Друзья не подключатся: логин и гейм слушают 127.0.0.1.' },
  { kind: 'radmin', name: 'Radmin VPN', text: 'Своя сеть с именем и паролем, radmin-vpn.com. Проверено с пацанами.', site: 'radmin-vpn.com' },
  { kind: 'tailscale', name: 'Tailscale', text: 'Друзья входят в твою сеть по приглашению, tailscale.com.', site: 'tailscale.com' },
  { kind: 'zerotier', name: 'ZeroTier', text: 'Сеть по ID, участников одобряешь сам, zerotier.com.', site: 'zerotier.com' },
  { kind: 'lan', name: 'Локальная сеть', text: 'Друг в той же квартире: тот же Wi-Fi или роутер, без VPN.' },
  { kind: 'internet', name: 'Интернет', text: 'Без VPN-программ: друзья заходят на внешний адрес твоего роутера. Нужен белый адрес у провайдера и порты 2106 и 7777 на роутере — откроются по UPnP или пробрось вручную.' },
];
const HOWTO = {
  radmin: ['Поставь Radmin VPN (radmin-vpn.com), создай сеть — имя и пароль придумай. Здесь выбери Radmin VPN и перезапусти сервер. При первом запуске Windows спросит про брандмауэр для Java — разреши и для частных, и для общественных сетей (сеть Radmin Windows обычно считает общественной).',
    'Radmin VPN → «Присоединиться к сети» по имени и паролю от тебя.'],
  tailscale: ['Поставь Tailscale (tailscale.com), войди и пригласи друзей в свою сеть из админки Tailscale. Здесь выбери Tailscale и перезапусти сервер; брандмауэр для Java — разреши.',
    'Поставить Tailscale и войти по твоему приглашению.'],
  zerotier: ['Поставь ZeroTier One (zerotier.com), создай сеть в my.zerotier.com, подключись к ней и одобри друзей. Здесь выбери ZeroTier и перезапусти сервер; брандмауэр для Java — разреши.',
    'ZeroTier One → «Join New Network» по ID твоей сети; ждать, пока ты одобришь.'],
  lan: ['Здесь выбери локальную сеть и перезапусти сервер; брандмауэр для Java — разреши для частных сетей. Адрес этого ПК в сети может смениться после перезагрузки роутера — тогда выбери способ заново.',
    'Подключиться к тому же Wi-Fi или роутеру.'],
  internet: ['Нужен белый адрес у провайдера (часто платная услуга): с серым (CGNAT) снаружи не достучаться. Порты 2106 и 7777 L2Hub откроет на роутере по UPnP и проверит при каждом запуске сервера; нет UPnP — пробрось их в настройках роутера на адрес этого ПК в локальной сети. Брандмауэр для Java — разреши. Белый адрес у многих меняется — тогда включи способ заново и разошли новый L2.ini.',
    'Ничего ставить не нужно — только присланный L2.ini или клиент целиком. Играть с домашнего интернета: мобильный в части регионов пускает только по «белым спискам». Стоят Zapret или VPN — смотри README пакета.'],
};
let inetProbing = false;
// «Интернет»: спросить роутер по UPnP (~2 с) и перерисовать «Друзей».
async function probeInternet() {
  if (inetProbing) return;
  inetProbing = true;
  try { await api.internet_probe(); } finally { inetProbing = false; }
  renderFriends();
}
function internetCard(w, r, common) {
  const i = r.internet;
  const active = common && common.mode === 'friends' && common.kind === 'internet';
  const lan = r.lan.length ? r.lan.join(', ') : 'нет';
  const port = (n) => { const x = i?.ports?.[n]; return x ? `${n} ${x.open && x.mine ? '<span class="yes">✓</span>' : x.open ? `<span class="warnc">на ${esc(x.client)}</span>` : '<span class="no">закрыт</span>'}` : `${n}`; };
  const recheck = `<button class="sbtn" data-inet="probe"${inetProbing ? ' disabled' : ''}>${inetProbing ? 'Спрашиваю роутер…' : 'Проверить роутер'}</button>`;
  let status, btns = '';
  if (!i) {
    status = 'спрашиваю роутер по UPnP…';
    if (!inetProbing) setTimeout(probeInternet, 0);
  } else if (i.found && i.external && !i.grey) {
    status = `внешний адрес: <span class="w-cmd">${esc(i.external)}</span> · порты: ${Object.values(r.ports).map(port).join(', ')}`;
    const closed = Object.values(r.ports).some((n) => !(i.ports?.[n]?.open && i.ports?.[n]?.mine));
    btns = (active ? '<span class="way-on">выбрано</span>' + (closed ? ' <button class="sbtn primary" data-inet="open">Открыть порты</button>' : '')
      : `<button class="sbtn primary" data-way="friends" data-kind="internet" data-addr="${esc(i.external)}">Включить везде</button>`) + ' ' + recheck;
  } else if (i.found && i.grey) {
    status = `<span class="no">внешний адрес роутера ${esc(i.external || '?')} — ${esc(i.grey)}.</span>`;
    btns = recheck;
  } else {
    // Без UPnP: порты — руками в роутере, адрес — свой или через ipify.org (только по кнопке).
    const now = active ? common.address : '';
    const [pa, pb] = Object.values(r.ports);  // логин и гейм (network.PORTS); «и» — в шаблоне, не в подстановке
    status = `<span class="warnc">${esc(i.why || 'роутер не ответил')}.</span> Пробрось на роутере TCP ${pa} и ${pb} на адрес этого ПК: ${esc(lan)}.`
      + `<input id="inetAddr" class="field" style="margin-top:6px" placeholder="внешний адрес роутера" value="${esc(now)}" spellcheck="false">`;
    btns = (active ? '<span class="way-on">выбрано</span> ' : '') + `<button class="sbtn primary" data-inet="manual">${active ? 'Сменить адрес' : 'Включить везде'}</button>`
      + ' <button class="sbtn" data-inet="lookup" title="Сторонний сервис узнает твой адрес. Включённый VPN подменит его — выключи на время.">Узнать через ipify.org</button>'
      + ` ${recheck}`;
  }
  return `<div class="way${active ? ' on' : ''}${i && i.found && i.grey ? ' off' : ''}"><h4>${esc(w.name)}</h4><p>${esc(w.text)}</p><div class="way-st">${status}</div><div class="way-act">${btns}</div></div>`;
}
async function internetAction(what) {
  if (what === 'probe') return probeInternet();
  if (what === 'open') {
    const r = await api.internet_ports(true);
    if (!r.ok) return toast(`Порты не открылись: ${r.error}`, true);
    toast('Порты 2106 и 7777 открыты на роутере.');
    return renderFriends();
  }
  if (what === 'lookup') {
    const r = await api.internet_lookup();
    if (!r.ok) return toast(r.error, true);
    $('inetAddr').value = r.address;
    return toast(`ipify.org: ${r.address}. Проверь, что VPN выключен — иначе это адрес VPN.`);
  }
  if (what === 'manual') return setWay('friends', $('inetAddr').value.trim() || null, 'internet');
}
let netView = null;
let packChron = load('packChron');

async function renderFriends() {
  const r = await api.network_overview();
  netView = r;
  const mine = r.items.filter((x) => x.supported);
  const common = r.common;
  // Сейчас: один способ во всех хрониках или по-разному.
  let now;
  if (!mine.length) now = '<div class="note">Нет хроник, где можно настроить сеть.</div>';
  else if (common && common.mode === 'friends') now = `<b>${esc(common.label)}</b> · друзьям отдаётся <span class="w-cmd">${esc(common.address)}</span> · во всех хрониках`;
  else if (common && common.mode === 'local') now = '<b>Только этот ПК</b> · во всех хрониках. Выбери ниже, как друзья подключаются.';
  else now = '<b>Хроники настроены по-разному</b> — выбери способ ниже, он встанет во все.';
  const warn = mine.filter((x) => x.mode === 'friends' && !x.addressOk).length
    ? '<div class="note bad-text" style="margin-top:8px">У этого ПК сейчас нет адреса из настроек — сеть выключена или адрес сменился. Включи её или выбери способ заново.</div>' : '';
  const restart = mine.filter((x) => x.restartNeeded).map((x) => x.name);
  $('netNow').innerHTML = `<div class="netnow-in"><span class="dot ${common?.mode === 'friends' ? 'on' : ''}"></span><span>${now}</span></div>${warn}`
    + (restart.length ? `<div class="note bad-text" style="margin-top:8px">Сеть поменялась после запуска: перезапусти ${esc(restart.join(', '))}, чтобы применить.</div>` : '');
  // Карточки способов.
  const cards = WAYS.map((w) => {
    if (w.kind === 'internet') return internetCard(w, r, common);
    const found = r.candidates.filter((c) => c.kind === w.kind);
    const active = common && (w.kind === 'local' ? common.mode === 'local' : common.mode === 'friends' && common.kind === w.kind);
    let status, btns;
    if (w.kind === 'local') {
      status = 'всегда доступно';
      btns = active ? '<span class="way-on">выбрано</span>' : '<button class="sbtn" data-way="local">Выбрать</button>';
    } else if (!found.length) {
      status = `<span class="no">${w.site ? `не найден — поставь с ${esc(w.site)} и подключись к сети` : 'не найден — нет адаптера в частной сети'}</span>`;
      btns = '';
    } else {
      status = `адрес этого ПК: ${found.map((c) => `<span class="w-cmd" title="${esc(c.adapter)}">${esc(c.address)}</span>`).join(' ')}`;
      btns = found.map((c) => (active && common.address === c.address ? '<span class="way-on">выбрано</span>'
        : `<button class="sbtn primary" data-way="friends" data-kind="${w.kind}" data-addr="${esc(c.address)}">${found.length > 1 ? esc(c.address) : 'Включить везде'}</button>`)).join(' ');
    }
    return `<div class="way${active ? ' on' : ''}${!found.length && w.kind !== 'local' ? ' off' : ''}"><h4>${esc(w.name)}</h4><p>${esc(w.text)}</p><div class="way-st">${status}</div><div class="way-act">${btns}</div></div>`;
  }).join('') + `<div class="way plan"><h4>Выделенный сервер <span class="badge-plan">для богатых · в планах</span></h4>
    <p>Сервер круглосуточно на арендованной машине (VPS): друзья играют и без тебя. Нужно: аренда Windows-сервера, перенос хроники и базы, открытые порты 2106 и 7777, L2.ini друзьям с его адресом.</p>
    <div class="way-st">L2Hub пока поднимает сервер только на этом ПК.</div></div>`;
  $('netWays').innerHTML = cards;
  $('netWays').querySelectorAll('[data-way]').forEach((b) => (b.onclick = () => setWay(b.dataset.way, b.dataset.addr || null, b.dataset.kind || null)));
  $('netWays').querySelectorAll('[data-inet]').forEach((b) => (b.onclick = () => internetAction(b.dataset.inet)));
  // Хроники.
  $('netChrons').innerHTML = r.items.map((x) => {
    const st = !x.supported ? `<span class="no">${esc(x.why || 'не поддерживается')}</span>`
      : x.mode === 'other' ? '<span class="warnc">настроено вручную</span>'
        : x.restartNeeded ? '<span class="warnc">нужен перезапуск</span>' : '<span class="yes">✓</span>';
    const how = !x.supported ? '—' : x.mode === 'local' ? 'Только этот ПК' : x.mode === 'friends' ? `${esc(x.label)} · ${esc(x.address)}` : 'вручную';
    return `<div class="list-row"><span>${esc(x.name)}${x.running ? ' <small>· работает</small>' : ''}<small style="display:block">${how}</small></span>${st}</div>`;
  }).join('');
  // Для друзей: хроника, для которой собрать.
  const sel = $('packChron');
  if (!mine.some((x) => x.id === packChron)) packChron = (mine.find((x) => x.id === last.running) || mine.find((x) => x.id === selected) || mine[0])?.id;
  sel.innerHTML = mine.map((x) => `<option value="${x.id}"${x.id === packChron ? ' selected' : ''}>${esc(x.name)}</option>`).join('');
  const pc = mine.find((x) => x.id === packChron);
  // Способ или адрес сменились после сборки: такой файл другу не подойдёт.
  const stale = (address) => pc.mode === 'friends' && pc.address && address && address !== pc.address;
  $('friendIni').innerHTML = !pc ? '' : (pc.pack ? `<div class="note">Клиент целиком: ${esc(pc.pack.path)} · ${mb(pc.pack.size)} · ${esc(pc.pack.time)}.</div>` : '<div class="note">Клиент целиком ещё не собран.</div>')
    + (pc.pack && stale(pc.pack.address) ? `<div class="note bad-text">В этом архиве адрес ${esc(pc.pack.address)}, а друзья сейчас подключаются на ${esc(pc.address)}: другу он не подойдёт, собери заново.</div>` : '')
    + (pc.friendIni ? `<div class="note">${pc.friendIni.endsWith('L2Hub.ini')
      ? `${esc(pc.friendIni.split('\\').pop())}: ${esc(pc.friendIni)} — друзьям в ${esc(pc.clientDir)}\\${esc(pc.friendIni.split('\\').pop())} их клиента (клиент 4game: запуск — ${esc(pc.clientExe)} -INI=.\\L2Hub.ini).`
      : `${esc(pc.friendIni.split('\\').pop())}: ${esc(pc.friendIni)} — друзьям в ${esc(pc.clientDir)}\\${esc(pc.friendIni.split('\\').pop())} их клиента, с заменой.`}</div>` : '')
    + (pc.friendIni && stale(pc.friendIniAddress) ? `<div class="note bad-text">В этом файле адрес ${esc(pc.friendIniAddress)}, а друзья сейчас подключаются на ${esc(pc.address)}: другу он не подойдёт, собери заново.</div>` : '');
  // Как подключить — под выбранный способ.
  const kind = common?.mode === 'friends' ? common.kind : pc?.mode === 'friends' ? pc.kind : null;
  const how = HOWTO[kind];
  $('netHowTo').innerHTML = how
    ? `<div class="note"><b>Ты.</b> ${esc(how[0])} Собери L2.ini или клиент целиком и отправь друзьям.</div>
       <div class="note"><b>Друзья.</b> ${esc(how[1])} Клиент — той же хроники и с той же системой, что у тебя; присланный L2.ini — с заменой в папку системы клиента (свой сохранить рядом). Аккаунт создаётся сам при первом входе — логин и пароль любые новые.</div>`
    : '<div class="note">Выбери способ выше — здесь появится, что сделать тебе и друзьям.</div>';
  renderPlayers();
}
// Кто играет: аккаунты живых игроков из баз всех хроник, что сейчас видно (Api.players), — без зашитых имён.
async function renderPlayers() {
  const r = await api.players();
  const ago = (ms) => {
    if (!ms) return '';
    const min = Math.round((Date.now() - ms) / 60000);
    return min < 2 ? 'только что' : min < 60 ? `${min} мин назад` : min < 48 * 60 ? `${Math.round(min / 60)} ч назад` : `${Math.round(min / 1440)} дн назад`;
  };
  const rows = r.items.map((a) => {
    const chars = a.chars.map((ch) => `${ch.online ? '<b translate="no">' : '<span translate="no">'}${esc(ch.name)} ${ch.level}${ch.online ? '</b>' : '</span>'} <small>${esc(ch.chron)}</small>`).join(' · ');
    const seen = a.online ? '<span class="yes">в игре</span>' : esc(ago(a.last));
    return `<div class="friend"><div class="ava">${esc(a.account.slice(0, 1).toUpperCase())}</div>`
      + `<div class="who"><span translate="no">${esc(a.account)}</span><small>${chars}</small></div>`
      + `<div class="seen">${seen}${a.from ? `<small>${esc(a.from)}</small>` : ''}</div></div>`;
  }).join('');
  const hidden = r.hidden.length ? `<div class="note" style="margin-top:8px">Не видно — база выключена: ${esc(r.hidden.join(', '))}.</div>` : '';
  $('whoPlays').innerHTML = (rows || '<div class="note">Пока никто не заходил — или базы хроник выключены.</div>') + hidden;
}
async function setWay(mode, address, kind) {
  const r = await api.set_network_all(mode, address, kind);
  if (!r.ok) return toast(r.error, true);
  const restart = r.done.filter((x) => x.restart).map((x) => x.name);
  // «Интернет»: порты на роутере по UPnP — открылись или пробросить вручную.
  const ports = r.kind !== 'internet' || !r.ports ? '' : r.ports.ok ? ' Порты 2106 и 7777 открыты на роутере.'
    : ` Порты на роутере сами не открылись (${r.ports.error}) — пробрось 2106 и 7777 вручную.`;
  toast((mode === 'local' ? 'Только этот ПК — во всех хрониках.' : `${r.label}: ${r.address} — во всех хрониках.`)
    + ports + (restart.length ? ` Перезапусти ${restart.join(', ')}, чтобы применить.` : '')
    + (r.failed.length ? ` Не вышло: ${r.failed.map((x) => x.name).join(', ')}.` : ''), r.failed.length > 0 || (r.kind === 'internet' && r.ports && !r.ports.ok));
  renderFriends();
}
$('packChron').onchange = (e) => { packChron = e.target.value; store('packChron', packChron); renderFriends(); };
$('friendPackMake').onclick = () => packChron && call(api.make_client_pack(packChron));
$('friendIniMake').onclick = async () => {
  if (!packChron) return;
  const r = await api.make_friend_l2ini(packChron);
  if (!r.ok) return toast(r.error, true);
  toast(`${r.path.split('\\').pop()} для друзей собран.`);
  renderFriends();
};
$('friendDir').onclick = () => packChron && call(api.open_path(packChron, 'friends'));

// ---------- Бэкапы базы ----------
const BACKUPS_SHOWN = 12;
const mb = (n) => `${(n / 2 ** 20).toFixed(1).replace('.', ',')} МБ`;

async function renderBackups() {
  const box = $('backups');
  const r = await api.backup_list(selected);
  box.innerHTML = r.blocker ? `<div class="note">${esc(r.blocker)}</div>` : '';
  if (!r.items.length) box.insertAdjacentHTML('beforeend', '<div class="note">Бэкапов базы пока нет.</div>');
  for (const b of r.items.slice(0, BACKUPS_SHOWN)) {
    const row = document.createElement('div');
    row.className = 'list-row';
    row.innerHTML = `<span>${esc(b.when)} <small>· ${esc(b.labelText)} · ${mb(b.size)}</small></span>`;
    const btn = document.createElement('button');
    btn.className = 'sbtn';
    btn.textContent = 'Откатить';
    btn.onclick = () => restoreBackup(b);
    row.appendChild(btn);
    if (profiles[selected]?.type === 'mobius') row.appendChild(sbtn('В Корзину', () => trashBackup(b)));
    box.appendChild(row);
  }
  if (r.items.length > BACKUPS_SHOWN) box.insertAdjacentHTML('beforeend', `<div class="note">И ещё ${r.items.length - BACKUPS_SHOWN} — в папке бэкапов.</div>`);
  renderWipe();
  renderSpace();
}

function sbtn(text, onclick, cls = 'sbtn') {
  const b = document.createElement('button');
  b.className = cls;
  b.textContent = text;
  b.onclick = onclick;
  return b;
}

async function trashBackup(b) {
  if (!confirm(`Бэкап от ${b.when} (${b.labelText}, ${mb(b.size)}) — в Корзину?\n\nОткатить базу к нему будет нельзя, пока не вернёшь его из Корзины Windows.`)) return;
  await call(api.space_trash(selected, 'backups', [b.name]));
}

// Место на диске (space.py, docs/SPACE.md): что занимает хроника, что убрать в Корзину, переустановка базы и удаление хроники.
// Насовсем ничего не удаляется: файлы — в Корзину Windows, база перед сносом — в бэкап.
const sizeText = (n) => (n >= 2 ** 30 ? `${(n / 2 ** 30).toFixed(2).replace('.', ',')} ГБ` : mb(n));
const SPACE_WARN = {
  backups: 'Откатить базу к ним будет нельзя, пока не вернёшь их из Корзины.',
  configs: 'Это копии файлов настроек перед каждой правкой из окна и пересборкой. Сами настройки не меняются.',
  wipes: 'Это файлы старых миров после вайпов: откатить такой вайп будет нельзя.',
  friends: 'Это клиент, собранный для друзей. Собрать заново — во «Друзьях».',
};

async function renderSpace() {
  const box = $('spaceBox');
  const id = selected;
  box.innerHTML = '<div class="note" style="margin-top:14px"><b>Место на диске.</b> Считаю…</div>';
  const r = await api.space_state(id);
  if (id !== selected) return;
  if (!r.allowed) { box.innerHTML = ''; return; }
  const total = r.parts.reduce((s, x) => s + (x.size || 0), 0);
  box.innerHTML = `<div class="note" style="margin-top:14px"><b>Место на диске:</b> ${sizeText(total)}. Убранное лежит в Корзине Windows, база перед сносом уходит в бэкап.${r.blocker ? `<br>${esc(r.blocker)}` : ''}</div>`;
  for (const x of r.parts) {
    const row = document.createElement('div');
    row.className = 'list-row';
    const size = x.id === 'database' ? (x.size == null ? 'база выключена' : sizeText(x.size)) : x.exists ? sizeText(x.size) : 'нет';
    row.innerHTML = `<span>${esc(x.title)} <small>· ${size}${x.id === 'backups' && x.files ? ` · ${x.files} шт.` : ''}</small></span>`;
    let btn = null;
    if (x.id in SPACE_WARN && x.exists) btn = sbtn(x.id === 'backups' ? 'Все в Корзину' : 'В Корзину', () => askTrash(x));
    else if (x.id === 'database') btn = sbtn('Переустановить базу…', askReinstallDb, 'sbtn danger');
    else if (x.id === 'server') btn = sbtn('Удалить хронику…', () => askRemove(r), 'sbtn danger');
    if (btn) { btn.disabled = !!r.blocker; row.appendChild(btn); }
    box.appendChild(row);
  }
}

async function askTrash(x) {
  if (!confirm(`${x.title} (${sizeText(x.size)}) — в Корзину?\n\n${SPACE_WARN[x.id]} Вернуть можно из Корзины Windows.`)) return;
  await call(api.space_trash(selected, x.id));
}

async function askReinstallDb() {
  const name = nameOf(selected);
  const ok = await askModal({ title: `Переустановить базу ${esc(name)}?`, ok: 'Переустановить',
    body: `<p>База поставится заново из установщика сборки, как при первой установке: персонажи, кланы, предметы, пешки и <b>учётки</b> начнутся с нуля.</p>
      <p class="w-muted" style="font-size:13px">Сначала снимается бэкап «перед переустановкой базы»: вернуть всё можно кнопкой «Откатить» в «Бэкапах». Файлы мира вне базы (память мозгов, журналы модов) уйдут в Корзину. Настройки сервера и ключи мозгов останутся. Чтобы сохранить учётки, есть вайп мира выше.</p>
      <label style="display:block;margin:10px 0"><input type="checkbox" id="reinstallSure"> Понимаю, что учётки тоже начнутся с нуля</label>` });
  if (!ok) return;
  if (!$('reinstallSure').checked) return toast('Переустановка отменена: галочка не поставлена.', true);
  await call(api.space_reinstall_db(selected, selected));
}

async function askRemove(r) {
  const name = nameOf(selected);
  const part = (id) => r.parts.find((x) => x.id === id) || {};
  const ok = await askModal({ title: `Удалить хронику ${esc(name)}?`, ok: 'Удалить',
    body: `<p>Сервер (${sizeText(part('server').size || 0)}: исходники, сборка, папка server) и профиль хроники уйдут в Корзину. Поставить заново — кнопкой «Установить»: исходники скачаются и соберутся снова, папку клиента нужно будет указать заново.</p>
      <label style="display:block;margin:8px 0"><input type="checkbox" id="removeDb"> И базу мира (${part('database').size == null ? 'база выключена' : sizeText(part('database').size)}): перед сносом — бэкап «перед удалением хроники»</label>
      <label style="display:block;margin:8px 0"><input type="checkbox" id="removeBackups"> И бэкапы базы (${sizeText(part('backups').size || 0)}) — в Корзину</label>
      <p class="w-muted" style="font-size:13px">Без галочки «И базу» мир остаётся в MariaDB: после новой установки персонажи и пешки будут на месте. Копии настроек, старые миры и клиент для друзей не трогаются — их можно убрать здесь же по отдельности.</p>
      <label style="display:block;margin:10px 0"><input type="checkbox" id="removeSure"> Понимаю, что хроника уйдёт из списка до новой установки</label>` });
  if (!ok) return;
  if (!$('removeSure').checked) return toast('Удаление отменено: галочка не поставлена.', true);
  await call(api.space_remove(selected, selected, $('removeDb').checked, $('removeBackups').checked));
}

async function afterRemove(id) {
  const base = byId(id)?.base;
  catalog = await api.catalog();
  delete profiles[id];
  if (selected !== id) return;
  if (!byId(id)) { // свой мир и вариант есть в каталоге только через профиль: строки больше нет, стоять не на чем
    edits = {};
    return select(byId(base) ? base : 'ct26_highfive');
  }
  renderList();
  renderMain();
}

// Вайп мира Mobius (wipe.py, docs/WIPE.md): сначала холостой прогон, в окне подтверждения — что уйдёт и что останется.
async function renderWipe() {
  const box = $('wipeBox');
  const r = await api.wipe_state(selected);
  box.innerHTML = '';
  if (!r.allowed) return;
  box.innerHTML = `<div class="note" style="margin-top:10px"><b>Вайп мира.</b> Персонажи, кланы, предметы и пешки начнутся с нуля. Учётки, настройки сервера и ключи мозгов останутся. Перед вайпом снимается бэкап, он проверяется заливкой рядом, а откатить вайп можно здесь же.${r.blocker ? `<br>${esc(r.blocker)}` : ''}</div>
    <div class="row2" style="margin:10px 0 0"><button class="sbtn danger" id="wipeWorld" ${r.blocker ? 'disabled' : ''}>Вайпнуть мир…</button></div>`;
  $('wipeWorld').onclick = askWipe;
  for (const m of r.wipes) {
    const row = document.createElement('div');
    row.className = 'list-row';
    row.innerHTML = `<span>Вайп ${esc(m.stamp)} <small>· старый мир — ${esc(m.backup)}</small></span>`;
    const btn = document.createElement('button');
    btn.className = 'sbtn';
    btn.textContent = 'Откатить вайп';
    btn.disabled = !!r.blocker;
    btn.onclick = () => askWipeUndo(m);
    row.appendChild(btn);
    box.appendChild(row);
  }
}

async function askWipe() {
  const id = selected; // пока идёт предпросмотр, в списке можно щёлкнуть другой мир
  const name = nameOf(id);
  const b = $('wipeWorld');
  b.disabled = true;
  b.textContent = 'Считаю…';
  const pre = await api.wipe_preview(id);
  b.disabled = false;
  b.textContent = 'Вайпнуть мир…';
  if (id !== selected) return;
  if (!pre.ok) return toast(pre.error, true);
  if (pre.blocker) return toast(pre.blocker, true);
  if (pre.leftover) return toast('Остался прерванный вайп: сначала откати его.', true);
  const n = (t) => pre.before[t] || 0;
  const names = pre.people.slice(0, 8).map((x) => `${esc(x[0])} (${esc(x[1])})`).join(', ');
  const ok = await askModal({ title: `Вайпнуть мир ${esc(name)}?`, ok: 'Вайпнуть',
    body: `<p>Людей: <b>${pre.people.length}</b>${names ? ` — ${names}${pre.people.length > 8 ? '…' : ''}` : ''}.<br>Пешек и прочих фантомов: <b>${n('characters') - pre.people.length}</b>. Кланов: <b>${n('clan_data')}</b>. Предметов: <b>${n('items')}</b>.</p>
      <p class="w-muted" style="font-size:13px">Останутся учётки, настройки сервера, журналы, ключи мозгов и бэкапы. Старый мир уйдёт в бэкап «перед вайпом», файлы мира — в папку вайпа; откат — кнопкой в «Бэкапах».${pre.schema.length ? ` <span>Столбцы базы станут как в установщике: ${pre.schema.length}.</span>` : ''}</p>
      <label style="display:block;margin:10px 0"><input type="checkbox" id="wipeSure"> Понимаю, что мир начнётся с нуля</label>` });
  if (!ok) return;
  if (!$('wipeSure').checked) return toast('Вайп отменён: галочка не поставлена.', true);
  await call(api.wipe_world(id, id));
}

async function askWipeUndo(m) {
  const ok = await askModal({ title: `Откатить вайп ${esc(m.stamp)}?`, ok: 'Откатить',
    body: `<p>Мир вернётся к бэкапу ${esc(m.backup)}.</p><p class="w-muted" style="font-size:13px">Новый мир не пропадёт: база уйдёт в бэкап «перед откатом», файлы — в папку вайпа. Учётки вернутся такими, какими были перед вайпом.</p>` });
  if (ok) await call(api.wipe_undo(selected, m.stamp, selected));
}

async function restoreBackup(b) {
  const name = nameOf(selected);
  if (!confirm(`Откатить базу ${name} к бэкапу от ${b.when} (${b.labelText})?\n\nТекущая база сначала сохранится бэкапом «перед откатом».`)) return;
  await call(api.restore_backup(selected, b.name));
}
$('backupNow').onclick = () => call(api.make_backup(selected));

// ---------- Настройки ----------
let KEYS = {};
let FILES = [];
let edits = {};
let curFile = 'game/Rates.ini';
let onlyChanged = false;
let keyQuery = '';

const valOf = (k) => (k.id in edits ? edits[k.id] : k.value);
const norm = (v) => String(v ?? '').trim().toLowerCase().replace(/\.0*$/, '');
const isNonDefault = (k) => k.default !== null && k.default !== undefined && !/[a-zа-я]{4,}\s/i.test(k.default) && norm(k.value) !== norm(k.default);
const findKey = (name, part = 'game') => Object.values(KEYS).find((k) => k.key === name && k.part === part);


// Подсказки ключей — комментарии ini. Наши — по-русски, в английском окне их перевод лежит отдельно (ui/i18n/keys_en.js).
function englishHints(files, hints) {
  for (const f of files) for (const s of f.sections) {
    for (const k of s.keys) k.description = hints[`${f.file}:${k.key}`]?.[1] || k.description;
    s.title = hints[`${f.file}#${s.title}`]?.[1] || s.title;
  }
}

async function loadSchema() {
  const id = selected;
  const schema = await api.settings_schema(id);
  if (id !== selected) return;
  FILES = [...schema.game.map((f) => ({ ...f, part: 'game' })), ...schema.login.map((f) => ({ ...f, part: 'login' }))];
  if (window.L2I18N?.lang === 'en') englishHints(FILES, window.L2_KEYS_EN || {});
  KEYS = {};
  for (const f of FILES) for (const s of f.sections) for (const k of s.keys) {
    const id = `${f.part}/${f.file}/${k.key}`;
    KEYS[id] = { ...k, id, file: f.file, part: f.part, section: s.title, group: f.group };
  }
  schemaFor = id;
  // Файл рейтов у сборок называется по-разному (Rates.ini, rates.properties): нет выбранного — открываем рейты или первый.
  if (!FILES.some((f) => `${f.part}/${f.file}` === curFile)) {
    const f = FILES.find((x) => x.part === 'game' && /^rates\./i.test(x.file)) || FILES[0];
    if (f) curFile = `${f.part}/${f.file}`;
  }
  $('allBadge').textContent = Object.keys(KEYS).length;
  $('keySearch').placeholder = `Поиск по ${Object.keys(KEYS).length} настройкам: имя или описание`;
  renderBasic(); renderFiles(); renderKeys(); renderNet(); updatePending();
  if (typeof gmShopRefresh === 'function') gmShopRefresh();
}

let schemaFor = null; // чьи ключи в KEYS
// Страница настроек нарисована (settings.js): её мир — выбранный, и ключи уже его — можно щёлкать.
window.settingsDrawn = (id) => { if (id === selected && id === schemaFor) $('viewSettings').inert = false; };

function setVal(k, v) {
  if (String(v) === String(k.value)) delete edits[k.id]; else edits[k.id] = String(v);
  updatePending();
}
function updatePending() {
  const n = Object.keys(edits).length;
  $('pendingInfo').textContent = !n ? 'Изменений нет.' : `Несохранённых правок: ${n}. ${settingsTiming(selected, Object.keys(edits).map(id => KEYS[id]).filter(Boolean))}`;
  $('viewFoot').hidden = !n;
}

function control(k, onChange) {
  const v = valOf(k);
  if (k.secret) { const s = document.createElement('span'); s.className = 'kv-secret'; s.textContent = 'правит лаунчер'; return s; }
  if (k.type === 'bool') {
    const b = document.createElement('button');
    b.className = 'switch'; b.setAttribute('role', 'switch');
    b.setAttribute('aria-checked', String(v).toLowerCase() === 'true');
    b.onclick = () => { const nv = b.getAttribute('aria-checked') !== 'true'; b.setAttribute('aria-checked', nv); setVal(k, nv ? 'True' : 'False'); onChange && onChange(); };
    return b;
  }
  const i = document.createElement('input');
  i.className = 'field'; i.value = v;
  i.oninput = () => { setVal(k, i.value); onChange && onChange(); };
  return i;
}

// Календарь сезонных событий и расписание PvP-ивентов (Api.event_calendar, modes.calendar, L2HubEvents.ini):
// окно каждого события полосой на год и строкой «дд ММ-дд ММ»; PvpEvents — выключателем выше, здесь его нет.
const DAYS_IN = [31, 28, 31, 30, 31, 30, 31, 31, 30, 31, 30, 31];
const dayOfYear = (d, m) => DAYS_IN.slice(0, m - 1).reduce((s, x) => s + x, 0) + d - 1;
const WINDOW_RE = /^(\d{2}) (\d{2})(?: \d{4})?(?: (?:[01]\d|2[0-3]):[0-5]\d)?-(\d{2}) (\d{2})(?: \d{4})?(?: (?:[01]\d|2[0-3]):[0-5]\d)?$/;
const calendarDrafts = {};
const windowOk = (v) => { const m = WINDOW_RE.exec(v); return v === '' || /^off$/i.test(v) || (!!m && +m[1] >= 1 && +m[1] <= 31 && +m[2] >= 1 && +m[2] <= 12 && +m[3] >= 1 && +m[3] <= 31 && +m[4] >= 1 && +m[4] <= 12); };
function calBar(v) {
  const m = WINDOW_RE.exec(v || '');
  if (!m) return `<div class="cal-bar ${/^off$/i.test(v || '') ? 'off' : 'def'}" title="${/^off$/i.test(v || '') ? 'выключено' : 'как в config.xml события'}"></div>`;
  const a = dayOfYear(+m[1], +m[2]), b = dayOfYear(+m[3], +m[4]);
  const seg = (x, y) => `<i style="left:${(x / 365 * 100).toFixed(2)}%;width:${Math.max(0.8, (y - x) / 365 * 100).toFixed(2)}%"></i>`;
  const [start, end] = v.split('-');
  const datePart = (stamp) => stamp.replace(/ \d{2}:\d{2}$/, '');
  const sameDayWithTime = a === b && datePart(start) === datePart(end) && end > start;
  return `<div class="cal-bar">${b > a || sameDayWithTime ? seg(a, b) : seg(a, 365) + (b > 0 ? seg(0, b) : '')}</div>`;
}
async function renderCalendar(host, id, section = 'all') {
  const r = await api.event_calendar(id).catch(() => null);
  if (id !== selected || !host.isConnected || !r?.ok) return;
  if (section !== 'all') {
    if (section !== 'seasonal') r.events = [];
    r.pvp = Object.fromEntries(Object.entries(r.pvp).filter(([key]) => section === 'pvp' ? !/^(Elpies|Rabbits|Race)/.test(key) : section !== 'seasonal' && key.toLowerCase().startsWith(section)));
  }
  const name = (e) => { const i = e.note.indexOf(':'); return i > 0 && i < 40 ? [e.note.slice(0, i), e.note.slice(i + 1).trim()] : [e.key, e.note]; };
  const rows = r.events.map((e) => { const [n, d] = name(e); return `<div class="cal-row"><div class="cal-name" title="${esc(e.key)}: ${esc(e.note)}">${esc(n)}<small>${esc(d || e.key)}</small></div>
    ${calBar(e.value)}<input class="field cal-in" aria-label="${esc(n)}" data-cal="${esc(e.key)}" data-was="${esc(e.value)}" value="${esc(e.value)}" placeholder="как в Mobius" spellcheck="false"></div>`; }).join('');
  const PVP = { PvpOnlyWithPlayers: 'Только при живом игроке', PvpMinLevel: 'Минимальный уровень', TvTMinParticipants: 'TvT — минимум участников', TvTMaxParticipants: 'TvT — всего мест', TvTReservedSlots: 'TvT — места живым игрокам', TvTFightMinutes: 'TvT — бой, минут', PvpRegistrationMinutes: 'PvP — запись, минут', CtFFightMinutes: 'CtF — бой, минут', DeathmatchFightMinutes: 'Deathmatch — бой, минут', TvT: 'TvT — расписание', Deathmatch: 'Deathmatch — расписание', CtF: 'CtF — расписание', PvpLevelGap: 'Разница уровней участников', PvpRewardMobs: 'Базовая награда, эквивалент мобов', PvpRewardWinnerFactor: 'Множитель награды победителя', PvpRewardScrolls: 'Свитки победителям', PvpRewardMedals: 'Медали за полный бой', PvpRewardMedalItem: 'Предмет медали' };
  const ELP = { ElpiesSchedule: 'Расписание', ElpiesMinutes: 'Длительность, мин', ElpiesOnlyWithPlayers: 'Только при живом игроке' };
  const RABBITS = { RabbitsSchedule: 'Расписание', RabbitsMinutes: 'Длительность, мин', RabbitsOnlyWithPlayers: 'Только при живом игроке' };
  const RACE = { RaceSchedule: 'Расписание', RaceRegistrationMinutes: 'Запись, мин', RaceMinutes: 'На бег, мин', RaceOnlyWithPlayers: 'Только при живом игроке' };
  const TOWN = { Elpies: ['Нашествие эльпи', 'Расписание нашествия эльпи', ELP], Rabbits: ['Кролики и сундуки', 'Расписание кроликов', RABBITS], Race: ['Забег', 'Расписание забега', RACE] };
  const team = (r.tvt?.events || []).filter((ev) => r.pvp[ev]);  // у этих ивентов свои карточки
  const rowsOf = (labels) => Object.entries(labels).filter(([k]) => r.pvp[k] && !team.some((ev) => k.startsWith(ev))).map(([k, t]) => { const x = r.pvp[k];
    const input = x.type === 'bool' ? `<select class="field cal-in" data-cal="${k}" data-was="${esc(x.value)}"><option${x.value === 'True' ? ' selected' : ''}>True</option><option${x.value === 'False' ? ' selected' : ''}>False</option></select>`
      : `<input class="field cal-in" data-cal="${k}" data-was="${esc(x.value)}" value="${esc(x.value)}" placeholder="${x.type === 'cron' ? 'не проводить' : ''}" spellcheck="false">`;
    return `<div class="cal-row pvp"><div class="cal-name">${t}<small>${esc(x.note || (x.type === 'cron' ? 'минуты часы день месяц день_недели' : ''))}</small></div><div></div>${input}</div>`; }).join('');
  const pvp = rowsOf(PVP);
  const town = Object.entries(TOWN).map(([ev, [title, , labels]]) => { const rows = rowsOf(labels); return rows && `<div class="mode-group">${title}</div><div class="phint town-next" data-town="${ev}"></div>${rows}`; }).join('');
  const card = document.createElement('div');
  card.className = 'card wide cal-card';
  card.innerHTML = `<h3>${esc(section === 'pvp' ? 'Расписание и награды PvP' : Object.entries(TOWN).find(([ev]) => ev.toLowerCase() === section)?.[1][1] || 'Календарь событий')}</h3>
    ${r.events.length ? `<div class="note">Окно — «дд ММ-дд ММ» каждый год (конец — начало указанного дня; конец не позже начала — через Новый год, «01 01-01 01» — весь год), «дд ММ гггг-дд ММ гггг» — один раз, Off — выключено, пусто — как в Mobius. Действует со следующего запуска гейма.</div>
    <div class="cal-row cal-head"><div></div><div class="cal-months">${(window.L2I18N?.lang === 'en' ? 'JFMAMJJASOND' : 'ЯФМАМИИАСОНД').split('').map((c) => `<span>${c}</span>`).join('')}</div><div></div></div>` : '<p class="phint">Изменения расписания применяются после перезапуска сервера.</p>'}
    ${rows}${team.length ? `${team.map((ev) => tvtCard(r, ev)).join('')}<details class="tvt-other"><summary>${team.length > 1 ? 'Общие правила PvP' : 'Общие правила PvP, Deathmatch и CtF'}</summary>${pvp}</details>` : pvp ? `<div class="mode-group">PvP-ивенты</div>${pvp}` : ''}${town}
    <div class="cal-foot"><span class="cal-state" id="calState"></span><button class="sbtn" id="calReset" disabled>Отменить</button><button class="sbtn primary" id="calSave" disabled>${esc(r.events.length ? 'Сохранить календарь' : 'Сохранить расписание')}</button></div>`;
  host.querySelector('.cal-card')?.remove();
  host.appendChild(card);
  const inputs = [...card.querySelectorAll('[data-cal]')];
  inputs.filter(i => i.closest('.cal-row')).forEach((i) => { i.setAttribute('aria-label', i.closest('.cal-row').querySelector('.cal-name').childNodes[0].textContent); });
  const updateTvt = team.length ? bindTvt(card, r, id) : null;
  // Ближайший старт мирного ивента и что ему помешает. Участников набирать не надо: хватает одного игрока.
  const updateTown = () => card.querySelectorAll('[data-town]').forEach((box) => {
    const ev = box.dataset.town;
    const raw = (key) => card.querySelector(`[data-cal="${ev}${key}"]`)?.value.trim() ?? r.pvp[ev + key]?.value ?? '';
    const pattern = raw('Schedule'), next = pattern && tvtNext(pattern), enabled = /^true$/i.test(r.pvp[ev]?.value || '');
    const line = (text) => { const p = document.createElement('div'); p.textContent = text; return p; };
    const parts = [townForecast(pattern, enabled, next, (+raw('RegistrationMinutes') || 0) + (+raw('Minutes') || 0))];
    if (enabled && next) {
      const when = line('Ближайший старт: '), b = document.createElement('b');
      b.textContent = new Intl.DateTimeFormat(window.L2I18N?.lang === 'en' ? 'en-GB' : 'ru-RU', { day: '2-digit', month: '2-digit', hour: '2-digit', minute: '2-digit', hourCycle: 'h23' }).format(next);
      when.append(b);
      box.replaceChildren(when, line(/^false$/i.test(raw('OnlyWithPlayers')) ? 'Начнётся и без игроков в мире.' : 'Без игрока в мире старт пропускается. Хватает одного, набирать участников не нужно.'), ...parts.filter(Boolean).map(line));
    } else box.replaceChildren(...parts.filter(Boolean).map(line));
  });
  const draft = calendarDrafts[id] ||= {};
  let saving = false;
  inputs.forEach((i) => { if (i.dataset.cal in draft) i.value = draft[i.dataset.cal]; });
  const changed = () => inputs.filter((i) => i.value.trim() !== i.dataset.was);
  const sync = () => {
    let bad = 0;
    inputs.forEach((i) => {
      const isWin = !(i.dataset.cal in r.pvp);
      const ok = isWin ? windowOk(i.value.trim()) : i.validity.valid;
      i.classList.toggle('bad', !ok);
      i.classList.toggle('chg', i.value.trim() !== i.dataset.was);
      if (i.value.trim() !== i.dataset.was) draft[i.dataset.cal] = i.value.trim(); else delete draft[i.dataset.cal];
      if (!ok) bad++;
      if (isWin && ok) i.previousElementSibling.outerHTML = calBar(i.value.trim());
    });
    if (updateTvt) updateTvt();
    updateTown();
    const n = changed().length;
    card.querySelector('#calSave').disabled = saving || !n || bad > 0;
    card.querySelector('#calReset').disabled = !n;
    card.querySelector('#calState').textContent = bad ? (team.length ? 'Проверьте выделенные поля.' : `ошибок в окнах: ${bad}`) : n ? `изменено: ${n}` : '';
  };
  inputs.forEach((i) => (i.oninput = i.onchange = sync));
  sync();
  card.querySelector('#calReset').onclick = () => { inputs.forEach((i) => (i.value = i.dataset.was)); sync(); };
  card.querySelector('#calSave').onclick = async () => {
    const values = Object.fromEntries(changed().map((i) => [i.dataset.cal, i.value.trim()]));
    saving = true; sync();
    let res;
    try { res = await api.save_calendar(id, values); } catch (e) { res = {ok: false, error: String(e?.message || e)}; }
    saving = false;
    if (!res.ok) { sync(); return toast(res.error, true); }
    // Обновляем текущую форму без запоздалой перерисовки, которая могла стереть следующую правку.
    inputs.forEach((i) => {
      if (!(i.dataset.cal in values)) return;
      i.dataset.was = values[i.dataset.cal];
      const k = Object.values(KEYS).find((k) => k.file.endsWith('L2HubEvents.ini') && k.key === i.dataset.cal);
      if (id === selected && k) k.value = i.dataset.was;
    });
    sync();
    toast(res.restart ? `Календарь: правок ${res.changed} — после перезапуска гейма. Прежний файл — в бэкапе конфигов.`
      : `Календарь: правок ${res.changed}. Прежний файл — в бэкапе конфигов.`);
    // Те же ключи L2HubEvents.ini стоят выключателями на страницах (PvP-ивенты, эльпи): схема перечитывается, черновики правок — в calendarDrafts.
    if (id === selected) window.renderBasic?.();
  };
}

function renderFiles() {
  const box = $('files');
  box.innerHTML = '';
  const groups = [['Основные', (f) => f.part === 'game' && f.group === 'Core'], ['Кастомные фичи', (f) => f.part === 'game' && f.group === 'Custom'], ['Логин-сервер', (f) => f.part === 'login']];
  for (const [title, pred] of groups) {
    const files = FILES.filter(pred);
    if (!files.length) continue;
    box.insertAdjacentHTML('beforeend', `<div class="grp">${title}</div>`);
    for (const f of files) {
      const id = `${f.part}/${f.file}`;
      const ks = Object.values(KEYS).filter((k) => k.part === f.part && k.file === f.file);
      const pending = ks.filter((k) => k.id in edits).length;
      const b = document.createElement('button');
      b.className = 'fileb' + (id === curFile && !keyQuery ? ' on' : '');
      b.innerHTML = `${esc(f.file.replace(/\.(ini|properties)$/, ''))}${pending ? `<span class="chg">● ${pending}</span>` : ''}<span class="c">${ks.length}</span>`;
      b.onclick = () => { curFile = id; keyQuery = ''; $('keySearch').value = ''; renderFiles(); renderKeys(); };
      box.appendChild(b);
    }
  }
}

function renderKeys() {
  const box = $('keysList');
  box.innerHTML = '';
  const q = keyQuery.trim().toLowerCase();
  let list = Object.values(KEYS).filter((k) => (q ? `${k.key} ${k.description}`.toLowerCase().includes(q) : `${k.part}/${k.file}` === curFile));
  if (onlyChanged) list = list.filter((k) => isNonDefault(k) || k.id in edits);
  if (!list.length) { box.innerHTML = '<div class="empty">Ничего не нашлось.</div>'; return; }
  const shown = list.slice(0, 250);
  let sec = null;
  for (const k of shown) {
    const head = q ? `${k.part === 'login' ? 'Логин · ' : ''}${k.file}` : k.section;
    if (head !== sec) { sec = head; if (head) box.insertAdjacentHTML('beforeend', `<div class="sec-title">${esc(head)}</div>`); }
    const row = document.createElement('div');
    const mark = () => { row.className = 'kv' + (isNonDefault(k) ? ' changed' : '') + (k.id in edits ? ' edited' : ''); };
    mark();
    const left = document.createElement('div');
    // «не сохранено» — элементом, а не content в CSS: так его видит английский переводчик окна (виден у .kv.edited).
    left.innerHTML = `<div class="k">${esc(k.key)}${q ? `<span class="f"> · ${esc(k.file)}</span>` : ''}<span class="unsaved">не сохранено</span></div>${k.description ? `<div class="d">${esc(k.description)}</div>` : ''}${k.default != null ? `<div class="dv">по умолчанию: ${esc(k.default)}</div>` : ''}`;
    const ctl = document.createElement('div');
    ctl.appendChild(control(k, () => { mark(); renderFiles(); }));
    const rst = document.createElement('button');
    rst.className = 'reset';
    rst.title = k.id in edits ? 'Отменить правку' : 'Вернуть по умолчанию';
    rst.innerHTML = '<svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2"><path d="M4 12a8 8 0 1 0 2.3-5.7M4 4v5h5"/></svg>';
    rst.onclick = () => {
      if (k.id in edits) delete edits[k.id];
      else if (k.default != null) setVal(k, k.default);
      updatePending(); renderKeys(); renderFiles();
    };
    row.append(left, ctl, rst);
    box.appendChild(row);
  }
  if (list.length > shown.length) box.insertAdjacentHTML('beforeend', `<div class="empty">Показано ${shown.length} из ${list.length}. Уточни поиск.</div>`);
}
$('keySearch').oninput = (e) => { keyQuery = e.target.value; renderFiles(); renderKeys(); };
$('onlyChanged').onclick = (e) => { onlyChanged = !onlyChanged; e.currentTarget.setAttribute('aria-checked', onlyChanged); renderKeys(); };

function renderNet() {
  const p = profiles[selected];
  const rows = (pairs) => pairs.map(([a, b]) => `<div class="kvline"><span>${a}</span><span>${esc(b)}</span></div>`).join('');
  $('net').innerHTML = `
    <div class="card"><h3>Клиент</h3>${rows([['Папка', p.client.path], ['Запуск', p.client.exe], ['Система', p.client.system || '—'], ['Протокол', p.client.protocol || '—']])}
      <div class="row2"><button class="sbtn" data-path2="client">Открыть папку клиента</button></div></div>
    <div class="card"><h3>Сервер</h3>${rows([['Сборка', p.build], ['Папка', p.server], ['База', p.database], ['Порты', `логин ${p.ports.login}, гейм ${p.ports.game}, база ${p.ports.db}`]])}
      <div class="row2"><button class="sbtn" data-path2="config">Открыть конфиги</button></div></div>
    <div class="card wide" id="langCard" hidden></div>
    <div class="card wide"><h3>Как поменять</h3><div class="note">Папку клиента — кнопкой ниже или «указать» в шапке хроники. Игра с друзьями — раздел «Друзья». Всё остальное — профиль хроники <span style="font-family:var(--mono)">profiles\\${esc(selected)}.json</span>.</div>
      <div class="row2"><button class="sbtn" id="netPick">Указать другую папку клиента…</button></div></div>`;
  $('net').querySelectorAll('[data-path2]').forEach((b) => (b.onclick = () => call(api.open_path(selected, b.dataset.path2))));
  $('netPick').onclick = () => pickClient(selected);
  renderLang(selected);
  renderFresh(selected);
}

// Свежесть сборки Mobius (Api.mobius_freshness): закреплённый коммит против master — строкой в карточке «Сервер».
async function renderFresh(id) {
  const r = await api.mobius_freshness(id).catch(() => null);
  const card = [...document.querySelectorAll('#net .card')].find((c) => c.querySelector('h3')?.textContent === 'Сервер');
  if (id !== selected || !card || !r || (r.ok && !r.supported)) return;
  const text = !r.ok ? esc(r.error) : !r.behind ? `свежая — ${esc(r.pinned.date || r.pinned.commit)}`
    : `закреплена ${esc(r.pinned.date || r.pinned.commit)}, в master новее на ${r.behind >= 100 ? '100+' : r.behind} коммит(ов) — ${esc(r.latest.date)}`;
  const line = document.createElement('div');
  line.className = 'kvline';
  line.title = r.ok && r.behind ? 'Обновление сборки — пока через агента: наши патчи и врезки фантомов проверяются на новом коммите.' : '';
  line.innerHTML = `<span>Mobius</span><span>${text}</span>`;
  card.querySelector('.row2')?.before(line);
}

async function chooseRussianClient(id, canImport, importOnly = false) {
  const intro = importOnly ? '' : '<p>Лаунчер создаст отдельную папку system_ru для ввода кириллицей. Переключить язык можно в разделе «Клиент и сеть».</p>';
  const files = canImport ? `${importOnly ? '' : '<p>Если пропустить этот шаг, тексты меню останутся английскими.</p>'}
    <label for="ruFolder">Папка с русскими DAT от Essence 542</label>
    <div class="row2"><input id="ruFolder" class="field" style="flex:1"><button class="sbtn" id="ruPick">Выбрать…</button></div>
    <p>Если в system_ru уже есть перевод, несовместимые таблицы будут заменены штатными и могут вернуться к английскому. Лаунчер сохранит заменённые файлы в резервной копии.</p>`
    : '<p>Тексты меню останутся английскими.</p>';
  const asked = askModal({ title: importOnly ? 'Подключить русские тексты' : 'Русский в клиенте?', ok: importOnly ? 'Подключить' : 'Сделать русский', body: intro + files });
  const folder = canImport ? $('ruFolder') : null;
  if (folder) $('ruPick').onclick = async () => {
    const r = await api.pick_folder();
    if (r.ok) folder.value = r.path;
    else if (!r.cancelled) toast(r.error, true);
  };
  if (!await asked) return;
  const source = folder?.value.trim();
  if (importOnly && !source) return toast('Укажи папку с русскими DAT от Essence 542.', true);
  const r = await api.set_client_language(id, 'ru', source || null);
  if (!r.ok) return toast(r.error, true);
  await poll();
}

function showClientImport(result, error) {
  const notice = error ? `<p>${esc(error)}</p>` : '';
  const skipped = result.skipped.map(([name, reason]) => `<li><b>${esc(name)}</b> · <span>${esc(reason)}</span></li>`).join('');
  const details = skipped ? `<details class="dat-import-details"><summary>Пропущенные таблицы</summary><ul>${skipped}</ul></details>` : '';
  askModal({ title: 'Импорт русских DAT', ok: 'Закрыть', cancel: false,
    body: `<p>Подключено таблиц: ${result.imported}</p>${notice}${details}` });
}

// Язык клиента 4game (Classic, Essence; Api.client_language, l2hub/clientsys.py): штатная system — английский (EU),
// system_ru — копия с языком Russia: ввод кириллицей; тексты русские, только если в неё положены тексты той же сборки.
async function renderLang(id) {
  const box = $('langCard');
  const r = await api.client_language(id).catch(() => null);
  if (id !== selected || !box || box !== $('langCard') || !r?.supported) return;
  box.hidden = false;
  const lang = r.current;
  if (r.h5) {
    // У High Five выбираем папку. Реальный язык меню зависит от установленного клиента.
    box.innerHTML = `<h3>Система клиента High Five</h3>
      <div class="row2"><button class="sbtn" id="h5Switch">${lang === 'en' ? 'Использовать system_ru' : 'Использовать system'}</button></div>`;
    $('h5Switch').onclick = () => switchClientSystem(id, lang === 'en' ? 'ru' : 'en');
    return;
  }
  box.innerHTML = `<h3>Язык клиента<span class="src">${lang === 'ru' ? 'system_ru' : 'system'}</span></h3>
    <div class="seg modes" id="langSeg"><button data-lang="ru" class="${lang === 'ru' ? 'on' : ''}">Русский</button><button data-lang="en" class="${lang === 'en' ? 'on' : ''}">English</button></div>
    <div class="note">${!r.client ? 'Сначала укажи папку клиента.' : lang === 'ru'
      ? 'Клиент запускается из system_ru. Язык меню зависит от текстов в этой папке.'
      : `Клиент запускается из штатной system (EU, английский). ${r.ruReady ? 'Русская system_ru уже есть — переключение мгновенное.' : 'Русский — лаунчер сделает system_ru, копию системы с языком Russia (штатная не меняется), это займёт минуту.'}`}</div>
    ${r.ruTextsSupported && r.client ? '<button class="sbtn" id="ruTexts">Подключить русские тексты…</button>' : ''}`;
  if ($('ruTexts')) $('ruTexts').onclick = () => chooseRussianClient(id, true, true);
  box.querySelectorAll('[data-lang]').forEach((b) => (b.onclick = async () => {
    if (b.dataset.lang === lang) return;
    if (b.dataset.lang === 'ru' && !r.ruReady) return chooseRussianClient(id, r.ruTextsSupported);
    await switchClientSystem(id, b.dataset.lang);
  }));
}

document.querySelectorAll('.tab').forEach((t) => (t.onclick = () => {
  document.querySelectorAll('.tab').forEach((x) => x.classList.toggle('on', x === t));
  document.querySelectorAll('.pane').forEach((p) => p.classList.toggle('on', p.id === 'pane-' + t.dataset.tab));
  if (t.dataset.tab === 'basic') renderBasic();
  if (t.dataset.tab === 'all') { renderFiles(); renderKeys(); }
}));
$('discardBtn').onclick = () => { edits = {}; renderBasic(); renderFiles(); renderKeys(); updatePending(); };
// Общая подсказка для «Всех ключей», выключателей, режимов и пресетов.
function gameOn(id) {
  const game = window.compsOf(id)?.game;
  return game ? game.state === 'on' || game.state === 'starting' : last.running === id;
}

function huntersTiming(id) {
  return gameOn(id) ? 'Сервер применит настройки в течение 10 секунд.' : 'Настройки вступят в силу при запуске сервера.';
}

function settingsTiming(id, list) {
  if (!gameOn(id)) return 'Настройки вступят в силу при запуске сервера.';
  const live = list.filter(s => s.file === 'PhantomHunters.ini' && !s.restart);
  if (!live.length) return 'Перезапусти сервер, чтобы применить настройки.';
  if (live.length === list.length) return huntersTiming(id);
  return 'Сервер прочитает PhantomHunters.ini в течение 10 секунд. Для остальных изменений может понадобиться перезапуск.';
}

$('saveBtn').onclick = async () => {
  const list = Object.entries(edits).map(([id, value]) => { const k = KEYS[id]; return { part: k.part, file: k.file, key: k.key, value }; });
  if (!list.length) return toast('Изменений нет.');
  const id = selected;
  const r = await api.save_settings(id, list);
  if (!r.ok) return toast(`Не сохранено: ${r.error}`, true);
  edits = {};
  await loadSchema();
  toast(`Сохранено ${r.saved} правок в ${r.files} файл(ах). ${settingsTiming(id, list)} Бэкап: ${r.backup}`);
};

// ---------- Окно ----------
$('wMin').onclick = () => (DEV ? toast('В браузере окно не сворачивается.') : api.minimize());
$('wMax').onclick = () => (DEV ? toast('В браузере окно не разворачивается.') : api.toggle_maximize());
// Двойной щелчок по шапке — развернуть или вернуть, как у обычного окна.
document.querySelector('.titlebar').addEventListener('dblclick', (e) => {
  if (e.target.closest('button') || DEV) return;
  api.toggle_maximize();
});
// Края безрамочного окна: тянет Python (winframe.start_resize), пока зажата кнопка мыши.
document.querySelectorAll('.rz').forEach((el) => (el.onpointerdown = (e) => {
  if (DEV || e.button !== 0) return;
  e.preventDefault();
  api.start_resize(el.dataset.rz);
}));
// Крестик: что делать — из настроек L2Hub (closeRunning / closeIdle); «ask» — окно с выбором.
// База без хроники («Только база», упавшая установка) — тоже «работает»: молча выйти значило бы бросить MariaDB.
$('wClose').onclick = async () => {
  if (await unfinishedStays()) return;
  if (await api.finishing()) return closeAs('exit');
  const running = (await api.running()) || (await api.db_alone());
  if (!running) return appSet.closeIdle === 'tray' ? closeAs('tray') : closeAs('exit');
  if (appSet.closeRunning === 'ask') return askClose();
  closeAs(appSet.closeRunning);
};
// Сборка, база, вайп, откат, установка: закрытое окно оборвало бы их посередине. Вернёт true — окно остаётся.
async function unfinishedStays() {
  const step = await api.unfinished();
  if (!step) return false;
  const yes = await askModal({ title: 'Работа ещё идёт', ok: 'Всё равно закрыть', no: 'Подождать',
    body: `<p>${esc(step)}</p><p>Закроешь сейчас — она оборвётся посередине, и сервер может не запуститься, пока не повторишь. Лучше подождать.</p>` });
  if (yes) api.close();
  return true;
}
// Окно выбора — и из трея («Выйти»), где спрашиваем всегда, что бы ни стояло в настройках.
async function askClose() {
  if (await unfinishedStays()) return;
  if (await api.finishing()) return closeAs('exit');
  const running = await api.running();
  const alone = running ? null : await api.db_alone();
  if (!running && !alone) return closeAs('exit');
  const gm = running && last.running === running && last.components ? last.components.game : null;
  const up = gm && gm.uptime_s ? ` ${fmtUptime(gm.uptime_s)}` : '';
  $('closeText').textContent = alone ? `${alone.engine} работает без сервера. Куда деть L2Hub?` : `${nameOf(running)} работает${up}. Куда деть L2Hub?`;
  $('cmRemember').checked = false;
  $('closeModal').classList.add('on');
}
window.askClose = askClose;
async function closeAs(kind) {
  if (DEV) return toast(`В браузере окно не закрывается (выбрано: ${kind}).`);
  if (kind === 'tray') {
    const r = await api.hide_to_tray();
    return r.ok ? null : toast(r.error, true);
  }
  if (kind === 'stop') {
    const running = await api.running();
    const r = running ? await api.stop(running) : (await api.db_alone()) ? await api.stop_db(selected) : null;
    if (r?.ok) {
      const id = running || selected;
      while (true) { await new Promise((r) => setTimeout(r, 700)); const s = await api.state(id); last = s; renderHealth(); if (!s.job || s.job.done) break; }
    } else if (r) return toast(r.error, true);
  }
  api.close();
}
async function closeChoice(kind) {
  if ($('cmRemember').checked) await saveApp({ closeRunning: kind });
  $('closeModal').classList.remove('on');
  closeAs(kind);
}
$('cmCancel').onclick = () => $('closeModal').classList.remove('on');
$('cmTray').onclick = () => closeChoice('tray');
$('cmStop').onclick = () => closeChoice('stop');
$('cmLeave').onclick = () => closeChoice('leave');

// ---------- Старт ----------
$('chronSearch').oninput = (e) => { query = e.target.value; renderList(); };
document.querySelectorAll('.fchip').forEach((b) => (b.onclick = () => {
  filter = b.dataset.f;
  document.querySelectorAll('.fchip').forEach((x) => x.classList.toggle('on', x === b));
  renderList();
}));

(async function init() {
  catalog = await api.catalog();
  appSet = await api.app_settings();
  applyTheme(appSet.theme);
  fbEnabled = await api.feedback_enabled().catch(() => false);
  if (appSet.checkUpdates) setTimeout(async () => {
    const r = await api.update_check(false).catch(() => null);
    renderUpdate(r);
    if (r?.newer) toast(`Вышла L2Hub ${r.latest} — «L2Hub» → «Обновления».`);
  }, 4000);
  document.querySelectorAll('.fb-only').forEach((el) => (el.style.display = fbEnabled ? '' : 'none'));
  if (fbEnabled) setTimeout(async () => {
    if (await fbLoadReplies(false) && fbReplies.some((r) => r.new)) toast('Автор ответил на твой отзыв — открой «Отзыв».');
  }, 6000);
  if (DEV) document.title = 'L2Hub · дев-режим';
  last.running = await api.running();
  if (!byId(selected) || !visibleChron(byId(selected))) selected = last.running || 'ct26_highfive';
  const ver = `v${await api.version()}`; // единственное место версии — l2hub/__init__.py
  $('versionTag').textContent = ver;
  $('aboutVer').textContent = `L2Hub ${ver.slice(1)}`;
  $('footVer').textContent = DEV ? `${ver} · дев-режим` : ver;
  await select(selected);
  showSection(section);
  setInterval(poll, 1000);
})();
