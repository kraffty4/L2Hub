// Конструктор не пользуется общей очередью edits. У него свой черновик на профиль.
// Запись возможна только после отдельного сравнения и подтверждения в ядре.
window.L2WorldBuilder = (() => {
  const sessions = new Map();
  const validRate = v => Number.isFinite(v) && v >= 0.1 && v <= 1000 && Math.abs(v * 100 - Math.round(v * 100)) < 1e-7;
  const fresh = data => ({ values: { ...data.current }, pins: new Set(), scenario: '', tab: 'mods' });
  const equal = (a, b) => Object.keys(a).length === Object.keys(b).length && Object.keys(a).every(k => a[k] === b[k]);

  function restore(data, raw) {
    const saved = JSON.parse(raw);
    const keys = Object.keys(data.current);
    if (saved?.profile !== data.profile || !saved.values || Object.keys(saved.values).length !== keys.length
        || !keys.every(k => typeof data.current[k] === 'number'
          ? saved.values[k] === data.current[k] || validRate(saved.values[k]) : typeof saved.values[k] === 'boolean')
        || !Array.isArray(saved.pins) || !saved.pins.every(k => keys.includes(k))) return null;
    return { values: saved.values, pins: new Set(saved.pins), scenario: '', tab: 'diff' };
  }

  function fill(draft, values) {
    for (const [k, value] of Object.entries(values)) {
      if (!draft.pins.has(k) && Object.hasOwn(draft.values, k)) draft.values[k] = value;
    }
  }

  function warnings(data, live, v) {
    const lines = [];
    if (data.dynamicExp) lines.push('На карточках указан базовый опыт сценария. В этом мире опыт и SP останутся по уровням.');
    if (data.customPrices) lines.push('У GM-шопа свои цены. Сценарии их не меняют.');
    if (v.classmaster && !data.current.classmaster) lines.push('Мастер профессий сохранит цены из ClassMaster.xml. Обычный переключатель устанавливает цены охотников.');
    if (v.pathstates) lines.push('Повторный поиск пути может замедлить работу сервера.');
    if (v.gmshop && v.adena > v.drop * 2) lines.push('Адена растёт быстрее добычи. Проверь цены GM-шопа.');
    const needs = { hunterpvp: ['pvpevents'], raidadmission: ['raids'], enchantstores: ['hunterenchant'],
      enchantstock: ['hunterenchant', 'enchantstores'], enchantresale: ['hunterenchant', 'enchantstores', 'enchantstock'],
      regularbuyers: ['hunterenchant', 'enchantstores'] };
    const missing = new Set();
    for (const k of Object.keys(v).filter(k => v[k] === true)) {
      for (const parent of needs[k] || []) if (!v[parent]) missing.add(Object.keys(data.fields[parent].parts)[0]);
      // Две зависимости редактируются здесь же. Остальные проверены ядром по файлам.
      for (const key of live?.requirements[k] || []) if (!['HunterEnchant', 'HunterRaids'].includes(key)) missing.add(key);
    }
    return lines.map(s => '<div>' + esc(s) + '</div>').join('')
      + (missing.size ? `<div><b>Требуется</b> · <code>${esc([...missing].join(', '))}</code></div>` : '');
  }

  const show = value => value == null ? '—' : typeof value === 'boolean' ? (value ? 'Вкл' : 'Выкл') : '×' + value;
  const skipText = { missing: 'Ключ отсутствует или значение не распознано', mixed: 'В группе разные значения', dynamic: 'По уровням' };

  function draw(box, state, pending) {
    const data = state.worldBuilder;
    const { current, fields, scenarios, profile } = data;
    // Повторный ответ при открытии той же страницы не должен срывать подтверждение.
    const busy = box.querySelector('.world-builder[inert]');
    if (busy && busy.dataset.profile === profile && busy.dataset.revision === data.revision) return;
    const key = 'worldDraft.v1.' + profile;
    const keys = Object.keys(current);
    const skipped = Object.keys(fields).filter(k => fields[k].skip);
    const prev = sessions.get(profile);
    let draft = prev && equal(prev.base, current) ? prev.draft : fresh(data);
    let message = prev && draft !== prev.draft ? 'Настройки изменились. Сравнение начато заново.' : '';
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
      const name = byId(profile)?.name || profile;
      const valid = () => root.isConnected && selected === profile && !Object.keys(edits).length;
      root.inert = true;
      try {
        const plan = await api.preview_world_changes(profile, data.revision, action, action === 'apply' ? draft.values : {});
        if (!valid()) return;
        if (!plan.ok) {
          message = plan.error;
          render();
          toast(plan.error, true);
          return;
        }
        const rows = plan.changes.map(c => `<div class="wb-delta"><span>${esc(fields[c.id].title)}</span>
          <span><span>${show(c.before)}</span> → <b>${show(c.after)}</b></span></div>`).join('');
        const files = plan.files.map(path => `<div><code>${esc(path)}</code></div>`).join('');
        const detail = undo
          ? `<p>Вернуть файлы целиком к состоянию до последнего применения конструктора?</p><code>${esc(data.rollback.when)}</code>`
          : `<p>Перед записью лаунчер сохранит копии всех изменяемых файлов. Настройки вступят в силу при следующем запуске.</p>
             <div class="phint">${warnings(data, state.livePresets, draft.values)}</div>
             ${skipped.length ? `<div class="phint"><b>Пропущено</b> · ${skipped.map(k => `<span>${esc(fields[k].title)}</span>`).join(' · ')}</div>` : ''}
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
          title: undo ? 'Откат настроек мира' : 'Применение настроек мира',
          body: `<p><b>${esc(name)}</b></p>${detail}<h4 class="psub"><span>Файлы</span> · ${plan.files.length}</h4>
            <div class="wb-files">${files}</div><p class="w-small">База, персонажи и цены останутся без изменений.</p>`,
          ok: undo ? 'Восстановить настройки' : 'Создать копию и применить'
        });
        if (!yes || !valid()) return;
        const res = await api.confirm_world_changes(profile, plan.token);
        if (res.ok) sessions.delete(profile);
        if (!res.ok) toast(res.error, true);
        else if (forget) toast('Текущие настройки и папка копии сохранены.');
        else toast(undo ? 'Исходные настройки мира восстановлены.' : `Настройки мира сохранены. Копия в ${res.backup}`);
        if (profile === selected && !Object.keys(edits).length) await loadSchema();
      } catch (err) {
        toast(String(err), true);
      } finally {
        root.inert = false;
      }
    }

    function render() {
      sessions.set(profile, { base: current, draft });
      const { values, pins, tab } = draft;
      const changed = keys.filter(k => current[k] !== values[k]);
      const lists = { diff: changed, pins: [...pins], skip: skipped };
      for (const group of ['rates', 'mods', 'live']) lists[group] = keys.filter(k => fields[k].group === group);
      const scenario = scenarios.find(s => s.id === draft.scenario);
      const row = k => {
        const f = fields[k], v = values[k], diff = changed.includes(k);
        const details = Object.entries(f.parts).map(([part, value]) => esc(part) + ' = ' + show(value)).join(' · ');
        const label = `<details class="prow-m"><summary class="prow-t">${esc(f.title)}</summary>
          ${notes[k] ? `<div class="phint">${esc(notes[k])}</div>` : ''}
          <div class="phint">${esc(f.file)}</div><span class="wb-keys">${details}</span></details>`;
        if (f.skip) return `<div class="prow">${label}<span class="live-result">${skipText[f.skip]}</span></div>`;
        const editor = f.group === 'rates'
          ? `<input class="field knum" type="number" min="0.1" max="1000" step="0.01" aria-label="${esc(f.title)}" data-wb-rate="${k}" value="${v}">`
          : `<button class="switch" role="switch" aria-label="${esc(f.title)}" aria-checked="${v}" data-wb="toggle" data-key="${k}"></button>`;
        return `<div class="prow wb-row">${label}
          <span class="live-result${diff ? ' changed' : ''}"><span>${show(current[k])}</span>${diff ? ` → <b>${show(v)}</b>` : ''}</span>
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
      const filters = Object.keys(tabs).filter(k => k !== 'skip' || skipped.length).map(k =>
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
        <div class="live-actions">
          <button class="sbtn primary" data-wb="apply" ${blocked || recovery || !changed.length ? 'disabled' : ''}>Проверить и применить</button>
          ${recovery && data.rollbackError ? forgetButton : ''}
          ${data.rollback && !data.rollbackError ? `<button class="sbtn" data-wb="restore" ${blocked ? 'disabled' : ''}>${recovery ? 'Завершить восстановление' : 'Откатить настройки'}</button>` : ''}
          <button class="w-link" data-wb="refresh" ${pending ? 'disabled' : ''}>Обновить сравнение</button>
        </div>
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
          <p>Дроп и спойл меняют количество добычи. При совпадении рейтов награды за задания меняются вместе с основными рейтами.</p>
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
      if (!validRate(v)) {
        input.value = draft.values[k];
        toast('Введи число от 0,1 до 1000 с точностью до сотых.', true);
        return;
      }
      if (v === draft.values[k]) return;
      draft.values[k] = v;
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
        fill(draft, scenarios.find(s => s.id === k).values);
        draft.scenario = k;
        draft.tab = 'diff';
      }
      if (wb === 'live') {
        const preset = state.livePresets.choices.find(s => s.id === k);
        fill(draft, preset.values);
        message = 'Набор изменён только в черновике. Закреплённые поля сохранены.';
      }
      if (wb === 'reset') draft = fresh(data);
      if (wb === 'pin') pins.has(k) ? pins.delete(k) : pins.add(k);
      if (wb === 'toggle' || wb === 'undo') {
        values[k] = wb === 'toggle' ? !values[k] : current[k];
        pins.add(k);
      }
      if (wb === 'save') {
        const raw = JSON.stringify({ profile, values, pins: [...pins] });
        store(key, raw);
        message = load(key) === raw ? 'Черновик сохранён. Настройки сервера не изменились.' : 'Не удалось сохранить черновик в этом окне.';
      }
      if (wb === 'load') {
        let saved;
        try { saved = restore(data, load(key)); } catch { /* Повреждённый черновик не заменяет текущий. */ }
        if (saved) draft = saved;
        message = saved ? 'Черновик открыт для сравнения.' : 'Черновик повреждён или состав настроек изменился.';
      }
      render();
      const replacement = root.querySelector(k ? `[data-wb="${wb}"][data-key="${k}"]` : `[data-wb="${wb}"]`);
      replacement?.focus({ preventScroll: true });
    };
    render();
  }

  return { draw };
})();
