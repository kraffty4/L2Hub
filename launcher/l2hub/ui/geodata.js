// L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
// SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0
// Вложенная страница «Обзора». Задания продолжаются при переходе между вкладками и хрониками.
const geoPage = (() => {
  let owner, recovery, generation = 0, rows = [], choice, folder = '', pending = false, running = false, stamp;
  const pane = () => $('cpane-geo');
  const current = () => ctab === 'geo' && owner === selected;
  const jobHere = () => last.job?.action === 'geodata' && last.job.chronicle === owner ? last.job : null;
  const starting = () => ['login', 'game'].some(part => last.components?.[part]?.state === 'starting');
  const key = () => [last.running, starting(), last.job?.id, last.job?.done, last.job?.cancelled].join('|');
  const text = (s) => '<span translate="no">' + esc(s) + '</span>';
  const active = () => rows.find(s => s.active);
  const base = () => rows.find(s => s.default);
  const upload = { name: '', kind: 'folder' };
  const rank = s => s.default ? 0 : s.kind === 'recipe' ? 1 : s.declared ? 2 : 3;
  const title = s => {
    if (!s) return 'Нет активного набора';
    if (s === upload) return 'Своя папка';
    if (!s.declared && s.kind === 'custom') return '<span>Своя папка</span> · ' + text(s.title || s.name);
    if (!s.declared) return text(s.name);
    if (s.kind === 'recipe') return 'С исправлениями';
    if (s.default) return 'Штатный';
    return s.kind === 'copy' ? 'Из High Five' : 'Из карт клиента';
  };
  function done(job) {
    switch (job.geo?.op) {
      case 'check': return job.geo.report?.ok ? 'Папка проверена. Можно добавить набор.' : 'Проверь замечания к папке.';
      case 'add': return 'Набор добавлен. Активная геодата не изменилась.';
      case 'remove': return 'Копия набора перемещена в Корзину.';
      case 'switch': return 'Набор выбран. Сервер прочитает его при следующем запуске.';
      default: return 'Геодата подготовлена. Активный набор отмечен в списке.';
    }
  }
  function status(s) {
    if (!s.name) return 'Проверить и добавить';
    if (s.outdated) return 'Рецепт устарел';
    if (s.skipped.length) return 'Есть пропущенные исправления';
    if (!s.regions) return s.kind === 'download' ? 'Не скачан' : 'Не собран';
    return regionCount(s);
  }
  function regionCount(s) {
    return s.expected ? `Регионов ${s.regions} из ${s.expected}` : `Регионов ${s.regions}`;
  }
  const btn = (action, label, off = false, primary = true) =>
    `<button type="button" class="sbtn${primary ? ' primary' : ''}" data-geo="${action}"${off ? ' disabled' : ''}>${label}</button>`;
  const warning = s => `<div class="note geo-warn" role="alert">${s}</div>`;
  function header() {
    const state = starting() ? 'starting' : running ? 'on' : 'off';
    const label = starting() ? 'Сервер запускается' : running ? 'Сервер запущен' : 'Сервер остановлен';
    return `<div class="geo-head"><div class="ppage-h"><button class="linkbtn" data-geo="back">← Обзор</button><h2>Геодата</h2></div>
      <div><span class="dot ${state}"></span><span>${label}</span>
        ${btn('refresh', 'Обновить список', pending || busy(), false)}</div></div>`;
  }
  function report(r) {
    const line = (label, values) => values?.length ? `<p><b>${label}</b> ${text(values.join(', '))}</p>` : '';
    return `<div class="note geo-report"><b class="${r.ok ? 'geo-good' : 'geo-warn'}">${r.ok ? 'Проверка пройдена' : 'Папка требует исправлений'}</b>
      <p><span>${`Прочитано файлов ${r.valid} из ${r.regions}`}</span> · ${sizeText(r.size)}</p>
      ${r.expected ? `<p>${`Нужно регионов для хроники — ${r.expected}`}</p>` : ''}
      ${line('Не хватает', r.missing)}${line('Лишние регионы', r.extra)}
      ${r.errors.map(e => `<p class="geo-warn">${esc(e)}</p>`).join('')}
      ${r.ok ? '<p>Все регионы на месте. Качество маршрутов нужно проверить в игре.</p>' : ''}</div>`;
  }
  function own(job, locked) {
    const checked = job?.done && !job.error && !job.cancelled && job.geo?.op === 'check' && job.geo.folder === folder;
    const r = checked && job.geo.report;
    return `<p>Выбери папку с файлами .l2j. Сначала сверим состав и проверим каждый регион. При добавлении сохраним отдельную копию.</p>
      <div class="geo-path"><input id="geoFolder" aria-label="Папка геодаты" placeholder="Путь к папке" value="${esc(folder)}">
      ${btn('pick', 'Обзор…', busy(), false)}</div>
      <div id="geoReport">${r ? report(r) : ''}</div>
      <div class="geo-actions">${btn('check', 'Проверить папку', !folder || busy(), !r?.ok)}
      ${btn('add', 'Добавить набор', locked || !r?.ok)}</div>`;
  }
  function details(s, locked) {
    let body = '', actions = '';
    const ready = s.regions && !s.outdated && (s.kind === 'recipe'
      ? s.regions === s.expected : !s.expected || s.regions >= s.expected || s.wasActive);
    if (s.declared && s.kind === 'recipe') {
      const source = rows.find(row => row.name === s.base);
      const needsBase = !source?.regions || source.regions !== source.expected;
      body += '<p>Собирается отдельный набор на основе штатной геодаты. До переключения сервер продолжит использовать прежний.</p>';
      if (s.replacements.includes('17_10') && owner === 'ct26_highfive') {
        body += '<div class="note"><b>17_10 · Стадионы Олимпиады</b><p>На проверенной карте клиента все 24 стартовые точки рядом с полом. На штатной карте таких точек 12.</p></div>';
      } else body += '<div class="note"><b>Регионы для исправления</b> ' + text([...s.replacements, ...s.edits].join(', ')) + '</div>';
      if (s.outdated) body += warning(s.active ? 'Рецепт изменился. Верни штатный набор и собери исправленный заново.' : 'Рецепт изменился. Собери набор заново.');
      if (s.skipped.length) body += warning('<b>Сохранены штатные регионы</b>' + s.skipped.map(k =>
        `<p>${text(k)} · <span>${esc(s.reasons[k] || 'Замена пропущена')}</span></p>`).join(''));
      if (needsBase) body += warning('Сначала подготовь полный штатный набор.');
      if (!s.active) actions += btn('get', s.regions ? 'Собрать заново' : 'Собрать с исправлениями', locked || needsBase, !ready || !!s.skipped.length);
    } else if (s.declared) {
      body += `<p>${esc(s.title)}</p>`;
      if (s.kind === 'client') {
        if (!s.expected) body += warning('Нет карт клиента. Укажи папку клиента в настройках сервера.');
        else body += '<p>Построение всех карт может занять несколько часов. После остановки готовые регионы сохранятся.</p>';
      }
      if (!s.regions || s.regions < s.expected) {
        const get = s.kind === 'download' ? (s.regions ? 'Докачать' : 'Скачать') : s.kind === 'copy' ? 'Скопировать' : (s.regions ? 'Достроить' : 'Построить');
        if (s.download) body += `<p><span>Размер архива</span> · ${sizeText(s.download)}</p>`;
        actions += btn('get', get, locked || (s.kind === 'client' && !s.expected));
      }
    } else {
      body += s.kind === 'custom' ? '<p>Копия из своей папки. Перед переключением ещё раз сверим содержимое.</p>' : '<p>Местный набор. Для проверки и добавления выбери «Своя папка».</p>';
    }
    if (!s.declared && s.kind === 'custom' && s.origin) body += `<p><span>Исходная папка</span> · ${text(s.origin)}</p>`;
    if (s.regions) body += `<div class="note geo-meta"><b>${regionCount(s)}</b><span>${sizeText(s.size)}</span><span>${text(s.created)}</span><small>${text(s.dir)}</small></div>`;
    if (s.active) body += '<strong class="geo-good">Этот набор активен</strong>';
    else if (ready && (s.declared || s.kind === 'custom' || s.wasActive)) actions += btn('switch', s.default ? 'Вернуть штатный' : 'Сделать активным', locked);
    if (active() && !active().default && !s.default && base()?.regions) actions += btn('restore', 'Вернуть штатный', locked, !actions);
    if (!s.active && !s.declared && s.kind === 'custom' && /^custom_[0-9a-f]{16}$/.test(s.name)) {
      actions += `<button class="sbtn danger" data-geo="remove"${locked ? ' disabled' : ''}>Удалить набор</button>`;
    }
    return body + `<div class="geo-actions">${actions}</div>`;
  }
  async function recover(id, name) {
    if (!await askModal({title: 'Вернуть набор?', body: `<p>Сервер снова будет использовать прежний набор.</p><p>${text(name)}</p>`,
      ok: 'Вернуть набор'})) return;
    if (selected !== id) return;
    const r = await api.geodata_switch(id, name, null);
    if (!r.ok) toast(r.error, true);
    await poll();
  }
  function paint() {
    const job = jobHere();
    const doing = job && !job.done;
    const list = [...rows, upload];
    const s = list.find(row => row.name === choice) || active() || list[0];
    choice = s.name;
    const fault = rows[0]?.warning;
    const locked = busy() || starting() || running || !!fault;
    const nav = list.map((item, i) => `<button data-geo="choose" data-index="${i}" aria-pressed="${s === item}" ${doing ? 'disabled' : ''}>
        ${item.active ? '<small class="geo-good">● Активен</small>' : ''}<b>${title(item)}</b>
        <small class="${item.outdated || item.skipped?.length ? 'geo-warn' : ''}">${status(item)}</small></button>`).join('');
    const progress = doing ? `<div role="status" id="geoStep"></div><progress id="geoProgress" max="1"></progress>
      ${job.geo?.op === 'switch' ? '' : btn('stop', job.cancelled ? 'Останавливаю…' : 'Остановить', job.cancelled, false)}` : '';
    pane().innerHTML = `${header()}
      ${fault ? warning(esc(fault)) : ''}
      ${running ? warning('Для сборки, добавления и смены набора сначала останови сервер этой хроники.') : ''}
      ${job?.done && (job.error || job.warning) ? warning(esc(job.error || job.warning)) : ''}
      <div class="geo-grid"><nav aria-label="Наборы геодаты">${nav}</nav>
        <section><div class="geo-current"><span>Активный набор</span> · <b>${title(active())}</b></div>
          <h3 class="side-title">${title(s)}</h3>${progress || (s === upload ? own(job, locked) : details(s, locked))}
        </section></div>`;
    if (recovery && !doing) {
      pane().innerHTML = header() + `<div class="note" role="alert" style="color:var(--bad)">
        <b>Смена геодаты прервалась. Верни прежний набор до запуска сервера.</b>
        <p>${title(rows.find(row => row.name === recovery))}</p>
        ${running ? '<p>Сначала останови сервер этой хроники.</p>' : ''}
        ${job?.error && job.geo?.name === recovery ? `<p>${esc(job.error)}</p>` : ''}
        ${fault ? '<p>' + esc(fault) + '</p>' : ''}
        ${btn('recover', 'Вернуть набор', locked)}</div>`;
    }
    const input = $('geoFolder');
    if (input) input.oninput = () => {
      folder = input.value.trim();
      $('geoReport').replaceChildren();
      pane().querySelector('[data-geo=add]').disabled = true;
      pane().querySelector('[data-geo=check]').disabled = !folder || busy();
    };
    pane().onclick = async event => {
      const button = event.target.closest('button[data-geo]');
      if (!button || button.disabled || !current()) return;
      const id = owner, version = generation;
      const action = button.dataset.geo;
      if (action === 'back') return showCtab('over');
      if (action === 'refresh') return open();
      if (action === 'choose') { choice = list[Number(button.dataset.index)].name; return paint(); }
      button.disabled = true;
      try {
        if (action === 'pick') {
          const r = await api.pick_folder();
          if (id !== selected || version !== generation) return;
          if (r.ok) { folder = r.path; paint(); }
          else if (!r.cancelled) toast(r.error, true);
          return;
        }
        let r;
        if (action === 'recover') return await recover(id, recovery);
        if (action === 'remove') {
          const body = `<p><b>${title(s)}</b> · ${sizeText(s.size)}</p>
            <p>В Корзину попадёт только копия на диске сервера. Исходная папка останется без изменений.</p>`;
          if (!await askModal({title: 'Удалить набор?', body, ok: 'Удалить набор'})) return;
          if (!current() || version !== generation) return;
          r = await api.geodata_remove(id, s.name, s.title, s.size);
        } else if (action === 'switch' || action === 'restore') {
          const target = action === 'restore' ? base() : s;
          const prev = active();
          const body = `<p><b><span>${title(prev)}</span> → <span>${title(target)}</span></b></p>
            <p>При следующем запуске сервер возьмёт высоты и препятствия из выбранного набора. Точки охоты и NPC останутся на своих местах.</p>
            ${prev ? '<p>Прежний набор сохранится. Для возврата останови сервер, выбери прежний набор и сделай его активным.</p>' : ''}
            ${target.skipped.length ? warning('Часть исправлений пропущена. Сохранены штатные регионы.') : ''}`;
          if (!await askModal({title: 'Сменить геодату?', body, ok: 'Подтвердить смену'})) return;
          if (!current() || version !== generation) return;
          r = await api.geodata_switch(id, target.name, prev?.name ?? null);
        } else if (action === 'get') r = await api.geodata_get(id, s.name);
        else if (action === 'check') r = await api.geodata_check(id, folder);
        else if (action === 'add') r = await api.geodata_add(id, job.id);
        else if (action === 'stop') r = await api.cancel_job(job.id);
        if (!r.ok) toast(r.error, true);
        await poll();
      } catch (error) { toast(error.message, true); }
      finally { button.disabled = false; }
    };
    updateProgress();
  }

  function updateProgress() {
    const job = jobHere();
    if (!job || job.done || !$('geoStep')) return;
    const step = $('geoStep');
    if (step.dataset.raw !== job.step) {
      step.dataset.raw = job.step;
      step.innerHTML = job.step.split(' · ').map(part => `<span>${esc(part)}</span>`).join(' · ');
    }
    $('geoProgress').value = job.progress;
  }

  async function open(follow = false) {
    const id = selected, version = ++generation;
    const changed = owner !== id;
    if (changed) { folder = ''; choice = null; rows = []; }
    owner = id;
    pending = true;
    stamp = key();
    if (changed) pane().innerHTML = '<div class="note">Загружаю наборы…</div>';
    try {
      const result = await api.geodata_sets(id);
      if (!current() || version !== generation) return;
      if (result.available === false) return showCtab('over');
      if (!result.ok) throw new Error(result.error);
      recovery = result.restore;
      rows = result.sets.sort((a, b) => rank(a) - rank(b));
      running = result.running || last.running === id;
      const job = jobHere();
      if (job?.geo && (follow || !job.done || (changed && job.geo.op === 'check'))) {
        const g = job.geo;
        if (g.folder) folder = g.folder;
        choice = g.name ?? '';
      }
      if (choice === null) choice = rows.find(row => row.kind === 'recipe')?.name ?? active()?.name;
      pending = false;
      paint();
    } catch (error) {
      if (!current() || version !== generation) return;
      pane().innerHTML = warning(esc(error.message)) + btn('back', 'Вернуться в обзор');
      pane().onclick = () => showCtab('over');
    } finally { if (version === generation) pending = false; }
  }
  function tick() {
    if (!current() || pending) return;
    if (key() === stamp) return updateProgress();
    // Во время двух переименований не сканируем перемещаемые папки.
    const job = jobHere();
    if (job && !job.done && rows.length) {
      stamp = key();
      if (job.geo?.folder) folder = job.geo.folder;
      choice = job.geo?.name ?? '';
      paint();
    } else open(true);
  }
  return { open, tick, done, recover, starting };
})();
