// L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
// SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0
'use strict';

// «Мой мир» (docs/WORLD_CONTROL.md): обзор, население, напарники, разум и правила мира — поверх тех же методов Api.
// Всё внутри IIFE: app.js держит общие $, esc, api, toast, call, poll, last, byId, fmtUptime, worldId, compsOf, а имена вроде edits уже заняты.
(() => {
  const W = {
    open: false, screen: 'overview', chron: null, lastRunning: null,
    h: null, hErr: null, hBusy: null, timer: null,       // hunters(): охотники, режим, стратег, свежесть
    comps: null, compsErr: null,                           // companions()
    brain: null, brainErr: null, brainEdit: null, models: [], // brain_settings() и правки модели до «Сохранить»
    strat: null,                                           // правки стратега до «Сохранить»
    mind: null, mindErr: null, mindTab: 'feed', mindWho: null, mindPlayer: 'ALL', mindOpen: new Set(), // mind_view(): лента, выводы, память
    schema: null, schemaErr: null, restart: null, crGroup: 'activity',
    editsBy: {},                                           // хроника → несохранённые правки «Создателя»: переживают смену разделов
    filter: 'ALL', query: '', sort: 'level', sel: null,
    mods: null, modsErr: null,                             // phantoms_status(): где стоит модуль и свежий ли он
    map: null, mapErr: null, mapView: null, mapOffline: false, // world_map(): точки на карте; mapView — WorldMap.create
    mapKinds: new Set(['hunter', 'store', 'companion', 'player', 'superchampion', 'raidboss', 'epic']),
  };
  // Миры со своим интерфейсом вместо охотников и напарников (C4 — L2Solo, ui/l2solo.js). Регистрация по полю server
  // из chronicles.json: window.worldKinds.l2solo = {
  //   note: 'подпись в выборе мира', screens: [['map', 'Карта мира', '<path d="…"/>'], …],
  //   enter(screen, ctx) → Promise — загрузить данные экрана (при входе и когда сервер встал или лёг),
  //   render(screen, main, ctx) — нарисовать экран в main, tick(ctx) → Promise — раз в 10 с, пока раздел открыт (необязательно) }.
  // ctx = { chron, name, running, comps, rerender } — rerender() перерисовывает экран с сохранением прокрутки.
  window.worldKinds = window.worldKinds || {};
  // Хроника без фантомов и без своего интерфейса (Gracia Final, Essence) — мир «только карта».
  const MAP_ONLY = { note: 'только карта', screens: [['map', 'Карта', '<path d="M3 6.5l6-3 6 3 6-3v14l-6 3-6-3-6 3z"/><path d="M9 3.5v14M15 6.5v14"/>']],
    enter: () => loadMap(), render: (screen, main) => mapView(main), tick: () => loadMap() };
  const phantomWorld = (id) => (W.mods?.items || []).some((x) => x.id === id && x.world && x.installed);
  const kindOf = (id) => window.worldKinds[byId(id)?.server] || (W.mods && byId(id)?.installed && !phantomWorld(id) ? MAP_ONLY : undefined);
  const ctx = () => ({ chron: W.chron, name: byId(W.chron)?.name || W.chron, running: running(), comps: window.compsOf(W.chron), rerender: () => W.open && render(true) });
  // Чей мир смотреть: выбранный здесь, иначе запущенной хроники с миром, иначе первый мир. Миры — хроники с phantoms/<id>
  // и установленные хроники, у чьего сервера есть свой интерфейс мира.
  const worlds = () => [
    ...(W.mods?.items || []).filter((x) => x.world && x.installed),
    ...catalog.filter((c) => c.installed && window.worldKinds[c.server]).map((c) => ({ id: c.id, name: c.name, kind: c.server })),
    ...(W.mods ? catalog.filter((c) => c.installed && !window.worldKinds[c.server] && !phantomWorld(c.id)).map((c) => ({ id: c.id, name: c.name, kind: 'map' })) : []),
  ];
  window.worldId = () => {
    const has = (id) => worlds().some((x) => x.id === id);
    let pick = null;
    try { pick = localStorage.getItem('l2hub.world'); } catch (e) { /* без хранилища — без выбора */ }
    if (pick && has(pick)) return pick;
    if (last.running && has(last.running)) return last.running;
    if (worlds().length) return worlds()[0].id;
    return last.running && byId(last.running)?.installed ? last.running : 'ct26_highfive';
  };
  function pickWorld(id) {
    try { localStorage.setItem('l2hub.world', id); } catch (e) { /* без хранилища — до перезапуска окна */ }
    reset(id);
    enter(W.screen);
  }
  // С главной («Пульт и карта»): мир этой хроники на нужном экране; раздел открывает app.js (showSection('world')).
  window.openWorldFor = (id, screen) => {
    try { localStorage.setItem('l2hub.world', id); } catch (e) { /* без хранилища — до перезапуска окна */ }
    if (W.chron !== id) reset(id);
    if (screen) W.screen = screen;
  };
  // Есть ли у хроники мир (модуль фантомов или свой интерфейс) и какой экран открыть первым.
  window.worldEntry = (id) => {
    const K = kindOf(id);
    if (K && byId(id)?.installed) return K.screens[0][0];
    return worlds().some((x) => x.id === id) ? 'map' : null;
  };
  const edits = () => (W.editsBy[W.chron] ||= {});

  // ---------- Мелочи ----------
  const PH = { HUNT: 'На каче', TOWN: 'В городе', STORE: 'В лавке', RECRUIT: 'Идёт в пати', PARTY: 'В пати', DEAD: 'Убит' };
  // Занятие поверх фазы — activity в L2HubHunters.json (docs/PHANTOMS.md, «Занятие…» после 4.34): pvp > raid > seasonal.
  const ACT_STAGE = { REGISTERED: 'записан', ARENA: 'на арене', GATHER: 'сбор', FIGHT: 'бой', LOOT: 'лут', GOING: 'идёт к NPC', AT_NPC: 'у NPC' };
  const FISH_STAGE = { SHOP: 'идёт к рыбаку', SHORE: 'идёт к воде', MONSTER: 'отбивается от монстра', SELL: 'несёт улов' };
  // «TvT: записан» переводчик делит по «: » — название и этап по отдельности; кусок «, убийств…» — только целым вариантом.
  const actText = (a) => !a ? '' : a.kind === 'pvp' ? (a.stage === 'ARENA' ? `${a.title}: на арене, убийств ${a.kills ?? 0}, смертей ${a.deaths ?? 0}` : `${a.title}: ${ACT_STAGE[a.stage] || a.stage}`)
    : a.kind === 'fishing' ? (a.stage === 'FISH' ? `рыбалка: удит, поймано ${a.caught ?? 0}` : `рыбалка: ${FISH_STAGE[a.stage] || a.stage}`)
    : a.kind === 'materials' ? `добывает сырьё: ${a.item}`
    : a.kind === 'raid' ? raidText(a, ACT_STAGE[a.stage] || a.stage)
      : a.npc ? `${a.title}: ${ACT_STAGE[a.stage] || a.stage}, ${a.npc}` : `${a.title}: ${ACT_STAGE[a.stage] || a.stage}`;
  // Каждый вариант — целой строкой: шаблон с подстановками вплотную («рейд на {0}{1}{2}») английский переводчик разбирает неверно.
  const raidText = (a, stage) => (a.superChampion
    ? (a.bossLevel ? `рейд на легендарного чемпиона ${a.title} (${a.bossLevel} ур.): ${stage}` : `рейд на легендарного чемпиона ${a.title}: ${stage}`)
    : (a.bossLevel ? `рейд на ${a.title} (${a.bossLevel} ур.): ${stage}` : `рейд на ${a.title}: ${stage}`));
  // Настроение охотника (патч 0026): сервер считает его из состояния.
  const MOOD = { tired: 'устал', guarded: 'настороже', focused: 'занят делом', restless: 'скучает', sociable: 'хочет поболтать', calm: 'спокоен' };
  // Отношения охотника к живым игрокам (патч 0032): враг, друг или так, и последние поступки.
  const REL_KIND = { enemy: 'враг', friend: 'друг', neutral: 'знакомый' };
  const REL_WHY = { killed: 'убил', attacked: 'нападал', healed: 'хилил', revived: 'реснул', saved: 'спас', hunted: 'качались вместе', contested: 'отжал моба', apologized: 'извинился', insulted: 'послал',
    duel_win: 'победил на дуэли', duel_loss: 'проиграл дуэль', clan_harm: 'обидел соклановца', friend_killed: 'убил друга', clan_help: 'выручил соклановца',
    friended: 'добавил в друзья', gifted: 'подарил вещь', buffed: 'дал бафф', sold: 'продал, что просили', gift_given: 'получил подарок', loot_fight: 'забрал дроп', scammed: 'кинул в обмене',
    promise_kept: 'пришёл, как договаривались', promise_broken: 'не пришёл, как договаривались', meeting_kept: 'пришёл на встречу', meeting_missed: 'не пришёл на встречу', defended: 'вступился', reconciled: 'помирились', respected: 'честный соперник' };
  // Клан охотника (docs/PHANTOMS.md, 4.50): свой клан охотников или клан живого игрока; одиночка в кланы не идёт. Война — этапы 3 и 4.
  // Каждый вариант подписи клана — целой строкой: куски «, глава», «, союз …» вплотную английский переводчик не разберёт.
  const clanBits = (x) => {
    const lvl = x.clanLevel ?? 0, a = x.clanAlly ? esc(x.clanAlly) : '';
    if (x.hunterClan) return x.clanLeader ? (a ? `· ${lvl} ур., глава, союз ${a}` : `· ${lvl} ур., глава`) : (a ? `· ${lvl} ур., союз ${a}` : `· ${lvl} ур.`);
    return x.clanLeader ? (a ? `· ${lvl} ур., глава, клан игрока, союз ${a}` : `· ${lvl} ур., глава, клан игрока`)
      : (a ? `· ${lvl} ур., клан игрока, союз ${a}` : `· ${lvl} ур., клан игрока`);
  };
  const clanText = (x) => (x.clan ? `${esc(x.clan)} <span class="w-muted">${clanBits(x)}</span>`
      + (x.clanWar ? `<br><span class="w-muted">${x.clanWarPlayer ? 'воюет с кланом игрока' : 'воюет с'}</span> ${esc(x.clanWar)} <span class="w-muted">· счёт ${esc(x.clanWarScore || '0:0')}</span>` : '')
    : x.loner ? '<span class="w-muted">одиночка — в кланы не идёт</span>' : '—');
  // «Copper — враг, убил 3 (убил, нападал)»: главное — целой строкой на каждый вид, поводы в скобках — каждый своим узлом
  // (английский переводчик не берёт русское слово в коротком шаблоне «{0} — {1}» и русские слова в скобках). Узлы — <bdi>,
  // а не <span>: значение в сетке .w-facts, и «.w-facts span:nth-child(odd)» перекрасил бы вложенные span.
  const relMain = (r) => {
    const n = esc(r.name), k = r.kills > 1 ? r.kills : 0;
    if (r.kind === 'enemy') return k ? `${n} — враг, убил ${k}` : `${n} — враг`;
    if (r.kind === 'friend') return k ? `${n} — друг, убил ${k}` : `${n} — друг`;
    if (r.kind === 'neutral') return k ? `${n} — знакомый, убил ${k}` : `${n} — знакомый`;
    return k ? `${n} — ${esc(r.kind)}, убил ${k}` : `${n} — ${esc(r.kind)}`;
  };
  const relationsText = (list) => (list && list.length
    ? list.map((r) => `<bdi>${relMain(r)}</bdi>` + (r.reasons?.length ? ` (${[...new Set(r.reasons)].map((x) => `<bdi>${REL_WHY[x] || esc(x)}</bdi>`).join(', ')})` : '')).join('<br>')
    : '—');
  const DECISION = { HUNT: 'качаться тут', SPOT_UP: 'спот выше', SPOT_DOWN: 'спот ниже', TOWN: 'в город', STORE: 'в лавку', PARTY: 'искать пати', RAID: 'собрать рейд' };
  // «Разум 2.0», шаг 3: решение с именем — «SPOT_TO <спот>», «BUY <вещь>», «SELL <вещь>», «PARTY <кого>»; ядро не выполнило
  // решение — strategy.ok false и reason.
  const decisionText = (d) => {
    const a = /^AFK\s+(\d+)$/.exec(d || '');
    if (a) return `отдых ${a[1]} мин`;
    // Шаг 6 (docs/MIND.md, раздел 6): с живым рядом — «HELP <кого>», «SHARE <кого>», «YIELD <кому>», «TRADE <кому>; <вещь>; <цена>».
    const t = /^TRADE\s+([^;]+);\s*([^;]+?)(?:;\s*(\d+))?$/.exec(d || '');
    if (t) return t[3] ? `предложить ${t[1]}: ${t[2]} за ${money(+t[3])}` : `предложить ${t[1]}: ${t[2]}`;
    const s = /^(SPOT_TO|BUY|SELL|PARTY|HELP|SHARE|YIELD)\s+(.+)$/.exec(d || '');
    if (s) return { SPOT_TO: `на спот ${s[2]}`, BUY: `купить ${s[2]}`, SELL: `продать ${s[2]}`, PARTY: `в пати с ${s[2]}`,
                    HELP: `помочь ${s[2]}`, SHARE: `делить спот с ${s[2]}`, YIELD: `уступить спот ${s[2]}` }[s[1]];
    return DECISION[d] || d;
  };
  const refused = (st) => (st && st.ok === false ? `<span class="w-muted"> · не вышло</span>` : '');
  // 1 234 567 → «1,2кк», 12 345 → «12к» — как говорят в игре. В английском окне — сразу «1.2M», «12k»: русская единица
  // в подстановке ломает переводчику короткие шаблоны («~{0}/ч», «за {0}»), а так подстановка — без кириллицы.
  const EN_MONEY = L2I18N.lang === 'en';
  // i18n-safe — метка для tools/i18n_extract.py --lint: money в английском окне кириллицы не даёт.
  const money = (n) => (n == null ? '—' : n >= 1e6 ? (EN_MONEY ? `${(n / 1e6).toFixed(1)}M` : `${(n / 1e6).toFixed(1).replace('.', ',')}кк`)
    : n >= 1e3 ? (EN_MONEY ? `${Math.floor(n / 1e3)}k` : `${Math.floor(n / 1e3)}к`) : String(n));
  // Строка лавки пешки: «куплю X ×100 — 12к» — каждый вариант целой строкой (английский переводчик окна).
  const goodsLine = (buy, i) => {
    const what = i.count > 1 ? `${esc(i.name)} ×${i.count}` : esc(i.name);
    return buy ? `куплю ${what} — ${money(i.price)}` : `${what} — ${money(i.price)}`;
  };
  const tokens = (n) => (n >= 1e6 ? `${(n / 1e6).toFixed(1).replace('.', ',')} млн` : n >= 1e3 ? `${Math.round(n / 1e3)} тыс.` : String(n));
  const usd = (x) => `$${x.toFixed(x < 1 ? 3 : 2)}`;
  const hhmm = (ms) => new Date(ms).toLocaleTimeString(L2I18N.locale, { hour: '2-digit', minute: '2-digit' });
  function ago(ms) { const m = Math.floor((Date.now() - ms) / 60000); return m < 1 ? 'только что' : m < 60 ? `${m} мин назад` : `${Math.floor(m / 60)} ч ${m % 60} мин назад`; }
  function median(a) { if (!a.length) return 0; const s = [...a].sort((x, y) => x - y); return s[Math.floor(s.length / 2)]; }
  const pill = (cls, html) => `<span class="w-pill ${cls}">${html}</span>`;
  // Куски через « · », каждый своим узлом: ложные (пустые) пропускаются. Куски — уже HTML (esc — на вызывающем).
  const dotted = (xs) => xs.filter(Boolean).map((x) => `<span>${x}</span>`).join(' · ');
  const phaseKey = (x) => (x.phase === 'RECRUIT' || (x.party && x.phase === 'HUNT') ? 'PARTY' : x.phase);
  // Пати охотника: лидер — «ведёт пати: A, B», участник — «пати у Лидера».
  const partyText = (x) => {
    if (!x.party) return '';
    const others = (x.partyMembers || []).filter((n) => n !== x.name && n !== x.party);
    if (x.party === x.name) return `ведёт пати${others.length ? `: ${others.join(', ')}` : ''}`;
    return others.length ? `пати у ${x.party} (ещё ${others.join(', ')})` : `пати у ${x.party}`;
  };
  const running = () => last.running === W.chron;
  const supported = () => !(W.h && W.h.ok === false);
  const liveAge = () => (W.h && W.h.liveAt ? Math.round((Date.now() - W.h.liveAt) / 1000) : null);
  const stale = () => running() && W.h && W.h.ok && (liveAge() === null || liveAge() > 25);
  const ICONS = {
    overview: '<path d="M4 13h6V4H4zM14 20h6v-9h-6zM4 20h6v-4H4zM14 4v4h6V4z"/>',
    people: '<circle cx="9" cy="8" r="3.5"/><path d="M2.5 20c.6-3.6 3.2-5.5 6.5-5.5s5.9 1.9 6.5 5.5"/><circle cx="17" cy="9" r="2.6"/><path d="M16.5 14.6c2.6.2 4.4 1.9 5 4.9"/>',
    comp: '<path d="M12 3l7 3v6c0 4.5-3 7.5-7 9-4-1.5-7-4.5-7-9V6z"/><path d="M9 12l2 2 4-4"/>',
    mind: '<path d="M9 4a3 3 0 0 0-3 3v.5A3 3 0 0 0 4 10.3 3 3 0 0 0 5.5 15 3 3 0 0 0 9 19.5V4zM15 4a3 3 0 0 1 3 3v.5a3 3 0 0 1 2 2.8 3 3 0 0 1-1.5 4.7A3 3 0 0 1 15 19.5V4z"/>',
    creator: '<path d="M4 6h10M18 6h2M4 12h4M12 12h8M4 18h12"/><circle cx="16" cy="6" r="2"/><circle cx="10" cy="12" r="2"/><circle cx="18" cy="18" r="2"/>',
    module: '<path d="M12 3l8 4.5v9L12 21l-8-4.5v-9z"/><path d="M4 7.5l8 4.5 8-4.5M12 12v9"/>',
    map: '<path d="M3 6.5l6-3 6 3 6-3v14l-6 3-6-3-6 3z"/><path d="M9 3.5v14M15 6.5v14"/>',
    chronicle: '<path d="M6 3h11a2 2 0 0 1 2 2v14a2 2 0 0 1-2 2H6z"/><path d="M6 3a2 2 0 0 0-2 2v14a2 2 0 0 0 2 2"/><path d="M9 8h7M9 12h7M9 16h4"/>',
    society: '<path d="M12 3l7 3v5c0 5-3 8-7 10-4-2-7-5-7-10V6z"/><path d="M12 8v8M8.5 11.5h7"/>',
  };
  const svg = (k) => `<svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.7">${ICONS[k]}</svg>`;

  // Свой диалог вместо confirm(): resolve(true) — подтвердили.
  function ask({ title, body, ok, danger = false }) {
    return new Promise((resolve) => {
      const box = $('uiModalBox');
      box.className = 'modal' + (danger ? ' danger' : '');
      box.innerHTML = `<h2>${title}</h2>${body}<div class="row2"><button class="sbtn" data-a="no">Отмена</button><button class="sbtn ${danger ? 'danger' : 'primary'}" data-a="yes">${ok}</button></div>`;
      $('uiModal').classList.add('on');
      const done = (v) => { $('uiModal').classList.remove('on'); resolve(v); };
      box.querySelector('[data-a="no"]').onclick = () => done(false);
      box.querySelector('[data-a="yes"]').onclick = () => done(true);
      $('uiModal').onclick = (e) => { if (e.target.id === 'uiModal') done(false); };
      box.querySelector('[data-a="no"]').focus();
    });
  }
  const modalOpen = () => $('uiModal').classList.contains('on');
  // Пока висит вопрос, worldTick может сменить мир: согласие относится к тому, что назван в вопросе.
  const worldLine = (chron) => `<p>Мир: <b>${esc(byId(chron)?.name || chron)}</b></p>`;
  const sameWorld = (chron) => {
    if (chron === W.chron) return true;
    toast('Пока был открыт вопрос, «Мой мир» переключился на другой мир. Ничего не сделано.', true);
    return false;
  };

  // ---------- Загрузка данных ----------
  function loadHunters() {
    if (W.hBusy) return W.hBusy; // один запрос за раз: кто пришёл позже, ждёт тот же ответ. Смена мира (reset) запрос забывает.
    const chron = W.chron;
    const going = (async () => {
      try {
        const r = await api.hunters(chron);
        if (chron !== W.chron) return;
        // Секретные (Thanatos, решение автора 2026-10-23): ни в списке, ни в счётчиках, ни на карте — только строка-глюк
        // последней в «Населении» (secretRows).
        if (r.items) { r.secret = r.items.filter((x) => x.secret); r.items = r.items.filter((x) => !x.secret); }
        W.h = r; W.hErr = null;
        if (r.strategy && !W.strat) W.strat = stratFrom(r.strategy);
      } catch (e) {
        if (chron === W.chron) W.hErr = e.message || String(e);
      } finally {
        if (W.hBusy === going) W.hBusy = null;
      }
    })();
    W.hBusy = going;
    return going;
  }
  async function loadComps() {
    try { W.comps = await api.companions(W.chron); W.compsErr = null; } catch (e) { W.compsErr = e.message || String(e); }
  }
  async function loadBrain() {
    try {
      const r = await api.brain_settings(W.chron);
      W.brain = r; W.brainErr = null;
      if (r.ok && !brainDirty()) W.brainEdit = JSON.parse(JSON.stringify(r.settings));
    } catch (e) { W.brainErr = e.message || String(e); }
  }
  async function loadMind() {
    const chron = W.chron;
    try {
      const r = await api.mind_view(chron);
      if (chron !== W.chron) return;
      W.mind = r; W.mindErr = null;
    } catch (e) { if (chron === W.chron) W.mindErr = e.message || String(e); }
  }
  async function loadSchema() {
    try {
      const r = await api.settings_schema(W.chron);
      if (window.L2I18N?.lang === 'en') englishHints([...r.game, ...r.login], window.L2_KEYS_EN || {});
      W.schema = r; W.schemaErr = null;
    } catch (e) { W.schemaErr = e.message || String(e); }
  }
  async function loadMap() {
    const chron = W.chron;
    try {
      const r = await api.world_map(chron, W.mapOffline);
      if (chron !== W.chron) return;
      if (r.points) r.points = r.points.filter((p) => !p.secret);
      W.map = r; W.mapErr = r.ok ? null : r.error;
    } catch (e) { if (chron === W.chron) W.mapErr = e.message || String(e); }
  }
  async function loadChron() {
    const chron = W.chron;
    try {
      const r = await api.world_chronicle(chron);
      if (chron !== W.chron) return;
      W.chronicle = r; W.chronErr = r.ok ? null : r.error;
    } catch (e) { if (chron === W.chron) W.chronErr = e.message || String(e); }
  }
  async function loadSociety() {
    const chron = W.chron;
    try {
      const r = await api.world_society(chron);
      if (chron !== W.chron) return;
      W.society = r; W.socErr = r.ok ? null : r.error; W.socAt = Date.now();
    } catch (e) { if (chron === W.chron) W.socErr = e.message || String(e); }
  }
  async function loadMods() {
    try { W.mods = await api.phantoms_status(); W.modsErr = null; } catch (e) { W.modsErr = e.message || String(e); }
  }
  async function loadRestart() {
    try { W.restart = await api.restart_needed(W.chron); } catch (e) { W.restart = null; }
  }

  // Данные раздела: при входе — что ещё не загружено; раз в 10 с — охотники (так сервер пишет L2HubHunters.json).
  async function enter(screen) {
    const K = kindOf(W.chron);
    if (K) { // свой интерфейс мира: экраны и данные — у него
      if (screen !== 'module' && !K.screens.some(([k]) => k === screen)) screen = K.screens[0][0];
      W.screen = screen;
      render();
      if (screen === 'module') await loadMods();
      else await Promise.resolve(K.enter?.(screen, ctx())).catch(() => null);
      if (W.open && W.screen === screen) render();
      return;
    }
    if (screen !== 'module' && !SCREENS.some(([k]) => k === screen)) screen = 'overview';
    W.screen = screen;
    render();
    const jobs = [];
    if (!W.h || ['overview', 'people', 'mind'].includes(screen)) jobs.push(loadHunters());
    if (screen === 'overview' || screen === 'comp') jobs.push(loadComps());
    if (screen === 'overview' && !W.brain) jobs.push(loadBrain());
    if (screen === 'mind' && (!W.brain || !brainDirty())) jobs.push(loadBrain());
    if (screen === 'mind') jobs.push(loadMind());
    if (screen === 'mind' && !W.comps) jobs.push(loadComps()); // «Память»: собеседник-напарник — фантом, а не живой игрок
    if (screen === 'creator') { if (!W.schema) jobs.push(loadSchema()); jobs.push(loadRestart()); }
    if (screen === 'module') jobs.push(loadMods());
    if (screen === 'map') jobs.push(loadMap());
    if (screen === 'chronicle') jobs.push(loadChron());
    if (screen === 'society') jobs.push(loadSociety());
    if (screen === 'society' && W.socTab === 'forum') openForum();
    await Promise.all(jobs);
    if (W.open && W.screen === screen) render();
  }
  async function tick10() {
    if (!W.open) return;
    const K = kindOf(W.chron);
    if (K) {
      if (W.screen !== 'module' && K.tick) { await Promise.resolve(K.tick(ctx())).catch(() => null); render(true); }
      return;
    }
    if (W.screen === 'map') { await loadMap(); if (W.open) render(true); return; }
    if (W.screen === 'chronicle') { await loadChron(); if (W.open) render(true); return; }
    if (W.screen === 'society') { // форум сам не меняется, а строка ввода живёт в DOM
      if (W.socTab === 'forum') return;
      if (Date.now() - (W.socAt || 0) > 30000) await loadSociety();
      if (W.open && W.screen === 'society' && W.socTab !== 'forum') render(true);
      return;
    }
    await loadHunters();
    // «Разум»: лента и память — заново; модель и стратег не перерисовывать — там правят поля.
    if (W.open && W.screen === 'mind' && W.mindTab !== 'settings') { await loadMind(); if (W.open && W.screen === 'mind') render(true); }
    else if (W.open && ['overview', 'people'].includes(W.screen)) render(true);
    else renderHead();
  }

  // ---------- Открыть, закрыть, смена хроники и сервера ----------
  function reset(chron) {
    Object.assign(W, { chron, h: null, hErr: null, hBusy: null, comps: null, compsErr: null, brain: null, brainErr: null, brainEdit: null, models: [],
      mind: null, mindErr: null, mindWho: null, mindPlayer: 'ALL', mindOpen: new Set(), strat: null, schema: null, schemaErr: null, restart: null, sel: null, lastRunning: last.running === chron, map: null, mapErr: null, chronicle: null, chronErr: null, society: null, socErr: null, socAt: 0, forum: null, forumErr: null, forumOpen: null, forumBusy: false, forumSending: null, forumDraft: '' });
  }
  // «Мой мир» — раздел L2Hub, а не вид хроники: чей мир смотреть, решает app.js (window.worldId()).
  window.openWorld = async () => {
    W.open = true;
    $('viewWorld').classList.add('on');
    clearInterval(W.timer);
    W.timer = setInterval(tick10, 10000);
    // Список миров — до выбора мира: иначе на первом открытии выбор метнулся бы на тот, что виден раньше.
    if (!W.mods) { $('worldMain').innerHTML = loadingView(); await loadMods(); if (!W.open) return; }
    const id = window.worldId();
    if (W.chron !== id) reset(id);
    enter(W.screen);
  };
  function closeWorld() {
    W.open = false;
    clearInterval(W.timer);
    $('viewWorld').classList.remove('on');
  }
  window.closeWorld = closeWorld;
  // Раз в секунду из poll(): шапка, свежесть; сменилась хроника или сервер встал/лёг — перечитать.
  // Подложка скачалась (задача maps) — карту заново.
  window.worldMapReload = async () => { W.map = null; W.mapView = null; await loadMap(); render(); };
  window.worldTick = () => {
    if (!W.open || !W.mods) return; // список миров ещё грузится — выбор мира подождёт
    // Сборка модуля закончилась — перечитать список и перерисовать экран (один раз на одну сборку). Любая другая задача держит «Пересобрать» серой — перерисовать, когда она кончилась.
    if (last.job && last.job.action === 'build' && !last.job.done) W.buildWasRunning = true;
    else if (W.buildWasRunning) { W.buildWasRunning = false; loadMods().then(() => W.open && W.screen === 'module' && render()); }
    if (W.chron !== window.worldId()) { reset(window.worldId()); enter(W.screen); return; }
    const busy = !!(last.job && !last.job.done);
    if (busy !== W.lastBusy) { W.lastBusy = busy; if (W.screen === 'module') render(true); }
    const now = running();
    if (now !== W.lastRunning) {
      W.lastRunning = now;
      const K = kindOf(W.chron);
      if (K) Promise.resolve(W.screen !== 'module' && K.enter?.(W.screen, ctx())).catch(() => null).then(() => W.open && render(true));
      else Promise.all([loadHunters(), loadComps(), W.screen === 'creator' ? loadRestart() : null]).then(() => W.open && render(true));
    }
    renderHead();
  };
  document.addEventListener('keydown', (e) => {
    if (e.key === 'Escape' && modalOpen()) $('uiModalBox').querySelector('[data-a="no"]')?.click();
  });

  // ---------- Шапка и навигация ----------
  // День мира и темп — только пока сервер их присылает: у выключенного мира день ещё изменится (docs/PHANTOMS.md, раздел 4.187).
  const worldDay = () => { const t = W.h?.worldTime; return !t ? [] : [`день мира ${t.day}`, t.tempo === 0 ? 'рост на паузе' : t.tempo !== 100 && `темп ${t.tempo} %`]; };
  function renderHead() {
    const c = byId(W.chron);
    $('worldChron').textContent = c ? `· ${c.name}` : '';
    const job = last.job;
    let srv;
    if (job && !job.done && job.chronicle === W.chron) srv = pill('warn', `<i class="dot starting"></i>${esc(job.step || 'сервер меняет состояние…')}`);
    else if (!supported()) srv = pill('', '<i class="dot"></i>без живого мира');
    else if (running()) {
      const g = window.compsOf(W.chron)?.game || {};
      // Части через « · » — каждая своим узлом (английский переводчик окна): «{0}{1}{2}» вплотную он не разберёт.
      srv = pill('', '<i class="dot on"></i>' + dotted(['сервер работает', g.uptime_s && fmtUptime(g.uptime_s), g.world && `онлайн ${g.world.total}`, g.online != null && `живых ${g.online}`, ...worldDay()]));
    } else srv = pill('', '<i class="dot"></i>сервер выключен — мир стоит');
    setHtml('worldSrv', srv);
    let fresh = '';
    if (!kindOf(W.chron) && supported() && running()) {
      const age = liveAge();
      if (W.hErr) fresh = pill('bad', `нет ответа: ${esc(W.hErr)}`);
      else if (!W.h) fresh = pill('', 'загружаю…');
      else if (age === null) fresh = pill('warn', 'сервер ещё не прислал состояние пешек');
      else fresh = age <= 25 ? pill('', `живые данные · обновлено ${age} с назад`) : pill('warn', `данные устарели: сервер молчит ${age} с`);
    }
    setHtml('worldFresh', fresh);
    renderNav();
  }
  function setHtml(id, html) { const el = $(id); if (el.dataset.html !== html) { el.dataset.html = html; el.innerHTML = html; return true; } return false; }
  const SCREENS = [['overview', 'Обзор'], ['map', 'Карта'], ['people', 'Население'], ['chronicle', 'Летопись'], ['society', 'Общество'], ['comp', 'Напарники'], ['mind', 'Разум'], ['creator', 'Создатель']];
  const WSTATE = { fresh: 'модуль свежий', stale: 'модуль устарел — пересобрать', notbuilt: 'модуль не собран' };
  function renderNav() {
    const dirty = Object.keys(edits()).length > 0;
    const sel = worlds().map((x) => {
      const c = byId(x.id);
      const thumb = c?.cover ? `<span class="thumb" style="background-image:url(assets/cover_${c.cover}.jpg)"></span>` : '<span class="thumb"></span>';
      const live = last.running === x.id ? '<i class="dot on"></i>' : '';
      const note = x.kind ? esc((window.worldKinds[x.kind] || (x.kind === 'map' ? MAP_ONLY : null))?.note || '') : WSTATE[x.state] || '';
      return `<button data-w="${x.id}" class="wpick${x.id === W.chron ? ' on' : ''}">${thumb}<span><span class="n">${esc(x.name)}</span><span class="m">${live}${note}</span></span></button>`;
    }).join('');
    const K = kindOf(W.chron);
    const own = K ? K.screens.map(([k, t, icon]) => `<button data-s="${k}" class="${k === W.screen ? 'on' : ''}"><svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.7">${icon || ICONS.overview}</svg>${esc(t)}</button>`).join('') : '';
    const html = (sel ? `<div class="wsel">${sel}</div><div class="nav-h">Мир ${esc(byId(W.chron)?.name || '')}</div>` : '') + own + (K ? [] : SCREENS).map(([k, t]) => {
      let extra = '';
      if (k === 'people' && W.h?.ok) extra = `<span class="cnt">${W.h.items.length}</span>`;
      if (k === 'comp' && W.comps?.ok) extra = `<span class="cnt">${W.comps.items.length}</span>`;
      if (k === 'mind' && supported() && W.h) extra = `<span class="cnt"><i class="dot ${mindDot()}"></i></span>`;
      if (k === 'creator' && dirty) extra = '<span class="unsaved" title="Есть несохранённые правки"></span>';
      return `<button data-s="${k}" class="${k === W.screen ? 'on' : ''}">${svg(k)}${t}${extra}</button>`;
    }).join('') + `<div class="nav-h">Для всех миров</div><button data-s="module" class="${W.screen === 'module' ? 'on' : ''}">${svg('module')}Модуль фантомов${W.mods?.items?.some((x) => x.state === 'stale') ? '<span class="unsaved" title="Где-то модуль устарел"></span>' : ''}</button>`;
    if (setHtml('worldNav', html)) {
      $('worldNav').querySelectorAll('button[data-s]').forEach((b) => (b.onclick = () => enter(b.dataset.s)));
      $('worldNav').querySelectorAll('button[data-w]').forEach((b) => (b.onclick = () => b.dataset.w !== W.chron && pickWorld(b.dataset.w)));
    }
  }

  // ---------- Тело раздела ----------
  // keep — периодическое обновление: сохранить фокус, курсор и прокрутку, чтобы список не прыгал.
  function render(keep = false) {
    if (!W.open) return;
    renderHead();
    const main = $('worldMain');
    const state = keep ? saveUi(main) : null;
    main.className = 'w-main';
    const K = kindOf(W.chron);
    if (W.screen === 'module') moduleView(main);
    else if (K) K.render(W.screen, main, ctx());
    else if (W.screen === 'map') mapView(main);
    else if (W.h && !supported()) main.innerHTML = unsupportedView();
    else if (!W.h && !W.hErr && W.screen !== 'creator') main.innerHTML = loadingView();
    else if (W.screen === 'chronicle') chronicleView(main);
    else if (W.screen === 'society') societyView(main);
    else ({ overview: overviewView, people: peopleView, comp: compView, mind: mindView, creator: creatorView })[W.screen](main);
    bindCommon(main);
    if (state) restoreUi(main, state);
  }
  function saveUi(main) {
    const a = document.activeElement;
    return { id: a && main.contains(a) ? a.id : null, start: a?.selectionStart, end: a?.selectionEnd,
      scroll: [...main.querySelectorAll('[data-keep]')].map((el) => [el.dataset.keep, el.scrollTop]) };
  }
  function restoreUi(main, s) {
    for (const [k, top] of s.scroll) { const el = main.querySelector(`[data-keep="${k}"]`); if (el) el.scrollTop = top; }
    if (s.id) { const el = $(s.id); if (el) { el.focus(); if (s.start != null && el.setSelectionRange) el.setSelectionRange(s.start, s.end); } }
  }
  function unsupportedView() {
    const c = byId(W.chron);
    return `<div class="card" style="max-width:640px;margin:40px auto;text-align:center;padding:26px">
      <div style="font-family:var(--serif);font-size:20px;color:var(--gold-hi)">В ${esc(c?.name || W.chron)} нет живого мира</div>
      <p class="w-t2" style="line-height:1.6;font-size:14px">Пешек, напарников и мозгов в этой сборке нет. Сервер отвечает: <span class="w-cmd">${esc(W.h.error)}</span></p>
      <p class="w-muted" style="font-size:13px">Живой мир есть там, где стоит модуль фантомов — выбери мир слева.</p></div>`;
  }

  // ---------- Карта мира (worldmap.js) ----------
  const MAP_KINDS = [['hunter', 'Пешки'], ['store', 'Лавки'], ['companion', 'Напарники'], ['player', 'Игроки'], ['superchampion', 'Суперчемпионы'], ['raidboss', 'Рейд-боссы'], ['epic', 'Эпики']];
  const KIND_NAME = { hunter: 'пешка', store: 'лавка', companion: 'напарник', player: 'игрок', superchampion: 'суперчемпион', raidboss: 'рейд-босс', epic: 'эпик' };
  function mapTip(p) {
    if (p.kind === 'raidboss' || p.kind === 'epic') return `<b>${esc(p.name)}</b> <span class="w-muted">${p.grand ? 'эпик' : 'рейд-босс'} · ${p.level} ур.</span>${p.town ? `<br>у ${esc(p.town)}` : ''}<br>жив`;
    if (p.kind === 'superchampion') return `<b>${esc(p.name)}</b> <span class="w-muted">суперчемпион · ${p.level} ур.</span>${p.town ? `<br>у ${esc(p.town)}` : ''}${p.since ? `<br>живёт ${ago(p.since).replace(' назад', '')}` : ''}`;
    const where = [p.spot, p.town].filter(Boolean).join(' · ');
    return `<b>${esc(p.name)}</b> <span class="w-muted">${KIND_NAME[p.kind] || p.kind}${p.level ? ` · ${p.level} ур.` : ''}</span>`
      + (p.phase ? `<br>${esc(PH[p.phase] || p.phase)}${where ? ` · ${esc(where)}` : ''}` : '')
      + (p.activity ? `<br><b>${esc(actText(p.activity))}</b>` : '')
      + (p.party ? `<br>пати: ${esc(p.party)}` : '')
      + (p.owner ? `<br>напарник у ${esc(p.owner)}` : '')
      + (p.live ? '' : `<br><span class="w-muted">${p.online === false ? 'не в игре — где вышел' : 'место на последнем сохранении'}</span>`);
  }
  function mapView(main) {
    main.className = 'w-main flush';
    const d = W.map;
    if (W.mapErr) { main.innerHTML = `<div style="padding:16px 18px">${errorView(W.mapErr)}</div>`; return; }
    if (!d) { main.innerHTML = `<div style="padding:16px 18px">${loadingView()}</div>`; return; }
    if (!d.tiles) {
      // Подложку не раздаём (лицензии нет) — «Скачать» собирает её у пользователя (Api.world_tiles_get, worldtiles.py).
      const job = last.job && last.job.action === 'maps' && !last.job.done ? last.job : null;
      main.innerHTML = `<div style="padding:16px 18px"><div class="note">${esc(d.note)}</div>${d.tilesSource ? `<div class="row2" style="margin-top:10px">${job
        ? `<span class="note">${esc(job.step)}</span>` : '<button class="sbtn primary" id="wmGet">Скачать подложку</button>'}</div>` : ''}</div>`;
      const b = main.querySelector('#wmGet');
      if (b) b.onclick = async () => { b.disabled = true; const r = await api.world_tiles_get(); if (!r.ok) { b.disabled = false; toast(r.error, true); } else toast('Качаю подложку карты — прогресс в строке состояния.'); };
      return;
    }
    const counts = Object.fromEntries(MAP_KINDS.map(([k]) => [k, d.points.filter((p) => p.kind === k).length]));
    const src = !d.db ? 'база выключена — точек нет' : d.live ? 'живые координаты от сервера' : 'места — из базы, на последнем сохранении персонажа';
    const bar = `<div class="wm-bar">${MAP_KINDS.map(([k, t]) => `<button class="wm-f k-${k}${W.mapKinds.has(k) ? ' on' : ''}" data-mk="${k}"><i></i>${t} <span>${counts[k]}</span></button>`).join('')}
      <label class="wm-off"><input type="checkbox" data-moff ${W.mapOffline ? 'checked' : ''}> и не в игре</label>
      <input class="wm-find" data-mfind placeholder="Найти персонажа" list="wmNames"><datalist id="wmNames">${d.points.map((p) => `<option value="${esc(p.name)}">`).join('')}</datalist>
      <span class="wm-src">${esc(src)}</span></div>`;
    let wrap = main.querySelector('.wm-wrap');
    if (!wrap || wrap.dataset.chron !== W.chron || !W.mapView?.alive()) {
      W.mapView?.destroy();
      main.innerHTML = `<div class="wm-wrap" data-chron="${esc(W.chron)}"><div class="wm-head"></div><div class="wm-host"></div></div>`;
      wrap = main.querySelector('.wm-wrap');
      W.mapView = window.WorldMap.create(wrap.querySelector('.wm-host'), d.tiles, { tip: mapTip });
    }
    const head = wrap.querySelector('.wm-head');
    const focused = document.activeElement?.dataset?.mfind !== undefined;
    if (!focused) head.innerHTML = bar; // не сбивать ввод в поиске при обновлении раз в 10 с
    W.mapView.setPoints(d.points.filter((p) => W.mapKinds.has(p.kind)));
    head.querySelectorAll('[data-mk]').forEach((b) => (b.onclick = () => {
      W.mapKinds.has(b.dataset.mk) ? W.mapKinds.delete(b.dataset.mk) : W.mapKinds.add(b.dataset.mk);
      mapView(main);
    }));
    const off = head.querySelector('[data-moff]');
    if (off) off.onchange = async () => { W.mapOffline = off.checked; await loadMap(); if (W.open) mapView(main); };
    const find = head.querySelector('[data-mfind]');
    if (find) find.onchange = () => W.mapView.focus(find.value.trim());
  }

  // ---------- Модуль фантомов: где стоит и свежий ли в сборке ----------
  // Свежесть — модуль phantoms/ и патчи patches/<id> с врезками против последней сборки (Api.phantoms_status).
  const MSTATE = { fresh: ['yes', '✓ совпадает с phantoms/ и patches/'], stale: ['warnc', '! устарел'], notbuilt: ['warnc', 'не собран'], plan: ['no', '—'], no: ['no', 'нельзя'] };
  function moduleView(main) {
    if (W.modsErr) { main.innerHTML = errorView(W.modsErr); return; }
    if (!W.mods) { main.innerHTML = loadingView(); return; }
    const rows = W.mods.items.map((x) => {
      const [cls, label] = MSTATE[x.state] || ['', x.state];
      const busyNow = last.job && !last.job.done;
      const runningX = last.running === x.id;
      const act = x.world && x.installed
        ? `<button class="sbtn" data-build="${x.id}" ${busyNow || runningX ? 'disabled' : ''} title="${runningX ? 'Сначала останови сервер' : 'scripts\\server_build.ps1 -Id ' + x.id}">Пересобрать</button>` : '';
      const built = x.world ? (x.state === 'notbuilt' ? 'ещё не собирали' : `${esc(x.builtAt || '')}${x.changed ? ` · изменено файлов: ${x.changed}` : ''}${x.patches ? ` · патчей не в сборке: ${x.patches}` : ''}`) : '';
      const listed = [...(x.changedFiles || []), ...(x.patchFiles || [])];
      return `<tr class="${x.world ? '' : 'off'}"><td><span class="n">${esc(x.name)}</span><small>${esc(x.build || x.server)}</small></td>
        <td>${x.world ? `<span class="yes">✓ ${x.data}</span><small>файлов данных</small>` : '<span class="no">—</span>'}</td>
        <td>${x.world ? `<span class="yes">✓ ${x.glue}</span><small>файлов Mobius</small>` : '<span class="no">—</span>'}</td>
        <td><span class="${cls}">${label}</span><small>${x.world ? built : esc(x.why)}</small>${listed.length ? `<small class="w-cmd">${listed.map(esc).join('<br>')}</small>` : ''}</td>
        <td>${act}</td></tr>`;
    }).join('');
    main.innerHTML = `<div class="w-title"><h3 class="w-h">Модуль фантомов</h3><span class="w-pill">phantoms/core · файлов ${W.mods.coreFiles}</span></div>
      <div class="w-t2" style="font-size:13px;line-height:1.55;margin:4px 0 12px;max-width:820px">Один код пешек, напарников и мозгов на все хроники Mobius. Хроника получает модуль при сборке сервера:
        код — из <span class="w-cmd">core</span>, данные мира — свои (<span class="w-cmd">phantoms/&lt;id&gt;/dist</span>), врезки в Mobius — <span class="w-cmd">glue.patch</span>.
        «Свежий» — файлы модуля и патчи хроники совпадают с теми, что были в последней сборке (<span class="w-cmd">.module_manifest.json</span>, <span class="w-cmd">.patches_manifest.json</span>).</div>
      <div class="card" style="padding:4px 8px"><table class="mt"><tr><th>Хроника</th><th>Данные мира</th><th>Врезки</th><th>В сборке сервера</th><th></th></tr>${rows}</table></div>
      <div class="note" style="margin-top:12px;max-width:820px">Пересборка — тот же <span class="w-cmd">scripts\\server_build.ps1</span>, что из консоли: копирует модуль в исходники, накладывает патчи и собирает Ant. Сервер этой хроники должен быть выключен. Ход — в панели внизу, вывод — <span class="w-cmd">data\\logs\\server_build_&lt;id&gt;.log</span>.</div>`;
    main.querySelectorAll('[data-build]').forEach((b) => (b.onclick = async () => {
      const name = nameOf(b.dataset.build);
      const ok = await ask({ title: `Пересобрать ${esc(name)}?`, ok: 'Пересобрать',
        body: `<p>Сборка скопирует модуль фантомов в исходники ${esc(name)}, наложит патчи и соберёт сервер. Это займёт время; запускать хронику, пока идёт сборка, нельзя.</p>` });
      if (!ok) return;
      await call(api.rebuild_module(b.dataset.build));
    }));
  }
  function loadingView() {
    return `<div class="w-muted" style="font-size:13px;margin-bottom:10px">Загружаю мир…</div><div class="w-grid w-g4">${'<div class="card"><div class="w-skel" style="width:40%"></div><div class="w-skel" style="margin-top:10px;width:70%"></div></div>'.repeat(4)}</div>
      <div class="card" style="margin-top:12px">${'<div class="w-skel" style="margin:9px 0"></div>'.repeat(8)}</div>`;
  }
  function errorView(text) {
    return `<div class="note w-note-bad" style="max-width:640px">Не удалось получить данные мира: ${esc(text)}.<br>Показываю пусто, а не старое — чтобы не выдать прошлое за настоящее.</div>
      <div class="row2"><button class="sbtn" data-act="retry">Повторить</button></div>`;
  }
  function serverOffNote() {
    const job = last.job;
    if (job && !job.done && job.chronicle === W.chron) return `<div class="note w-note-warn">Сервер меняет состояние: ${esc(job.step || '')}. Пешки выйдут в мир, когда гейм-сервер загрузится.</div>`;
    return `<div class="note">Сервер выключен — мир стоит: пешки не качаются, напарники спят. ${W.h?.db ? 'Уровни и классы — из базы.' : 'База тоже выключена — уровней не видно.'}
      <div class="row2"><button class="sbtn primary" data-act="start">Запустить мир без клиента</button><span class="w-muted" style="font-size:12.5px">то же, что «Играть» → «Только сервер»</span></div></div>`;
  }
  function bindCommon(root) {
    root.querySelectorAll('[data-act="start"]').forEach((b) => (b.onclick = () => call(api.play(W.chron, false))));
    root.querySelectorAll('[data-act="retry"]').forEach((b) => (b.onclick = () => { W.hErr = null; enter(W.screen); }));
  }

  // ---------- Обзор ----------
  function brainComp() { return running() ? window.compsOf(W.chron)?.brain || { state: 'off' } : { state: 'off' }; }
  // Отвал модели — только сбой самого запроса к ней (brain.py: ModelDown, llmOk = false до следующего удачного). Кривой ответ
  // стратега и свой лимит в минуту модель не роняют — это счётчики bad и limited. Сервис мозгов до 0.4.265 llmOk не знает: по lastError.
  function llmDown(b) { return b.llmOk === false || (!('llmOk' in b) && !!b.lastError); }
  function mindDot() {
    const b = brainComp();
    return b.state === 'off' ? '' : b.state === 'nokey' || llmDown(b) ? 'nokey' : 'on';
  }
  // «Летопись» (Api.world_chronicle, game/log/L2HubChronicle.json, патч 0023 c4-interlude): лента заметных событий,
  // новые сверху, по дням; фильтр по виду. Текст готов к показу — сервер пишет его по-русски.
  const CHRON_KINDS = [['all', 'Всё'], ['boss', 'Боссы', ['raid_killed', 'super_killed', 'epic_killed', 'epic_spawned', 'epic_raid']], ['pvp', 'PvP', ['pvp_result', 'pk', 'thanatos', 'olympiad']],
    ['events', 'События', ['seasonal_start', 'seasonal_end', 'elpies', 'tradition', 'caravan', 'sevensigns']], ['growth', 'Рост', ['level', 'profession', 'enchant', 'dream', 'craft', 'world_offline']],
    ['clans', 'Кланы', ['clan', 'clan_war', 'siege_register', 'siege_start', 'siege_taken', 'siege_end']],
    ['stories', 'Истории', ['quarrel', 'peace', 'rival', 'drop_fight', 'scam', 'left', 'gone', 'back']]];
  const CHRON_MARK = { raid_killed: '⚔', super_killed: '★', epic_killed: '☠', epic_spawned: '◆', pvp_result: '⚑', seasonal_start: '✦', seasonal_end: '✧', elpies: '❀', tradition: '✿', caravan: '⚖', level: '▲', profession: '♛', enchant: '✚', clan: '⚜', clan_war: '⚒', world_offline: '☾', quarrel: '✖', peace: '☮', rival: '⇄', drop_fight: '✕', scam: '$', left: '←', gone: '○', back: '●',
    epic_raid: '⚔', pk: '†', thanatos: '☠', olympiad: '♕', sevensigns: '☯', dream: '☆', craft: '⚙', siege_register: '♜', siege_start: '♜', siege_taken: '♚', siege_end: '♜' };
  function chronicleView(main) {
    if (W.chronErr) { main.innerHTML = errorView(W.chronErr); return; }
    const r = W.chronicle;
    if (!r) { main.innerHTML = loadingView(); return; }
    if (!r.entries) { main.innerHTML = `<div class="note">${esc(r.note)}</div>`; return; }
    const f = CHRON_KINDS.find(([k]) => k === (W.chronFilter || 'all'));
    const list = r.entries.filter((e) => !f[2] || f[2].includes(e.kind)).slice().reverse();
    const chips = CHRON_KINDS.map(([k, t, kinds]) => `<button data-cf="${k}" class="${k === (W.chronFilter || 'all') ? 'on' : ''}">${t} <span class="w-muted">${kinds ? r.entries.filter((e) => kinds.includes(e.kind)).length : r.entries.length}</span></button>`).join('');
    let day = '';
    const rows = list.map((e) => {
      const d = new Date(e.time).toLocaleDateString(L2I18N.locale, { day: 'numeric', month: 'long' });
      const head = d !== day ? `<div class="mode-group">${(day = d)}</div>` : '';
      return `${head}<div class="w-chron k-${esc(e.kind)}"><span class="w-chron-t">${new Date(e.time).toLocaleTimeString(L2I18N.locale, { hour: '2-digit', minute: '2-digit' })}</span><span class="w-chron-m">${CHRON_MARK[e.kind] || '·'}</span><span>${esc(e.text)}${e.where ? ` <span class="w-muted">· ${esc(e.where)}</span>` : ''}</span></div>`;
    }).join('');
    main.innerHTML = `<div class="card"><h3>Летопись мира <span class="r w-muted">${r.entries.length ? `последние ${r.entries.length}` : ''}</span></h3>
      <div class="seg w-chron-f">${chips}</div>
      <div class="w-chron-list" data-keep="chron">${rows || '<div class="note">Пока пусто — летопись пишется по ходу игры: убитые боссы, ивенты, уровни пешек.</div>'}</div></div>`;
    main.querySelectorAll('[data-cf]').forEach((b) => (b.onclick = () => { W.chronFilter = b.dataset.cf; render(true); }));
  }

  // «Общество» (Api.world_society, l2hub/society.py): страница сервера — топы, кланы, войны, замки, герои, вражда и дружба.
  const SOC_TABS = [['top', 'Топ'], ['clans', 'Кланы'], ['castles', 'Замки и герои'], ['ties', 'Вражда и дружба'], ['forum', 'Форум']];
  const SOC_SORT = [['level', 'По уровню'], ['pvp', 'PvP'], ['pk', 'ПК']];
  const SOC_ROWS = 100;
  const socDate = (ms) => (ms ? new Date(ms).toLocaleDateString(L2I18N.locale, { day: 'numeric', month: 'long' }) : '');
  const socName = (name, kind, online) => `${online ? '<i class="dot on"></i> ' : ''}<span class="nm">${esc(name)}</span>${kind === 'player' ? ' <span class="w-muted">· живой</span>' : ''}`;
  function socTop(r) {
    const by = W.socSort || 'level';
    const list = r.people.filter((x) => by === 'level' || x[by] > 0).sort((a, b) => (b[by] || 0) - (a[by] || 0) || b.level - a.level || a.name.localeCompare(b.name));
    const row = (x, i) => `<tr class="${x.kind === 'player' ? 'w-soc-me ' : ''}${x.kind === 'hunter' ? '' : 'w-soc-static'}" data-sn="${x.kind === 'hunter' ? esc(x.name) : ''}"><td class="w-n w-muted">${i + 1}</td><td>${socName(x.name, x.kind, x.online)}</td><td class="w-n">${x.level}</td><td>${esc(x.cls) || '<span class="w-muted">—</span>'}</td><td>${esc(x.clan) || '<span class="w-muted">—</span>'}</td><td class="w-n">${x.pvp ?? '—'}</td><td class="w-n">${x.pk ?? '—'}</td></tr>`;
    const shown = list.slice(0, SOC_ROWS).map(row);
    list.forEach((x, i) => { if (i >= SOC_ROWS && x.kind === 'player') shown.push(row(x, i)); }); // живого видно и за пределами сотни
    const sort = SOC_SORT.map(([k, t]) => `<button data-ss="${k}" class="${k === by ? 'on' : ''}">${t}</button>`).join('');
    return `<div class="seg w-chron-f">${sort}</div><div class="w-tbl" data-keep="soc" style="max-height:60vh"><table><colgroup><col style="width:7%"><col style="width:29%"><col style="width:7%"><col style="width:22%"><col style="width:19%"><col style="width:8%"><col style="width:8%"></colgroup>
      <thead><tr><th class="w-n">#</th><th>Имя</th><th class="w-n">Ур.</th><th>Профессия</th><th>Клан</th><th class="w-n">PvP</th><th class="w-n">ПК</th></tr></thead><tbody>${shown.join('')}</tbody></table>${shown.length ? '' : '<div class="w-blank">Здесь пока никого: никто никого не убивал.</div>'}</div>`;
  }
  function socClans(r) {
    if (!r.clans.length) return '<div class="w-blank">Кланов пока нет.</div>';
    const list = r.clans.slice().sort((a, b) => b.level - a.level || (b.rep || 0) - (a.rep || 0) || b.members - a.members);
    const rows = list.map((c) => `<tr class="w-soc-static"><td><span class="nm">${esc(c.name)}</span>${c.ally ? ` <span class="w-muted">· ${esc(c.ally)}</span>` : ''}</td><td class="w-n">${c.level}</td><td class="w-n">${c.rep ?? '—'}</td><td class="w-n">${c.online}/${c.members}</td><td>${esc(c.leader) || '<span class="w-muted">—</span>'}</td><td title="${esc([c.castle, c.hall].filter(Boolean).join(' · '))}">${[c.castle, c.hall].filter(Boolean).map(esc).join(' · ') || '<span class="w-muted">—</span>'}</td><td title="${esc(c.wars.join(', '))}">${esc(c.wars.join(', ')) || '<span class="w-muted">—</span>'}</td></tr>`).join('');
    const wars = r.wars.map((w) => `<div class="w-soc-tie"><span class="nm">${esc(w.a)}</span> ⚒ <span class="nm">${esc(w.b)}</span>${w.killsA != null ? ` <span class="w-muted">· убийств ${w.killsA}:${w.killsB}</span>` : ''}</div>`).join('');
    return `<div class="w-tbl" data-keep="soc" style="max-height:60vh"><table><colgroup><col style="width:26%"><col style="width:6%"><col style="width:9%"><col style="width:10%"><col style="width:17%"><col style="width:12%"><col style="width:20%"></colgroup>
      <thead><tr><th>Клан</th><th class="w-n">Ур.</th><th class="w-n">Реп.</th><th class="w-n" title="В сети из всех">Состав</th><th>Глава</th><th>Замок, холл</th><th>Воюет с</th></tr></thead><tbody>${rows}</tbody></table>
      ${wars ? `<div class="mode-group">Идут войны</div>${wars}` : ''}</div>`;
  }
  function socCastles(r) {
    const hasTax = r.castles.some((c) => c.tax != null);
    const castles = r.castles.map((c) => `<tr class="w-soc-static"><td><span class="nm">${esc(c.name)}</span></td><td>${esc(c.owner) || '<span class="w-muted">NPC</span>'}</td>${hasTax ? `<td class="w-n">${c.tax ?? '—'}${c.tax != null ? ' %' : ''}</td>` : ''}<td>${socDate(c.siege) || '<span class="w-muted">—</span>'}</td></tr>`).join('');
    const heroes = r.heroes.slice().sort((a, b) => b.now - a.now || b.count - a.count).map((h) => `<tr class="w-soc-static"><td>${socName(h.name, h.kind)}${h.now ? ' <span class="w-muted">· сейчас</span>' : ''}</td><td>${esc(h.cls)}</td><td>${esc(h.clan) || '<span class="w-muted">—</span>'}</td><td class="w-n">${h.count}</td></tr>`).join('');
    return `<div class="w-tbl" data-keep="soc" style="max-height:60vh">
      ${castles ? `<table><thead><tr><th>Замок</th><th>Владелец</th>${hasTax ? '<th class="w-n">Налог</th>' : ''}<th>Осада</th></tr></thead><tbody>${castles}</tbody></table>` : '<div class="w-blank">О замках пока нет данных.</div>'}
      <div class="mode-group">Герои</div>
      ${heroes ? `<table><thead><tr><th>Имя</th><th>Профессия</th><th>Клан</th><th class="w-n">Раз</th></tr></thead><tbody>${heroes}</tbody></table>` : '<div class="w-blank">Героев пока нет: олимпиада их ещё не выбрала.</div>'}</div>`;
  }
  function socTies(r) {
    const t = r.ties || { enemies: [], friends: [] };
    const row = (x) => `<div class="w-soc-tie${x.living ? ' w-soc-me' : ''}"><span class="nm">${esc(x.a)}</span> и <span class="nm">${esc(x.b)}</span>${x.reasons.length ? `<div class="w-muted">${[...new Set(x.reasons)].map((w) => REL_WHY[w] || w).join(', ')}${x.kills > 1 ? ` · убийств ${x.kills}` : ''}</div>` : ''}</div>`;
    const col = (title, list, blank) => `<div><div class="mode-group">${title}</div>${list.map(row).join('') || `<div class="w-blank">${blank}</div>`}</div>`;
    return `<div class="w-soc-ties" data-keep="soc">${col('Вражда', t.enemies, 'Пока никто ни с кем не враждует.')}${col('Дружба', t.friends, 'Пока никто ни с кем не сдружился.')}</div>`;
  }
  // Форум сервера (l2hub/forum.py): темы из летописи и вечные, пишут охотники, живой может ответить.
  const forumLang = () => (L2I18N.locale.startsWith('en') ? 'en' : 'ru');
  function socForum(r) {
    if (W.forumErr) return errorView(W.forumErr);
    const f = W.forum;
    if (!f) return loadingView();
    if (f.enabled === false) return '<div class="note">Форум выключен: «Разум» → «Модель и стратег».</div>';
    const notes = `${W.forumBusy ? '<div class="note" style="margin-bottom:8px">Кто-то пишет…</div>' : ''}${f.error ? `<div class="note w-note-warn" style="margin-bottom:8px">Мозги не ответили: ${esc(f.error)}</div>` : ''}`;
    const t = W.forumOpen && f.threads.find((x) => x.id === W.forumOpen);
    if (t) {
      const posts = t.posts.map((p) => `<div class="w-soc-tie${p.you ? ' w-soc-me' : ''}"><span class="nm">${esc(p.by)}</span> <span class="w-muted" style="font-size:11.5px">${hhmmDay(p.time)}</span><div>${esc(p.text)}</div></div>`).join('');
      const mine = r.people.filter((x) => x.kind === 'player').sort((a, b) => b.level - a.level);
      const form = mine.length ? `<div class="row2" style="margin-top:10px"><select id="worldForumNick">${mine.map((x) => `<option${x.name === W.forumNick ? ' selected' : ''}>${esc(x.name)}</option>`).join('')}</select>
          <input class="field" style="flex:1" id="worldForumText" maxlength="400" placeholder="Написать в ветку" value="${esc(W.forumDraft || '')}"><button class="sbtn primary" id="worldForumSend" ${W.forumSending ? 'disabled' : ''}>${W.forumSending ? 'Отправляю…' : 'Ответить'}</button></div>`
        : '<div class="note" style="margin-top:10px">Ответить можно, когда в этом мире есть твой персонаж.</div>';
      return `${notes}<div class="row2" style="margin-bottom:6px"><button class="sbtn" id="worldForumBack">← К темам</button></div><div class="mode-group">${esc(t.title)}</div><div data-keep="soc" style="max-height:48vh;overflow:auto">${posts}</div>${form}`;
    }
    if (f.nobody) return `${notes}<div class="note">Форум появится, когда в мире появятся жители: запусти его хотя бы раз.</div>`;
    const rows = f.threads.map((x) => `<tr data-ft="${x.id}"><td title="${esc(x.title)}"><span class="nm">${esc(x.title)}</span></td><td>${esc(x.by)}</td><td class="w-n">${x.posts.length}</td><td>${hhmmDay(x.updated)}</td></tr>`).join('');
    return `${notes}<div class="w-tbl" data-keep="soc" style="max-height:56vh"><table><colgroup><col style="width:55%"><col style="width:18%"><col style="width:10%"><col style="width:17%"></colgroup>
      <thead><tr><th>Тема</th><th>Автор</th><th class="w-n">Постов</th><th>Обновлена</th></tr></thead><tbody>${rows}</tbody></table>${rows ? '' : `<div class="w-blank">${W.forumBusy ? 'Первые темы пишутся.' : 'Тем пока нет.'}</div>`}</div>
      <div class="w-muted" style="font-size:12px;margin-top:8px">Пишут пешки через мозги: темы из летописи мира, новая ветка раз в 4 часа, и то когда страница открыта.</div>`;
  }
  async function loadForum(fresh = false) {
    const chron = W.chron;
    try {
      const r = await (fresh ? api.world_forum_refresh(chron, forumLang()) : api.world_forum(chron));
      if (chron !== W.chron) return;
      W.forum = r; W.forumErr = r.ok ? null : r.error;
    } catch (e) { if (chron === W.chron) W.forumErr = e.message || String(e); }
  }
  async function openForum() {
    const same = () => W.open && W.screen === 'society' && W.socTab === 'forum';
    await loadForum();
    if (same()) render(true);
    if (W.forum?.enabled === false || W.forumBusy) return;
    W.forumBusy = true;
    if (same()) render(true);
    await loadForum(true);
    W.forumBusy = false;
    if (same()) render(true);
  }
  async function sendForum() {
    const text = (W.forumDraft || '').trim();
    if (!text || W.forumSending) return;
    const chron = W.chron, id = W.forumOpen;
    W.forumNick = $('worldForumNick').value;
    const mine = W.forumSending = {}; // метка этой отправки: смена мира (reset) её снимает, и опоздавший ответ чужой не тронет
    render(true);
    try {
      const r = await api.world_forum_reply(chron, id, W.forumNick, text, forumLang());
      if (mine !== W.forumSending) return;
      if (r.ok) { W.forum = r; W.forumDraft = ''; } else toast(r.error, true);
    } catch (e) {
      if (mine !== W.forumSending) return;
      toast(e.message || String(e), true);
    }
    W.forumSending = null;
    if (!W.open || W.screen !== 'society') return;
    render();
    const list = document.querySelector('#worldMain [data-keep="soc"]'); // свой пост и ответы — внизу ветки
    if (list) list.scrollTop = list.scrollHeight;
  }
  function societyView(main) {
    if (W.socErr) { main.innerHTML = errorView(W.socErr); return; }
    const r = W.society;
    if (!r) { main.innerHTML = loadingView(); return; }
    if (r.empty) { main.innerHTML = '<div class="note">Пока пусто: страница заполнится, когда мир запустится хотя бы раз.</div>'; return; }
    const tab = W.socTab || 'top';
    const tabs = SOC_TABS.map(([k, t]) => `<button data-st="${k}" class="${k === tab ? 'on' : ''}">${t}</button>`).join('');
    const note = r.partial ? '<div class="note" style="margin-bottom:10px">База выключена, снимка ещё нет: тут только уровни и кланы из файлов сервера. PvP, ПК, замки и войны появятся, когда мир запустится.</div>'
      : r.live ? '' : `<div class="note" style="margin-bottom:10px">База выключена: это снимок за ${socDate(r.time)}. Свежие цифры появятся, когда мир запустится.</div>`;
    const online = r.people.filter((x) => x.online).length;
    main.innerHTML = `<div class="card"><h3>Общество <span class="r w-muted">${dotted([`персонажей ${r.people.length}`, !r.partial && `в сети ${online}`, `кланов ${r.clans.length}`, !r.partial && `войн ${r.wars.length}`])}</span></h3>${note}
      <div class="seg w-chron-f">${tabs}</div>${{ top: socTop, clans: socClans, castles: socCastles, ties: socTies, forum: socForum }[tab](r)}</div>`;
    main.querySelectorAll('[data-st]').forEach((b) => (b.onclick = () => { W.socTab = b.dataset.st; render(); if (W.socTab === 'forum') openForum(); }));
    main.querySelectorAll('[data-ft]').forEach((b) => (b.onclick = () => { W.forumOpen = Number(b.dataset.ft); W.forumDraft = ''; render(); }));
    if ($('worldForumBack')) $('worldForumBack').onclick = () => { W.forumOpen = null; render(); };
    if ($('worldForumText')) {
      $('worldForumText').oninput = (e) => { W.forumDraft = e.target.value; };
      $('worldForumText').onkeydown = (e) => { if (e.key === 'Enter') sendForum(); };
    }
    if ($('worldForumSend')) $('worldForumSend').onclick = sendForum;
    main.querySelectorAll('[data-ss]').forEach((b) => (b.onclick = () => { W.socSort = b.dataset.ss; render(); }));
    main.querySelectorAll('[data-sn]').forEach((b) => { if (b.dataset.sn) b.onclick = () => { W.sel = b.dataset.sn; enter('people'); }; });
  }

  // «Мир сейчас» (game/log/L2HubWorld.json, патч 0022 c4-interlude): суперчемпионы, сезонные события, ближайшие ивенты.
  const hhmmDay = (ms) => { const d = new Date(ms); const same = d.toDateString() === new Date().toDateString();
    return `${same ? '' : d.toLocaleDateString(L2I18N.locale, { day: '2-digit', month: '2-digit' }) + ' '}${d.toLocaleTimeString(L2I18N.locale, { hour: '2-digit', minute: '2-digit' })}`; };
  // Ближайшие ивенты из снимка: [время, имя] по порядку. Их же показывает карточка «Обзора» (app.js).
  function nextEvents(wn) {
    const pvp = wn.schedule?.pvp, elp = wn.schedule?.elpies;
    return [...(pvp?.enabled ? (pvp.events || []) : []).filter((e) => e.next).map((e) => [e.next, e.id]), ...(elp?.enabled && elp.next ? [[elp.next, 'Эльпи']] : []), ...(wn.schedule?.town || []).filter((e) => e.next).map((e) => [e.next, e.title])].sort((a, b) => a[0] - b[0]);
  }
  window.nextWorldEvent = (wn) => {
    const now = Date.now(), oly = wn.h5Olympiad;
    const seasons = (wn.seasonal || []).filter((e) => !e.active).map((e) => [e.start, e.title.split(':')[0]]);
    const [at, name] = [...nextEvents(wn), ...(oly?.start ? [[oly.start, 'Олимпиада']] : []), ...seasons].filter(([t]) => t > now).sort((a, b) => a[0] - b[0])[0] || [];
    return at ? { name, when: hhmmDay(at) } : null;
  };
  // High Five, серверный снимок раз в минуту. Изменения ini до перезапуска на него не влияют.
  function olympiadForecast(f, now) {
    if (!f || !Number.isSafeInteger(f.observed) || f.observed > now + 5000 || now - f.observed > 100000) return '';
    const fmt = (ms) => esc(hhmmDay(ms));
    const card = (title, body) => `<div class="card w-stat" style="margin-top:12px"><h3>Олимпиада <span class="r w-muted">${title}</span></h3>${body}</div>`;
    const need = Number.isSafeInteger(f.minMatches) && f.minMatches > 0
      ? `<div class="kvline"><span>Для геройства боёв за сезон</span><span>${f.minMatches} · <span>и хотя бы одна победа</span></span></div>` : '';
    if (Number.isSafeInteger(f.validationEnd)) return card('Сезон завершён', `<div class="kvline"><span>Новый сезон</span><span>${fmt(f.validationEnd)}</span></div>
      <div class="s">Победители забирают геройство у монументов. Запись откроется в новом сезоне.</div>`);
    const season = Number.isSafeInteger(f.seasonEnd) && f.seasonEnd > now ? `<div class="kvline"><span>Конец сезона</span><span>${fmt(f.seasonEnd)}</span></div>` : '';
    if (!Number.isSafeInteger(f.start)) {
      return season ? card('Соревнований больше не будет', season + need) : Number.isSafeInteger(f.seasonEnd) ? card('Подводим итоги сезона', '') : '';
    }
    if (![f.start, f.close, f.end].every(Number.isSafeInteger) || f.end <= now
        || f.start >= f.close || f.close > f.end || typeof f.active !== 'boolean') return '';
    const title = f.active ? (now > f.close ? 'Регистрация закрыта' : 'Идёт регистрация')
      : now >= f.start ? 'Ждём подтверждения старта' : 'Ближайшая регистрация';
    const head = `<div class="card w-stat" style="margin-top:12px"><h3>Олимпиада <span class="r w-muted">${title}</span></h3>`;
    const time = `<div class="kvline"><span>Окно регистрации</span><span>${fmt(f.start)} – ${fmt(f.close)}</span></div>
      <div class="kvline"><span>Конец соревнований</span><span>${fmt(f.end)}</span></div>${season}${need}`;
    if (!f.active) return head + time + '</div>';
    const queues = [['Внеклассовые бои', f.open], ['Самая большая очередь одного класса', f.classed], ['Бои 3×3, команд', f.teams]];
    if (!queues.every(([, q]) => Array.isArray(q) && q.length === 2 && q.every(Number.isSafeInteger) && q[0] >= 0 && q[1] >= 0)) return head + time + '</div>';
    // Порог из ini ниже 2 (окно такой не сохранит, только ручная правка) Mobius принимает, но пару всё равно собирает из двух.
    const rows = queues.map(([name, [count, set]]) => {
      const min = Math.max(set, 2);
      const state = count >= min ? 'порог набран' : `не хватает ${min - count}`;
      return `<div class="kvline"><span>${name}</span><span><b>${count} / ${min}</b> · <span>${state}</span></span></div>`;
    }).join('');
    return head + time + rows + `<div class="s"><span>Снимок очередей</span> ${fmt(f.observed)} · <span>Даже при набранном пороге бой зависит от подбора пары и свободной арены.</span></div></div>`;
  }

  function worldNowCard(wn) {
    if (!wn) return '';
    const sc = wn.superChampions || {};
    const alive = (sc.alive || []).slice().sort((a, b) => a.level - b.level);
    const scTxt = !sc.enabled ? 'выключены' : alive.length ? alive.slice(0, 8).map((x) => `${esc(x.name)} <span class="w-muted">${x.level} · ${esc(x.town || '')}</span>`).join('<br>')
      + (alive.length > 8 ? `<br><span class="w-muted">и ещё ${alive.length - 8}</span>` : '') : 'сейчас нет';
    const ddmm = (ms) => new Date(ms).toLocaleDateString(L2I18N.locale, { day: '2-digit', month: '2-digit' });
    const seas = (wn.seasonal || []).map((e) => `${e.active ? '<b>' : ''}${esc(e.title.split(':')[0])}${e.active ? '</b> — идёт' : ''} <span class="w-muted">${e.active ? `до ${ddmm(e.end - 1)}` : `с ${ddmm(e.start)}`}</span>`).join('<br>') || 'нет';
    const pvp = wn.schedule?.pvp, elp = wn.schedule?.elpies;
    const next = nextEvents(wn);
    const nextTxt = next.length ? next.slice(0, 4).map(([t, n]) => `${esc(n)} <span class="w-muted">${hhmmDay(t)}</span>`).join('<br>') + ((pvp?.onlyWithPlayers || elp?.onlyWithPlayers) ? '<br><span class="w-muted">стартуют при живом игроке</span>' : '')
      : 'ничего не запланировано';
    const rbs = wn.raidBosses || [];
    const rbAlive = rbs.filter((x) => !x.grand && x.alive);
    const bands = [[1, 39], [40, 59], [60, 75], [76, 99]].map(([a, b]) => [a, b, rbAlive.filter((x) => x.level >= a && x.level <= b).length]).filter((x) => x[2]);
    const soon = rbs.filter((x) => !x.grand && !x.alive && x.respawnAt).sort((a, b) => a.respawnAt - b.respawnAt).slice(0, 4);
    const grand = rbs.filter((x) => x.grand).sort((a, b) => a.level - b.level);
    const rbCard = rbs.length ? `<div class="w-grid w-g2" style="margin-top:12px">
      <div class="card w-stat"><h3>Рейд-боссы <span class="r w-muted">живых ${rbAlive.length} из ${rbs.filter((x) => !x.grand).length}</span></h3><div class="s" style="line-height:1.6">${
        bands.map(([a, b, n]) => `${a}–${b === 99 ? '…' : b} ур.: <b>${n}</b>`).join(' · ') || 'живых нет'}${soon.length ? `<br><span class="w-muted">скоро встанут:</span> ${soon.map((x) => `${esc(x.name)} <span class="w-muted">${x.level} · ${hhmmDay(x.respawnAt)}</span>`).join(', ')}` : ''}<br><span class="w-muted">живые — на карте</span></div></div>
      <div class="card w-stat"><h3>Эпики</h3><div class="s" style="line-height:1.6">${grand.map((x) => `${esc(x.name)} <span class="w-muted">${x.level} · ${x.alive ? 'жив' : x.respawnAt ? `встанет ${hhmmDay(x.respawnAt)}` : 'спит — ждёт входа'}</span>`).join('<br>') || 'нет'}</div></div></div>` : '';
    // Олимпиада (блок olympiad, c4-interlude): только когда соревнования идут или есть герои — пустой карточки не надо.
    const oly = wn.olympiad;
    const olyCard = oly?.enabled && (oly.competition || oly.heroes?.length) ? `<div class="card w-stat" style="margin-top:12px"><h3>Олимпиада <span class="r w-muted">${oly.competition ? 'соревнования идут' : ''}</span></h3>
      ${oly.daily ? `<div class="kvline"><span>Соревнования</span><span>каждый день ${esc(oly.daily)}</span></div>` : ''}
      ${oly.periodEnd ? `<div class="kvline"><span>Период до</span><span>${ddmm(oly.periodEnd)}</span></div>` : ''}
      ${oly.nobles != null ? `<div class="kvline"><span>Дворян</span><span>${oly.nobles}${oly.registered != null ? ` · записались ${oly.registered}` : ''}</span></div>` : ''}
      ${oly.heroes?.length ? `<div class="kvline"><span>Герои</span><span>${oly.heroes.map(esc).join(', ')}</span></div>` : ''}</div>` : '';
    // Зачистка (блок purge, classic-essence, есть только у Essence): топ-5 каждой зоны получает награду недели; живые ниже топа —
    // отдельно, чтобы игрок видел, сколько ему до награды. Очки Mobius — очки + ключи × 1 000 000. Пустые зоны не показываем.
    const pg = wn.purge;
    const pgZones = (pg?.zones || []).filter((z) => z.top?.length || z.players?.length);
    const pgPts = (n) => `${(n % 1e6).toLocaleString(L2I18N.locale)}${n >= 1e6 ? ` · <span>ключей ${Math.floor(n / 1e6)}</span>` : ''}`;
    const pgWho = (x) => x.secret ? '<span class="w-muted" translate="no">???</span>' : x.phantom ? esc(x.name) : `<b>${esc(x.name)}</b> <span class="w-muted">живой</span>`;
    const pgRow = (x) => `<div class="kvline"><span>${x.rank}. ${pgWho(x)}</span><span>${pgPts(x.points)}</span></div>`;
    const pgAllHot = pg?.zones?.length && pg.zones.every((z) => z.hot);  // часы у зон обычно общие — тогда одной строкой в шапке
    const pgCard = pg ? `<div class="card w-stat" style="margin-top:12px"><h3>Зачистка <span class="r w-muted">${pgAllHot ? '<span>горячий час, очки ×2</span> · ' : ''}<span>${pg.nextReward > Date.now() ? `награды недели — ${hhmmDay(pg.nextReward)}` : 'награды недели — сейчас'}</span></span></h3>
      ${pgZones.length ? `<div class="w-grid w-g3">${pgZones.map((z) => `<div><div class="mode-group">${esc(z.name)}${z.hot && !pgAllHot ? ' <span class="w-muted">· горячий час, очки ×2</span>' : ''}</div>${(z.top || []).map(pgRow).join('')}${
        z.players?.length ? `<div class="w-muted" style="font-size:12px;margin-top:4px">Ниже топ-5:</div>${z.players.map(pgRow).join('')}` : ''}</div>`).join('')}</div>` : '<div class="s">В рейтинге пока никого.</div>'}
      <div class="w-muted" style="font-size:12px;margin-top:8px">Топ-5 зоны получает награду в воскресенье в 00:00. Живые — жирным.</div></div>` : '';
    return rbCard + (running() ? olympiadForecast(wn.h5Olympiad, Date.now()) : '') + olyCard + pgCard + `<div class="w-grid w-g3" style="margin-top:12px">
      <div class="card w-stat"><h3>Суперчемпионы <span class="r w-muted">${sc.enabled ? alive.length : ''}</span></h3><div class="s" style="line-height:1.6">${scTxt}</div></div>
      <div class="card w-stat"><h3>Сезонные события</h3><div class="s" style="line-height:1.6">${seas}</div></div>
      <div class="card w-stat"><h3>Ближайшие ивенты</h3><div class="s" style="line-height:1.6">${nextTxt}</div></div></div>`;
  }

  function overviewView(main) {
    if (W.hErr) { main.innerHTML = errorView(W.hErr); return; }
    const h = W.h;
    const items = h.items;
    const live = h.live;
    const phases = { HUNT: 0, TOWN: 0, STORE: 0, PARTY: 0, DEAD: 0 };
    items.forEach((x) => { if (x.phase) phases[phaseKey(x)]++; });
    const inWorld = items.filter((x) => x.phase).length;
    const started = items.filter((x) => x.level != null).length;
    const b = brainComp();
    const st = h.strategy;
    const brainTxt = b.state === 'off' ? 'мозги спят вместе с сервером' : b.state === 'nokey' ? 'нет ключа API' : llmDown(b) ? 'не отвечает' : 'на связи';
    const comps = W.comps?.ok ? W.comps.items : [];
    const modeSeg = ['OFF', 'ALWAYS', 'WITH_PLAYERS'].map((m) => `<button data-mode="${m}" class="${h.mode === m ? 'on' : ''}">${{ OFF: 'выкл', ALWAYS: 'всегда', WITH_PLAYERS: 'с игроками' }[m]}</button>`).join('');
    let html = running() ? '' : serverOffNote() + '<div style="height:12px"></div>';
    if (stale() && live) html += `<div class="note w-note-warn" style="margin-bottom:12px">Сервер ${liveAge()} с не обновлял L2HubHunters.json. Цифры ниже — с того момента.</div>`;
    html += `<div class="w-grid w-g4 w-top">
      <div class="card w-stat"><h3>Пешки</h3><div class="v">${live ? inWorld : h.db ? started : '—'}<small> / ${items.length}</small></div>
        <div class="s">${live ? 'в мире сейчас' : !h.db ? 'база выключена — уровней не видно' : started ? 'начали путь (из базы)' : 'ещё не начинали'}</div>
        <div class="row2"><span class="seg" id="worldMode">${modeSeg}</span></div></div>
      <div class="card w-stat"><h3>Напарники</h3><div class="v">${W.comps?.ok ? comps.length : '—'}</div>
        <div class="s">${comps.map((c) => esc(c.name)).join(', ') || (W.comps && !W.comps.ok ? esc(W.comps.error) : '…')}</div>
        <div class="s2">${comps.some((c) => c.online) ? 'кто-то в мире' : comps.length ? 'не в мире — зовут в игре' : ''}</div></div>
      <div class="card w-stat"><h3>Разум <span class="r"><i class="dot ${mindDot()}"></i></span></h3><div class="v" style="font-size:17px;line-height:1.35">${esc(b.model || W.brain?.settings?.[W.brain.settings.mode]?.model || '—')}</div>
        <div class="s">${brainTxt}${b.lastReplyAt ? ` · ответ в ${esc(b.lastReplyAt)}` : ''}</div>
        <div class="s2">${dotted([`стратег: ${st ? { OFF: 'выключен', WITH_PLAYERS: 'с игроками', ALWAYS: 'всегда' }[st.when] : 'нет в сборке'}`, b.decisions != null && `решений с запуска: ${b.decisions}`])}</div></div>
      <div class="card w-stat"><h3>Игроки</h3><div class="v">${h.players ?? '—'}</div>
        <div class="s">${!running() ? 'сервер выключен' : h.players ? 'живых в игре' : 'живых нет'}</div>
        <div class="s2">пешки ${{ OFF: 'выключены', ALWAYS: 'живут всегда', WITH_PLAYERS: 'живут только с игроками' }[h.mode]}</div></div>
    </div>`;
    html += worldNowCard(h.world);
    if (live) {
      const total = Object.values(phases).reduce((a, n) => a + n, 0) || 1;
      const bar = Object.entries(phases).filter(([, n]) => n).map(([p, n]) => `<i class="w-ph-${p}" style="width:${(n / total) * 100}%" title="${PH[p]}: ${n}"></i>`).join('');
      const leg = Object.entries(phases).map(([p, n]) => `<button data-f="${p}"><i class="w-sw w-ph-${p}"></i>${PH[p]} <b>${n}</b></button>`).join('');
      const earned = items.map((x) => x.earnedPerHour || 0).filter((x) => x > 0);
      const buckets = {};
      items.forEach((x) => { if (x.level) { const k = Math.floor((x.level - 1) / 5); buckets[k] = (buckets[k] || 0) + 1; } });
      const keys = Object.keys(buckets).map(Number);
      let hist = '';
      if (keys.length) {
        const max = Math.max(...Object.values(buckets));
        for (let k = Math.min(...keys); k <= Math.max(...keys); k++) hist += `<div class="bar"><em>${buckets[k] || ''}</em><i style="height:${((buckets[k] || 0) / max) * 80}px"></i><small>${k * 5 + 1}–${k * 5 + 5}</small></div>`;
      }
      const recent = items.filter((x) => x.strategy).sort((a, c) => c.strategy.at - a.strategy.at).slice(0, 5);
      const parties = {};
      items.forEach((x) => { if (x.party && x.phase !== 'DEAD') parties[x.party] = x.partyMembers && x.partyMembers.length ? x.partyMembers : [...(parties[x.party] || [x.party]), x.name]; });
      const hunterNames = new Set(items.map((x) => x.name));
      const partyRows = Object.entries(parties).map(([lead, members]) => `<div class="it"><span class="who">${esc(lead)}</span>${hunterNames.has(lead) ? '' : ' <span class="w-muted">(живой игрок)</span>'} → ${members.filter((n) => n !== lead).map(esc).join(', ') || '—'}</div>`).join('');
      html += `<div class="w-grid w-g2" style="margin-top:12px">
        <div class="card"><h3>Чем занят мир <span class="r"><button class="w-link" data-f="ALL">все пешки →</button></span></h3><div class="w-occ">${bar}</div><div class="w-legend">${leg}</div></div>
        <div class="card"><h3>Экономика</h3><div class="w-kv">
          <span>Адены у всех</span><span>${money(items.reduce((s, x) => s + (x.adena || 0), 0))}</span>
          <span>Доход с охоты, медиана</span><span>${earned.length ? `~${money(median(earned))}/ч` : '—'}</span>
          <span>Квестов в работе</span><span>${items.filter((x) => x.quest || x.realQuest).length}</span>
          <span>Копят на профу</span><span>${items.filter((x) => x.professionDue).length}</span>
          <span>Лавок в Гиране</span><span>${items.filter((x) => x.store).length}</span></div></div>
      </div>
      <div class="w-grid w-g2" style="margin-top:12px">
        <div class="card"><h3>Уровни пешек</h3><div class="w-hist">${hist || '<span class="w-muted">—</span>'}</div></div>
        <div class="card"><h3>Последние решения стратега${st && st.when === 'OFF' ? ' <span class="r w-muted">стратег выключен</span>' : ''}</h3>
          <div class="w-feed">${recent.length ? recent.map((x) => `<div class="it"><span class="who">${esc(x.name)}</span> <span class="w-dec">${esc(decisionText(x.strategy.decision))}</span>${refused(x.strategy)} <span class="w-muted">${ago(x.strategy.at)}</span>${x.strategy.thought ? `<br><span class="th">«${esc(x.strategy.thought)}»</span>` : ''}</div>`).join('') : '<span class="w-muted">Пока никто не решал.</span>'}</div></div>
      </div>
      <div class="card" style="margin-top:12px"><h3>Пати сейчас <span class="r w-muted">${Object.keys(parties).length}</span></h3><div class="w-feed">${partyRows || '<span class="w-muted">Никто ни с кем не в пати.</span>'}</div></div>`;
    } else if (running() && !started) {
      html += '<div class="card" style="margin-top:12px"><div class="w-blank">Пешки ещё не начинали: после сброса они выходят с 1 уровня в течение 10 секунд.</div></div>';
    }
    main.innerHTML = html;
    main.querySelectorAll('[data-f]').forEach((b2) => (b2.onclick = () => { W.filter = b2.dataset.f; enter('people'); }));
    main.querySelectorAll('#worldMode button').forEach((b2) => (b2.onclick = async () => {
      const r = await api.set_hunters_mode(W.chron, b2.dataset.mode);
      if (!r.ok) return toast(r.error, true);
      toast({ OFF: 'Пешки уйдут из мира.', ALWAYS: 'Пешки живут всегда.', WITH_PLAYERS: 'Пешки живут, пока в игре есть игроки.' }[b2.dataset.mode] + (running() ? ' Сервер подхватит за 10 секунд.' : ''));
      await loadHunters(); render(true);
    }));
  }

  // ---------- Население ----------
  function peopleView(main) {
    main.className = 'w-main flush';
    if (W.hErr) { main.className = 'w-main'; main.innerHTML = errorView(W.hErr); return; }
    const h = W.h;
    const counts = { ALL: h.items.length };
    h.items.forEach((x) => { const p = phaseKey(x) || 'NONE'; counts[p] = (counts[p] || 0) + 1; });
    const chips = [['ALL', 'Все'], ['HUNT', 'На каче'], ['TOWN', 'В городе'], ['STORE', 'В лавке'], ['PARTY', 'В пати'], ['DEAD', 'Убиты']]
      .filter(([k]) => k === 'ALL' || counts[k] || W.filter === k)
      .map(([k, t]) => `<button class="fchip ${W.filter === k ? 'on' : ''}" data-f="${k}">${k !== 'ALL' ? `<i class="w-sw w-ph-${k}"></i> ` : ''}${t} <small>${counts[k] || 0}</small></button>`).join('');
    const rows = h.items.filter((x) => (W.filter === 'ALL' || phaseKey(x) === W.filter) && x.name.toLowerCase().includes(W.query.toLowerCase()));
    const sorters = { level: (a, b) => (b.level || 0) - (a.level || 0) || a.name.localeCompare(b.name), name: (a, b) => a.name.localeCompare(b.name),
      earned: (a, b) => (b.earnedPerHour || 0) - (a.earnedPerHour || 0), adena: (a, b) => (b.adena || 0) - (a.adena || 0) };
    rows.sort(sorters[W.sort]);
    const sel = h.items.find((x) => x.name === W.sel) || null;
    const where = (x) => (x.activity ? actText(x.activity) : x.phase === 'TOWN' ? x.town : x.phase === 'STORE' ? `лавка, ${x.town}` : x.phase === 'PARTY' ? partyText(x) : x.phase === 'RECRUIT' ? 'идёт к позвавшему' : x.phase === 'DEAD' ? `убит${x.spot ? `, ${x.spot}` : ''}` : x.spot && x.party ? `${x.spot} · ${partyText(x)}` : x.spot) || 'выбирает спот';
    const tbody = rows.map((x) => `<tr data-n="${esc(x.name)}" class="${x.name === W.sel ? 'sel' : ''}">
        <td title="${esc(x.name)}"><span class="nm">${esc(x.name)}</span></td><td class="w-n">${x.level ?? '—'}</td><td title="${esc(x.cls)}">${esc(x.cls) || '<span class="w-muted">—</span>'}</td>
        <td title="${x.phase ? `${PH[x.phase]}: ${esc(where(x))}` : ''}">${x.phase ? `<span class="w-phase"><i class="w-sw w-ph-${x.phase}"></i>${esc(where(x))}</span>` : '<span class="w-muted">нет данных</span>'}</td>
        <td class="w-n">${x.adena != null ? money(x.adena) : '—'}</td><td class="w-n">${x.earnedPerHour ? money(x.earnedPerHour) : '—'}</td>
        <td>${x.strategy ? `<span class="w-dec" title="${x.goal ? `цель: ${esc(x.goal)} · ` : ''}«${esc(x.strategy.thought)}»">${esc(decisionText(x.strategy.decision))}</span>${refused(x.strategy)}` : '<span class="w-muted">—</span>'}</td></tr>`).join('')
      + (W.filter === 'ALL' && !W.query ? secretRows(h.secret) : '');
    const anyStarted = h.items.some((x) => x.level != null);
    const table = anyStarted || !running()
      ? `<table><colgroup><col style="width:15%"><col style="width:7%"><col style="width:17%"><col style="width:26%"><col style="width:11%"><col style="width:11%"><col style="width:13%"></colgroup>
          <thead><tr><th>Имя</th><th class="w-n">Ур.</th><th>Профессия</th><th>Где и чем занят</th><th class="w-n">Адена</th><th class="w-n" title="Доход с охоты в час">В час</th><th>Стратег</th></tr></thead><tbody>${tbody}</tbody></table>${rows.length ? '' : '<div class="w-blank">Никого не нашлось — сбрось фильтр или поиск.</div>'}`
      : '<div class="w-blank">Пешки ещё не начинали путь.<br>Они выходят с 1 уровня в стартовых деревнях своих рас — после сброса это 10 секунд.</div>';
    main.innerHTML = `<div class="w-pop">
      <div class="w-pop-l">
        <div class="w-tools"><input class="search" id="worldQuery" placeholder="Найти по имени" value="${esc(W.query)}"><div class="w-chips">${chips}</div><span class="spacer"></span>
          <select id="worldSort"><option value="level">по уровню</option><option value="name">по имени</option><option value="earned">по доходу</option><option value="adena">по адене</option></select></div>
        ${running() ? '' : `<div style="padding:10px 14px 0">${serverOffNote()}</div>`}
        ${stale() && h.live ? `<div style="padding:10px 14px 0"><div class="note w-note-warn">Данные устарели: сервер ${liveAge()} с не обновлял состояние. Строки приглушены, пока не придут свежие.</div></div>` : ''}
        <div class="w-tbl ${stale() ? 'stale' : ''}" data-keep="tbl">${table}</div>
        <div class="w-tools" style="border-top:1px solid var(--line);border-bottom:0"><span class="w-muted" style="font-size:12.5px">${rows.length} из ${h.items.length} · обновляется раз в 10 с</span><span class="spacer"></span><button class="sbtn danger" id="worldResetAll">Сбросить всех</button></div>
      </div>
      <div class="w-pop-r" data-keep="card">${sel ? hunterCard(sel, h) : '<div class="w-blank">Выбери пешку в списке — здесь появится её карточка: что делает, экономика, квест, лавка и мысли стратега.</div>'}</div>
    </div>`;
    $('worldSort').value = W.sort;
    $('worldQuery').oninput = (e) => { W.query = e.target.value; render(true); };
    $('worldSort').onchange = (e) => { W.sort = e.target.value; render(true); };
    main.querySelectorAll('[data-f]').forEach((b) => (b.onclick = () => { W.filter = b.dataset.f; render(true); }));
    main.querySelectorAll('tbody tr[data-n]').forEach((tr) => (tr.onclick = () => { W.sel = tr.dataset.n; render(true); }));
    $('worldResetAll').onclick = () => resetHunters(null);
    main.querySelectorAll('[data-reset]').forEach((b) => (b.onclick = () => resetHunters(b.dataset.reset)));
  }
  // Строка секретного персонажа: последней, без данных, с глюками; от уровня — еле видное «76». Не выбирается.
  const GLITCH = '▓▒░█▚▞#%&?¿§∆';
  const glitchText = (n) => Array.from({ length: n }, () => GLITCH[Math.floor(Math.random() * GLITCH.length)]).join('');
  function secretRows(list) {
    return (list || []).map((x) => `<tr class="w-secret" translate="no" aria-hidden="true">
        <td><span class="nm w-glitch" data-glitch="8">${glitchText(8)}</span></td><td class="w-n"><span class="w-ghost">${x.level ?? ''}</span></td>
        <td><span class="w-glitch" data-glitch="6">${glitchText(6)}</span></td><td colspan="4"><span class="w-glitch w-glitch-dim" data-glitch="22">${glitchText(22)}</span></td></tr>`).join('');
  }
  setInterval(() => document.querySelectorAll('.w-glitch').forEach((el) => {
    if (Math.random() < 0.5) el.textContent = glitchText(+el.dataset.glitch || 6);
  }), 140);
  function hunterCard(x, h) {
    const st = h.strategy;
    // Настоящий квест (HunterRealQuests): «Orc Hunting 7/10», имя — как в игре.
    const q = x.realQuest ? `<span translate="no">${esc(x.realQuest)}</span>` : x.quest ? (x.quest.ready ? `${x.quest.level} ур. — сделан, несёт сдавать` : `${x.quest.level} ур. — до ${hhmm(x.quest.until)}`) : '—';
    let next = '—';
    if (x.nextThink && st && st.when !== 'OFF') {
      const m = Math.ceil((x.nextThink - Date.now()) / 60000);
      next = st.when === 'WITH_PLAYERS' && !h.players ? 'ждёт живых игроков' : m <= 0 ? (x.phase === 'HUNT' ? 'думает…' : 'когда вернётся на спот') : `через ${m} мин`;
    }
    const facts = [
      ['Уровень', x.level ?? 'ещё не начинал'], ['Профессия', esc(x.cls) || '—'],
      ['Занятие', x.phase ? `<span class="w-phase"><i class="w-sw w-ph-${x.phase}"></i>${PH[x.phase]}</span>` : '<span class="w-muted">нет данных</span>'],
      ...(x.activity ? [['Сейчас', `<b>${esc(actText(x.activity))}</b>${x.activity.since ? ` <span class="w-muted">· ${ago(x.activity.since)}</span>` : ''}`
        + (x.activity.place ? (x.activity.leader ? `<br>сбор: ${esc(x.activity.place)}, ведёт он` : `<br>сбор: ${esc(x.activity.place)}`) : '')
        + (x.activity.result ? `<br><span class="w-muted">${esc(x.activity.result)}</span>` : '')]] : []),
      // Цель ставит мозг-стратег («Разум 2.0», шаг 3) — свободный текст модели, переводчик окна его не трогает.
      ['Цель', x.goal ? `<span translate="no">${esc(x.goal)}</span>` : '—'],
      ['Настроение', MOOD[x.mood] || '—'], ['Отношения', relationsText(x.relations)],
      // Соперник и открытые обиды (ключи HunterRivals и HunterQuarrels): нет — нет и строк.
      ...(x.rival ? [['Соперник', `<bdi>${esc(x.rival.name)}</bdi>${x.rival.level ? ` <span class="w-muted">${x.rival.level} ур.</span>` : ''} <span class="w-muted">· счёт ${esc(x.rival.score)}</span>`]] : []),
      ...(x.quarrels ? [['В обиде на', `<bdi>${esc(x.quarrels.name)}</bdi> (<bdi>${REL_WHY[x.quarrels.deed] || esc(x.quarrels.deed)}</bdi>)${x.quarrels.thing ? ` <span class="w-muted">· ${esc(x.quarrels.thing)}</span>` : ''}${x.quarrels.place ? ` <span class="w-muted">· ${esc(x.quarrels.place)}</span>` : ''}${x.quarrels.open > 1 ? ` <span class="w-muted">· всего ${x.quarrels.open}</span>` : ''}`]] : []),
      ['Спот', esc(x.spot) || '—'], ['Ближайший город', esc(x.town) || '—'], ['Пати', esc(partyText(x)) || '—'], ['Клан', clanText(x)],
      ['Адена', x.adena != null ? money(x.adena) : '—'], ['Доход с охоты', x.earnedPerHour ? `~${money(x.earnedPerHour)}/ч` : '—'],
      ['Квест', q], ['На профу', x.professionDue ? `не хватает ${money(x.professionDue)}` : x.phase ? 'не копит' : '—'],
    ];
    // store.kind: sell — продаёт добычу, buy — скупка «Куплю …» (docs/PHANTOMS.md, 4.29); без kind — продажа, как раньше.
    const buy = x.store?.kind === 'buy';
    const store = x.store ? `<div class="card" style="margin-top:12px"><h3>${buy ? 'Скупка' : 'Лавка'} в Гиране <span class="r w-muted">до ${hhmm(x.store.until)}</span></h3><div class="w-t2" style="font-size:13px">«${esc(x.store.title)}»${buy ? ' — покупает' : ''}</div>
      <div class="w-goods">${x.store.items.map((i) => goodsLine(buy, i)).join('<br>')}</div></div>` : '';
    const think = x.strategy ? `<div class="card" style="margin-top:12px"><h3>Стратег <span class="r w-muted">${ago(x.strategy.at)}</span></h3>
      <span class="w-dec">${esc(decisionText(x.strategy.decision))}</span>${x.strategy.thought ? `<div class="w-t2" style="font-size:13px;margin-top:6px;font-style:italic;line-height:1.5">«${esc(x.strategy.thought)}»</div>` : ''}
      ${x.strategy.ok === false ? `<div class="w-muted" style="font-size:12px;margin-top:6px">не вышло: <span>${esc(x.strategy.reason || '—')}</span></div>` : ''}
      <div class="w-muted" style="font-size:12px;margin-top:6px">следующее решение: ${next}</div></div>` : '';
    return `<div class="w-card-h"><span class="big">${esc(x.name)}</span><span class="w-muted">${x.level ? `${x.level} ур.` : ''}</span></div>
      <div class="w-facts">${facts.map(([k, v]) => `<span>${k}</span><span>${v}</span>`).join('')}</div>${store}${think}
      <div class="note" style="margin-top:12px;font-size:12px">Здесь только то, что сервер отдаёт в L2HubHunters.json: опыта в %, HP, обид и шмота там нет.</div>
      ${x.level != null ? `<div class="row2" style="margin-top:12px"><button class="sbtn danger" data-reset="${esc(x.name)}">Сбросить прогресс</button></div>` : ''}`;
  }
  async function resetHunters(name) {
    const n = W.h.items.length, chron = W.chron;
    const ok = await ask({
      title: name ? `Сбросить ${esc(name)}?` : 'Сбросить всех пешек?', danger: true, ok: name ? `Сбросить ${esc(name)}` : 'Сбросить всех',
      // Текст после </b> — свой узел DOM: каждый вариант — целой фразой (английский переводчик окна).
      body: `${worldLine(chron)}<p>${name ? `<b>${esc(name)}</b> удалится из базы и начнёт заново с 1 уровня: уровень, профессия, адена, шмот и квесты пропадут.`
        : `<b>Все ${n} пешек</b> удалятся из базы и начнут заново с 1 уровня: уровень, профессия, адена, шмот и квесты пропадут.`}</p>
        <p class="w-small">Перед сбросом лаунчер сам снимет бэкап базы <span class="w-cmd">before-reset</span> — откат: вкладка «Бэкапы» у хроники, только на остановленном сервере. ${running() ? 'Сервер запущен — сброс за 10 секунд, без рестарта.' : 'Сервер выключен — сброс выполнится при старте.'}</p>`,
    });
    if (!ok || !sameWorld(chron)) return;
    const r = await api.reset_hunters(chron, name ? [name] : ['ALL']);
    if (!r.ok) return toast(r.error, true);
    toast(running() ? 'Сброс — в течение 10 секунд.' : 'Сброс выполнится при старте сервера.');
    setTimeout(() => tick10(), 11000);
  }

  // ---------- Напарники ----------
  // Что умеют — по нынешним патчам 0008–0011 и 0022 (ROLE_JOB в brain.py, PhantomOrders).
  const COMP_INFO = {
    HEALER: { job: 'Лечит пати, поднимает павших, в драку не лезет; садится на MP.', can: ['хил по просьбе и сам, когда у своих мало HP', 'рес павших', 'идёт следом, ждёт по команде, садится и встаёт', 'реплики на события: твой уровень, смерть, рес, отдых'] },
    BUFFER: { job: 'Держит бафы на всей пати, немного хилит и ресает, в драку не лезет.', can: ['баф пати по просьбе и при вступлении', 'немного хила и рес', 'идёт следом, ждёт по команде, садится и встаёт', 'реплики на события: твой уровень, смерть, рес, отдых'] },
    ARMED: { job: 'Держит песни, танцы или чанты на пати, а когда всё висит — дерётся.', can: ['баф пати по просьбе и при вступлении', 'бьёт твою цель, качается рядом или ведёт кач', 'идёт следом, ждёт по команде, садится и встаёт'] },
    MANA: { job: 'Льёт ману магам и хилерам, а когда кому-то плохо — лечит.', can: ['«лей ману» и «хватит маны»', 'бережёт свою ману на хил', 'бафает своих, ресает павших', 'идёт следом, ждёт по команде, садится и встаёт'] },
    TANK: { job: 'Держит мобов на себе и снимает их с лекаря, магов и остальных.', can: ['бьёт твою цель, качается рядом или ведёт кач', 'снимает моба, который бьёт своих; чужих и спящих не трогает', 'идёт следом и ждёт по команде'] },
    DAMAGE: { job: 'Бьёт цель напарника.', can: ['бьёт твою цель, качается рядом или ведёт кач', 'идёт следом и ждёт по команде'] },
  };
  const COMP_ROLE = { HEALER: 'хилер', BUFFER: 'баффер', TANK: 'танк', DAMAGE: 'дамагер' };
  // Новые роли High Five — по ключу профиля (tools/fake_companions_h5.py): что за роль и какая справка.
  const COMP_PROFILE = { silver_ranger: ['лучник'], treasure_hunter: ['кинжальщик'], swordsinger: ['певец', 'ARMED'], bladedancer: ['танцор', 'ARMED'], warcryer: ['чанты', 'ARMED'],
    overlord: ['бафы орка', 'ARMED'], mana_elven_elder: ['мана', 'MANA'], mana_shillien_elder: ['мана', 'MANA'] };
  const COMP_MODE = { ASSIST: 'идёт следом и бьёт цель хозяина', FOLLOW: 'идёт следом, только защищается', STAY: 'стоит на месте', HUNT: 'качается рядом с хозяином: сам бьёт мобов вокруг', LEAD: 'ведёт кач: сам выбирает мобов, хозяин идёт за ним' };
  // Режим словами — те же, что в окне .buddy (PersonalRoles.label): лекарь и баффер с посохом не дерутся.
  const compMode = (c) => ((c.role === 'HEALER' || c.role === 'BUFFER') && !c.armed
    ? [c.mode === 'STAY' ? 'стоит на месте' : 'идёт следом', c.mana ? 'льёт ману' : c.role === 'HEALER' ? 'лечит и поднимает' : 'держит бафы на пати']
    : [c.armed ? 'держит бафы на пати' : '', COMP_MODE[c.mode] || '']).filter(Boolean);
  function compView(main) {
    if (W.compsErr) { main.innerHTML = errorView(W.compsErr); return; }
    if (!W.comps) { main.innerHTML = loadingView(); return; }
    if (!W.comps.ok) { main.innerHTML = `<div class="note">${esc(W.comps.error)}</div>`; return; }
    const cards = W.comps.items.map((c) => {
      const [role, kind] = COMP_PROFILE[c.profile] || [COMP_ROLE[c.role] || c.role];
      const info = COMP_INFO[kind || c.role] || { job: '', can: [] };
      return `<div class="card w-comp"><div class="w-card-h"><span class="big">${esc(c.name)}</span><span class="role">${esc(role)}</span><span class="spacer"></span>
        ${c.online ? '<span class="w-pill"><i class="dot on"></i>в мире</span>' : '<span class="w-pill"><i class="dot"></i>не в мире</span>'}</div>
        <div class="w-facts"><span>Сейчас</span><span>${c.level ? `${c.level} ур. · ${esc(c.cls)}` : W.comps.db ? 'появится сам после «Позвать» в игре: .buddy или Alt+B → «Напарники»' : 'база выключена'}</span>
        ${c.owner && c.mode ? `<span>Режим</span><span>${compMode(c).map((t) => `<span>${esc(t)}</span>`).join(', ')}</span><span>Ходит с</span><span>${esc(c.owner)}</span>` : ''}
        <span>Путь класса</span><span>${esc(c.classPath.join(' → ')) || '—'}</span>
        <span>Имена в чате</span><span>${esc([c.name, ...c.aliases].join(', '))}</span></div>
        <div class="w-t2" style="font-size:13px;margin-top:10px;line-height:1.5">${esc(info.job)}</div><ul>${info.can.map((t) => `<li>${esc(t)}</li>`).join('')}</ul>
        ${c.traits ? `<div class="w-muted" style="font-size:12.5px;margin-top:8px;line-height:1.5;font-style:italic">«${esc(c.traits)}»</div>` : ''}</div>`;
    }).join('');
    main.innerHTML = `<div class="card" style="margin-bottom:12px"><h3>Как с ними играть — всё в игре</h3>
        <div class="w-t2" style="font-size:13.5px;line-height:1.8">Позвать: <span class="w-cmd">.buddy</span> или Alt+B → «Напарники» → «Позвать» — прибежит, подтянется до твоего уровня и вступит в пати.<br>
        Приказы словами в чате пати, шёпотом или в белый чат рядом: <span class="w-cmd">за мной</span> <span class="w-cmd">стой</span> <span class="w-cmd">бафни</span> <span class="w-cmd">хил</span> <span class="w-cmd">рес</span> <span class="w-cmd">лей ману</span> <span class="w-cmd">кач тут</span> <span class="w-cmd">веди</span> <span class="w-cmd">сядь</span> <span class="w-cmd">встань</span> <span class="w-cmd">пока</span>. Одному — по имени: <span class="w-cmd">Митяй, бафни</span>.<br>
        Поведение (опыт, лут, дистанции, реплики) — в «Создателе», группа «Поведение напарников».</div>
        <div class="note" style="margin-top:10px">Из лаунчера напарниками не управляют: они живут только рядом с тобой в игре. Здесь — справка и состояние; уровень и класс — из базы.</div></div>
      <div class="w-grid" style="grid-template-columns:repeat(2,minmax(0,1fr))">${cards}</div>`;
  }

  // ---------- Разум ----------
  const STRAT_KEYS = ['when', 'HunterStrategyPerHour', 'HunterStrategyPerMinute', 'HunterStrategySayChance'];
  const stratFrom = (st) => Object.fromEntries(STRAT_KEYS.map((k) => [k, st[k]]));
  const stratDirty = () => W.strat && W.h?.strategy && STRAT_KEYS.some((k) => String(W.strat[k]) !== String(W.h.strategy[k]));
  const BRAIN_KEYS = (s) => [s.mode, s.maxTokens, s.priceIn, s.priceOut, s.api.baseUrl, s.api.model, s.local.baseUrl, s.local.model,
    s.extended?.enabled, s.extended?.dailyUsd, s.voice?.live, s.voice?.swear, s.voice?.world, s.voice?.forum].map(String).join('|');
  const brainDirty = () => W.brain?.ok && W.brainEdit && BRAIN_KEYS(W.brainEdit) !== BRAIN_KEYS(W.brain.settings);
  // «Разум» (docs/MIND.md, шаг 5): «Мысли» — лента решений стратега с итогами, «Выводы» — опыт охотников, «Память» — разговоры
  // фантомов с заметками, «Модель и стратег» — настройки. Лента, выводы и память — из базы мозгов (Api.mind_view), и без сервера.
  const MIND_TABS = [['feed', 'Мысли'], ['lessons', 'Выводы'], ['memory', 'Память'], ['settings', 'Модель и стратег']];
  function mindView(main) {
    const head = mindState() + `<div class="w-mtabs"><span class="seg" id="worldMindTab">${MIND_TABS.map(([k, t]) => `<button data-t="${k}" class="${W.mindTab === k ? 'on' : ''}">${t}</button>`).join('')}</span></div>`;
    if (W.mindTab === 'settings') mindSettings(main, head);
    else if (W.mindErr) main.innerHTML = head + errorView(W.mindErr);
    else if (!W.mind) main.innerHTML = head + loadingView();
    else if (!W.mind.ok) main.innerHTML = head + `<div class="note">${esc(W.mind.error)}</div>`;
    else { main.innerHTML = head + { feed: mindFeed, lessons: mindLessons, memory: mindMemory }[W.mindTab](); bindMind(main); }
    const toggle = $('worldBrainToggle');
    if (toggle) toggle.onclick = async () => {
      toggle.disabled = true;
      const on = W.brain.enabled === false;
      const r = await api.set_mod_switch(W.chron, 'brains', on);
      if (!r.ok) { toggle.disabled = false; return toast(r.error, true); }
      await loadBrain();
      if (on) toast(running() ? 'Мозги включены — заработают после перезапуска сервера.' : 'Мозги включены.');
      else toast(running() ? 'Мозги выключены — замолчат после перезапуска сервера.' : 'Мозги выключены.');
      render(true);
    };
    main.querySelectorAll('#worldMindTab button').forEach((x) => (x.onclick = () => {
      W.mindTab = x.dataset.t;
      render();
      if (x.dataset.t !== 'settings') loadMind().then(() => W.open && W.screen === 'mind' && render(true));
    }));
  }
  // Связь с моделью — над всеми вкладками: пустая лента часто объясняется тем, что модели нет.
  function mindState() {
    if (!W.brain?.ok || !W.brainEdit) return '';
    const b = brainComp();
    const s = W.brainEdit;
    const st = W.h?.strategy;
    // Главный выключатель мозгов (FakePlayerBrain, modes.brains_enabled): null — у сборки его нет, кнопки тоже нет.
    const off = W.brain.enabled === false;
    const toggle = W.brain.enabled === true || off
      ? `<button class="sbtn" id="worldBrainToggle" style="margin-left:auto;flex:none;align-self:center" title="Без мозгов сервер не делает ни одного запроса к модели: пешки, напарники и фейки отвечают готовыми репликами и решают по правилам">${off ? 'Включить мозги' : 'Выключить мозги'}</button>` : '';
    let state;
    if (off) state = ['var(--off)', 'Мозги выключены', 'Пешки, напарники и фейки отвечают готовыми репликами и решают по правилам. Запросов к модели нет, платить не за что.'];
    else if (!running()) state = ['var(--off)', 'Мозги спят вместе с сервером', 'Сервис мозгов поднимается вместе с сервером. Модель и тариф можно менять и сейчас.'];
    else if (b.state === 'nokey' || (s.mode === 'api' && !W.brain.key)) state = ['var(--warn)', 'Мир живёт без LLM: нет ключа', `Пешки качаются, торгуют и ходят в пати по правилам, фейки и напарники отвечают заготовками. Положи ключ одной строкой в data\\brain\\${esc(s.api.keyFile)} — подхватится со следующей реплики.`];
    else if (b.state === 'off') state = ['var(--bad)', 'Сервис мозгов не отвечает', 'Мир не остановился: решают правила, реплики — заготовки. Перезапуск сервера поднимет мозги заново.'];
    else if (llmDown(b)) state = ['var(--bad)', 'LLM недоступна', `Последняя ошибка: <span class="w-cmd">${esc(b.lastError)}</span>. Мир не остановился: решают правила, реплики — заготовки.`];
    else if (st && st.when === 'OFF') state = ['var(--warn)', 'LLM на связи, стратег выключен', 'Фейки и напарники говорят через модель, пешки решают по правилам — это не остановка мира.', llmNotes(b)];
    else {
      const think = !st ? '' : st.when === 'ALWAYS' ? ' Стратег думает всегда.' : W.h.players ? ` Стратег думает: живых игроков — ${W.h.players}.` : ' Стратег ждёт живых игроков: без них решают правила, запросы не тратятся.';
      // Каждый вариант — целой фразой, мысль стратега — своим узлом (английский переводчик окна).
      const replies = b.lastReplyAt ? `Последний ответ в ${esc(b.lastReplyAt)}, сбоев модели с запуска — ${b.errors ?? 0}.` : `сбоев модели с запуска — ${b.errors ?? 0}.`;
      state = ['var(--ok)', `LLM на связи: ${esc(b.model || '')}`, replies + (think ? ` <span>${think.trim()}</span>` : ''), llmNotes(b)];
    }
    return `<div class="w-state"><span class="ic" style="border-color:${state[0]}"><i class="dot" style="background:${state[0]}"></i></span><div><b>${state[1]}</b><p>${state[2]}</p>${state[3] ? `<p>${state[3]}</p>` : ''}</div>${toggle}</div>`;
  }
  // Мелочи под «LLM на связи»: сбой, после которого модель снова ответила; ответы, которые не пошли в дело; свой лимит.
  function llmNotes(b) {
    return [
      // lastError и lastBad — сообщения brain.py: переводятся целиком; ответ модели внутри lastBad по-русски — вся строка останется русской.
      b.errors && b.lastError ? `<span>Модель снова отвечает, последний сбой — <span class="w-cmd">${esc(b.lastError)}</span>.</span>` : '',
      b.bad ? `<span>Неудачных ответов — ${b.bad}: за них решили правила, модель тут ни при чём. Последний — <span class="w-cmd">${esc(b.lastBad || '')}</span>.</span>` : '',
      b.limited ? `<span>Свой лимит запросов в минуту срабатывал: ${b.limited}.</span>` : '',
    ].filter(Boolean).join(' ');
  }
  // «Потянет ли этот ПК» (docs/MIND.md, «Своя модель на этом ПК»): замер brain.bench против потолка стратега и прочих запросов (+25 %).
  function benchRow(need) {
    const r = W.brain.bench;
    const loc = W.brain.settings.local;
    const fresh = r && r.mode === 'local' && r.baseUrl === loc.baseUrl && r.model === loc.model;
    let text = 'Шесть запросов размером с настоящие, по одному, — около полуминуты. Замер идёт по сохранённым настройкам.';
    if (fresh) {
      let verdict;
      if (r.fails) verdict = `<span class="bad-text">сбоев ${r.fails} из ${r.requests}: модель не успевает или недоступна</span>`;
      else if (r.empty * 2 >= r.requests) verdict = '<span class="bad-text">пустые ответы: выключи у модели размышление (thinking)</span>';
      else if (!need) verdict = 'стратег выключен — модели хватит болтовни';
      else if (r.perHour >= need * 1.5) verdict = `<span class="ok-text">потянет: нужно ≈ ${need} в час</span>`;
      else if (r.perHour >= need) verdict = `<span class="hint">впритык: нужно ≈ ${need} в час, в пики пешки будут ждать</span>`;
      else verdict = `<span class="bad-text">не потянет: нужно ≈ ${need} в час — убавь «Решений в час» или «Запросов в минуту»</span>`;
      // verdict — иногда с разметкой, поэтому всегда своим узлом: иначе узел замера кончается на « ·» или сливается с ним.
      text = `${esc(r.at)}: ≈ ${r.perHour} запросов в час, в среднем ${r.avgSec} с, худшее ${r.worstSec} с · <span>${verdict}</span>`;
    } else if (r) text += ' Прошлый замер был для другой модели.';
    return `<div class="opt"><div class="l">Потянет ли этот ПК<small>${text}</small></div><button class="sbtn" id="worldBrainBench">Замерить</button></div>`;
  }
  function mindSettings(main, head) {
    if (W.brainErr) { main.innerHTML = head + errorView(W.brainErr); return; }
    if (!W.brain) { main.innerHTML = head + loadingView(); return; }
    if (!W.brain.ok) { main.innerHTML = head + `<div class="note">${esc(W.brain.error)}</div>`; return; }
    const b = brainComp();
    const s = W.brainEdit;
    const st = W.h?.strategy;
    if (st && !W.strat) W.strat = stratFrom(st);
    const m = s.mode;
    const part = s[m];
    const u = W.brain.usage;
    const urow = (t, x) => `<span>${t}</span><span>${x.requests}</span><span>${tokens(x.in + x.out)}</span><span>${x.cost ? usd(x.cost) : '—'}</span>`;
    let stratCard = '<div class="card"><h3>Стратегия пешек</h3><div class="note">В этой сборке нет мозгов-стратега (патч 0019).</div></div>';
    if (st) {
      const perH = Number(W.strat.HunterStrategyPerHour), perM = Math.min(Number(W.strat.HunterStrategyPerMinute), st.rateCap);
      let cost = 'Выключен — запросов к модели нет.';
      if (W.strat.when !== 'OFF' && perH >= 1 && perM >= 1) {
        const n = Math.min(perH * st.hunters, perM * 60);
        cost = `Потолок: ≈ ${n} решений в час на ${st.hunters} пешек · ≈ ${tokens(n * (st.tokensIn + st.tokensOut))} токенов`;
        if (st.mode === 'local') cost += ' · своя модель — бесплатно';
        else if (st.priceIn || st.priceOut) cost += ` · ≈ ${usd((n * (st.tokensIn * st.priceIn + st.tokensOut * st.priceOut)) / 1e6)} в час игры`;
        cost += W.strat.when === 'WITH_PLAYERS' ? '. Без живых игроков — ноль.' : '.';
      }
      const num = (label, hint, key, lo, hi) => `<div class="opt"><div class="l">${label}<small>${hint}</small></div><input class="field ${String(W.strat[key]) !== String(st[key]) ? 'chg' : ''}" style="width:64px" data-sk="${key}" value="${esc(W.strat[key])}" inputmode="numeric" data-lo="${lo}" data-hi="${hi}"></div>`;
      stratCard = `<div class="card"><h3>Стратегия пешек</h3>
        <div class="opt"><div class="l">Когда думать</div><span class="seg" id="worldStratWhen">${[['OFF', 'выкл'], ['WITH_PLAYERS', 'с игроками'], ['ALWAYS', 'всегда']].map(([k, t]) => `<button data-w="${k}" class="${W.strat.when === k ? 'on' : ''}">${t}</button>`).join('')}</span></div>
        ${num('Решений в час на пешку', '1–60, по умолчанию 6', 'HunterStrategyPerHour', 1, 60)}
        ${num('Запросов в минуту на всех', `1–60; мозги дают стратегу до ${st.rateCap}`, 'HunterStrategyPerMinute', 1, 60)}
        ${num('Сказать мысль вслух, %', '0–100, если рядом живой игрок', 'HunterStrategySayChance', 0, 100)}
        <div class="row2"><button class="sbtn primary" id="worldStratSave" ${stratDirty() ? '' : 'disabled'}>Сохранить</button><span class="hint">${stratDirty() ? 'не сохранено' : ''}</span><span class="w-muted" style="font-size:12px">сервер подхватит на ходу</span></div>
        <div class="note" style="margin-top:10px">${cost}</div></div>`;
    }
    const need = st && W.strat.when !== 'OFF'
      ? Math.ceil(Math.min(Number(W.strat.HunterStrategyPerHour) * st.hunters, Math.min(Number(W.strat.HunterStrategyPerMinute), st.rateCap) * 60) * 1.25) : null;
    main.innerHTML = `${head}
      <div class="w-grid w-g3">
        <div class="card"><h3>Модель <span class="r seg" id="worldBrainMode"><button data-m="api" class="${m === 'api' ? 'on' : ''}">облако</button><button data-m="local" class="${m === 'local' ? 'on' : ''}">своя</button></span></h3>
          <div class="opt"><div class="l">Адрес<small>${m === 'api' ? 'OpenAI-совместимый API' : 'LM Studio :1234, Ollama :11434'}</small></div></div>
          <input class="field" style="width:100%" id="worldBrainUrl" value="${esc(part.baseUrl)}">
          ${m === 'local' ? '<div class="row2" style="margin-top:6px"><button class="sbtn" data-preset="http://127.0.0.1:1234/v1">LM Studio</button><button class="sbtn" data-preset="http://127.0.0.1:11434/v1">Ollama</button></div>' : ''}
          <div class="opt"><div class="l">Модель<small>${m === 'api' ? 'например deepseek-flash' : 'пусто — первая загруженная'}</small></div></div>
          <input class="field" style="width:100%" id="worldBrainModel" list="worldModelList" value="${esc(part.model)}"><datalist id="worldModelList">${W.models.map((x) => `<option value="${esc(x)}">`).join('')}</datalist>
          ${m === 'api' ? `<div class="opt"><div class="l">Ключ<small>${esc(W.brain.settings.api.keyFile)} в папке мозгов; сам ключ здесь не показывается${W.brain.keyEnv ? ' · <span>задана переменная DEEPSEEK_API_KEY — она главнее файла</span>' : ''}</small></div>${W.brain.key ? '<span class="ok-text">есть</span>' : '<span class="bad-text">нет</span>'}</div>
          <input class="field" style="width:100%" type="password" id="worldBrainKey" autocomplete="off" spellcheck="false" placeholder="${W.brain.key ? 'новый ключ — заменит прежний' : 'вставь ключ API'}">
          <div class="row2" style="margin-top:6px"><button class="sbtn" id="worldBrainKeySave">Записать ключ</button></div>` : ''}
          ${m === 'local' ? benchRow(need) : ''}
          <div class="opt"><div class="l">Длина ответа<small>токенов, 16–1024</small></div><input class="field" style="width:70px" id="worldBrainTokens" value="${esc(s.maxTokens)}"></div>
          ${extRows(s, u)}
          ${voiceRows(s)}
          <div class="row2"><button class="sbtn" id="worldBrainModels">Список моделей</button><button class="sbtn" id="worldBrainTest" title="Один настоящий запрос к модели">Проверить</button><button class="sbtn primary" id="worldBrainSave" ${brainDirty() ? '' : 'disabled'}>Сохранить</button></div>
          <div class="w-muted" style="font-size:12px;margin-top:8px">${brainDirty() ? '<span class="hint">не сохранено · </span>' : ''}Применяется со следующей реплики, без перезапуска.</div></div>
        ${stratCard}
        <div class="card"><h3>Расходы</h3>
          <div class="w-usage"><span class="h"></span><span class="h">запросов</span><span class="h">токенов</span><span class="h">цена</span>${urow('Сегодня', u.today)}${urow('Неделя', u.week)}${urow('Всё время', u.all)}</div>
          <div class="opt" style="margin-top:8px"><div class="l">Тариф, $ за 1 млн токенов<small>вход / выход — с сайта сервиса</small></div><input class="field" style="width:56px" id="worldPriceIn" value="${esc(s.priceIn || '')}"><input class="field" style="width:56px" id="worldPriceOut" value="${esc(s.priceOut || '')}"></div>
          ${st ? `<div class="opt"><div class="l">В среднем на запрос<small>${st.requests >= 10 ? `по usage.json, ${st.requests} запросов` : 'оценка, запросов пока мало'}</small></div><span class="w-t2">${st.tokensIn} / ${st.tokensOut}</span></div>` : ''}
          <div class="opt"><div class="l">С запуска сервиса мозгов<small>ответов · молчал · ошибок · решений</small></div><span class="w-t2">${b.state === 'off' ? '—' : `${b.replies ?? '—'} · ${b.silent ?? '—'} · ${b.errors ?? '—'} · ${b.decisions ?? '—'}`}</span></div>
          <div class="w-muted" style="font-size:12px;margin-top:8px">${st ? `Лимитов в деньгах сервер не знает: есть потолки запросов (40 в минуту на всё, стратегу — до ${st.rateCap}). Тариф нужен для оценки цены.` : 'Лимитов в деньгах сервер не знает: есть потолки запросов (40 в минуту на всё). Тариф нужен для оценки цены.'}</div></div>
      </div>`;
    const edit = () => { renderHead(); };
    main.querySelectorAll('#worldBrainMode button').forEach((x) => (x.onclick = () => { W.brainEdit.mode = x.dataset.m; render(true); }));
    main.querySelectorAll('[data-preset]').forEach((x) => (x.onclick = () => { W.brainEdit.local.baseUrl = x.dataset.preset; render(true); }));
    $('worldBrainUrl').onchange = (e) => { W.brainEdit[m].baseUrl = e.target.value.trim(); render(true); };
    $('worldBrainModel').onchange = (e) => { W.brainEdit[m].model = e.target.value.trim(); render(true); };
    $('worldBrainTokens').onchange = (e) => { W.brainEdit.maxTokens = Number(e.target.value) || 0; render(true); };
    const ext = $('worldBrainExt');
    if (ext) ext.onclick = async () => {
      const on = !W.brainEdit.extended.enabled;
      if (on && !(await ask({ title: 'Расширенное обдумывание', ok: 'Включить', body: extWarning(W.brainEdit) }))) return;
      W.brainEdit.extended.enabled = on;
      render(true);
    };
    $('worldBrainVoice').onclick = () => { W.brainEdit.voice.live = !W.brainEdit.voice.live; render(true); };
    const swear = $('worldBrainSwear');
    if (swear) swear.onclick = () => { W.brainEdit.voice.swear = !W.brainEdit.voice.swear; render(true); };
    $('worldBrainWorld').onclick = () => { W.brainEdit.voice.world = !W.brainEdit.voice.world; render(true); };
    $('worldBrainForum').onclick = () => { W.brainEdit.voice.forum = !W.brainEdit.voice.forum; render(true); };
    const extUsd = $('worldBrainExtUsd');
    if (extUsd) extUsd.onchange = (e) => { W.brainEdit.extended.dailyUsd = Number(e.target.value.replace(',', '.')) || 0; render(true); };
    $('worldPriceIn').onchange = (e) => { W.brainEdit.priceIn = Number(e.target.value.replace(',', '.')) || 0; render(true); };
    $('worldPriceOut').onchange = (e) => { W.brainEdit.priceOut = Number(e.target.value.replace(',', '.')) || 0; render(true); };
    $('worldBrainModels').onclick = async () => {
      const r = await api.brain_models(W.chron, W.brainEdit.mode, W.brainEdit[W.brainEdit.mode].baseUrl);
      if (!r.ok) return toast(r.error, true);
      W.models = r.models;
      render(true);
      toast(r.models.length ? `Моделей: ${r.models.length} — выбери в поле «Модель».` : 'Сервер ответил, но моделей нет: загрузи модель.', !r.models.length);
    };
    const benchBtn = $('worldBrainBench');
    if (benchBtn) benchBtn.onclick = async () => {
      if (brainDirty()) return toast('Сначала сохрани правки модели: замер идёт по сохранённым настройкам.', true);
      benchBtn.disabled = true;
      toast('Замеряю свою модель — около полуминуты…');
      const r = await api.brain_bench(W.chron);
      if (!r.ok) { benchBtn.disabled = false; return toast(`Замер не вышел: ${r.error}`, true); }
      toast(`≈ ${r.bench.perHour} запросов в час, в среднем ${r.bench.avgSec} с.`, !!(r.bench.fails || r.bench.empty));
      await loadBrain(); render(true);
    };
    const keySave = $('worldBrainKeySave');
    if (keySave) keySave.onclick = async () => {
      const box = $('worldBrainKey');
      if (!box.value.trim()) return toast('Вставь ключ в поле слева.', true);
      const r = await api.save_brain_key(W.chron, box.value);
      box.value = '';
      if (!r.ok) return toast(r.error, true);
      toast(r.keyEnv ? `Ключ записан в ${r.keyFile}, но действует переменная DEEPSEEK_API_KEY. Жми «Проверить».` : `Ключ записан в ${r.keyFile}. Жми «Проверить».`, r.keyEnv);
      await loadBrain(); render(true);
    };
    $('worldBrainTest').onclick = async () => {
      if (brainDirty()) return toast('Сначала сохрани правки модели: проверка идёт по сохранённым настройкам.', true);
      toast('Спрашиваю модель…');
      const r = await api.brain_test(W.chron);
      if (!r.ok) return toast(`Не ответила: ${r.error}`, true);
      toast(`${r.model}: «${r.reply}» за ${(r.ms / 1000).toFixed(1)} с`);
      await loadBrain(); render(true);
    };
    $('worldBrainSave').onclick = async () => {
      const r = await api.save_brain_settings(W.chron, W.brainEdit);
      if (!r.ok) return toast(r.error, true);
      toast(W.brainEdit.mode === 'api' ? 'Сохранил: мозги в облаке.' : 'Сохранил: своя модель на этом ПК.');
      W.brainEdit = null;
      await Promise.all([loadBrain(), loadHunters()]);
      render(true);
    };
    if (st) {
      main.querySelectorAll('#worldStratWhen button').forEach((x) => (x.onclick = () => { W.strat.when = x.dataset.w; render(true); }));
      main.querySelectorAll('[data-sk]').forEach((i) => (i.onchange = () => { W.strat[i.dataset.sk] = i.value.trim(); render(true); }));
      $('worldStratSave').onclick = async () => {
        const r = await api.set_hunter_strategy(W.chron, W.strat);
        if (!r.ok) return toast(r.error, true);
        toast({ OFF: 'Стратег выключен: пешки живут по правилам.', WITH_PLAYERS: 'Сохранил: стратег думает, пока в игре есть игроки.', ALWAYS: 'Сохранил: стратег думает всегда.' }[W.strat.when] + (running() ? ' Сервер подхватит на ходу.' : ''));
        W.strat = null;
        await loadHunters();
        render(true);
      };
    }
    edit();
  }

  // Числа итогов: «+2,4%», «−38к», в час — по минутам на месте.
  const num1 = (x) => Number(x || 0).toLocaleString(L2I18N.locale, { maximumFractionDigits: 1 });
  const signed = (x, f) => (x < 0 ? `−${f(-x)}` : `+${f(x)}`);
  const perHour = (x, min) => (min ? (x * 60) / min : 0);
  // Давно — дата и время, недавно — «N мин назад».
  const when = (ms) => (Date.now() - ms < 12 * 3600e3 ? ago(ms) : new Date(ms).toLocaleString(L2I18N.locale, { day: '2-digit', month: '2-digit', hour: '2-digit', minute: '2-digit' }));
  const hunterLevel = (fpc, level) => level || (W.h?.items || []).find((x) => x.name === fpc)?.level || 0;
  // Итог решения из журнала (шаг 4): не вышло, вышло не всё, и что дало за время до следующего решения.
  function resultHtml(r) {
    if (!r) return '';
    const parts = [];
    if (r.minutes >= 1) {
      // Поход в город — без опыта и мобов: там важны деньги и время, «+0% уровня, без смертей» — шум.
      const hunted = r.exp || r.kills;
      if (hunted) parts.push(`${signed(r.exp, num1)}% уровня`);
      if (hunted || r.deaths) parts.push(r.deaths ? `смертей ${r.deaths}` : 'без смертей');
      if (r.adena) parts.push(`адена ${signed(r.adena, money)}`);
      if (r.kills) parts.push(`мобов ${r.kills}`);
      if (r.party >= 1) parts.push(`в пати ${Math.round(r.party)} мин`);
    }
    const head = !r.ok ? '<span class="bad-text">не вышло</span>' : r.reason ? '<span class="w-t2">вышло не всё</span>' : '';
    // reason — наш текст из ядра (перевод — ключи из seen.json), spot — имя спота со стороной света: оба переводятся.
    const why = r.reason ? `: <span>${esc(r.reason)}</span>` : '';
    const span = r.minutes >= 1 ? `за ${Math.round(r.minutes)} мин` : '';
    const spot = r.spot ? ` <span>${esc(r.spot)}</span>` : '';
    return `<div class="w-res">${head}${why}${head && span ? ' · ' : ''}${span ? `${span}${spot}: ${parts.join(', ')}` : ''}</div>`;
  }
  function mindFeed() {
    const m = W.mind;
    const items = m.feed.filter((x) => !W.mindWho || x.fpc === W.mindWho);
    const extOn = W.brain?.settings?.extended?.enabled;
    const ext = m.extNow.length ? `<div class="note" style="margin-bottom:12px">Сейчас в расширенном режиме: <b>${m.extNow.map(esc).join(', ')}</b> — решают моделью с размышлением, рядом с живым игроком.</div>`
      : extOn && running() ? '<div class="w-muted" style="font-size:12.5px;margin-bottom:10px">Расширенное обдумывание включено, но за 15 минут никто не решал с размышлением: оно — для пешек рядом с живым игроком.</div>' : '';
    const who = W.mindWho ? `<span class="r"><span class="w-muted">только ${esc(W.mindWho)} · </span><button class="w-link" data-who="">все пешки</button></span>`
      : m.feed.length ? `<span class="r w-muted">последние ${m.feed.length}</span>` : '';
    const rows = items.map((x) => `<div class="it"><button class="w-link who" data-who="${esc(x.fpc)}">${esc(x.fpc)}</button> <span class="w-dec">${esc(decisionText(x.decision))}</span>${x.ext ? ' <span class="w-dec w-ext" title="Решал с размышлением: расширенный режим">думал</span>' : ''} <span class="w-muted">${when(x.at)}</span>`
      + (x.goal ? `<div class="w-t2" style="font-size:12.5px">цель: <span translate="no">${esc(x.goal)}</span></div>` : '')
      + (x.thought ? `<div class="th" translate="no">«${esc(x.thought)}»</div>` : '') + resultHtml(x.result) + '</div>').join('');
    return `${ext}<div class="card"><h3><span>Лента мыслей</span>${who}</h3>
      <div class="w-feed w-mfeed">${rows || `<div class="w-blank">${W.mindWho ? 'У этой пешки решений в ленте нет.' : 'Стратег в этом мире ещё ничего не решал. Решения появятся, когда стратег включён и думает — вкладка «Модель и стратег».'}</div>`}</div>
      <div class="w-muted" style="font-size:12px;margin-top:10px">Итог под решением — что оно дало до следующего: его присылает сервер, когда пешка решает снова. Без итога — решение свежее или сервер собран до «Разума 2.0», шаг 4.</div></div>`;
  }
  function mindLessons() {
    const all = W.mind.hunters;
    if (!all.length) return '<div class="card"><div class="w-blank">Пешки этого мира ещё ничего не решали моделью — ни опыта, ни выводов нет.</div></div>';
    // Без итогов и выводов — одной строкой: карточка «итогов нет» на каждого — шум.
    const hs = all.filter((h) => h.results || h.lessons);
    const bare = all.filter((h) => !h.results && !h.lessons);
    const bareNote = bare.length ? `<div class="note" style="margin-top:12px">Ещё без итогов (${bare.length}): <span translate="no">${bare.map((h) => esc(h.fpc)).join(', ')}</span>. Итоги решений присылает сервер, собранный с «Разумом 2.0», шаг 4: если модуль фантомов устарел — пересобери.</div>` : '';
    const cards = hs.map((h) => {
      const lvl = hunterLevel(h.fpc, h.level);
      const places = h.places.map((p) => `<span>${esc(p.spot)}</span><span>${Math.round(p.minutes)} мин</span><span>${signed(perHour(p.exp, p.minutes), num1)}%</span><span>${num1(perHour(p.deaths, p.minutes))}</span><span>${signed(Math.round(perHour(p.adena, p.minutes)), money)}</span>`).join('');
      const les = h.lessons
        ? `<div class="th" translate="no">${esc(h.lessons.text)}</div><div class="w-muted" style="font-size:12px;margin-top:4px">выводы на ${h.lessons.level} ур. · ${when(h.lessons.at)}</div>`
        : `<div class="w-muted" style="font-size:12.5px">Выводов ещё нет: они пишутся, когда в журнале наберётся 8 итогов (сейчас ${h.results}).</div>`;
      return `<div class="card"><h3><button class="w-link who" data-who="${esc(h.fpc)}" title="Его решения в ленте">${esc(h.fpc)}</button>${lvl ? ` <span class="w-muted w-lv">${lvl} ур.</span>` : ''}
          <span class="r w-muted" style="font-size:12px">решений ${h.decisions} · итогов ${h.results}</span></h3>
        ${les}
        ${places ? `<div class="w-places"><span class="h">где качался</span><span class="h">время</span><span class="h">опыт/ч</span><span class="h">смертей/ч</span><span class="h">адена/ч</span>${places}</div>` : ''}
        ${h.results || h.lessons ? `<div class="row2"><button class="sbtn" data-forget="lessons" data-fpc="${esc(h.fpc)}" data-n="${h.results}">Забыть опыт</button></div>` : ''}</div>`;
    }).join('');
    return `${cards ? `<div class="w-grid w-g2">${cards}</div>` : ''}${bareNote}
      <div class="w-muted" style="font-size:12px;margin-top:10px">Опыт по местам — за двое суток на уровнях ±3 от нынешнего, места от 10 минут. Его и выводы пешка видит, когда решает, что делать дальше.</div>`;
  }
  function mindMemory() {
    const m = W.mind;
    if (!m.talks.length) return `<div class="card"><div class="w-blank">Фантомы этого мира ещё ни с кем не разговаривали.</div></div>${forgottenNote()}`;
    // Живые игроки — отдельно от болтовни фантомов между собой (собеседник — охотник или напарник этого мира).
    const bots = new Set([...(W.h?.items || []), ...(W.comps?.items || [])].map((x) => x.name));
    const live = m.talks.filter((t) => !bots.has(t.player));
    const byPlayer = {};
    live.forEach((t) => (byPlayer[t.player] = (byPlayer[t.player] || 0) + 1));
    const players = Object.entries(byPlayer).sort((a, b2) => b2[1] - a[1]).slice(0, 10);
    if (!['ALL', 'BOTS'].includes(W.mindPlayer) && !byPlayer[W.mindPlayer]) W.mindPlayer = 'ALL';
    const chip = (k, t, n) => `<button class="fchip ${W.mindPlayer === k ? 'on' : ''}" data-pl="${esc(k)}">${t} <small>${n}</small></button>`;
    const chips = `<div class="w-chips" style="margin-bottom:12px">${chip('ALL', 'С игроками', live.length)}${players.map(([p, n]) => chip(p, esc(p), n)).join('')}`
      + `${m.talks.length > live.length ? chip('BOTS', 'Фантомы между собой', m.talks.length - live.length) : ''}</div>`;
    const shown = m.talks.filter((t) => (W.mindPlayer === 'ALL' ? !bots.has(t.player) : W.mindPlayer === 'BOTS' ? bots.has(t.player) : t.player === W.mindPlayer));
    const said = (t, r) => (r.role === 'player' ? esc(t.player) : r.role === 'event' ? 'в игре' : esc(t.fpc));
    const rel = (t) => {
      const r = (W.h?.items || []).find((x) => x.name === t.fpc)?.relations?.find((x) => x.name === t.player);
      return r ? ` · <span class="${r.kind === 'enemy' ? 'bad-text' : r.kind === 'friend' ? 'ok-text' : 'w-t2'}">${REL_KIND[r.kind] || r.kind}</span>` : '';
    };
    const cards = shown.map((t) => {
      const key = `${t.fpc}|${t.player}`;
      return `<div class="card w-talk"><h3 class="w-lv">${esc(t.fpc)} <span class="w-muted">↔</span> ${esc(t.player)}${rel(t)}</h3>
        <div class="w-muted w-sub"><span>${t.said ? `реплик ${t.n}, от ${esc(t.player)} ${t.said}` : `реплик ${t.n}`}</span> · ${when(t.at)}</div>
        ${t.note ? `<div class="th" translate="no">${esc(t.note.text)}</div><div class="w-muted" style="font-size:12px;margin-top:4px">заметка о давних разговорах · ${when(t.note.at)}</div>` : '<div class="w-muted" style="font-size:12.5px">Заметки пока нет: она пишется, когда реплик наберётся 24, — до тех пор фантом помнит последние 12 реплик как есть.</div>'}
        <details data-open="${esc(key)}" ${W.mindOpen.has(key) ? 'open' : ''}><summary>последние реплики</summary>
          <div class="w-lines" translate="no">${t.recent.map((r) => `<div><span class="w-muted">${hhmm(r.at)}</span> <b>${said(t, r)}</b>: ${esc(r.text)}</div>`).join('')}</div></details>
        <div class="row2"><button class="sbtn" data-forget="talk" data-fpc="${esc(t.fpc)}" data-pl="${esc(t.player)}" data-n="${t.n}">Забыть разговор</button></div></div>`;
    }).join('');
    return `${chips}${cards ? `<div class="w-grid w-g2">${cards}</div>` : '<div class="card"><div class="w-blank">С живыми игроками фантомы этого мира ещё не разговаривали.</div></div>'}${forgottenNote()}`;
  }
  const forgottenNote = () => `<div class="w-muted" style="font-size:12px;margin-top:10px">«Забыть» не стирает насовсем: строки уходят в архив той же базы мозгов (таблица forgotten), мозги их больше не видят.${W.mind.forgotten ? ` <span>В архиве — ${W.mind.forgotten}.</span>` : ''}</div>`;
  function bindMind(main) {
    main.querySelectorAll('[data-who]').forEach((x) => (x.onclick = () => { W.mindWho = x.dataset.who || null; W.mindTab = 'feed'; render(); }));
    main.querySelectorAll('.w-chips [data-pl]').forEach((x) => (x.onclick = () => { W.mindPlayer = x.dataset.pl; render(true); }));
    main.querySelectorAll('details[data-open]').forEach((d) => (d.ontoggle = () => { if (d.open) W.mindOpen.add(d.dataset.open); else W.mindOpen.delete(d.dataset.open); }));
    main.querySelectorAll('[data-forget]').forEach((x) => (x.onclick = async () => {
      const { forget, fpc, pl, n } = x.dataset;
      const talk = forget === 'talk', chron = W.chron;
      const body = talk
        ? `<p>${esc(fpc)} забудет разговор с ${esc(pl)}: реплики (${n}) и заметку о нём. При следующей встрече — как в первый раз.</p>`
        : `<p>${esc(fpc)} забудет опыт: журнал итогов (${n}) и выводы из него. Опыт начнёт копиться заново.</p>`;
      if (!(await ask({ title: talk ? 'Забыть разговор' : 'Забыть опыт', ok: 'Забыть', danger: true,
        body: `${worldLine(chron)}${body}<p class="w-small">Насовсем не стирается: строки уйдут в архив базы мозгов (таблица forgotten).</p>` }))) return;
      if (!sameWorld(chron)) return;
      const r = await api.mind_forget(chron, forget, fpc, pl || '');
      if (!r.ok) return toast(r.error, true);
      toast(r.lines ? `Забыто строк: ${r.lines}.` : 'Забывать было нечего.');
      await loadMind();
      render(true);
    }));
  }

  // «Расширенное обдумывание» (docs/MIND.md): охотники рядом с игроком решают моделью с размышлением; лимит денег в день.
  function extRows(s, u) {
    const e = s.extended;
    if (s.mode !== 'api') return '<div class="opt"><div class="l">Расширенное обдумывание<small>только в облаке: у своей модели размышления нет</small></div></div>';
    const spent = u.extendedToday || { cost: 0, requests: 0 };
    return `<div class="opt"><div class="l">Расширенное обдумывание<small>пешки рядом с тобой (до ${e.focusMax}) думают с размышлением — дороже</small></div><button class="switch" role="switch" aria-checked="${e.enabled}" id="worldBrainExt"></button></div>
      <div class="opt"><div class="l">Лимит в день, $<small>сегодня: ${usd(spent.cost)} за ${spent.requests} решений; дошли до лимита — до завтра обычные мозги</small></div><input class="field" style="width:56px" id="worldBrainExtUsd" value="${esc(e.dailyUsd)}"></div>`;
  }
  // Живая речь (docs/MIND.md): манера письма и жизнь за окном у фейков, напарников и охотников; мат — отдельно.
  function voiceRows(s) {
    const v = s.voice;
    return `<div class="opt"><div class="l">Живая речь<small>пишут как люди в чате: обрывки, опечатки, жизнь за окном по часам ПК</small></div><button class="switch" role="switch" aria-checked="${v.live}" id="worldBrainVoice"></button></div>
      ${v.live ? `<div class="opt"><div class="l">Мат<small>у кого есть, решает ник: кто-то не матерится совсем</small></div><button class="switch" role="switch" aria-checked="${v.swear}" id="worldBrainSwear"></button></div>` : ''}
      <div class="opt"><div class="l">Слухи мира<small>знают, что случилось на сервере: кто взял РБ, кто с кем воюет, кто сломал пуху, что ты делал другим</small></div><button class="switch" role="switch" aria-checked="${v.world}" id="worldBrainWorld"></button></div>
      <div class="opt"><div class="l">Форум сервера<small>«Общество» → «Форум»: темы из летописи пишут сами жители; новая ветка раз в 4 часа, пока страница открыта</small></div><button class="switch" role="switch" aria-checked="${v.forum}" id="worldBrainForum"></button></div>`;
  }
  function extWarning(s) {
    return `<p>Пешки рядом с тобой — до ${s.extended.focusMax} ближайших, кого ты видишь, с кем ты в пати или говоришь, — будут решать, что делать дальше, моделью с размышлением. Остальные живут по правилам, как сейчас.</p>
      <p>Это дороже: решение около $0,002 — раз в пять дороже обычного. При 3–5 пешках рядом выходит примерно $0,13–0,33 за час игры.</p>
      <p class="note">Больше $${s.extended.dailyUsd} в день не уйдёт: лимит выбран — до завтра обычные мозги. Работает, когда сервер помечает пешек рядом (модуль фантомов).</p>`;
  }

  // ---------- Создатель ----------
  // Метаданные — здесь: в ini нет диапазонов и признака «на ходу». На ходу сервер перечитывает только PhantomHunters.ini (раз в 10 с),
  // остальное — после перезапуска гейм-сервера. Показываются только ключи, которые есть в схеме этой сборки.
  const GROUPS = [['activity', 'Активность пешек'], ['economy', 'Экономика и снабжение'], ['progress', 'Охота и прогрессия'],
    ['players', 'Взаимодействие с игроками'], ['clans', 'Кланы пешек'], ['companions', 'Поведение напарников'], ['ai', 'Параметры ИИ']];
  const META = {
    HuntersMode: ['activity', 'Когда живут пешки', 'enum', ['OFF', 'ALWAYS', 'WITH_PLAYERS'], 'OFF — их нет в мире, ALWAYS — пока запущен сервер, WITH_PLAYERS — только пока в игре есть живой игрок.'],
    HuntersIdleTimeout: ['activity', 'Уходят из мира без игроков через, с', 'int', [0, null], 'Только для «с игроками»: столько ждут после выхода последнего игрока.'],
    HuntersPerSpot: ['activity', 'Пешек на спот', 'int', [1, null], 'Больше не ставится, пока есть свободные споты того же уровня.'],
    HunterTownInterval: ['activity', 'Заход в город раз в, мин', 'int', [1, null], 'Даже если сосов и места хватает.'],
    HunterRespawnDelay: ['activity', 'Лежит убитым, с', 'int', [0, null], 'Потом возвращается в город.'],
    HunterReviveWait: ['activity', 'Ждёт реса, если рядом живой, с', 'int', [0, null], 'Живой игрок (не враг) в 1500 от трупа — лежит дольше: вдруг реснёт. На каст реса ждёт до конца в любом случае. 0 — не ждать.'],
    DropAmountMultiplierByItemId: ['economy', 'Адена с мобов (для всех)', 'list', null, 'Rates.ini: «57,3» — адена ×3. Касается и живых игроков.'],
    HunterDropChanceMultiplier: ['economy', 'Шанс вещей с мобов пешек', 'float', [0, null], 'Только пешкам — чтобы было что ставить в лавку.'],
    HunterShotBudget: ['economy', 'Бюджет на сосы, % свободной адены', 'int', [0, 100], 'Мало денег — бьёт без сосов, как новичок.'],
    HunterShotCount: ['economy', 'Запас сосов', 'int', [0, null], 'Покупает в городе по цене магазина.'],
    HunterAmmoCount: ['economy', 'Запас стрел у лучников', 'int', [0, null], 'Покупаются первыми: без них лук не стреляет.'],
    HunterPotionCount: ['economy', 'Запас хилок', 'int', [0, null], 'AutoUse пьёт их на 40 % HP.'],
    HunterTeleportFee: ['economy', 'Телепорт с 40-го уровня', 'int', [0, null], 'До 40-го бесплатно. Та же цена у телепорта игрока на спот пешки с Alt+B.'],
    HunterProfessionPrices: ['economy', 'Цена профессии', 'list', null, '«уровень:цена;…» — не накопил, качается без профы и копит. 0 — даром (у Essence так по умолчанию).'],
    HunterStoreMinPrices: ['economy', 'Порог вещи для лавки', 'list', null, '«уровень:адена;…» — дороже порога не сдаёт NPC, а продаёт в Гиране.'],
    HunterMaxStores: ['economy', 'Лавок одновременно', 'int', [0, null], ''],
    HunterStoreMinMinutes: ['economy', 'Лавка сидит от, мин', 'int', [1, null], ''],
    HunterStoreMaxMinutes: ['economy', 'Лавка сидит до, мин', 'int', [1, null], ''],
    RateXp: ['progress', 'Опыт (для всех)', 'float', [0, null], 'Rates.ini — касается и живых игроков.'],
    RateSp: ['progress', 'SP (для всех)', 'float', [0, null], 'Rates.ini.'],
    DeathDropChanceMultiplier: ['progress', 'Шанс дропа (для всех)', 'float', [0, null], 'Rates.ini.'],
    DeathDropAmountMultiplier: ['progress', 'Количество дропа (для всех)', 'float', [0, null], 'Rates.ini.'],
    HunterQuests: ['progress', 'Квесты-симуляция', 'bool', null, 'На уровнях из списка берёт квест, через 15–25 мин сдаёт в городе.'],
    HunterQuestLevels: ['progress', 'Уровни квестов', 'list', null, 'Через запятую.'],
    HunterQuestMinutes: ['progress', 'Длительность квеста, мин', 'list', null, '«от,до».'],
    HunterQuestReward: ['progress', 'Награда квеста', 'int', [0, null], 'Награда = это × уровень² адены (40 → 16 тыс. на 20-м).'],
    HunterLfm: ['players', 'Отклик на «лфм»', 'bool', null, 'Слышат «лфм / нужен хил / танк / дд» и просятся в пати.'],
    PhantomGeneralChat: ['players', 'Белый чат рядом', 'bool', null, 'Напарники из пати отвечают вслух, пешка — по имени.'],
    PhantomOverhearChance: ['players', 'Пешка встревает сама, %', 'int', [0, 100], 'Без имени и только если рядом нет других живых.'],
    PhantomOverhearCooldown: ['players', 'Одна пешка встревает не чаще, с', 'int', [0, null], ''],
    PhantomOverhearPlayerCooldown: ['players', 'На одного игрока не чаще, с', 'int', [0, null], ''],
    FakePlayerBrainSayRange: ['players', 'Фейк отвечает в белый чат на расстоянии', 'int', [0, null], '0 — выключить.'],
    HunterInitiative: ['players', 'Пешка заговаривает первой', 'bool', null, 'Заметил живого игрока рядом — иногда сам здоровается или говорит по ситуации. Без мозгов молчит.'],
    HunterInitiativeRange: ['players', 'Замечает игрока на расстоянии', 'int', [100, null], 'Игрок должен побыть рядом пару секунд: пролёт мимо не в счёт.'],
    HunterInitiativeChanceKnown: ['players', 'Шанс со знакомым, %', 'int', [0, 100], 'Знакомый — кто уже писал этой пешке. × общительность пешки (0,2–1,5).'],
    HunterInitiativeChanceStranger: ['players', 'Шанс с незнакомым, %', 'int', [0, 100], '× общительность пешки.'],
    HunterInitiativeHunterCooldown: ['players', 'Одна пешка заговаривает первой не чаще, с', 'int', [0, null], 'С кем угодно.'],
    HunterInitiativePairCooldown: ['players', 'С тем же игроком — не чаще, с', 'int', [0, null], 'Переживает рестарт сервера.'],
    HunterInitiativePlayerGap: ['players', 'К одному игроку любая пешка — не чаще, с', 'int', [0, null], 'Двое разом не здороваются.'],
    HunterInitiativePlayerPerHour: ['players', 'Обращений к одному игроку в час', 'int', [0, null], 'От всех пешек вместе; 0 — выключить.'],
    HunterInitiativeAnswerWait: ['players', 'Ждёт ответа, с', 'int', [10, null], 'Не ответил — эта пешка больше не заговаривает с ним первой, пока игрок сам не напишет.'],
    HunterInitiativeRecentTalk: ['players', 'Говорили недавно — молчит, с', 'int', [0, null], 'Разговор только что был — первым не лезет.'],
    HunterChatQuiet: ['players', 'Тишина в округе после реплики, с', 'int', [0, null], 'Сказал кто-то из фантомов вслух — другие рядом молчат с непрошеным: мысли вслух, «о, опять ты», встрять, заговорить первым. Ответы игроку не ждут. 0 — выключить.'],
    HunterChatSpeakerGap: ['players', 'Сам говоривший молчит, с', 'int', [0, null], 'Следующая непрошеная реплика того же фантома — не раньше.'],
    HunterChatTopicGap: ['players', 'Та же тема рядом — не чаще, с', 'int', [0, null], 'Например, две мысли вслух подряд от соседей по споту.'],
    HunterRelations: ['players', 'Отношения пешек к игрокам', 'bool', null, 'Обида (убил, нападал) и благодарность (хилил, реснул, спас, качались в пати) копятся и остывают. Враг — отказ в пати и «о, опять ты», друг — заговаривает чаще. Выкл — как раньше: убил хоть раз — враг навсегда.'],
    HunterRelationHalfLife: ['players', 'Обида и благодарность остывают вдвое за, ч', 'int', [0, null], 'Часы игры пешки: пока сервер выключен, не остывают. 0 — не остывают.'],
    HunterNeighbors: ['players', 'Пешки помогают и спорят между собой', 'bool', null, 'Хилеры-пешки хилят и ресают соседних пешек (врагам — нет); «отжал моба» — обида тому, кто стал бить чужого моба (пешке или тебе).'],
    HunterBanter: ['players', 'Перепалки и приветствия пешек', 'bool', null, 'Встретились враги — подкалывают друг друга, друзья — здороваются. Только если рядом живой игрок и вокруг тихо. Две реплики модели на встречу.'],
    HunterBanterChance: ['players', 'Шанс перепалки при встрече, %', 'int', [0, 100], '× общительность пешки.'],
    HunterBanterCooldown: ['players', 'Одна пара пешек — не чаще, с', 'int', [0, null], 'Бросок тоже: не выпало — молчат до следующего раза.'],
    HunterParties: ['players', 'Пати пешек между собой', 'bool', null, 'Друзья собираются, враги — никогда, остальные — бросок. Лидер качается на своём споте, остальные ходят с ним. Ушёл лидер с кача или время вышло — пати распускается.'],
    HunterPartyMax: ['players', 'Пешек в такой пати', 'int', [2, 9], 'Вместе с лидером.'],
    HunterPartyChance: ['players', 'Шанс собраться: незнакомые и «сложные», %', 'int', [0, 100], '× общительность того, кто зовёт.'],
    HunterPartyChanceFriend: ['players', 'Шанс собраться: друзья, %', 'int', [0, 100], ''],
    HunterPartyMinutes: ['players', 'Пати пешек живёт, мин', 'list', null, '«от,до».'],
    HunterBrawls: ['players', 'Махач пешек-врагов', 'bool', null, 'После порога обиды враги дерутся. Зачинщик бьёт, только если второй ответит (флаг, ПвП без кармы), иначе отходит. Угрозы и итог — вслух при живом зрителе.'],
    HunterBrawlGrudge: ['players', 'Невозможно терпеть — с обиды', 'int', [1, null], 'Убил — +3, напал — +1, отжал моба — +1. Остывает вдвое за 72 ч игры.'],
    HunterBrawlChance: ['players', 'Шанс сорваться при поводе, %', 'int', [0, 100], 'Повод — отжал моба или встреча врагов.'],
    HunterBrawlCooldown: ['players', 'Одна пара дерётся не чаще, с', 'int', [0, null], ''],
    HunterBrawlLevelGap: ['players', 'Разница уровней для махача, не больше', 'int', [0, null], 'На сильного не лезет, слабого не бьёт.'],
    HunterBrawlWitness: ['players', 'Махач только при живом зрителе', 'bool', null, 'Живой игрок в 2000 — драка должна быть видна.'],
    HunterContestRudeChance: ['players', 'Шанс «пнх» на предъяву за моба, %', 'int', [0, 100], '× вспыльчивость (0,5–1,5); врагу чаще, другу реже. Иначе «сорян» и уходит на другой спот.'],
    HunterRelationEnemy: ['players', 'Враг — с обиды', 'int', [1, null], 'И если она больше благодарности. Убил — +3, напал — +1. Два реса перевешивают одно убийство.'],
    HunterMood: ['players', 'Настроение пешек', 'bool', null, 'Из состояния, без модели: устал, настороже, занят, скучает, хочет поболтать. Усталый и настороженный не встревают, скучающий заговаривает чаще; мозги говорят в настроении.'],
    // Кланы охотников (docs/PHANTOMS.md, 4.41 и 4.50).
    HunterClans: ['clans', 'Пешки основывают кланы', 'bool', null, 'Сами: основание, набор, уровни, скиллы, роспуск. Имя клана придумывают мозги, без них — из слогов. Кланы ложатся в базу; .clans reset (GM) — распустить все.'],
    HunterClanFoundChance: ['clans', 'Шанс основать клан раз в 10 минут, %', 'int', [0, 100], '× лидерство пешки × доля пешек без клана × друзья рядом.'],
    HunterClanSize: ['clans', 'Размер, к которому стремится клан', 'list', null, '«от,до»; у общительного главы — ближе к верху.'],
    HunterClanShare: ['clans', 'Обида и благодарность расходятся по клану, %', 'int', [0, 100], 'Обидел одного — остальные в сети помнят столько. 0 — каждый помнит только своё.'],
    HunterClanJoin: ['clans', 'Пешка вступает в клан игрока', 'bool', null, 'Приглашение из окна клана, как живому. Друг вступает, враг и незнакомый отказывают; из клана пешек уходит, только если ты для него сделал достаточно.'],
    HunterClanJoinMax: ['clans', 'Пешек в клане игрока, не больше', 'int', [0, null], '0 — без предела (предел — лимит членов Mobius по уровню клана).'],
    HunterClanReputation: ['clans', 'Репутация клану за рейды пешек', 'bool', null, 'Убит РБ — клану каждого живого из рейда (.raid). Клан, чьи пешки были там без своих живых, получает долю ниже; клан пешек — с 5-го уровня.'],
    HunterClanRaidReputation: ['clans', 'Репутация за рейд', 'list', null, '«от,до»: РБ 20-го уровня и ниже — от, 80-го и выше — до; эпик — вдвое больше.'],
    HunterClanReputationAway: ['clans', 'Без своих живых в рейде — доля, %', 'int', [0, 100], 'Клану, чьи пешки были в рейде без его живых игроков.'],
    HunterClanWars: ['clans', 'Войны кланов пешек', 'bool', null, 'Обиды между кланами копятся — глава обиженного объявляет войну. Враги дерутся при встрече без флага и кармы, счёт и перемирие — в «Летописи». Выкл — идущие войны кончаются перемирием.'],
    HunterClanWarGrudge: ['clans', 'Война — с суммы обид', 'int', [1, null], 'Обиды пешек одного клана на членов другого, в обе стороны. Убил — +3, напал — +1.'],
    HunterClanWarLevel: ['clans', 'Воюют кланы с уровня', 'int', [0, null], ''],
    HunterClanWarHours: ['clans', 'Перемирие через, ч', 'int', [0, null], '0 — без предела.'],
    HunterClanWarKills: ['clans', 'Перемирие после убийств на двоих', 'int', [0, null], '0 — без предела.'],
    HunterClanWarTruceHours: ['clans', 'Мир после войны, ч', 'int', [0, null], '0 — без перемирия.'],
    DailyRhythmStrength: ['players', 'Настоящие сутки: живут по расписанию, %', 'int', [0, 100], 'Остальные весь день в сети.'],
    DailyRhythmShift: ['players', 'Настоящие сутки: сдвиг часов', 'int', [-12, 12], 'Играешь ночью — поставь 6, и твои 2 часа ночи станут вечерними 8.'],
    HunterRegularsShare: ['activity', 'Завсегдатаи: любят людные места, %', 'int', [0, 100], ''],
    HunterRegularsPlaces: ['activity', 'Завсегдатаи: людных мест на диапазон уровней', 'int', [1, null], 'Несколько, чтобы все не сбились в одно.'],
    HunterRegularsCrowd: ['activity', 'Завсегдатаи: человек на людном месте', 'int', [1, null], ''],
    HunterRegularsNearLiving: ['players', 'Завсегдатаи: приходят на твой спот', 'int', [0, null], '0 — специально не приходят.'],
    HunterSpotDisputeShare: ['players', 'Споры за спот: доля горячих, %', 'int', [0, 100], 'Кроме них спорят рисковые, осторожные никогда.'],
    HunterSpotDisputeMinutes: ['players', 'Споры за спот: та же пара не чаще, мин', 'int', [1, null], ''],
    HunterRaidRivalChance: ['activity', 'Очередь за РБ: шанс второго рейда, %', 'int', [0, 100], ''],
    HunterRaidWatchMinutes: ['activity', 'Караул у респа: выходят заранее, не больше чем за, мин', 'int', [3, null], ''],
    HunterStoryGapMinutes: ['activity', 'Истории: ссора и махач на весь мир не чаще, мин', 'int', [0, null], '0 — без предела.'],
    HunterAbsenceChance: ['activity', 'Перерывы в игре: шанс раз в 4 недели, %', 'int', [0, 100], 'При 35 % отсутствуют в среднем 7 пешек из 109.'],
    HunterAbsenceDaysMin: ['activity', 'Перерывы в игре: дней от', 'int', [1, 28], ''],
    HunterAbsenceDaysMax: ['activity', 'Перерывы в игре: дней до', 'int', [1, 28], ''],
    HunterAbsenceRageChance: ['activity', 'Уход сгоряча после поломки, %', 'int', [0, 100], 'Сломал заточку от +6 и бросил игру на 2–6 дней.'],
    HunterMomentGapMinutes: ['activity', 'Случайности: случай одного вида на мир не чаще, мин', 'int', [1, null], 'Подарки, разборки за дроп, кидалы.'],
    HunterGestureIdleCooldown: ['activity', 'Жесты: от скуки в городе не чаще, с', 'int', [10, null], 'Каждый раз × 0,5–1,5.'],
    HunterGestureIdleChance: ['activity', 'Жесты: шанс от скуки, %', 'int', [0, 100], '× общительность пешки.'],
    HunterFavorChance: ['players', 'Просьбы встреченных: шанс, %', 'int', [0, 100], '× общительность пешки. Только мозгами.'],
    HunterFarWhisperCooldown: ['players', 'Знакомый пишет издалека: одному игроку не чаще, с', 'int', [60, null], ''],
    HunterFarWhisperChance: ['players', 'Знакомый пишет издалека: шанс за минуту, %', 'int', [0, 100], 'Когда прошло время выше. Только мозгами.'],
    HunterChatFlowBranchChance: ['players', 'Поток в трейде: другой ответит на строку, %', 'int', [0, 100], 'Только мозгами.'],
    HunterChatFlowAnswerChance: ['players', 'Поток в трейде: ответят тебе, %', 'int', [0, 100], 'Только мозгами.'],
    HunterWelcomeMinAway: ['players', 'Что было без тебя: после перерыва от, мин', 'int', [1, null], ''],
    HunterWelcomeLines: ['players', 'Что было без тебя: строк сводки', 'int', [0, null], '0 — без сводки.'],
    HunterWelcomeWhispers: ['players', 'Что было без тебя: сколько знакомых напишут', 'int', [0, null], '0 — никто. Только мозгами.'],
    HunterOfflineWorldShare: ['activity', 'Мир при выключенном сервере: играли от простоя, %', 'int', [0, 100], ''],
    HunterOfflineWorldMaxDays: ['activity', 'Мир при выключенном сервере: не больше дней за раз', 'int', [1, 60], ''],
    HunterSiegeAttackers: ['clans', 'Осады: кланов нападает на замок', 'int', [1, null], ''],
    HunterSiegeMinMembers: ['clans', 'Осады: бойцов клана в сети от 20-го уровня', 'int', [1, null], ''],
    HunterSiegeMinLevel: ['clans', 'Осады: уровень главы от', 'int', [1, null], ''],
    HunterSiegeRegisterHours: ['clans', 'Осады: запись до осады за, ч', 'int', [1, null], ''],
    HunterSiegeGarrison: ['clans', 'Осады: стражи в замке без владельца, %', 'int', [0, 100], '100 — вся, а это сотни на замок.'],
    HunterClanCrestLevel: ['clans', 'Эмблема клана с уровня', 'int', [0, null], ''],
    HunterClanRecruitPerMinute: ['clans', 'Заявки в твой клан: в минуту', 'int', [1, null], 'Пока глава в игре.'],
    HunterClanRecruitMax: ['clans', 'Заявки в твой клан: лежит разом', 'int', [1, null], ''],
    HunterClanDramaHours: ['clans', 'Драма кланов на весь мир не чаще, ч', 'int', [0, null], '0 — без ограничения.'],
    HunterClanWarWitness: ['clans', 'Драки войны только при живом зрителе', 'bool', null, 'Выкл — война идёт и без живых рядом.'],
    HunterClanWarsPlayer: ['clans', 'Войны кланов пешек с кланом игрока', 'bool', null, 'Твой клан или соклановцы сильно обидели клан пешек — его глава объявляет войну твоему клану (у обоих — от уровня войн). Одна такая война за раз, после неё — сутки мира. Выйти можно и самому — окном клана, по правилам Mobius.'],
    HunterClanWarPlayerAttackers: ['clans', 'На одного живого нападают разом, не больше', 'int', [1, null], 'Пешки клана-врага бьют тебя при встрече без флага и кармы.'],
    PhantomPartyExpShare: ['companions', 'Напарник берёт долю опыта', 'bool', null, 'Выкл — весь опыт живым.'],
    PhantomPartyLootShare: ['companions', 'Напарник берёт долю лута', 'bool', null, ''],
    PhantomCatchUpRange: ['companions', 'Отстал дальше — телепорт к тебе', 'int', [0, null], 'Игровые единицы.'],
    PhantomAssistRange: ['companions', 'Бьёт твою цель в радиусе', 'int', [0, null], ''],
    PhantomDefendRange: ['companions', 'Защищает пати в радиусе', 'int', [0, null], ''],
    PhantomOwnerLogoutGrace: ['companions', 'Ждёт вышедшего владельца, с', 'int', [0, null], ''],
    PhantomDeadRecallRange: ['companions', 'Мёртвый встаёт у тебя, если ты дальше', 'int', [0, null], 'Игровые единицы; и если ты в другом инстансе. 0 — не смотреть на расстояние.'],
    PhantomDeadRecallSeconds: ['companions', 'Мёртвый без реса встаёт у тебя через, с', 'int', [0, null], '0 — ждёт реса без срока.'],
    PhantomEventCooldown: ['companions', 'Реплика на событие не чаще, с', 'int', [0, null], ''],
    PhantomEventsPerMinute: ['companions', 'Реплик на события в минуту', 'int', [0, null], 'На всех напарников; сверх — заготовки или молчание.'],
    PhantomBrain: ['ai', 'Напарники говорят через мозги', 'bool', null, 'Выкл — только заготовки и приказы.'],
    FakePlayerBrain: ['ai', 'Фейки говорят через мозги', 'bool', null, 'Выкл — заготовки.'],
    FakePlayerBrainTimeout: ['ai', 'Ждать ответа мозгов, с', 'int', [1, null], 'Не дождался — заготовка.'],
  };
  function schemaIndex() {
    const idx = {};
    for (const f of W.schema?.game || []) for (const sec of f.sections) for (const k of sec.keys) if (!(k.key in idx)) idx[k.key] = { ...k, file: f.file };
    return idx;
  }
  function invalid(k, v) {
    const [, , type, range] = META[k];
    if (type === 'int' && !/^-?\d+$/.test(v)) return 'целое число';
    if (type === 'float' && !/^-?\d+(\.\d+)?$/.test(v)) return 'число, дробь через точку';
    if ((type === 'int' || type === 'float') && range) {
      const n = Number(v);
      if (n < range[0] || (range[1] != null && n > range[1])) return range[1] != null ? `от ${range[0]} до ${range[1]}` : `не меньше ${range[0]}`;
    }
    if (type === 'list' && /[\r\n]/.test(v)) return 'одной строкой';
    return '';
  }
  function creatorView(main) {
    main.className = 'w-main flush';
    if (W.schemaErr) { main.className = 'w-main'; main.innerHTML = errorView(W.schemaErr); return; }
    if (!W.schema) { main.className = 'w-main'; main.innerHTML = loadingView(); return; }
    const idx = schemaIndex();
    const E = edits();
    const keys = Object.keys(META).filter((k) => idx[k]);
    if (!keys.length) { main.className = 'w-main'; main.innerHTML = '<div class="note">В конфигах этой сборки нет правил живого мира — они появляются с патчами пешек и напарников High Five.</div>'; return; }
    const inGroup = (g) => keys.filter((k) => META[k][0] === g);
    if (!inGroup(W.crGroup).length) W.crGroup = GROUPS.find(([g]) => inGroup(g).length)[0];
    const groups = GROUPS.filter(([g]) => inGroup(g).length).map(([g, t]) => {
      const ch = inGroup(g).filter((k) => k in E).length;
      return `<button data-g="${g}" class="${g === W.crGroup ? 'on' : ''}">${t}${ch ? `<span class="chg">● ${ch}</span>` : `<span class="c">${inGroup(g).length}</span>`}</button>`;
    }).join('');
    const list = inGroup(W.crGroup).map((k) => {
      const [, label, type, range, hint] = META[k];
      const f = idx[k];
      const v = k in E ? E[k] : f.value;
      const bad = k in E ? invalid(k, E[k]) : '';
      const cls = `field ${k in E ? 'chg' : ''} ${bad ? 'bad' : ''}`;
      let ctl;
      if (type === 'bool') ctl = `<button class="switch" role="switch" aria-checked="${String(v).toLowerCase() === 'true'}" data-k="${k}"></button>`;
      else if (type === 'enum') ctl = `<select data-k="${k}" class="${cls}">${range.map((o) => `<option ${o === String(v).toUpperCase() ? 'selected' : ''}>${o}</option>`).join('')}</select>`;
      else ctl = `<input class="${cls}" data-k="${k}" value="${esc(v)}" ${type === 'int' ? 'inputmode="numeric"' : ''}>`;
      const rangeTxt = range && type !== 'enum' ? (range[1] != null ? `${range[0]}–${range[1]}` : `≥ ${range[0]}`) : type === 'list' ? 'список' : type === 'bool' ? 'да / нет' : '';
      return `<div class="w-param ${k in E ? 'edited' : ''}"><div><div class="w-plb">${esc(label)}<span class="unsaved">не сохранено</span></div>${hint || f.description ? `<div class="ds">${esc(hint || f.description)}</div>` : ''}
        <div class="meta"><code>${k}</code><span>${esc(f.file)}</span>${rangeTxt ? `<span>${rangeTxt}</span>` : ''}${f.file === 'PhantomHunters.ini' ? '<span class="live">● на ходу, за ~10 с</span>' : '<span class="rst">● после перезапуска гейм-сервера</span>'}${bad ? `<span style="color:var(--bad)">нужно: ${bad}</span>` : ''}</div></div>
        <div class="ctl">${ctl}</div></div>`;
    }).join('');
    const n = Object.keys(E).length;
    const later = Object.keys(E).filter((k) => idx[k] && idx[k].file !== 'PhantomHunters.ini').length;
    const anyBad = Object.keys(E).some((k) => invalid(k, E[k]));
    const files = W.restart?.running ? W.restart.files : [];
    main.innerHTML = `<div class="w-cr"><div class="w-cr-groups">${groups}
        <div class="note" style="margin-top:12px;font-size:12px">Стратег пешек — в «Разуме». Служебное (сброс, самопроверки, аккаунт фантомов) и остальные ключи — в «Настройки сервера» → «Все ключи».</div></div>
      <div class="w-cr-r">
        ${files.length ? `<div class="w-rst note w-note-warn">Сохранено, но ждёт перезапуска гейм-сервера: ${files.map((f) => `<span class="w-cmd">${esc(f)}</span>`).join(' ')}.<div class="row2"><button class="sbtn" id="worldRestart">Перезапустить гейм-сервер</button><span class="w-muted" style="font-size:12.5px">игроки и пешки вылетят примерно на полминуты</span></div></div>` : ''}
        <div class="w-cr-list" data-keep="cr">${list}</div>
        <div class="w-cr-foot"><span class="info ${n ? 'dirty' : ''}">${n ? `${dotted([`Не сохранено: ${n}`, later && `после перезапуска: ${later}`, anyBad && 'есть ошибки'])}. <span>Правки не пропадут при переходе между разделами.</span>` : 'Изменений нет.'}</span>
          <button class="sbtn" id="worldDiscard" ${n ? '' : 'disabled'}>Отменить правки</button><button class="sbtn primary" id="worldSave" ${n && !anyBad ? '' : 'disabled'}>Сохранить</button></div>
      </div></div>`;
    main.querySelectorAll('[data-g]').forEach((b) => (b.onclick = () => { W.crGroup = b.dataset.g; render(); }));
    const set = (k, val) => { if (String(val) === String(idx[k].value)) delete E[k]; else E[k] = val; render(true); };
    main.querySelectorAll('input[data-k]').forEach((i) => (i.onchange = () => set(i.dataset.k, i.value.trim())));
    main.querySelectorAll('select[data-k]').forEach((s) => (s.onchange = () => set(s.dataset.k, s.value)));
    main.querySelectorAll('.switch[data-k]').forEach((s) => (s.onclick = () => {
      const cur = String(idx[s.dataset.k].value);
      const on = s.getAttribute('aria-checked') !== 'true';
      set(s.dataset.k, cur === cur.toLowerCase() ? String(on) : on ? 'True' : 'False'); // регистр — как в файле
    }));
    $('worldDiscard').onclick = () => { for (const k of Object.keys(E)) delete E[k]; render(true); };
    $('worldSave').onclick = async () => {
      const list2 = Object.entries(E).map(([key, value]) => ({ part: 'game', file: idx[key].file, key, value }));
      const r = await api.save_settings(W.chron, list2);
      if (!r.ok) return toast(`Не сохранено: ${r.error}`, true);
      const live = list2.filter((e) => e.file === 'PhantomHunters.ini').length;
      for (const k of Object.keys(E)) delete E[k];
      await Promise.all([loadSchema(), loadRestart(), loadHunters()]);
      // Тост — один текстовый узел: варианты целыми строками (английский переводчик окна).
      const later = r.saved - live;
      toast(live && later ? `Сохранено: ${r.saved}. На ходу — ${live}. После перезапуска — ${later}. Бэкап конфигов: ${r.backup}`
        : live ? `Сохранено: ${r.saved}. На ходу — ${live}. Бэкап конфигов: ${r.backup}`
          : later ? `Сохранено: ${r.saved}. После перезапуска — ${later}. Бэкап конфигов: ${r.backup}` : `Сохранено: ${r.saved}. Бэкап конфигов: ${r.backup}`);
      render(true);
    };
    const rs = $('worldRestart');
    if (rs) rs.onclick = async () => {
      const ok = await ask({ title: 'Перезапустить гейм-сервер?', ok: 'Перезапустить',
        body: '<p>Мир сохранится и поднимется заново примерно за полминуты: игроки и пешки вылетят и вернутся, текущие квесты пешек начнутся заново.</p>' });
      if (!ok) return;
      await call(api.restart_game(W.chron));
      W.restart = null;
      render(true);
    };
  }
  loadMods(); // список миров сразу: по нему кнопка «Пульт и карта» на главной
})();
