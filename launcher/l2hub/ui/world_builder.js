// L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
// SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0
// Конструктор не пользуется общей очередью edits. У него свой черновик на профиль.
// Запись возможна только после отдельного сравнения и подтверждения в ядре.
window.L2WorldBuilder = (() => {
  const sessions = new Map();
  // У рейта границы общие, у поля со своими (темп мира) — из ответа ядра: оно же проверит их перед записью.
  const limits = f => ({ min: f.min ?? 0.1, max: f.max ?? 1000, step: f.step ?? 0.01 });
  const validRate = (v, f) => {
    const { min, max, step } = limits(f);
    return Number.isFinite(v) && v >= min && v <= max && Math.abs(v / step - Math.round(v / step)) < 1e-5;
  };
  // mixed — рейты с разными значениями в группе, которые игрок сам включил в применение: {поле: новое значение}.
  const fresh = data => ({ values: { ...data.current }, mixed: {}, pins: new Set(), scenario: '', tab: 'mods' });
  const equal = (a, b) => Object.keys(a).length === Object.keys(b).length && Object.keys(a).every(k => a[k] === b[k]);

  // Черновик переживает обновление программы: новые настройки берутся из мира, исчезнувшие отбрасываются (partial), а
  // чужой профиль и негодное значение — отказ.
  function restore(data, raw) {
    const saved = JSON.parse(raw);
    if (saved?.profile !== data.profile || !saved.values || !Array.isArray(saved.pins)) return null;
    const values = { ...data.current }, mixed = {};
    const good = (k, v, now) => typeof now === 'boolean' ? typeof v === 'boolean' : v === now || validRate(v, data.fields[k]);
    const all = { ...saved.values, ...saved.mixed };
    for (const [k, v] of Object.entries(all)) {
      const to = k in values ? values : data.mixed.includes(k) ? mixed : null;
      if (!to) continue;
      if (!good(k, v, data.current[k])) return null;
      to[k] = v;
    }
    const known = Object.keys(all).filter(k => k in values || k in mixed);
    if (!known.length) return null;
    return { draft: { values, mixed, pins: new Set(saved.pins.filter(k => known.includes(k))), scenario: '', tab: 'diff' },
      partial: known.length < Object.keys(all).length || Object.keys(values).some(k => !(k in all)) };
  }

  function fill(draft, values, mixed) {
    for (const [k, value] of Object.entries(values)) {
      if (!draft.pins.has(k) && Object.hasOwn(draft.values, k)) draft.values[k] = value;
    }
    if (mixed) for (const k of Object.keys(draft.mixed)) if (!draft.pins.has(k)) draft.mixed[k] = mixed[k];
  }

  // Мир перечитан с другими значениями: черновик новый, но закреплённое без правок остаётся закреплённым.
  function renew(data, prev) {
    const draft = fresh(data);
    if (prev) draft.pins = new Set([...prev.draft.pins].filter(k => k in data.current && prev.base[k] === prev.draft.values[k]));
    return draft;
  }

  function warnings(data, live, v) {
    const lines = [];
    if (data.dynamicExp) lines.push('На карточках указан базовый опыт сценария. В этом мире опыт и SP останутся по уровням.');
    if (data.customPrices) lines.push('У GM-шопа свои цены. Сценарии их не меняют.');
    if (v.classmaster && !data.current.classmaster) lines.push('Мастер профессий сохранит цены из ClassMaster.xml. Обычный переключатель устанавливает цены охотников.');
    if (v.pathstates) lines.push('Повторный поиск пути может замедлить работу сервера.');
    // Сервер умножает число предметов на рейт и отбрасывает дробь (NpcTemplate): одна вещь при ×0,8 — ничего, при ×1,5 — одна.
    const loot = ['drop', 'spoil'].map(k => v[k]).filter(x => typeof x === 'number' && !Number.isInteger(x));
    if (loot.some(x => x < 1)) lines.push('Количество дропа или спойла ниже ×1 убирает всё, что падает по одной штуке. Уменьшай шанс, а не количество.');
    if (loot.some(x => x > 1)) lines.push('Дробное количество добычи округляется вниз: одна вещь при ×1,5 остаётся одной. Для такой прибавки есть шанс.');
    if (v.tempo > 100) lines.push('Темп выше 100 % ускоряет опыт пешек в бою, а их адену нет. Снаряжение будет отставать от уровня.');
    if (v.gmshop && v.adena > v.drop * 2) lines.push('Адена растёт быстрее добычи. Проверь цены GM-шопа.');
    const needs = { hunterpvp: ['pvpevents'], townwarehouse: ['townerrands'], raidadmission: ['raids'], enchantstores: ['hunterenchant'],
      enchantstock: ['hunterenchant', 'enchantstores'], enchantresale: ['hunterenchant', 'enchantstores', 'enchantstock'],
      regularbuyers: ['hunterenchant', 'enchantstores'], leathercommand: ['craftorders'], marketdeals: ['marketchat'] };
    const missing = new Set();
    for (const k of Object.keys(v).filter(k => v[k] === true)) {
      for (const parent of needs[k] || []) if (!v[parent]) missing.add(Object.keys(data.fields[parent].parts)[0]);
      // Две зависимости редактируются здесь же. Остальные проверены ядром по файлам.
      for (const key of live?.requirements[k] || []) if (!['HunterEnchant', 'HunterRaids'].includes(key)) missing.add(key);
    }
    return lines.map(s => '<div>' + esc(s) + '</div>').join('')
      + (missing.size ? `<div><b>Требуется</b> · <code>${esc([...missing].join(', '))}</code></div>` : '');
  }

  const show = (value, unit) => value == null ? '—' : typeof value === 'boolean' ? (value ? 'Вкл' : 'Выкл')
    : typeof value === 'object' ? Object.values(value).map(v => show(v, unit)).join(' / ') : unit ? `${value} ${unit}` : '×' + value;
  const skipText = { missing: 'Ключ отсутствует или значение не распознано', mixed: 'В группе разные значения', dynamic: 'По уровням' };

  // Рейты, которые сценарий обошёл бы молча. Опыт по уровням отдельно объясняет warnings().
  const passedRates = (data, draft) => draft.scenario ? Object.keys(data.fields).filter(k => data.fields[k].group === 'rates'
    && data.fields[k].skip && !(k in draft.mixed) && !(data.dynamicExp && (k === 'xp' || k === 'sp'))) : [];

  function untouched(data, draft, buttons) {
    const scenario = data.scenarios.find(s => s.id === draft.scenario);
    const rates = passedRates(data, draft);
    const parts = k => Object.entries(data.fields[k].parts).map(([key, v]) => `<code>${esc(key)}</code> ${show(v, data.fields[k].unit)}`).join(', ');
    const lines = rates.map(k => `<div><b>${esc(data.fields[k].title)}</b> · ${parts(k)} · ${data.fields[k].skip === 'mixed'
      ? '<span>значения в группе разные, их задавали отдельно</span>' : '<span>ключа нет или значение не распознано</span>'}</div>`);
    const can = rates.filter(k => data.mixed.includes(k));
    const added = Object.keys(draft.mixed);
    const offer = can.map(k => `<span>${esc(data.fields[k].title)}</span> ${show(scenario.mixed[k], data.fields[k].unit)}`).join(', ');
    return (lines.length ? `<div class="note w-note-warn wb-untouched"><b>Сценарий не изменит эти рейты</b>${lines.join('')}
        ${buttons && can.length ? `<div class="live-actions"><button class="sbtn mini" data-wb="include">Включить в применение</button><span><span>Все значения группы станут одинаковыми:</span> ${offer}</span></div>` : ''}</div>` : '')
      + (buttons && added.length ? `<div class="note wb-untouched"><b>Включено в применение</b>${added.map(k => `<div><span>${esc(data.fields[k].title)}</span> · ${parts(k)} → <b>${show(draft.mixed[k], data.fields[k].unit)}</b></div>`).join('')}
        <div class="live-actions"><button class="sbtn mini" data-wb="exclude">Не трогать эти рейты</button></div></div>` : '');
  }

  const filesHtml = files => `<h4 class="psub"><span>Файлы</span> · ${files.length}</h4>
    <div class="wb-files">${files.map(path => `<div><code>${esc(path)}</code></div>`).join('')}</div>
    <p class="w-small">База, персонажи и цены останутся без изменений.</p>`;

  // Откат последнего применения — общий для конструктора и страницы «Пресеты». Без ответа — передумали или страница сменилась.
  async function restoreLast(data, valid) {
    const { when, source, steps } = data.rollback;
    const plan = await api.preview_world_changes(data.profile, data.revision, 'restore', {});
    if (!plan.ok) return plan;
    if (!valid()) return null;
    const yes = await askModal({
      title: 'Откат настроек мира',
      body: `<p><b>${esc(nameOf(data.profile))}</b></p>
        ${source === 'temper' ? '<p>Вернуть файлы целиком к состоянию до смены нрава мира?</p>' : source === 'live' ? '<p>Вернуть файлы целиком к состоянию до последнего применения пресета?</p>'
          : '<p>Вернуть файлы целиком к состоянию до последнего применения конструктора?</p>'}<code>${esc(when)}</code>
        ${steps > 1 ? `<p class="phint">${`После этого можно откатить ещё: ${steps - 1}`}</p>` : ''}${filesHtml(plan.files)}`,
      ok: 'Восстановить настройки'
    });
    return yes && valid() ? api.confirm_world_changes(data.profile, plan.token) : null;
  }

  // Строка о последнем применении: когда, откуда и сколько подряд ещё можно вернуть.
  const lastText = ({ when, source, steps }) => `<span>${source === 'temper' ? 'Последнее применение — нрав мира' : source === 'live' ? 'Последнее применение — пресет поведения' : 'Последнее применение — конструктор мира'}</span>
    · <span>${esc(when)}</span>${steps > 1 ? ` · <span>${`можно откатить подряд: ${steps}`}</span>` : ''}`;

  function draw(box, state, pending) {
    const data = state.worldBuilder;
    const { current, fields, scenarios, profile } = data;
    // Повторный ответ при открытии той же страницы не должен срывать подтверждение.
    const busy = box.querySelector('.world-builder[inert]');
    if (busy && busy.dataset.profile === profile && busy.dataset.revision === data.revision) return;
    const key = 'worldDraft.v1.' + profile;
    const keys = Object.keys(current);
    const prev = sessions.get(profile);
    const same = prev && equal(prev.base, current) && Object.keys(prev.draft.mixed).every(k => data.mixed.includes(k));
    let draft = same ? prev.draft : renew(data, prev);
    let message = prev && draft !== prev.draft && !prev.quiet ? 'Настройки изменились. Сравнение начато заново.' : '';
    const notes = Object.fromEntries(state.switches.map(s => [s.id, s.note]));
    const tabs = { diff: 'Изменения', rates: 'Рейты', mods: 'Моды и правила', live: 'Поведение пешек', pins: 'Закреплено', skip: 'Пропущено' };
    const root = document.createElement('div');
    root.className = 'world-builder';
    root.dataset.profile = profile;
    root.dataset.revision = data.revision;
    box.replaceChildren(root);

    async function run(action) {
      if (root.inert || profile !== selected || Object.keys(edits).length) return;
      const undo = action === 'restore';
      const forget = action === 'forget';
      const name = nameOf(profile);
      const valid = () => root.isConnected && selected === profile && !Object.keys(edits).length;
      root.inert = true;
      try {
        if (undo) {
          const res = await restoreLast(data, valid);
          if (!res) return;
          if (res.ok) sessions.set(profile, { base: current, draft, quiet: true });
          toast(res.ok ? 'Прежние настройки мира восстановлены.' : res.error, !res.ok);
          if (profile === selected && !Object.keys(edits).length) await loadSchema();
          return;
        }
        const plan = await api.preview_world_changes(profile, data.revision, action, action === 'apply' ? { ...draft.values, ...draft.mixed } : {});
        if (!valid()) return;
        if (!plan.ok) {
          message = plan.error;
          render();
          toast(plan.error, true);
          return;
        }
        const rows = plan.changes.map(c => `<div class="wb-delta"><span>${esc(fields[c.id].title)}</span>
          <span><span>${show(c.before, fields[c.id].unit)}</span> → <b>${show(c.after, fields[c.id].unit)}</b></span></div>`).join('');
        const others = skipped().filter(k => !passedRates(data, draft).includes(k));
        const detail = `<p>Перед записью лаунчер сохранит копии всех изменяемых файлов. Настройки вступят в силу при следующем запуске.</p>
             <div class="phint">${warnings(data, state.livePresets, { ...draft.values, ...draft.mixed })}</div>
             ${untouched(data, draft)}
             ${others.length ? `<div class="phint"><b>Пропущено</b> · ${others.map(k => `<span>${esc(fields[k].title)}</span>`).join(' · ')}</div>` : ''}
             <h4 class="psub"><span>Изменения</span> · ${plan.changes.length}</h4>${rows}`;
        const labels = { original: 'Исходный', applied: 'Применён', changed: 'Изменён отдельно', missing: 'Недоступен' };
        const yes = await askModal(forget ? {
          title: 'Забыть незавершённое применение?',
          body: `<p><b>${esc(name)}</b></p>
            <p>В мире могут остаться настройки из разных наборов. Все файлы останутся как сейчас. Автоматический откат этого набора станет недоступен.</p>
            <div class="wb-files">${Object.entries(data.rollback.states).map(([path, status]) =>
              `<div><code>${esc(path)}</code> · <span>${labels[status]}</span></div>`).join('')}</div>
            <div class="wb-files"><b>Папка копии</b><br><code>${esc(data.backupPath)}</code></div>`,
          ok: 'Оставить текущие файлы'
        } : {
          title: 'Применение настроек мира',
          body: `<p><b>${esc(name)}</b></p>${detail}${filesHtml(plan.files)}`,
          ok: 'Создать копию и применить'
        });
        if (!yes || !valid()) return;
        const res = await api.confirm_world_changes(profile, plan.token);
        if (!res.ok) toast(res.error, true);
        else if (forget) {
          sessions.delete(profile);
          toast('Текущие настройки и папка копии сохранены.');
        } else {
          // Черновик стал настройками мира: закрепления и выбранный сценарий остаются.
          Object.assign(draft.values, draft.mixed);
          draft.mixed = {};
          sessions.set(profile, { base: { ...draft.values }, draft, quiet: true });
          toast(`Настройки мира сохранены. Копия в ${res.backup}`);
        }
        if (profile === selected && !Object.keys(edits).length) await loadSchema();
      } catch (err) {
        toast(String(err), true);
      } finally {
        root.inert = false;
      }
    }

    function skipped() {
      return Object.keys(fields).filter(k => fields[k].skip && !(k in draft.mixed));
    }

    function render() {
      sessions.set(profile, { base: current, draft });
      const { pins, tab, mixed } = draft;
      const values = { ...draft.values, ...mixed };
      const changed = [...Object.keys(mixed), ...keys.filter(k => current[k] !== values[k])];
      const lists = { diff: changed, pins: [...pins], skip: skipped() };
      for (const group of ['rates', 'mods', 'live']) lists[group] = Object.keys(values).filter(k => fields[k].group === group);
      const scenario = scenarios.find(s => s.id === draft.scenario);
      const row = k => {
        const f = fields[k], v = values[k], diff = changed.includes(k);
        const details = Object.entries(f.parts).map(([part, value]) => `${esc(part)} = <span>${show(value, f.unit)}</span>`).join(' · ');
        const label = `<details class="prow-m"><summary class="prow-t">${esc(f.title)}</summary>
          ${notes[k] ? `<div class="phint">${esc(notes[k])}</div>` : ''}
          <div class="phint">${esc(f.file)}</div><span class="wb-keys">${details}</span></details>`;
        if (f.skip && !(k in mixed)) return `<div class="prow">${label}<span class="live-result">${skipText[f.skip]}</span></div>`;
        const editor = f.group === 'rates'
          ? `<input class="field knum" type="number" min="${limits(f).min}" max="${limits(f).max}" step="${limits(f).step}" aria-label="${esc(f.title)}" data-wb-rate="${k}" value="${v}">`
          : `<button class="switch" role="switch" aria-label="${esc(f.title)}" aria-checked="${v}" data-wb="toggle" data-key="${k}"></button>`;
        return `<div class="prow wb-row">${label}
          <span class="live-result${diff ? ' changed' : ''}"><span>${show(k in mixed ? f.parts : current[k], f.unit)}</span>${diff ? ` → <b>${show(v, f.unit)}</b>` : ''}</span>
          <div class="wb-actions">${editor}
            <button class="sbtn mini" aria-pressed="${pins.has(k)}" data-wb="pin" data-key="${k}">${pins.has(k) ? 'Открепить' : 'Закрепить'}</button>
            ${diff ? `<button class="w-link" data-wb="undo" data-key="${k}">Вернуть</button>` : ''}
          </div></div>`;
      };
      const live = state.livePresets;
      const recovery = data.rollback?.pending;
      const blocked = data.blocked || (pending ? 'Сохрани или отмени правки на других страницах.'
        : gameOn(profile) ? 'Сначала останови игровой сервер. Черновик можно сохранить отдельно.' : '');
      const forgetButton = `<button class="sbtn" data-wb="forget" ${blocked ? 'disabled' : ''}>Забыть незавершённое применение</button>`;
      const caution = warnings(data, live, values);
      const presets = (live?.choices || []).map(c => {
        const matches = !live.missing.length && lists.live.every(k => c.values[k] === values[k]);
        return `<button class="sbtn mini${matches ? ' on' : ''}" data-wb="live" data-key="${c.id}"
          aria-pressed="${matches}" title="${esc(c.note)}">${esc(c.title)}</button>`;
      }).join('');
      const cards = scenarios.map(s => `<button class="mcard${scenario === s ? ' on' : ''}" data-wb="pick" data-key="${s.id}" aria-pressed="${scenario === s}" title="${esc(s.note)}">
        <b>${esc(s.title)}</b><span>×${s.xp}</span></button>`).join('');
      const filters = Object.keys(tabs).filter(k => k !== 'skip' || lists.skip.length).map(k =>
        `<button class="sbtn mini${tab === k ? ' on' : ''}" data-wb="tab" data-key="${k}" aria-pressed="${tab === k}"><span>${tabs[k]}</span> · ${lists[k].length}</button>`).join('');
      root.innerHTML = `<div class="ppage-h"><h2>Конструктор мира</h2><span class="c">Предпросмотр</span></div>
        <p class="pabout">Сравни сценарий с сохранёнными настройками сервера. Черновик не меняет мир.</p>
        <div class="mcards">${cards}</div>
        <p class="pabout">${scenario ? esc(scenario.note) : 'Выбери сценарий или собери свой мир вручную.'}</p>
        <div class="live-actions">
          <button class="sbtn mini" data-wb="save" title="Для каждого профиля хранится один черновик в этом окне. Сохранение заменяет предыдущий.">Сохранить черновик</button>
          <button class="sbtn mini" data-wb="load" ${load(key) ? '' : 'disabled'}>Открыть черновик</button>
          <button class="w-link" data-wb="reset">Сбросить правки</button>
        </div>
        ${message ? `<p class="phint" role="status">${esc(message)}</p>` : ''}
        ${caution ? `<div class="phint live-warning">${caution}</div>` : ''}
        ${untouched(data, draft, true)}
        <div class="live-actions">
          <button class="sbtn primary" data-wb="apply" ${blocked || recovery || !changed.length ? 'disabled' : ''}>Проверить и применить</button>
          ${recovery && data.rollbackError ? forgetButton : ''}
          ${data.rollback && !data.rollbackError ? `<button class="sbtn" data-wb="restore" ${blocked ? 'disabled' : ''}>${recovery ? 'Завершить восстановление' : 'Откатить настройки'}</button>` : ''}
          <button class="w-link" data-wb="refresh" ${pending ? 'disabled' : ''}>Обновить сравнение</button>
        </div>
        ${data.rollback && !recovery ? `<p class="phint">${lastText(data.rollback)}</p>` : ''}
        ${blocked ? `<p class="phint bad-text">${esc(blocked)}</p>` : ''}
        ${recovery ? '<p class="phint bad-text">Запись прервалась. Перед запуском мира восстанови настройки или подтверди, что оставляешь текущие файлы.</p>' : ''}
        ${data.rollbackError ? `<p class="phint bad-text"><b>Откат недоступен</b> · <span>${esc(data.rollbackError)}</span></p>` : ''}
        ${data.backupPath ? `<div class="phint"><b>Папка копии</b> · <code>${esc(data.backupPath)}</code>
          ${recovery || data.rollbackError ? `<br><b>Журнал</b> · <code>${esc(data.journalPath)}</code>` : ''}</div>` : ''}
        ${data.backupRoot && data.backupRoot !== data.backupPath ? `<div class="phint"><b>Все копии конструктора</b> · <code>${esc(data.backupRoot)}</code></div>` : ''}
        ${recovery && !data.rollbackError ? `<details class="phint"><summary>Оставить текущие настройки без восстановления</summary>
          <p>Файлы останутся как сейчас. Восстановить этот набор автоматически уже не получится.</p>${forgetButton}</details>` : ''}
        <div class="live-actions wb-tabs">${filters}</div>
        ${tab === 'live' && presets ? `<div class="live-actions wb-tabs"><span class="live-result">Набор поведения</span>${presets}</div>` : ''}
        <details class="phint" data-wb-help ${root.querySelector('[data-wb-help]')?.open ? 'open' : ''}><summary>Как работает черновик</summary>
          <p>Слева текущее значение, справа предложение. Ручная правка и «Вернуть» закрепляют поле при смене сценария.</p>
          <p>Для каждого профиля хранится один черновик в этом окне. Сохранение заменяет предыдущий.</p>
          <p>Дроп и спойл меняют количество добычи, шанс — как часто она падает. При совпадении рейтов награды за задания меняются вместе с основными рейтами.</p>
        </details>
        <div class="pgroup">${lists[tab].map(row).join('') || '<p class="phint">Здесь пока нет настроек.</p>'}</div>`;
    }

    // Нажатие соседней кнопки завершает ввод числа раньше события click.
    // Оставляем саму кнопку на месте, пока обрабатывается это нажатие.
    let pressed = false;
    root.onpointerdown = e => { pressed = !!e.target.closest('[data-wb]'); };
    root.onpointercancel = () => { pressed = false; };
    root.onchange = e => {
      const input = e.target, k = input.dataset.wbRate;
      if (!k) return;
      const v = input.valueAsNumber;
      const values = k in draft.mixed ? draft.mixed : draft.values;
      if (!validRate(v, fields[k])) {
        input.value = values[k];
        toast('min' in fields[k] ? `Введи целое число от ${fields[k].min} до ${fields[k].max}.` : 'Введи число от 0,1 до 1000 с точностью до сотых.', true);
        return;
      }
      if (v === values[k]) return;
      values[k] = v;
      draft.pins.add(k);
      message = '';
      if (!pressed) render();
    };
    root.onclick = e => {
      pressed = false;
      const b = e.target.closest('[data-wb]');
      if (!b) return;
      const { wb, key: k } = b.dataset;
      if (wb === 'apply' || wb === 'restore' || wb === 'forget') return run(wb);
      if (wb === 'refresh') return loadSchema();
      const { pins, values } = draft;
      message = '';
      if (wb === 'tab') draft.tab = k;
      if (wb === 'pick') {
        const scenario = scenarios.find(s => s.id === k);
        fill(draft, scenario.values, scenario.mixed);
        draft.scenario = k;
        draft.tab = 'diff';
      }
      if (wb === 'live') {
        const preset = state.livePresets.choices.find(s => s.id === k);
        fill(draft, preset.values);
        message = 'Набор изменён только в черновике. Закреплённые поля сохранены.';
      }
      if (wb === 'include') {
        const scenario = scenarios.find(s => s.id === draft.scenario);
        for (const f of data.mixed) draft.mixed[f] ??= scenario.mixed[f];
        draft.tab = 'diff';
      }
      if (wb === 'exclude' || (wb === 'undo' && k in draft.mixed)) {
        for (const f of wb === 'undo' ? [k] : Object.keys(draft.mixed)) {
          delete draft.mixed[f];
          pins.delete(f);
        }
      } else if (wb === 'toggle' || wb === 'undo') {
        values[k] = wb === 'toggle' ? !values[k] : current[k];
        pins.add(k);
      }
      if (wb === 'reset') draft = fresh(data);
      if (wb === 'pin') pins.has(k) ? pins.delete(k) : pins.add(k);
      if (wb === 'save') {
        const raw = JSON.stringify({ profile, values, mixed: draft.mixed, pins: [...pins] });
        store(key, raw);
        message = load(key) === raw ? 'Черновик сохранён. Настройки сервера не изменились.' : 'Не удалось сохранить черновик в этом окне.';
      }
      if (wb === 'load') {
        let saved;
        try { saved = restore(data, load(key)); } catch { /* Повреждённый черновик не заменяет текущий. */ }
        if (saved) draft = saved.draft;
        message = !saved ? 'Черновик повреждён или от другого профиля.'
          : saved.partial ? 'Черновик открыт. Состав настроек с тех пор изменился: новых в черновике нет, они остались как в мире.' : 'Черновик открыт для сравнения.';
      }
      render();
      const replacement = root.querySelector(k ? `[data-wb="${wb}"][data-key="${k}"]` : `[data-wb="${wb}"]`);
      replacement?.focus({ preventScroll: true });
    };
    render();
  }

  return { draw, restoreLast, lastText };
})();
