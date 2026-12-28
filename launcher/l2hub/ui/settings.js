// L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
// SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0
// Вкладка «Настройки сервера» (docs/design/PULT.md, разделы 1 и 2): дерево страниц слева, по центру страница или результаты
// поиска, справа нагрузка (monitor.js; на прежних панелях её нет, им нужна ширина). Страницы — данные: pages в server_modes.json (Api.server_modes, l2hub/modes.py). Ключи, рейты и «Сохранить» —
// общие с app.js (KEYS, edits, setVal, control). «Клиент и сеть», «Все ключи» и «Цены GM-шопа» — прежние панели,
// их кнопки в дереве остаются вкладками .tab; страницы этого файла живут на панели basic.
// Грузится раньше app.js: окно зовёт renderBasic сразу после первого ответа сервера. Сверху — только document, остальное
// из app.js доступно уже при вызове.
(() => {
  const el = (id) => document.getElementById(id);
  const OTHER = { id: 'other', head: 'Служебное', title: 'Прочее', about: 'Выключатели, которым ещё не нашлось места в дереве.', subs: [] };
  const RATE_SHOWN = 30; // ключей в результатах поиска: дальше — «Все ключи»
  let state = null;      // ответ Api.server_modes выбранной хроники
  let pages = [];        // страницы этой сборки: только те, где есть хоть одна строка
  let page = null;
  let activeTab = 'basic';
  let query = '';
  let drawnFor = null;   // какая страница сейчас на экране: другая — прокрутка в начало
  let eventSection = 'catalog';
  let eventFilter = 'all';
  const opened = new Set(); // раскрытые заметки и свёртки переживают перерисовку после щелчка
  let changes = null;    // ответ Api.my_changes: чем настройки отличаются от сборки
  let target = [];       // поля, к которым перешли: draw прокрутит к первому и подсветит все

  const norm = (s) => String(s ?? '').toLowerCase().normalize('NFD').replace(/̈/g, ''); // без точек над ё: ищем и «щелкнуть»
  // В английском окне строки в данных всё равно русские: ищем и по переводу.
  const said = (s) => (window.L2I18N?.lang === 'en' ? `${s} ${window.L2I18N.tr(s)}` : s);

  function build(r) {
    const sw = Object.fromEntries((r.switches || []).filter((s) => s.available).map((s) => [s.id, s]));
    const coveredBySwitch = (key) => Object.values(sw).some((s) => s.part === key.part && s.keys.includes(key.key) && s.file.split(/[\\/]/).pop() === key.file.split(/[\\/]/).pop());
    const placed = new Set();
    const all = r.pages.map((p) => {
      const absent = [];
      const subs = (p.subs || []).map((x, n) => {
        for (const id of x.ids || []) {
          placed.add(id);
          if (!sw[id]) absent.push(id);
        }
        // Ключ уже стоит выключателем на этой же сборке — второй строки не надо.
        const scopedKey = (key) => x.file ? Object.values(KEYS).find((k) => k.part === 'game' && k.key === key && (k.file === x.file || k.file.endsWith('/' + x.file) || k.file.endsWith('\\' + x.file))) : findKey(key);
        const keys = (x.keys || []).map(([key, title, choices, text, meta]) => ({ k: scopedKey(key), title, choices, text: text && scopedKey(text), ...meta }))
          .filter((x2) => x2.k && !coveredBySwitch(x2.k));
        return { title: x.title || '', note: x.note || x.about, fold: x.rare ? `${p.id}-${n}` : null, rows: (x.ids || []).filter((id) => sw[id]).map((id) => sw[id]), keys };
      }).filter((x) => x.rows.length || x.keys.length);
      return { ...p, subs, absent: absent.map((id) => r.switches.find((s) => s.id === id)?.title).filter(Boolean),
        rates: rateList(p.rates), fine: rateList(p.fine) };
    });
    const rest = Object.values(sw).filter((s) => !placed.has(s.id));
    if (rest.length) all.push({ ...OTHER, subs: [{ title: '', rows: rest, keys: [] }], absent: [], rates: [], fine: [] });
    pages = all.filter((p) => p.subs.length || p.rates.length || p.fine.length || (p.kind === 'eventSchedule' && r.ok) || (p.kind === 'eventHub' && all.some((c) => c.parent === p.id && c.subs.length)) || (p.kind === 'mode' && r.modes?.length) || (p.kind === 'people' && r.huntersMax));
    const mode = pages.findIndex(p => p.kind === 'mode');
    if (r.worldBuilder && mode >= 0) {
      pages.splice(mode + 1, 0, { id: 'world-builder', head: pages[mode].head,
        title: 'Конструктор мира', subs: [], rates: [], fine: [] });
    }
    if (changes?.ok) {
      const at = pages.findLastIndex((p) => p.id === 'world-builder' || p.kind === 'mode');
      pages.splice(at + 1, 0, { id: 'my-changes', head: pages[at]?.head || 'Служебное',
        title: 'Мои изменения', subs: [], rates: [], fine: [] });
    }
    if (r.livePresets) {
      const first = pages.findIndex(p => p.head === 'Живой мир');
      pages.splice(first < 0 ? pages.length : first, 0, { id: 'live-presets', head: 'Живой мир',
        title: 'Пресеты живого мира', short: 'Пресеты', subs: [], rates: [], fine: [] });
    }
    const saved = String(load('setPage') || '').replace(/^x10-(general|farm|defence|hunt|rewards)$/, (_, name) => `event-${name === 'general' ? 'rules' : name}`);
    if (!pages.some((p) => p.id === page)) page = pages.some((p) => p.id === saved) ? saved : pages.find((p) => !p.parent)?.id;
    const current = pages.find((p) => p.id === page);
    if (current?.parent === 'events') eventSection = current.section;
  }
  // @adena — множитель адены внутри DropAmountMultiplierByItemId.
  const rateKey = (key) => findKey(key === '@adena' ? 'DropAmountMultiplierByItemId' : key);
  const rateList = (list) => (list || []).filter(([key]) => rateKey(key));
  const rowsOf = (p) => p.subs.flatMap((x) => x.rows);
  const swOf = (id) => state.switches.find((s) => s.id === id);

  // Адрес поля — id выключателя или «Файл.ini:Ключ»: так поля зовут условия, словарь поиска и «Мои изменения».
  const refOf = (k) => `${k.file.split(/[\\/]/).pop()}:${k.key}`;
  const huntersRef = () => (state.huntersMax ? 'PhantomHunters.ini:HuntersMax' : null);
  function place(ref) {
    for (const p of pages) {
      const x = p.subs.find((s) => s.rows.some((r) => r.id === ref) || s.keys.some((r) => refOf(r.k) === ref));
      if (x) return { p, fold: x.fold };
      const rate = (list) => list.some(([key]) => refOf(rateKey(key)) === ref);
      if (rate(p.rates)) return { p };
      if (rate(p.fine)) return { p, fold: 'fine' };
      if (p.kind === 'people' && ref === huntersRef()) return { p };
    }
    return null;
  }

  // Переход к полю: его страница, раскрытая свёртка, прокрутка и подсветка. Поля нет в дереве — «Все ключи».
  function reveal(refs, pageId) {
    const spots = refs.map(place).filter(Boolean);
    const id = pages.some((p) => p.id === pageId) ? pageId : spots[0]?.p.id;
    if (!id) return openKeys(refs[0].split(':').pop());
    for (const s of spots) if (s.p.id === id && s.fold) opened.add(s.fold);
    target = refs;
    openPage(id);
  }

  function openKeys(text) {
    const ks = el('keySearch');
    ks.value = text;
    ks.oninput({ target: ks });
    document.querySelector('.tab[data-tab="all"]').click();
  }

  // ---------- Дерево ----------
  function drawNav() {
    const visible = pages.filter((p) => !p.parent);
    const heads = [...new Set(visible.map((p) => p.head)), 'Служебное'];
    el('pnavTree').innerHTML = [...new Set(heads)].map((h) => `<div class="pnav-h">${esc(h)}</div>` + visible.filter((p) => p.head === h).map((p) => {
      const rows = rowsOf(p);
      const count = p.id === 'my-changes' ? `<span class="c">${changes.known ? changes.items.length : ''}</span>`
        : rows.length > 1 ? `<span class="c">${rows.filter((s) => s.value).length}/${rows.length}</span>` : '';
      const on = activeTab === 'basic' && !query && (p.id === page || pages.find((x) => x.id === page)?.parent === p.id);
      return `<button class="${on ? 'on' : ''}" data-p="${p.id}" title="${esc(p.title)}"${on ? ' aria-current="page"' : ''}><span>${esc(p.short || p.title)}</span>${count}</button>`;
    }).join('')).join('');
    el('pnavTree').querySelectorAll('[data-p]').forEach((b) => (b.onclick = () => openPage(b.dataset.p)));
  }

  function openPage(id) {
    page = id;
    const p = pages.find((x) => x.id === id);
    if (p?.parent === 'events') eventSection = p.section;
    store('setPage', id);
    clearQuery();
    if (activeTab !== 'basic') document.querySelector('.tab[data-tab="basic"]').click();
    else draw();
  }

  function clearQuery() {
    query = '';
    el('setSearch').value = '';
  }

  // ---------- Строки ----------
  // Условия поля (modes.requirements). Невыполненное видно всегда. Выполненное — если оно не стоит рядом, в той же группе.
  function reqHtml(ref, near = []) {
    const list = (state.requires?.[ref] || []).filter((c) => !c.met || !near.includes(c.id));
    if (!list.length) return '';
    return `<div class="prow-req"><span>Требуется:</span>${list.map((c) => `<span class="${c.met ? 'met' : 'unmet'}"><button class="w-link" data-goto="${esc(c.id)}">${esc(c.title)}</button>${c.met ? '' : ' <span>— выключено</span>'}</span>`).join('')}</div>`;
  }
  const nearOf = (x) => [...x.rows.map((s) => s.id), ...x.keys.map((r) => refOf(r.k))];

  function swRow(s, near) {
    const open = opened.has(s.id);
    const tags = (s.restart ? `<i title="${s.restart === 'login' ? 'Применится после перезапуска логина' : 'Применится после перезапуска сервера'}">перезапуск</i>` : '')
      + (s.brain ? '<i title="Работает только с мозгами">мозги</i>' : '');
    return `<div class="prow${open ? ' open' : ''}" data-id="${s.id}"><button class="prow-m" aria-expanded="${open}"><span class="prow-t">${esc(s.title)}</span><span class="prow-n" title="${esc(s.note)}">${esc(s.note)}</span>${s.technical === false ? '' : `<span class="prow-k">${esc(s.file)} · ${esc(s.keys.join(', '))}</span>`}</button>
      <span class="prow-tags">${window.L2Load?.chip(s.id) ?? ''}${tags}</span><button class="switch" role="switch" aria-checked="${s.value}" aria-label="${esc(s.title)}" data-sw="${s.id}"></button>${reqHtml(s.id, near)}</div>`;
  }

  // Строка ключа: разметка здесь, управление вешает bind — ему нужны обработчики, а не текст.
  const slots = [];
  function keyRow(x, near) {
    slots.push(x);
    return `<div class="prow key${x.k.id in edits ? ' edited' : ''}" data-ref="${esc(refOf(x.k))}" data-slot="${slots.length - 1}"><div class="prow-m"><span class="prow-t">${esc(x.title)}</span>${x.hint ? `<span class="prow-n">${esc(x.hint)}</span>` : ''}<span class="prow-c" hidden></span></div><span class="prow-ctl"></span>${reqHtml(refOf(x.k), near)}</div>${x.text ? `<textarea class="field prow-text" data-text="${slots.length - 1}" spellcheck="false"></textarea>` : ''}`;
  }

  function fillKey(row, x) {
    const mark = () => row.classList.toggle('edited', x.k.id in edits);
    const k = x.k;
    let ctl;
    if (x.choices) {
      ctl = document.createElement('select');
      ctl.className = 'knum';
      ctl.innerHTML = x.choices.map((c) => `<option${c === valOf(k) ? ' selected' : ''}>${esc(c)}</option>`).join('');
      ctl.onchange = () => { setVal(k, ctl.value); mark(); };
    } else if (k.type === 'bool' || k.secret || x.plain || !['int', 'float'].includes(k.type)) {
      ctl = control(k, mark);
    } else {
      ctl = document.createElement('input');
      ctl.className = 'field knum';
      ctl.type = 'number';
      const scale = x.scale || 1;
      ctl.value = x.scale ? Number(valOf(k)) / scale : valOf(k);
      if (x.min !== undefined) ctl.min = x.min;
      if (x.max !== undefined) ctl.max = x.max;
      if (x.step !== undefined) ctl.step = x.step;
      ctl.oninput = () => {
        const value = x.scale && ctl.value !== '' ? String(Number((Number(ctl.value) * scale).toFixed(8))) : ctl.value;
        setVal(k, value); mark();
      };
    }
    ctl.setAttribute('aria-label', x.title);
    ctl.title ||= x.hint || k.key;
    row.querySelector('.prow-ctl').appendChild(ctl);
    const c = row.querySelector('.prow-c');
    c.hidden = !!x.hint;
    c.textContent = x.plain ? k.file : k.key;
    if (x.plain && k.description) {
      const d = document.createElement('span');
      d.className = 'prow-n';
      d.textContent = d.title = k.description;
      row.querySelector('.prow-m').appendChild(d);
    }
  }

  function rateCell([key, label]) {
    const k = rateKey(key);
    const adena = key === '@adena';
    const cur = adena ? (valOf(k).match(/(?:^|;)57,([\d.]+)/) || [])[1] || '1' : valOf(k);
    const cell = document.createElement('div');
    cell.className = 'num';
    cell.dataset.ref = refOf(k);
    cell.title = adena ? 'DropAmountMultiplierByItemId · 57' : key;
    cell.innerHTML = `<label>${esc(label)}</label><input value="${esc(cur)}" inputmode="decimal">`;
    const inp = cell.querySelector('input');
    inp.classList.toggle('changed', k.id in edits);
    inp.oninput = () => {
      setVal(k, adena ? valOf(k).replace(/(^|;)57,[\d.]+/, `$157,${inp.value}`) : inp.value);
      inp.classList.toggle('changed', k.id in edits);
    };
    return cell;
  }
  const rateGrid = (list, cls) => {
    const grid = document.createElement('div');
    grid.className = `rates ${cls}`;
    grid.append(...list.map(rateCell));
    return grid;
  };

  const fold = (id, title, body = '', count = '') => `<button class="pfold${opened.has(id) ? ' open' : ''}" data-fold="${id}" aria-expanded="${opened.has(id)}"><svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2.4"><path d="M6 9l6 6 6-6"/></svg><span>${esc(title)}</span>${count ? `<span class="c">${count}</span>` : ''}</button><div class="pfold-body${opened.has(id) ? ' open' : ''}" id="fold-${id}">${body}</div>`;

  // ---------- Страница ----------
  function modeFiles(m) {
    const list = Object.keys(m.switches).map(swOf).filter(s => s?.available);
    if (!m.keepsRates) list.push({file: 'Rates.ini'});
    return list;
  }

  function modeBlock() {
    if (!state.ok) return `<div class="note">${esc(state.error)}</div>`;
    const active = state.modes.some((m) => m.active);
    const line = active ? '' : 'Рейты и моды сейчас свои: правятся ниже и во «Все ключи».';
    const timing = settingsTiming(selected, state.modes.flatMap(modeFiles));
    const live = (state.worldBuilder ? '<button class="w-link" data-open-builder>Конструктор мира →</button>' : '')
      + (state.livePresets ? '<button class="w-link" data-open-live>Пресеты живого мира →</button>' : '');
    return `<div class="mcards">${state.modes.map((m) => `<button class="mcard${m.active ? ' on' : ''}" data-mode="${m.id}" title="${esc(m.note)}"><b>${esc(m.title)}</b><span>${esc(m.short)}</span></button>`).join('')}</div>${line ? `<p class="phint">${esc(line)}</p>` : ''}<p class="phint">${esc(timing)}</p>${live}`;
  }

  // Набор населения (population.py): имена, прозвища и характеры пешек. Меняется с запуска гейма, пешки при этом те же.
  function populationBlock() {
    const pop = state.population;
    if (!pop) return '';
    const auto = pop.packs.find((x) => x.id === pop.auto && !x.error);
    const options = [`<option value="auto"${pop.choice === 'auto' ? ' selected' : ''}>По языку игры</option>`,
      `<option value="default"${pop.choice === 'default' ? ' selected' : ''}>Исходные имена</option>`,
      ...pop.packs.filter((x) => !x.error).map((x) => `<option value="${esc(x.id)}"${pop.choice === x.id ? ' selected' : ''}>${esc(x.title)}</option>`)];
    const broken = pop.packs.filter((x) => x.error);
    const active = pop.packs.find((x) => x.id === pop.active);
    return `<div class="phunters ppop"><div class="phunters-h"><span class="prow-t">Имена пешек</span><select class="field" id="popChoice" aria-label="Имена пешек">${options.join('')}</select>
      ${active ? `<small><span>В наборе имён для этого мира:</span> <span>${active.covered}</span> <span>из</span> <span>${pop.hunters}</span></small>` : ''}</div>
      ${pop.choice === 'auto' && !pop.pinned ? `<div class="note"><span>${auto ? 'Сейчас по языку игры:' : 'Сейчас по языку игры: исходные имена.'}</span>${auto ? ` <span>${esc(auto.title)}</span>` : ''}</div>` : ''}
      ${pop.choice === 'auto' && pop.pinned ? `<div class="note"><span>${auto ? 'Выбрано по языку игры и закреплено за этим миром:' : 'Выбрано по языку игры и закреплено за этим миром: исходные имена.'}</span>${auto ? ` <span>${esc(auto.title)}</span>.` : ''} <span>Сменишь язык — знакомые пешки останутся при своих именах.</span></div>` : ''}
      <div class="note">Набор меняет имена, прозвища и характеры пешек, а ещё напарников, которых ты пока не звал и не назвал сам. Уровни, вещи, кланы и отношения остаются при них. Имена сменятся с запуска гейма.</div>
      <div class="note"><span>Свой набор — файл в папке</span> <code>${esc(pop.folder)}</code></div>
      ${broken.map((x) => `<div class="note bad-text"><span>${esc(x.title)}</span>: <span>${esc(x.error)}</span></div>`).join('')}</div>`;
  }

  function huntersBlock() {
    const hm = state.huntersMax;
    if (!hm) return '';
    const selectedCount = hm.configured > 0 ? hm.configured : hm.count;
    const m = hm.machine;
    const room = m ? `На этой машине ОЗУ ${String(m.ramGb).replace('.', ',')} ГБ, ${m.threads} потоков, куча гейма ${hm.heapGb} ГБ: рекомендуем до ${m.recommended}.` : `Куча гейма на этой машине — ${hm.heapGb} ГБ.`;
    return `<div class="phunters${opened.has('hunters-note') ? ' open' : ''}" data-ref="PhantomHunters.ini:HuntersMax"><div class="phunters-h"><span class="prow-t">${esc(hm.title)}</span><input class="field knum" id="huntersMax" value="${selectedCount}" inputmode="numeric" aria-label="${esc(hm.title)}"><small>из ${hm.top} в таблице${hm.roster ? ` · <span>всего персонажей ${hm.roster.templates}</span>` : ''}</small></div>
      <input type="range" id="huntersRange" min="1" max="${hm.top}" value="${hm.count}" aria-label="${esc(hm.title)}">
      ${hm.tableMismatch ? `<div class="note bad-text">Сохранён лимит ${selectedCount}, но в XML доступно ${hm.top} пешек. Настройка сохранена; нужно обновить таблицу персонажей.</div>` : ''}
      <button class="prow-m" id="huntersNote"><span class="prow-n" title="${esc(hm.note)}"><span>${esc(hm.note)}</span> <span>${esc(room)}</span></span></button>
      ${(m?.warnings || []).map((w) => `<div class="note bad-text">${esc(w)}</div>`).join('')}${m && !m.fits ? `<button class="sbtn mini" id="huntersFit">Поставить ${m.recommended}</button>` : ''}</div>`;
  }

  // Частое — сверху и открыто, редкие группы (rare в server_modes.json) — свёртками ниже.
  function subsHtml(p) {
    const body = (x) => {
      const near = nearOf(x);
      return `${x.note ? `<p class="phint">${esc(x.note)}</p>` : ''}<div class="pgroup">${x.rows.map((s) => swRow(s, near)).join('')}${x.keys.map((k) => keyRow(k, near)).join('')}</div>`;
    };
    return p.subs.filter((x) => !x.fold).map((x) => `${x.title ? `<h4 class="psub">${esc(x.title)}</h4>` : ''}${body(x)}`).join('')
      + p.subs.filter((x) => x.fold).map((x) => fold(x.fold, x.title, body(x), x.rows.length + x.keys.length)).join('');
  }

  // ---------- Мои изменения ----------
  const lists = (a, b) => [a, b].every((s) => /^[^;]*\d,[^;]*(;|$)/.test(s)) && (a + b).includes(';');
  // Длинные списки «id,значение;…» — только разницей.
  function changeText(row) {
    if (row.before === null || !lists(row.before, row.now)) return [row.before, row.now];
    const [a, b] = [row.before, row.now].map((s) => s.split(';').map((x) => x.trim()).filter(Boolean));
    const only = (x, y) => {
      const d = x.filter((v) => !y.includes(v)).map((v) => (row.key === 'DropAmountMultiplierByItemId' ? v.replace(/^57,/, '') : v));
      return d.slice(0, 3).join('; ') + (d.length > 3 ? '; …' : '');
    };
    const pair = [only(a, b), only(b, a)];
    return pair.some(Boolean) ? pair : null;
  }

  function changeRow(x, n) {
    const value = (v) => (v === null ? '<span>нет в сборке</span>' : v === '' ? '<span>пусто</span>' : `<code title="${esc(v)}">${esc(v)}</code>`);
    const line = (key, was, now) => `<span class="chg-v">${key ? `<code>${esc(key)}</code>` : ''}${was} <i>→</i> <b>${now}</b></span>`;
    const word = (on) => (on ? '<span>включено</span>' : '<span>выключено</span>');
    const lines = x.whole ? '<span class="chg-v"><span>Файл отличается от сборки</span></span>'
      : x.on ? line('', word(x.on[0]), word(x.on[1]))
      : x.keys.map((row) => {
        const pair = changeText(row);
        return pair ? line(x.keys.length > 1 ? row.key : '', ...pair.map(value)) : '<span class="chg-v"><span>Другой порядок в списке</span></span>';
      }).join('');
    const back = x.keys.every((row) => row.before !== null);
    const keys = x.whole ? x.file : `${x.file} · ${x.keys.map((row) => row.key).join(', ')}`;
    return `<div class="prow chg" data-change="${esc(x.id)}"><div class="prow-m"><span class="prow-t">${x.title ? esc(x.title) : `<code>${esc(x.whole ? x.file : x.keys[0].key)}</code>`}</span>${lines}<span class="prow-c">${esc(keys)}</span></div>
      <button class="w-link" data-chg-go="${n}">Перейти</button>${back ? `<button class="sbtn mini" data-chg-back="${n}">Вернуть</button>` : '<span></span>'}</div>`;
  }

  function changesPage(box) {
    const list = changes.items;
    const shop = el('gmTab') && !el('gmTab').hidden;
    const unsaved = Object.keys(edits).length;
    const groups = [...new Set(list.map((x) => x.page))];
    const body = !changes.known ? '<div class="note">Сравнить не с чем: исходных настроек этой сборки рядом с сервером нет.</div>'
      : !list.length ? '<div class="empty">Все настройки как в сборке.</div>'
      : groups.map((id) => {
        const p = pages.find((x) => x.id === id);
        return `<h4 class="psub">${p ? esc(p.title) : '<span>Остальные ключи</span>'}</h4><div class="pgroup">${list.map((x, n) => (x.page === id ? changeRow(x, n) : '')).join('')}</div>`;
      }).join('');
    box.innerHTML = `<div class="ppage-h"><h2>Мои изменения</h2>${changes.known ? `<span class="c">${list.length}</span>` : ''}</div>
      <p class="pabout">Чем настройки сервера отличаются от сборки: было в ней и стоит сейчас. «Вернуть» ставит значение сборки, копия конфигов сохраняется.</p>
      ${unsaved ? `<p class="phint">${`Несохранённые правки сюда не входят: ${unsaved}.`}</p>` : ''}${shop ? '<p class="phint">Цены GM-шопа сравниваются на своей странице.</p>' : ''}${body}`;
    box.querySelectorAll('[data-chg-go]').forEach((b) => (b.onclick = () => {
      const x = list[+b.dataset.chgGo];
      if (x.whole && !x.switch && !x.page) return toast('Этот файл правится только в папке конфигов: «Клиент и сеть» → «Открыть конфиги».');
      reveal(x.switch ? [x.switch] : x.keys.map((row) => `${x.file}:${row.key}`), x.page);
    }));
    box.querySelectorAll('[data-chg-back]').forEach((b) => (b.onclick = () => revertChange(list[+b.dataset.chgBack], b)));
  }

  async function revertChange(x, button) {
    const id = selected;
    const name = x.title || x.keys[0].key || x.file;
    if (x.whole && !await askModal({ title: 'Вернуть файл целиком?', ok: 'Вернуть',
      body: `<p><code>${esc(x.file)}</code></p><p>Все правки в этом файле заменятся содержимым сборки. Копия конфигов сохранится.</p>` })) return;
    if (id !== selected) return;
    button.disabled = true;
    const res = await api.revert_change(id, x.id, x.keys).catch((err) => ({ ok: false, error: String(err) }));
    if (!res.ok) toast(res.error, true);
    else {
      if (id === selected) for (const row of x.keys) delete edits[`${x.part}/${x.file}/${row.key}`];
      toast(`${window.L2I18N?.tr(name) || name} — как в сборке. ${window.L2I18N?.tr(settingsTiming(id, [x])) || settingsTiming(id, [x])}`);
    }
    if (id === selected) await loadSchema();
  }

  // Один пункт дерева: растущий каталог живёт внутри раздела, карточки используют те же ключи и API.
  function drawEvents(box, current) {
    const root = pages.find((p) => p.id === 'events');
    const children = pages.filter((p) => p.parent === 'events');
    const tabs = [['catalog', 'Каталог событий'], ['rules', 'Общие правила'], ['contracts', 'Задания'], ['rewards', 'Награды и валюты']]
      .filter(([key]) => children.some((p) => p.section === key));
    if (!tabs.some(([key]) => key === eventSection)) eventSection = tabs[0]?.[0];
    const detail = current.parent === 'events' ? current : children.find((p) => p.section === eventSection);
    slots.length = 0;
    box.innerHTML = `<div class="event-hub"><div class="ppage-h"><h2>${esc(root.title)}</h2></div><p class="pabout">${esc(root.about)}</p>
      <nav class="event-tabs" aria-label="Разделы ивентов">${tabs.map(([key, title]) => `<button class="sbtn mini${key === eventSection ? ' on' : ''}" data-event-section="${key}" aria-pressed="${key === eventSection}">${esc(title)}</button>`).join('')}</nav><div id="eventContent"></div></div>`;
    const content = el('eventContent');
    if (eventSection === 'catalog' && current.id === 'events') {
      const categories = [['all', 'Все'], ['pve', 'PvE'], ['pvp', 'PvP'], ['seasonal', 'Сезонные']];
      const engine = swOf('event-engine');
      content.innerHTML = (engine?.available ? `<div class="event-engine">${swRow(engine)}</div>` : '')
        + `<div class="event-filters" aria-label="Виды ивентов">${categories.map(([key, title]) => `<button class="sbtn mini${key === eventFilter ? ' on' : ''}" data-event-filter="${key}" aria-pressed="${key === eventFilter}">${esc(title)}</button>`).join('')}</div><div class="event-cards"></div>`;
      const list = children.filter((p) => p.section === 'catalog' && (eventFilter === 'all' || p.category === eventFilter));
      content.querySelector('.event-cards').innerHTML = list.map((p) => {
        const s = swOf(p.eventSwitch);
        const paused = p.eventGroup && !swOf(p.eventGroup)?.value;
        const status = !s?.value ? 'Выключен в настройках' : paused ? 'Общая очередь выключена' : 'Включён в настройках';
        const summary = p.subs.flatMap((s) => s.keys).filter((x) => /^(Farm|Defence|Hunt)(IntervalMinutes|Minutes|Coins|WaveCoins)$/.test(x.k.key));
        return `<article class="event-card"><div class="event-card-head"><h3>${esc(p.title)}</h3>${s ? `<button class="switch" role="switch" aria-checked="${s.value}" aria-label="${esc(s.title)}" data-sw="${s.id}"></button>` : ''}</div>
          <span class="event-status">${esc(status)}</span><p>${esc(p.about)}</p>${summary.length ? `<dl>${summary.map((x) => `<div><dt>${esc(x.title)}</dt><dd>${esc(valOf(x.k))}</dd></div>`).join('')}</dl>` : ''}<button class="sbtn event-configure" data-event-open="${p.id}">${esc('Настроить')}</button></article>`;
      }).join('') || `<p class="phint">${esc('В этой категории нет доступных событий.')}</p>`;
    } else if (detail) {
      content.innerHTML = `${detail.section === 'catalog' ? `<button class="sbtn mini" data-event-back>${esc('К каталогу')}</button>` : ''}<h3 class="event-detail-title">${esc(detail.title)}</h3><p class="pabout">${esc(detail.about)}</p>${subsHtml(detail)}${detail.calendar ? '<div id="eventCalendar"></div>' : ''}`;
      if (detail.calendar) renderCalendar(el('eventCalendar'), selected, detail.calendar);
    }
  }

  // Выбор карточки меняет лишь предпросмотр. Запись — по подтверждённой разнице с прочитанными значениями.
  let savingPreset = false;
  let preview = null;
  const keep = new Set();
  let changesOnly = true;
  let mine = null; // «Свой»: значение каждой функции, выбранное здесь по одной

  // Условия функции (requires): свои — из этого же списка, внешние живут на других страницах и отсюда не включаются.
  const liveNeeds = (key, values) => (state.requires?.[key] || []).filter(c => c.id in values).map(c => c.id);
  const liveBlocked = (key, values) => (state.requires?.[key] || []).filter(c => !(c.id in values) && !c.met)
    .concat(liveNeeds(key, values).flatMap(parent => liveBlocked(parent, values)))
    .filter((c, i, all) => all.findIndex(x => x.id === c.id) === i);

  // Включение тянет условия из списка, выключение снимает всё, что без функции не работает.
  function chooseLive(values, key, on) {
    values[key] = on;
    for (const other of on ? liveNeeds(key, values) : Object.keys(values).filter(k => liveNeeds(k, values).includes(key))) {
      if (values[other] !== on) chooseLive(values, other, on);
    }
  }

  function livePage(box) {
    const data = state.livePresets;
    const { current, groups, choices, verified, missing } = data;
    const ids = Object.keys(current);
    const total = ids.length + missing.length;
    const detail = key => `data-detail="${key}"${opened.has('live-' + key) ? ' open' : ''}`;
    const count = values => Object.values(values).filter(Boolean).length;
    const custom = preview === 'custom';
    if (custom && !(mine && ids.length === Object.keys(mine).length && ids.every(key => key in mine))) mine = { ...current };
    const own = { id: 'custom', title: 'Свой', note: 'Функции по одной. Нужное для них из этого списка включится само.', values: custom ? mine : current };
    const selectedMode = custom ? own : choices.find(item => item.id === preview);
    const values = selectedMode?.values || current;
    const differs = key => current[key] !== values[key];
    const changed = ids.filter(key => differs(key) && !keep.has(key));
    const target = Object.fromEntries(ids.map(key => [key, keep.has(key) ? current[key] : values[key]]));
    const active = choices.find(item => item.id === data.active);
    const performance = data.performance.map(swOf).filter(s => s?.available);
    const title = key => swOf(key).title;
    const flags = keys => keys.map(key => `<span>${esc(title(key))}</span>`).join(' · ');
    const action = on => on ? 'Включить' : 'Выключить';
    const warnings = [];
    const enabled = ids.filter(k => target[k]).concat(performance.filter(s => s.value).map(s => s.id));
    for (const key of enabled) {
      // Условие из самого набора сверяем с выбранным, остальные — с тем, что стоит на сервере.
      const required = (state.requires?.[key] || []).filter(c => !(c.id in target ? target[c.id] : c.met));
      if (required.length) warnings.push(`<div><b>${esc(title(key))}</b> · <span>Требуется</span> ${required.map(c => `<button class="w-link" data-goto="${esc(c.id)}">${esc(c.title)}</button>`).join(', ')}</div>`);
    }
    if (target.pathstates) warnings.push('<div>Повторный поиск пути может замедлить работу сервера.</div>');
    if (missing.length) warnings.push(`<div><b>${`Нет в этой сборке: ${missing.length}`}</b> · ${flags(missing)}</div>`);
    const uncertain = ids.filter(key => target[key] && !verified.includes(key));
    const caution = warnings.join('');
    const row = key => {
      const item = swOf(key);
      const diff = differs(key);
      const label = diff && !keep.has(key) ? action(values[key]) : current[key] ? 'Включено' : 'Выключено';
      if (custom) {
        const blocked = liveBlocked(key, values);
        return `<div class="prow">
        <details class="prow-m" ${detail(key)}><summary class="prow-t">${esc(item.title)}</summary>
          <div class="phint">${esc(item.note)}</div><code>${esc(item.keys[0])}</code></details>
        <span class="live-result${diff ? ' changed' : ''}">${diff ? `<span>${label}</span> ` : ''}${blocked.length ? `<span>Требуется</span> ${blocked.map(c => `<button class="w-link" data-goto="${esc(c.id)}">${esc(c.title)}</button>`).join(', ')}` : ''}</span>
        <button class="switch" role="switch" aria-checked="${values[key]}" aria-label="${esc(item.title)}" data-mine="${key}"${blocked.length && !values[key] ? ' disabled' : ''}></button>
      </div>`;
      }
      return `<div class="prow">
        <details class="prow-m" ${detail(key)}><summary class="prow-t">${esc(item.title)}</summary>
          <div class="phint">${esc(item.note)}</div><code>${esc(item.keys[0])}</code></details>
        <span class="live-result${diff && !keep.has(key) ? ' changed' : ''}">${label}</span>
        ${diff ? `<button class="sbtn mini" data-preserve="${key}" aria-pressed="${keep.has(key)}">${keep.has(key) ? 'По пресету' : 'Оставить'}</button>` : '<span></span>'}
      </div>`;
    };
    const cards = [...choices, own].map(item => `<button class="mcard${preview === item.id ? ' on' : ''}" data-live="${item.id}" aria-pressed="${preview === item.id}">
      <b>${esc(item.title)}</b><span>${esc(item.note)}</span><small>${count(item.values)} / ${total}</small></button>`).join('');
    const showChanges = selectedMode && !custom && changesOnly && ids.some(differs);
    const allCompatible = custom && ids.every(key => values[key] || liveBlocked(key, values).length);
    const world = state.worldBuilder;
    const last = world?.rollback;
    const canUndo = last && !last.pending && last.source === 'live' && !world.rollbackError;
    const undo = !last ? '' : `<div class="live-actions">${canUndo ? `<button class="sbtn mini" data-undo${savingPreset ? ' disabled' : ''}>Откатить настройки</button>` : ''}
      <span class="phint">${window.L2WorldBuilder.lastText(last)}</span>
      ${last.pending || last.source !== 'live' ? '<button class="w-link" data-open-builder>Откат в конструкторе мира →</button>' : ''}</div>
      ${world.rollbackError ? `<p class="phint bad-text"><b>Откат недоступен</b> · <span>${esc(world.rollbackError)}</span></p>` : ''}`;
    const list = groups.map(([label, keys]) => {
      const visible = keys.filter(key => key in current && (!showChanges || differs(key)));
      return visible.length ? `<h4 class="psub">${esc(label)}</h4><div class="pgroup">${visible.map(row).join('')}</div>` : '';
    }).join('');
    box.innerHTML = `<div class="ppage-h"><h2>Пресеты живого мира</h2><span class="spacer"></span>
      <span class="c"><span>Сейчас</span> · ${count(current)} / ${total} · <span>${active ? esc(active.title) : 'Свой'}</span></span></div>
      <p class="pabout">Выбери набор для сравнения или «Свой», чтобы включать функции по одной. Рейты, население и остальные моды останутся как есть.</p>
      <div class="mcards live-cards">${cards}</div>
      <div class="live-actions">${selectedMode ? `<span class="live-count">${`Изменений: ${changed.length}`}</span>
        <button type="button" class="w-link" data-filter${ids.some(differs) && !custom ? '' : ' hidden'}>${showChanges ? 'Все настройки' : 'Только изменения'}</button>
        <span class="spacer"></span>${custom ? `<button class="sbtn mini" data-mine-all="1"${allCompatible ? ' disabled' : ''}>Включить все совместимые</button>
        <button class="sbtn mini" data-mine-all="0"${count(values) ? '' : ' disabled'}>Выключить все</button>` : ''}<button class="sbtn mini" data-clear>Сбросить выбор</button>
        <button class="sbtn mini primary" data-apply${changed.length && !savingPreset ? '' : ' disabled'}>Применить…</button>` : '<span>Текущие настройки</span>'}</div>
      ${undo}
      ${selectedMode && !custom && ids.some(differs) ? '<p class="phint">«Оставить» сохраняет текущее значение. «По пресету» возвращает предложенное.</p>' : ''}
      ${selectedMode && !ids.some(differs) ? '<p class="phint">Настройки уже совпадают.</p>' : ''}
      ${caution ? `<div class="note live-warning">${caution}</div>` : ''}
      ${uncertain.length ? `<details class="phint" ${detail('uncertain')}><summary>${`Без подтверждения в живом мире: ${uncertain.length}`}</summary>${flags(uncertain)}</details>` : ''}
      ${performance.length ? `<h4 class="psub">Производительность</h4>
        <p class="phint">Эти настройки меняются отдельно. Пресеты на них не влияют.</p>
        <div class="pgroup">${performance.map(swRow).join('')}</div>` : ''}
      ${list}`;
    box.querySelectorAll('[data-detail]').forEach(node => node.ontoggle = () => {
      if (!node.isConnected) return;
      const key = 'live-' + node.dataset.detail;
      if (node.open) opened.add(key); else opened.delete(key);
    });
    box.querySelectorAll('[data-live]').forEach(b => {
      b.onclick = () => {
        window.L2Load?.preview(null);
        if (preview === b.dataset.live) return;
        preview = b.dataset.live;
        // «Свой» начинается с того, что было на экране: с выбранного пресета или с настроек мира.
        if (preview === 'custom') mine = { ...target };
        keep.clear();
        changesOnly = true;
        draw();
        box.scrollTop = 0;
      };
      b.onmouseenter = () => window.L2Load?.preview({switches: (choices.find(x => x.id === b.dataset.live) || own).values});
      b.onmouseleave = () => window.L2Load?.preview(null);
    });
    const back = box.querySelector('[data-undo]');
    if (back) back.onclick = async () => {
      const id = data.profile;
      const valid = () => id === selected && state.livePresets === data && page === 'live-presets';
      if (!valid() || savingPreset) return;
      if (Object.keys(edits).length) return toast('Сначала сохрани или отмени правки ниже.', true);
      savingPreset = back.disabled = true;
      let res = null;
      try {
        res = await window.L2WorldBuilder.restoreLast(world, valid);
        if (res) toast(!res.ok ? res.error : gameOn(id) ? 'Настройки пешек возвращены. Сервер применит их в течение 10 секунд.' : 'Настройки пешек возвращены.', !res.ok);
      } catch (err) {
        toast(String(err), true);
      } finally {
        savingPreset = back.disabled = false;
        if (res?.ok) { preview = null; keep.clear(); }
        if (res && selected === id) await loadSchema();
      }
    };
    if (!selectedMode) return;
    box.querySelector('[data-clear]').onclick = () => { preview = null; keep.clear(); draw(); };
    box.querySelector('[data-filter]').onclick = () => { changesOnly = !changesOnly; draw(); };
    box.querySelectorAll('[data-preserve]').forEach(b => b.onclick = () => {
      const key = b.dataset.preserve;
      if (keep.has(key)) keep.delete(key); else keep.add(key);
      draw();
      box.querySelector(`[data-preserve="${key}"]`)?.focus({preventScroll: true});
    });
    box.querySelectorAll('[data-mine]').forEach(b => b.onclick = () => {
      chooseLive(mine, b.dataset.mine, !mine[b.dataset.mine]);
      draw();
      box.querySelector(`[data-mine="${b.dataset.mine}"]`)?.focus({preventScroll: true});
    });
    box.querySelectorAll('[data-mine-all]').forEach(b => b.onclick = () => {
      for (const key of ids) if (b.dataset.mineAll === '0') mine[key] = false; else if (!liveBlocked(key, mine).length) mine[key] = true;
      draw();
    });
    const apply = box.querySelector('[data-apply]');
    apply.onclick = async () => {
      const id = data.profile;
      if (id !== selected || savingPreset) return;
      if (Object.keys(edits).length) return toast('Сначала сохрани или отмени правки ниже.', true);
      const summary = [true, false].map(on => {
        const keys = changed.filter(key => target[key] === on);
        return keys.length ? `<p><b>${action(on)}</b><br>${flags(keys)}</p>` : '';
      }).join('');
      const name = nameOf(id);
      const body = `<p><b>${esc(name)}</b></p><p>${esc(selectedMode.title)}</p>${summary}${caution ? `<div class="note live-warning">${caution}</div>` : ''}
        <p>Сохраним копию конфигурации, её можно вернуть кнопкой «Откатить настройки».</p><p>${huntersTiming(id)}</p>`;
      if (!await askModal({title: 'Применить настройки пешек?', body, ok: 'Применить'})) return;
      if (savingPreset || selected !== id || state.livePresets !== data || preview !== selectedMode.id) return;
      savingPreset = apply.disabled = true;
      try {
        const res = await api.apply_live_preset(id, preview, current, [...keep], custom ? { ...mine } : null);
        if (!res.ok) toast(`${name} · ${window.L2I18N?.tr(res.error) || res.error}`, true);
        else toast(res.gameRunning ? `${name} · Настройки пешек сохранены. Сервер применит их в течение 10 секунд.`
          : `${name} · Настройки пешек сохранены. Они вступят в силу при запуске сервера.`);
      } catch (err) {
        toast(`${name} · ${String(err)}`, true);
      } finally {
        savingPreset = false;
        if (!apply.isConnected && page === 'live-presets' && state.livePresets && !query) draw();
        if (selected === id) await loadSchema();
      }
    };
  }

  // «Нрав мира» (world_temper.py): готовые значения ссор, войн и ПК. Сначала разница, потом подтверждение; откат общий с пресетами.
  const mood = { profile: null, pick: null, keep: new Set(), cruel: false, saving: false };
  const same = (a, b) => String(a).trim().toLowerCase() === String(b).trim().toLowerCase();
  const moodWord = (v) => (same(v, 'true') ? '<span>вкл</span>' : same(v, 'false') ? '<span>выкл</span>' : esc(v));

  function moodDiff(data) {
    const choice = data.choices.find((c) => c.id === mood.pick);
    if (!choice) return [];
    const values = { ...choice.values, ...(mood.cruel && choice.id === data.cruel.mode ? data.cruel.values : {}) };
    return Object.keys(values).filter((key) => !same(data.current[key], values[key])).map((key) => ({ key, was: data.current[key], now: values[key] }));
  }

  function temperBlock() {
    const data = state.worldTemper;
    if (!data) return '';
    if (mood.profile !== data.profile) Object.assign(mood, { profile: data.profile, pick: null, keep: new Set(), cruel: false });
    const active = data.choices.find((c) => c.id === data.active);
    const choice = data.choices.find((c) => c.id === mood.pick);
    const diff = moodDiff(data);
    const left = diff.filter((x) => !mood.keep.has(x.key));
    const last = state.worldBuilder?.rollback;
    const ours = last && !last.pending && last.source === 'temper';
    const undo = ours && !state.worldBuilder.rollbackError;
    // Что включил другой режим или ты сам, а этот не трогает: останется.
    const stays = choice ? Object.keys(data.current).filter((key) => !(key in choice.values) && same(data.current[key], 'true')) : [];
    // Каравану нужен спрос: режим включает его, а условие — нет.
    const caravan = diff.some((x) => x.key === 'CaravanEnabled' && same(x.now, 'true') && !mood.keep.has(x.key)) ? (state.requires?.caravan || []).filter((c) => !c.met) : [];
    const rows = diff.map((x) => `<div class="prow"><span class="prow-t">${esc(data.titles[x.key])}</span>
        <span class="live-result${mood.keep.has(x.key) ? '' : ' changed'}">${mood.keep.has(x.key) ? moodWord(x.was) : `${moodWord(x.was)} → <b>${moodWord(x.now)}</b>`}</span>
        <button class="sbtn mini" data-mood-keep="${esc(x.key)}" aria-pressed="${mood.keep.has(x.key)}">${mood.keep.has(x.key) ? 'По режиму' : 'Оставить'}</button></div>`).join('');
    return `<section data-ref="world-temper"><h4 class="psub">Нрав мира</h4>
      <div class="live-actions">${data.choices.map((c) => `<button class="sbtn mini${mood.pick === c.id ? ' primary' : ''}" data-mood="${c.id}" aria-pressed="${mood.pick === c.id}" title="${esc(c.note)}">${esc(c.title)}</button>`).join('')}
        <span class="spacer"></span><span class="live-count"><span>Сейчас</span> · <b>${esc(active ? active.title : 'Свой')}</b></span></div>
      ${choice ? `<p class="phint">${esc(choice.note)}</p>
        ${choice.id === data.cruel.mode ? `<div class="prow"><span class="prow-m"><span class="prow-t">Дроп злее официального</span><span class="phint">Не как на официальном сервере: красный теряет вещи уже с трёх убийств и чаще. Действует и на тебя.</span></span>
          <button class="switch" role="switch" aria-checked="${mood.cruel}" aria-label="Дроп злее официального" data-mood-cruel="1"></button></div>` : ''}
        ${rows ? `<div class="pgroup">${rows}</div>` : '<p class="phint">Настройки уже совпадают.</p>'}
        ${stays.length ? `<p class="phint"><span>Останется включённым</span>: ${stays.map((key) => `<span>${esc(data.titles[key])}</span>`).join(', ')}</p>` : ''}
        ${caravan.length ? `<p class="phint"><b>Караван с грабителями</b> · <span>Требуется</span> ${caravan.map((c) => `<button class="w-link" data-goto="${esc(c.id)}">${esc(c.title)}</button>`).join(', ')}</p>` : ''}
        ${left.some((x) => data.restart.includes(x.key)) ? '<p class="phint">Магазин для красных и дроп сервер прочитает при следующем запуске, остальное — сразу.</p>' : ''}
        <div class="live-actions"><span class="live-count">${`Изменений: ${left.length}`}</span><span class="spacer"></span><button class="sbtn mini" data-mood-clear="1">Сбросить выбор</button>
          <button class="sbtn mini primary" data-mood-apply="1"${left.length && !mood.saving ? '' : ' disabled'}>Применить…</button></div>`
        : '<p class="phint">Выбери, чтобы увидеть, что изменится. Без твоего подтверждения ничего не пишется, обновления режим не трогают.</p>'}
      ${undo ? `<div class="live-actions"><button class="sbtn mini" data-mood-undo="1"${mood.saving ? ' disabled' : ''}>Откатить нрав мира</button><span class="phint">${window.L2WorldBuilder.lastText(last)}</span></div>` : ''}
      ${ours && !undo ? `<p class="phint bad-text"><b>Откат недоступен</b> · <span>${esc(state.worldBuilder.rollbackError)}</span></p>` : ''}</section>`;
  }

  function wireTemper(box) {
    const data = state.worldTemper;
    if (!data) return;
    const on = (name, act) => box.querySelectorAll(`[data-mood${name}]`).forEach((b) => { b.onclick = () => act(b); });
    // Галка злого дропа показывает, что стоит сейчас: иначе повторное «Чистилище» молча сняло бы его.
    on('', (b) => { mood.pick = b.dataset.mood; mood.keep.clear(); mood.cruel = mood.pick === data.cruel.mode && data.cruel.on; draw(); });
    on('-keep', (b) => { const key = b.dataset.moodKeep; if (!mood.keep.delete(key)) mood.keep.add(key); draw(); });
    on('-cruel', () => { mood.cruel = !mood.cruel; draw(); });
    on('-clear', () => { mood.pick = null; mood.keep.clear(); mood.cruel = false; draw(); });
    on('-undo', async () => {
      const id = data.profile;
      const valid = () => id === selected && state.worldTemper === data;
      if (mood.saving || !valid()) return;
      if (Object.keys(edits).length) return toast('Сначала сохрани или отмени правки ниже.', true);
      mood.saving = true;
      try {
        const res = await window.L2WorldBuilder.restoreLast(state.worldBuilder, valid);
        if (res) toast(res.ok ? 'Прежний нрав мира вернулся.' : res.error, !res.ok);
      } catch (err) {
        toast(String(err), true);
      } finally {
        mood.saving = false;
        mood.pick = null;
        if (selected === id) await loadSchema();
      }
    });
    on('-apply', async () => {
      const id = data.profile;
      const choice = data.choices.find((c) => c.id === mood.pick);
      const list = moodDiff(data).filter((x) => !mood.keep.has(x.key));
      if (id !== selected || mood.saving || !choice || !list.length) return;
      if (Object.keys(edits).length) return toast('Сначала сохрани или отмени правки ниже.', true);
      const sent = { pick: mood.pick, keep: [...mood.keep], cruel: mood.cruel };
      const body = `<p><b>${esc(nameOf(id))}</b></p><p>${esc(choice.title)}</p>
        ${list.map((x) => `<div><span>${esc(data.titles[x.key])}</span>: ${moodWord(x.was)} → <b>${moodWord(x.now)}</b></div>`).join('')}
        ${sent.cruel ? '<div class="note live-warning">Дроп злее официального: не как на официальном сервере.</div>' : ''}
        <p>Сохраним копию конфигурации. Кнопка «Откатить нрав мира» вернёт её, пока эти файлы не меняли другим способом.</p>`;
      if (!await askModal({ title: 'Сменить нрав мира?', body, ok: 'Применить' })) return;
      if (mood.saving || selected !== id || state.worldTemper !== data) return;
      mood.saving = true;
      try {
        const res = await api.apply_world_temper(id, sent.pick, data.current, sent.keep, sent.cruel);
        if (!res.ok) toast(window.L2I18N?.tr(res.error) || res.error, true);
        else toast(res.gameRunning && res.restart ? 'Нрав мира сохранён. Магазин для красных и дроп — после перезапуска.' : 'Нрав мира сохранён.');
      } catch (err) {
        toast(String(err), true);
      } finally {
        mood.saving = false;
        mood.pick = null;
        if (selected === id) await loadSchema();
      }
    });
  }

  function drawPage(box) {
    const p = pages.find((x) => x.id === page);
    if (!p) { box.innerHTML = `<div class="note">${esc(state.error || 'У этой сборки настроек на страницах нет: всё — в «Все ключи».')}</div>`; return; }
    if (p.id === 'world-builder') { window.L2WorldBuilder.draw(box, state, Object.keys(edits).length); return; }
    if (p.id === 'live-presets') { livePage(box); return; }
    if (p.id === 'my-changes') { changesPage(box); return; }
    if (p.kind === 'eventHub' || p.parent === 'events') { drawEvents(box, p); return; }
    if (p.kind === 'eventSchedule') {
      slots.length = 0;
      box.innerHTML = '<div id="serverEventSchedule"></div>';
      drawSchedule(el('serverEventSchedule'), selected, p);
      return;
    }
    const rows = rowsOf(p);
    const onN = rows.filter((s) => s.value).length;
    const canOn = rows.some((s) => !s.value && s.bulk !== false);
    slots.length = 0;
    box.innerHTML = `<div class="ppage-h"><h2>${esc(p.title)}</h2>${rows.length > 1 && p.bulk !== false ? `<span class="c">${onN} из ${rows.length}</span><span class="spacer"></span><button class="sbtn mini" data-all="1"${canOn ? '' : ' disabled'}>Включить все</button><button class="sbtn mini" data-all="0"${onN ? '' : ' disabled'}>Выключить все</button>` : ''}</div>
      ${p.about && (p.kind !== 'mode' || state.ok) ? `<p class="pabout">${esc(p.about)}</p>` : ''}
      ${p.kind === 'mode' ? modeBlock() : ''}${p.kind === 'people' ? huntersBlock() + populationBlock() : ''}${p.id === 'hunters' ? temperBlock() : ''}
      <div id="rateMain"></div>${subsHtml(p)}${p.fine.length ? fold('fine', 'Тонкие рейты: группа, шансы, рейды, хербы, квесты, манор') : ''}
      ${p.kind === 'events' ? fold('cal', 'Календарь и расписание PvP') : ''}
      ${p.absent.length ? `<p class="phint pabsent">В этой сборке пока нет: ${esc(p.absent.join(', '))}.</p>` : ''}`;
    if (p.id === 'hunters') wireTemper(box);
    if (p.rates.length) {
      const main = el('rateMain');
      main.innerHTML = `<h4 class="psub">Рейты</h4>`;
      main.append(rateGrid(p.rates, 'five'));
      // Таблица опыта по уровням главнее RateXp и RateSp: без подписи поле «Опыт» врёт.
      if (state?.rates?.dynamicExp) main.insertAdjacentHTML('beforeend', `<p class="phint">${esc('Опыт и SP — по уровням (DynamicExpRates.xml), поля выше для них не действуют: x15 → x1.')}</p>`);
    }
    if (p.fine.length) el('fold-fine').append(rateGrid(p.fine, ''));
    if (p.kind === 'events' && opened.has('cal')) renderCalendar(el('fold-cal'), selected);
  }

  const week = [
    ['MONDAY', 'Пн'], ['TUESDAY', 'Вт'], ['WEDNESDAY', 'Ср'], ['THURSDAY', 'Чт'],
    ['FRIDAY', 'Пт'], ['SATURDAY', 'Сб'], ['SUNDAY', 'Вс'],
  ];
  const cronWeek = ['sun', 'mon', 'tue', 'wed', 'thu', 'fri', 'sat'];
  const scheduleDrafts = new Map();
  const cronModes = [['off', 'Отключено'], ['once', 'Один раз в день'], ['repeat', 'Повторять в течение дня'], ['advanced', 'Расширенное расписание']];
  const seasonModes = [['stock', 'По календарю Mobius'], ['off', 'Отключено'], ['annual', 'Каждый год'], ['once', 'Один раз']];
  const padTimePart = (number) => String(number).padStart(2, '0');

  function recurringParts(value) {
    const defaultDays = week.map(([day]) => day);
    const initial = { mode: value ? 'advanced' : 'off', time: '00:00', step: 3, days: defaultDays, value };
    const match = /^(\d{1,2})\s+(\d{1,2}|\*\/\d{1,2}|\d{1,2}-23\/\d{1,2})\s+\*\s+\*\s+(\*|[a-z0-6,]+)$/i.exec(value);
    if (!match) return initial;
    const [, minute, hours, weekdays] = match;
    const [range, step] = hours.split('/');
    const hour = Number(range === '*' ? 0 : range.split('-')[0]);
    const cronDays = weekdays.toLowerCase().split(',').map((day) => /^\d$/.test(day) ? cronWeek[Number(day)] : day);
    if (hour > 23 || +minute > 59 || (step && (+step < 1 || +step > 24)) ||
        (weekdays !== '*' && !cronDays.every((day) => cronWeek.includes(day)))) return initial;
    return { mode: step ? 'repeat' : 'once', time: `${String(hour).padStart(2, '0')}:${minute.padStart(2, '0')}`,
      step: step ? Number(step) : 3, days: weekdays === '*' ? defaultDays : defaultDays.filter((day) => cronDays.includes(day.slice(0, 3).toLowerCase())), value };
  }

  function recurringValue({ mode, time, step, days, value }) {
    if (mode === 'off') return '';
    if (mode === 'advanced') return value;
    const [hour, minute] = time.split(':').map(Number);
    const hours = mode === 'once' ? hour : `${hour === 0 ? '*' : `${hour}-23`}/${step}`;
    const weekdays = days.length === week.length ? '*' : days.map((day) => day.slice(0, 3).toLowerCase()).join(',');
    return `${minute} ${hours} * * ${weekdays}`;
  }

  function recurringSummary({ mode, time, step, days }) {
    if (mode === 'off' || mode === 'advanced' || !time || !days.length) return cronModes.find(([key]) => key === mode)[1];
    const period = days.length === week.length ? 'Каждый день' : week.filter(([day]) => days.includes(day)).map(([, title]) => window.L2I18N?.tr(title) || title).join(', ');
    const start = mode === 'repeat' ? `каждые ${step} ч. с ${time}` : `в ${time}`;
    const translated = window.L2I18N?.tr(period) || period;
    return `${translated} · ${window.L2I18N?.tr(start) || start}`;
  }

  function seasonParts(value) {
    const empty = { day: '01', month: '01', date: '', time: '00:00' };
    const pattern = /^(\d{2}) (\d{2})(?: (\d{4}))?(?: (\d{2}:\d{2}))?-(\d{2}) (\d{2})(?: (\d{4}))?(?: (\d{2}:\d{2}))?$/;
    const match = pattern.exec(value);
    if (!match) return { mode: /^off$/i.test(value) ? 'off' : 'stock', start: empty, end: empty };
    const part = (day, month, year, time) => ({ day, month, date: year ? `${year}-${month}-${day}` : '', time: time || '00:00' });
    return { mode: match[3] ? 'once' : 'annual', start: part(...match.slice(1, 5)), end: part(...match.slice(5, 9)) };
  }

  function seasonValue(mode, start, end) {
    if (mode === 'stock') return '';
    if (mode === 'off') return 'Off';
    const stamp = ({ date, day, month, time }) => {
      const base = mode === 'annual' ? `${padTimePart(day)} ${month}` : date.split('-').reverse().join(' ');
      return !time || time === '00:00' ? base : `${base} ${time}`;
    };
    return `${stamp(start)}-${stamp(end)}`;
  }

  function seasonSummary(mode, start, end) {
    const translation = (s) => window.L2I18N?.tr(s) || s;
    if (mode !== 'annual' && mode !== 'once') return translation(seasonModes.find(([key]) => key === mode)[1]);
    if (mode === 'annual' && `${start.month}${padTimePart(start.day)}${start.time}` === `${end.month}${padTimePart(end.day)}${end.time}`) return translation('Весь год');
    const formatter = new Intl.DateTimeFormat(window.L2I18N?.locale || 'ru-RU', { day: 'numeric', month: 'long', year: mode === 'once' ? 'numeric' : undefined, timeZone: 'UTC' });
    const format = ({ date, day, month, time }) => {
      const value = new Date(`${mode === 'once' ? date : `2000-${month}-${padTimePart(day)}`}T00:00:00Z`);
      return Number.isNaN(value.valueOf()) ? '' : `${formatter.format(value)}, ${time || '00:00'}`;
    };
    return `${format(start)} — ${format(end)}`;
  }

  async function drawSchedule(host, id, p) {
    const olympiad = p.id === 'olympiad';
    host.innerHTML = `<div class="ppage-h"><h2>${esc(p.title)}</h2></div><p class="phint">Загрузка расписания…</p>`;
    let response;
    try { response = await api.server_event_schedule(id); }
    catch (error) { response = { ok: false, error: String(error) }; }
    if (!host.isConnected || id !== selected) return;
    const body = host.querySelector('.phint');
    if (!response.ok) { body.textContent = response.error; return; }
    body.textContent = p.about || 'Время сервера. Изменения вступят в силу после перезапуска игрового сервера. Предупреждение появляется за 30 минут.';
    if (response.ready === false) host.insertAdjacentHTML('beforeend', '<div class="note">Сервер собран до появления этой страницы. Минуты осады, время в окнах событий и предупреждения за 30 минут заработают после «Пересобрать».</div>');
    const rows = response.rows;
    if (!rows.length) { host.insertAdjacentHTML('beforeend', '<p class="note">Настраиваемые события не найдены.</p>'); return; }
    const pending = scheduleDrafts.get(id) || {};
    scheduleDrafts.set(id, pending);
    const dayChecks = (days) => `<div class="schedule-days">${week.map(([key, title]) => `<label><input type="checkbox" data-schedule-day value="${key}"${days.includes(key) ? ' checked' : ''}>${title}</label>`).join('')}</div>`;
    const daysOf = (row, value) => row.kind === 'siege'
      ? `<select class="field" data-schedule-day aria-label="День осады">${week.map(([key, title]) => `<option value="${key}"${value.days.includes(key) ? ' selected' : ''}>${title}</option>`).join('')}</select>`
      : row.days === null ? '<span>Каждый день</span>' : dayChecks(value.days);
    const recurringControls = (value) => {
      const { mode, time, step, days } = recurringParts(value);
      return `<details class="schedule-recurring"><summary><span data-cron-summary></span><span class="schedule-edit">Изменить</span></summary>
        <div class="schedule-editor"><label>Повторение<select class="field" data-cron-mode>${cronModes.map(([key, title]) => `<option value="${key}"${mode === key ? ' selected' : ''}>${title}</option>`).join('')}</select></label>
          <div class="schedule-start" data-cron-simple><label>Первое начало<input class="field" type="time" data-cron-time value="${time}"></label>
            <label data-cron-repeat>Интервал, ч<input class="field" type="number" min="1" max="24" data-cron-step value="${step}"></label>
            ${dayChecks(days)}</div>
          <label data-cron-advanced>Выражение cron<input class="field" data-cron-value value="${esc(value)}" spellcheck="false"></label>
        </div></details>`;
    };
    const monthFormat = new Intl.DateTimeFormat(window.L2I18N?.locale || 'ru-RU', { month: 'long', timeZone: 'UTC' });
    const seasonControls = (value) => {
      const { mode, start, end } = seasonParts(value);
      const boundary = (key, title, part) => `<fieldset class="schedule-boundary" data-season-boundary="${key}"><legend>${title}</legend>
        <label data-season-annual>День<input class="field" type="number" min="1" max="31" data-season-day value="${esc(part.day)}"></label>
        <label data-season-annual>Месяц<select class="field" data-season-month>${Array.from({ length: 12 }, (_, i) => {
          const month = padTimePart(i + 1);
          return `<option value="${month}"${month === part.month ? ' selected' : ''}>${esc(monthFormat.format(new Date(Date.UTC(2000, i, 1))))}</option>`;
        }).join('')}</select></label>
        <label data-season-once>Дата<input class="field" type="date" data-season-date value="${esc(part.date)}"></label>
        <label>Время<input class="field" type="time" data-season-time value="${esc(part.time)}"></label></fieldset>`;
      return `<details class="schedule-recurring"><summary><span data-season-summary></span><span class="schedule-edit">Изменить</span></summary>
        <div class="schedule-editor"><label>Повторение<select class="field" data-season-mode>${seasonModes.map(([key, title]) => `<option value="${key}"${mode === key ? ' selected' : ''}>${title}</option>`).join('')}</select></label>
        ${boundary('start', 'Начало', start)}${boundary('end', 'Окончание', end)}</div></details>`;
    };
    const rowHtml = (row, index) => {
      const value = pending[row.id] ?? row;
      const editable = row.kind === 'cron' || row.kind === 'season';
      const controls = row.min !== undefined
        ? `<input class="field" type="number" required min="${row.min}" max="${row.max}" step="${row.step}" data-schedule-value value="${esc(pending[row.id] ?? row.value)}" aria-label="${esc(row.title)}">`
        : editable ? (row.kind === 'cron' ? recurringControls : seasonControls)(pending[row.id] ?? row.value)
        : daysOf(row, value) + `<input class="field" type="time" required data-schedule-value value="${esc(value.time)}" aria-label="${esc(row.title)}">`;
      return `<div class="prow schedule-row${editable ? ' schedule-recurring-row' : ''}" data-schedule-row="${index}"><span class="prow-t">${esc(row.title)}</span><div class="schedule-controls">${controls}</div></div>`;
    };
    const sections = olympiad ? [
      ['Расписание', 'Продолжительность соревнований задаётся с шагом 10 минут.', ['olympiad', 'duration']],
      ['Минимум участников для подбора соперников', '', ['queue']],
      ['Рейтинг и геройство', 'Для геройства нужна ещё хотя бы одна победа.', ['ranking']],
      ['Охотники на Олимпиаде', 'Повышение порога не отнимает дворянство. При включённом HunterCombatFixes для записи нужны третья профессия и оружие.', ['hunters']],
    ] : [
      ['Осады и Олимпиада', '', ['siege', 'olympiad']],
      ['События по расписанию', '', ['cron']],
      ['Сезонные события', '', ['season']],
    ];
    host.insertAdjacentHTML('beforeend', `<form class="event-schedule-form" novalidate>${sections.map(([title, help, kinds]) => {
      const lines = rows.map((row, i) => kinds.includes(row.kind) ? rowHtml(row, i) : '').join('');
      return lines ? `<h3 class="psub">${esc(title)}</h3>${help ? `<p class="phint">${esc(help)}</p>` : ''}<div class="pgroup">${lines}</div>` : '';
    }).join('')}<div class="cal-foot"><span class="cal-state" role="status"></span><button type="submit" class="sbtn primary" disabled>${olympiad ? 'Сохранить' : 'Сохранить расписание'}</button></div></form>`);
    const form = host.querySelector('form');
    const save = form.querySelector('button');
    const status = form.querySelector('[role=status]');
    const fields = [...form.querySelectorAll('[data-schedule-row]')];
    let saving = false;
    const selectedDays = (field) => [...field.querySelectorAll('input[data-schedule-day]:checked, select[data-schedule-day]')].map((e) => e.value);
    const selectDay = () => window.L2I18N?.tr('Выберите день проведения.') || 'Выберите день проведения.';
    const sync = () => {
      for (const field of fields) {
        const row = rows[Number(field.dataset.scheduleRow)];
        const days = selectedDays(field);
        if (row.kind === 'cron') {
          const mode = field.querySelector('[data-cron-mode]').value;
          const time = field.querySelector('[data-cron-time]');
          const step = field.querySelector('[data-cron-step]');
          const raw = field.querySelector('[data-cron-value]');
          const simple = mode === 'once' || mode === 'repeat';
          field.querySelector('[data-cron-simple]').hidden = !simple;
          field.querySelector('[data-cron-repeat]').hidden = mode !== 'repeat';
          field.querySelector('[data-cron-advanced]').hidden = mode !== 'advanced';
          time.disabled = !simple;
          time.required = simple;
          time.setCustomValidity(simple && !days.length ? selectDay() : '');
          step.disabled = mode !== 'repeat';
          step.required = !step.disabled;
          const parts = { mode, time: time.value, step: step.value, days, value: raw.value.trim() };
          field.querySelector('[data-cron-summary]').textContent = recurringSummary(parts);
          const value = recurringValue(parts);
          if (value === recurringValue(recurringParts(row.value))) delete pending[row.id];
          else pending[row.id] = value;
          continue;
        }
        if (row.kind === 'season') {
          const mode = field.querySelector('[data-season-mode]').value;
          const annual = mode === 'annual';
          const once = mode === 'once';
          const readBoundary = (key) => {
            const boundary = field.querySelector(`[data-season-boundary="${key}"]`);
            boundary.hidden = !(annual || once);
            const day = boundary.querySelector('[data-season-day]');
            const month = boundary.querySelector('[data-season-month]');
            const date = boundary.querySelector('[data-season-date]');
            const time = boundary.querySelector('[data-season-time]');
            for (const control of [day, month, date]) {
              const visible = control === date ? once : annual;
              control.closest('label').hidden = !visible;
              control.disabled = !visible;
              control.required = visible;
            }
            day.max = new Date(Date.UTC(2000, Number(month.value), 0)).getUTCDate();
            return { day: day.value, month: month.value, date: date.value, time: time.value };
          };
          const start = readBoundary('start');
          const end = readBoundary('end');
          field.querySelector('[data-season-summary]').textContent = seasonSummary(mode, start, end);
          // Неполное окно («Один раз» без даты, «Каждый год» без дня) в черновик не идёт: при перерисовке обрывок
          // читался как «По календарю Mobius» и уходил в сохранение пустой строкой.
          const complete = (mode !== 'annual' && mode !== 'once') || [start, end].every((part) => (mode === 'once' ? part.date : part.day && part.month));
          const value = seasonValue(mode, start, end);
          const original = seasonParts(row.value);
          if (!complete || value === seasonValue(original.mode, original.start, original.end)) delete pending[row.id];
          else pending[row.id] = value;
          continue;
        }
        const input = field.querySelector('[data-schedule-value]');
        const value = input.value.trim();
        const current = row.time === undefined ? value : { time: value, days: row.days === null ? null : days };
        const equal = typeof current === 'string' ? current === row.value : current.time === row.time &&
          (row.days === null || (days.length === row.days.length && days.every((day) => row.days.includes(day))));
        if (equal) delete pending[row.id];
        else pending[row.id] = current;
        let invalid = row.days && !days.length ? selectDay() : '';
        if (row.min !== undefined) {
          const v = input.validity;
          if (v.valueMissing || v.badInput || v.rangeUnderflow || v.rangeOverflow || v.stepMismatch || !/^[0-9]+$/.test(value)) {
            const reason = row.kind === 'duration' && v.stepMismatch
              ? 'Продолжительность соревнований задаётся с шагом 10 минут.'
              : `${row.title} — укажите целое число от ${row.min} до ${row.max}.`;
            invalid = window.L2I18N?.tr(reason) || reason;
          }
        }
        input.setCustomValidity(invalid);
      }
      save.disabled = saving || !Object.keys(pending).length;
    };
    form.oninput = sync;
    form.onchange = sync;
    form.onsubmit = async (e) => {
      e.preventDefault();
      if (saving) return;
      // novalidate у формы: иначе при невалидном поле в свёрнутой строке браузер молча отменяет отправку.
      form.querySelector(':invalid')?.closest('details')?.setAttribute('open', '');
      if (!form.reportValidity()) return;
      saving = true;
      form.inert = true;
      save.disabled = true;
      let result;
      try { result = await api.save_server_event_schedule(id, { ...pending }); }
      catch (error) { result = { ok: false, error: String(error) }; }
      saving = false;
      form.inert = false;
      if (result.ok) {
        scheduleDrafts.delete(id);
        loadSchema(); // «Все ключи» держат прежние значения этих же файлов; заодно перерисует страницу
        if (olympiad) toast(result.restart ? 'Настройки Олимпиады сохранены. Перезапустите игровой сервер.' : 'Настройки Олимпиады сохранены.');
        else toast(result.restart ? 'Расписание сохранено. Перезапустите игровой сервер.' : 'Расписание сохранено.');
      } else {
        status.textContent = result.error;
        sync();
      }
    };
    sync();
  }

  // Чужая раскладка: «cjcrb» — это «соски», «вкщз» — «drop».
  const relayout = (s, from, to) => s.toLowerCase().replace(/./gu, (c) => (from.includes(c) ? to[from.indexOf(c)] : c));

  // Игровое слово → адреса полей и «page:id» (settings_words.json). Начала слова из трёх букв хватает, окончание не мешает.
  function wordTargets(w) {
    const same = (x) => x === w || (w.length > 2 && x.startsWith(w)) || (x.length > 3 && w.startsWith(x) && w.length - x.length < 4);
    return new Set(state.words.words.filter((row) => [...row.ru, ...row.en].some((x) => same(norm(x)))).flatMap((row) => row.to));
  }

  function find(text) {
    const words = norm(text).split(/\s+/).filter(Boolean).map((w) => {
      const to = wordTargets(w);
      // У игрового слова текст ищется с начала слова: «боты» не находит «работы», а «ss» — «boss».
      return { w, to, re: to.size ? new RegExp(`(?<![\\p{L}\\p{N}])${w.replace(/[.*+?^${}()|[\]\\]/g, '\\$&')}`, 'u') : null };
    });
    const hay = (parts) => norm(`${parts.join(' ')} ${parts.join(' ').replace(/(\p{Ll})(?=\p{Lu})/gu, '$1 ')}`);
    // 2 — поле названо игровым словом, 1 — совпал текст, 0 — мимо.
    const score = (ref, ...parts) => {
      const h = hay(parts);
      let best = 1;
      for (const { w, to, re } of words) {
        if (to.has(ref)) best = 2;
        else if (!(re ? re.test(h) : h.includes(w))) return 0;
      }
      return words.length ? best : 0;
    };
    const pick = (list, rank) => list.map((x) => [rank(x), x]).filter(([n]) => n).sort((a, b) => b[0] - a[0]);
    const items = (list) => list.map(([, x]) => x);
    const top = (...all) => Math.max(0, ...all.flat().map(([n]) => n));
    const shown = new Set(state.switches.filter((s) => s.available).flatMap((s) => s.keys));
    const groups = [];
    for (const p of pages) {
      const extra = p.id === 'world-builder' ? state.worldBuilder.scenarios : p.id === 'live-presets' ? state.livePresets.choices : [];
      const own = score(`page:${p.id}`, said(p.title), ...extra.map((x) => said(x.title)));
      const keys = p.subs.flatMap((x) => x.keys);
      const rates = [...p.rates, ...p.fine];
      keys.forEach((x) => { shown.add(x.k.key); if (x.text) shown.add(x.text.key); });
      rates.forEach(([key]) => shown.add(rateKey(key).key));
      const rows = pick(rowsOf(p), (s) => score(s.id, said(s.title), said(s.note), s.file, s.keys.join(' ')));
      const keyHits = pick(keys, (x) => score(refOf(x.k), said(x.title), said(x.hint), x.k.key, x.k.file, x.k.description));
      const rateHits = pick(rates, ([key, label]) => score(refOf(rateKey(key)), said(label), rateKey(key).key));
      const hunters = p.kind === 'people' && huntersRef() ? score(huntersRef(), said(state.huntersMax.title), 'HuntersMax') : 0;
      const n = rows.length + keyHits.length + rateHits.length + (hunters ? 1 : 0);
      if (!n && !own) continue;
      groups.push({ p, n: n || 1, rank: Math.max(top(rows, keyHits, rateHits), hunters, own), hunters, rows: items(rows), keyHits: items(keyHits), rateHits: items(rateHits) });
    }
    if (huntersRef()) shown.add('HuntersMax');
    groups.sort((a, b) => b.rank - a.rank);
    const rest = items(pick(Object.values(KEYS).filter((k) => !shown.has(k.key)), (k) => score(refOf(k), k.key, k.file, k.description)));
    return { text, groups, rest, total: groups.reduce((sum, g) => sum + g.n, rest.length) };
  }

  function drawSearch(box) {
    let found = find(query);
    if (!found.total) {
      const [en, ru] = state.words.layout;
      const other = [relayout(query, en, ru), relayout(query, ru, en)].filter((s) => s !== query.toLowerCase()).map(find).find((x) => x.total);
      if (other) found = other;
    }
    const { groups, rest, total } = found;
    slots.length = 0;
    const html = (g) => `<h4 class="psub"><button class="psub-go" data-p="${g.p.id}">${esc(g.p.title)}</button></h4>${g.rateHits.length ? `<div data-rates="${g.p.id}"></div>` : ''}<div class="pgroup">${
      g.hunters ? `<div class="prow key"><span class="prow-t">${esc(state.huntersMax.title)}</span><button class="w-link" data-goto="${huntersRef()}">Перейти</button></div>` : ''}${g.rows.map((s) => swRow(s)).join('')}${g.keyHits.map((x) => keyRow(x)).join('')}</div>`;
    const restHtml = rest.length ? `<h4 class="psub">Все ключи</h4><div class="pgroup">${rest.slice(0, RATE_SHOWN).map((k) => keyRow({ k, title: k.key, plain: true })).join('')}</div>${rest.length > RATE_SHOWN ? `<p class="phint">Показано ${RATE_SHOWN} из ${rest.length}. <button class="w-link" id="openKeys">Открыть в «Все ключи»</button></p>` : ''}` : '';
    box.innerHTML = `<div class="ppage-h"><h2>Поиск</h2><span class="c">найдено: ${total}</span></div>${found.text !== query ? `<p class="phint"><span>Показано по запросу</span> <b>${esc(found.text)}</b></p>` : ''}${groups.map(html).join('')}${restHtml}${total ? '' : '<div class="empty">Ничего не нашлось.</div>'}`;
    for (const g of groups) if (g.rateHits.length) box.querySelector(`[data-rates="${g.p.id}"]`).append(rateGrid(g.rateHits, ''));
    box.querySelectorAll('.psub-go').forEach((b) => (b.onclick = () => {
      const g = groups.find((x) => x.p.id === b.dataset.p);
      reveal([...(g.hunters ? [huntersRef()] : []), ...g.rows.map((s) => s.id), ...g.rateHits.map(([key]) => refOf(rateKey(key))), ...g.keyHits.map((x) => refOf(x.k))], g.p.id);
    }));
    const more = el('openKeys');
    if (more) more.onclick = () => openKeys(found.text);
  }

  function draw() {
    const box = el('basic');
    if (!state) return;
    const key = query ? '?' : `${page}:${eventSection}:${eventFilter}`;
    const top = box.scrollTop;
    if (query) drawSearch(box); else drawPage(box);
    box.scrollTop = key === drawnFor ? top : 0;
    drawnFor = key;
    bind(box);
    drawNav();
    if (!query && target.length) showTarget(box);
  }

  function showTarget(box) {
    const refs = target;
    target = [];
    const rows = [...box.querySelectorAll('[data-id], [data-ref]')].filter((row) => refs.includes(row.dataset.id || row.dataset.ref));
    if (!rows.length) return;
    rows.forEach((row) => row.classList.add('found'));
    box.scrollTop += rows[0].getBoundingClientRect().top - box.getBoundingClientRect().top - 60;
  }

  // ---------- Действия ----------
  async function toggle(b) {
    const id = selected;
    const s = swOf(b.dataset.sw);
    const on = b.getAttribute('aria-checked') !== 'true';
    b.setAttribute('aria-checked', on);
    const res = await api.set_mod_switch(id, s.id, on);
    if (!res.ok) { b.setAttribute('aria-checked', !on); return toast(res.error, true); }
    // Каждый вариант — целой строкой: куски вплотную («{0}: {1}{2}.») английский переводчик окна не разберёт.
    if (s.file === 'PhantomHunters.ini' && !s.restart) {
      const running = gameOn(id);
      if (running) toast(on ? `${s.title}: вкл — в течение 10 секунд.` : `${s.title}: выкл — в течение 10 секунд.`);
      else toast(on ? `${s.title}: вкл — при запуске сервера.` : `${s.title}: выкл — при запуске сервера.`);
      if (selected === id) await loadSchema();
      return;
    }
    const tail = !res.restart ? '' : s.part === 'login' ? 'login' : 'game';
    toast(on ? (tail === 'login' ? `${s.title}: вкл — после перезапуска логина.` : tail ? `${s.title}: вкл — после перезапуска гейма.` : `${s.title}: вкл.`)
      : (tail === 'login' ? `${s.title}: выкл — после перезапуска логина.` : tail ? `${s.title}: выкл — после перезапуска гейма.` : `${s.title}: выкл.`));
    await loadSchema();
  }

  async function setAll(on) {
    const id = selected;
    const list = rowsOf(pages.find((p) => p.id === page)).filter((s) => s.value !== on && (!on || s.bulk !== false));
    if (!list.length) return;
    const res = await api.set_mod_switches(id, Object.fromEntries(list.map((s) => [s.id, on])));
    if (!res.ok) return toast(res.error, true);
    const n = res.changed.length;
    const timing = settingsTiming(id, list.filter(s => res.changed.includes(s.id)));
    for (const sid of res.changed) if (place(sid)?.fold) opened.add(place(sid).fold); // что переключилось в свёртках, видно
    toast(on ? `Включено: ${n}. ${timing}` : `Выключено: ${n}. ${timing}`);
    if (selected === id) await loadSchema();
  }

  async function applyMode(modeId) {
    const id = selected;
    const m = state.modes.find((x) => x.id === modeId);
    const timing = settingsTiming(id, modeFiles(m));
    if (Object.keys(edits).length) return toast('Сначала сохрани или отмени правки ниже.', true);
    if (!(await askModal({ title: `Режим «${esc(m.title)}»`, ok: 'Включить', body: `<p>${esc(m.note)}.</p><p class="note">${m.keepsRates ? 'Выключатели перепишутся разом' : 'Рейты и выключатели перепишутся разом'}, прежние конфиги — в бэкап (data\\backups\\config). Вернуть свои — «Все ключи» или другой режим.</p><p>${esc(timing)}</p>` }))) return;
    const res = await api.apply_server_mode(id, m.id);
    if (!res.ok) return toast(res.error, true);
    const t = res.title, k = res.changed, miss = res.skipped.join(', ');  // варианты — целыми строками (английский переводчик окна)
    toast(miss ? `Режим «${t}»: правок ${k}, в сборке нет: ${miss}. ${timing}` : `Режим «${t}»: правок ${k}. ${timing}`);
    await loadSchema();
  }

  async function setHunters(value) {
    const res = await api.set_hunters_max(selected, value);
    if (!res.ok) { toast(res.error, true); return res; }
    toast(res.cut ? `Пешек в мире: ${res.count} из ${res.top} — больше в таблице нет. Сервер применит сам, за 10 секунд.`
      : `Пешек в мире: ${res.count} из ${res.top}. Сервер применит сам, за 10 секунд.`);
    await loadSchema();
    return res;
  }

  function bindPopulation() {
    const choice = el('popChoice');
    if (!choice) return;
    choice.onchange = async () => {
      const res = await api.set_population(selected, choice.value);
      if (!res.ok) { toast(res.error, true); choice.value = state.population.choice; return; }
      toast(res.restart ? 'Набор выбран. Имена сменятся после перезапуска гейма.' : 'Набор выбран. Имена сменятся с запуска гейма.');
      await loadSchema();
    };
  }

  function bindHunters() {
    bindPopulation();
    const num = el('huntersMax');
    if (!num) return;
    const hm = state.huntersMax;
    const range = el('huntersRange');
    const commit = async (value) => {
      window.L2Load?.preview(null);
      const res = await setHunters(value);
      if (!res.ok) num.value = range.value = hm.count;
    };
    range.oninput = () => {
      num.value = range.value;
      window.L2Load?.preview({ hunters: +range.value });
    };
    range.onchange = () => commit(range.value);
    num.onchange = () => commit(num.value);
    el('huntersNote').onclick = () => {
      const open = !opened.has('hunters-note');
      if (open) opened.add('hunters-note'); else opened.delete('hunters-note');
      num.closest('.phunters').classList.toggle('open', open);
    };
    const fit = el('huntersFit');
    if (fit) fit.onclick = () => commit(hm.machine.recommended);
  }

  function bind(box) {
    const builder = box.querySelector('[data-open-builder]');
    if (builder) builder.onclick = () => openPage('world-builder');
    const live = box.querySelector('[data-open-live]');
    if (live) live.onclick = () => openPage('live-presets');
    box.querySelectorAll('[data-event-section]').forEach((b) => (b.onclick = () => { eventSection = b.dataset.eventSection; openPage('events'); }));
    box.querySelectorAll('[data-event-filter]').forEach((b) => (b.onclick = () => { eventFilter = b.dataset.eventFilter; draw(); }));
    box.querySelectorAll('[data-event-open]').forEach((b) => (b.onclick = () => openPage(b.dataset.eventOpen)));
    box.querySelectorAll('[data-event-back]').forEach((b) => (b.onclick = () => { eventSection = 'catalog'; openPage('events'); }));
    box.querySelectorAll('[data-sw]').forEach((b) => (b.onclick = () => toggle(b)));
    box.querySelectorAll('[data-goto]').forEach((b) => (b.onclick = () => reveal([b.dataset.goto])));
    // Тень на полосках: что изменится от щелчка.
    const shade = (node, switches) => {
      node.onmouseenter = () => window.L2Load?.preview({ switches: switches() });
      node.onmouseleave = () => window.L2Load?.preview(null);
    };
    box.querySelectorAll('.prow[data-id]').forEach((row) => shade(row, () => {
      const b = row.querySelector('[data-sw]');
      return { [b.dataset.sw]: b.getAttribute('aria-checked') !== 'true' };
    }));
    box.querySelectorAll('[data-mode]').forEach((b) => shade(b, () => state.modes.find((m) => m.id === b.dataset.mode)?.switches || {}));
    box.querySelectorAll('.prow[data-id] .prow-m').forEach((b) => (b.onclick = () => {
      const row = b.closest('.prow');
      const open = row.classList.toggle('open');
      b.setAttribute('aria-expanded', open);
      if (open) opened.add(row.dataset.id); else opened.delete(row.dataset.id);
    }));
    box.querySelectorAll('.prow[data-slot]').forEach((row) => fillKey(row, slots[+row.dataset.slot]));
    box.querySelectorAll('[data-text]').forEach((t) => {
      const k = slots[+t.dataset.text].text;
      t.value = valOf(k);
      t.oninput = () => setVal(k, t.value);
    });
    box.querySelectorAll('[data-all]').forEach((b) => (b.onclick = () => setAll(b.dataset.all === '1')));
    box.querySelectorAll('[data-mode]').forEach((b) => (b.onclick = () => applyMode(b.dataset.mode)));
    box.querySelectorAll('[data-fold]').forEach((b) => (b.onclick = () => {
      const id = b.dataset.fold;
      const open = !opened.has(id);
      if (open) opened.add(id); else opened.delete(id);
      b.classList.toggle('open', open);
      b.setAttribute('aria-expanded', open);
      el(`fold-${id}`).classList.toggle('open', open);
      if (id === 'cal' && open) renderCalendar(el('fold-cal'), selected);
    }));
    bindHunters();
  }

  // Прежние панели — вкладки .tab: у «Всех ключей» и шопа свой поиск, общий над ними лишний.
  document.querySelectorAll('.tab').forEach((t) => t.addEventListener('click', () => {
    activeTab = t.dataset.tab;
    if (activeTab !== 'basic') clearQuery();
    el('viewSettings').classList.toggle('own-search', activeTab === 'all' || activeTab === 'gmshop');
    el('viewSettings').classList.toggle('no-load', activeTab !== 'basic');
    if (activeTab !== 'basic') drawNav();
  }));
  el('setSearch').oninput = (e) => {
    query = e.target.value.trim();
    if (activeTab === 'basic') draw();
    else document.querySelector('.tab[data-tab="basic"]').click();
  };

  window.setHuntersMax = setHunters;
  // Карточки «Обзора» ведут на страницу: вкладка может быть ещё не открыта, тогда страницу возьмёт build.
  window.openSettingsPage = (id) => { page = id; store('setPage', id); clearQuery(); showCtab('set'); document.querySelector('.tab[data-tab="basic"]').click(); };

  // Имя прежнее: его зовут loadSchema, вкладка basic и «Отменить правки» в app.js.
  let settingsRequest = 0;
  window.renderBasic = async function renderBasic() {
    // При повторном открытии вкладки старый ответ не должен заменить уже открытое сравнение.
    const request = ++settingsRequest;
    const id = selected;
    const [r, diff] = await Promise.all([api.server_modes(id).catch(() => null), api.my_changes(id).catch(() => null), window.L2Load?.refresh()]); // цены в строках — из прогноза
    if (id !== selected || request !== settingsRequest) return;
    if (!r) { el('basic').innerHTML = '<div class="note">Не удалось прочитать настройки сервера.</div>'; window.settingsDrawn?.(id); return; }
    // После отдельной настройки производительности сохраняем сравнение и ручные исключения.
    const prev = state?.livePresets;
    const same = page === 'live-presets' && prev?.profile === id && r.livePresets?.profile === id
      && JSON.stringify(prev.current) === JSON.stringify(r.livePresets.current);
    state = r;
    changes = diff;
    if (!same) {
      preview = null;
      keep.clear();
    }
    build(r);
    draw();
    window.settingsDrawn?.(id);
  };
})();
