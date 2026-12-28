// L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
// SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0
// PvP-ивенты High Five: TvT, Deathmatch, CtF. Для прогноза достаточно полей формы и последнего снимка охотников.
// Правила у трёх скриптов одни, ключи отличаются приставкой. wait — сколько минут стоят на арене до боя.
const PVP_EVENTS = {
  TvT: {title: 'Командный бой', wait: 1, note: 'Пустые поля с подсказкой наследуют общие значения PvP. За минуту до боя команды выходят на арену.', group: 'Состав команд'},
  Deathmatch: {title: 'Все против всех', wait: 1 / 3, note: 'Пустые поля с подсказкой наследуют общие значения PvP. За 20 секунд до боя участники выходят на арену. Побеждает лучший по убийствам.', group: 'Состав участников'},
  CtF: {title: 'Захват флага', wait: 1, note: 'Пустые поля с подсказкой наследуют общие значения PvP. За минуту до боя команды выходят на арену. Очко команде даёт флаг, донесённый до своей базы.', group: 'Состав команд'},
};

function tvtEstimate(rules, party, snapshot, now = Date.now()) {
  const {people, lowest, highest, manual} = party;
  const {min, max, gap, floor, ceiling, reserve, cap, required, hunters} = rules;
  const low = Math.max(floor, gap ? highest - gap : floor);
  const high = Math.min(ceiling, gap ? lowest + gap : ceiling);
  const fresh = snapshot && now >= snapshot.at && now - snapshot.at < 60000;
  const available = fresh ? snapshot.levels.filter(level => low <= level && level <= high).length : manual;
  const need = Math.max(0, min - people);
  const slots = Math.max(0, max - Math.max(people, reserve));
  const fill = hunters ? Math.min(available, slots, cap) : 0;
  const reason = people > max ? 'Слишком много игроков для этой арены.'
    : people < required ? 'Для старта нужно больше записавшихся игроков.'
    : lowest < floor || highest > ceiling || lowest > highest || (gap && highest - lowest > gap) ? 'Уровни игроков не подходят.'
    : !need ? 'Для старта хватает самих игроков.'
    : !hunters ? 'Добор пешек выключен или шанс записи равен нулю.'
    : slots < need ? 'Резерв оставляет слишком мало мест пешкам.'
    : cap < need ? 'Мешает предел добора пешек.'
    : available < need ? 'Мало подходящих пешек.'
    : 'Состав возможен. Запись пешек случайна, старт не гарантирован.';
  return {low, high, available, need, fill, reason, fresh};
}

// Какие PvP-ивенты ещё могут идти в момент старта: сервер тогда этот старт пропускает.
// others — [{name, pattern, minutes}], minutes — от записи до возврата с арены.
function pvpOverlap(start, others) {
  if (!start) return [];
  return others.filter(({pattern, minutes}) => {
    const earlier = pattern && tvtNext(pattern, new Date(+start - minutes * 60000 - 1));
    return earlier && earlier <= start;
  }).map(other => other.name);
}

// Мирные ивенты без набора участников: что помешает ближайшему старту.
function townForecast(pattern, enabled, next, minutes) {
  if (!enabled) return 'Ивент выключен.';
  if (!pattern) return 'Нет расписания: запустит только команда GM.';
  if (!next) return 'Действует расписание cron.';
  const again = tvtNext(pattern, next);
  return again && again - next < minutes * 60000 ? 'Следующий старт наступит раньше конца этого и будет пропущен.' : '';
}

// Подмножество cron из редактора событий. Время сервера локальное, воскресенье имеет номер 0.
function tvtNext(pattern, now = new Date()) {
  function field(expr, min, max, names = []) {
    const result = new Set();
    const num = s => /^\d+$/.test(s) ? Number(s) : names.indexOf(s) + min;
    for (const part of expr.toLowerCase().split(',')) {
      const match = /^(\*|\d+|[a-z]{3})(?:-(\d+|[a-z]{3}))?(?:\/(\d{1,2}))?$/.exec(part);
      if (!match) return null;
      const [, a, b, stride] = match, step = Number(stride || 1);
      const start = a === '*' ? min : num(a), end = b ? num(b) : a === '*' ? max : start;
      if (!step || step > max - min + 1 || (a === '*' && b) || start < min || end < min || start > max || end > max) return null;
      for (let i = start; i <= (end < start ? max : end); i += step) result.add(i);
      if (end < start) for (let i = min; i <= end; i += step) result.add(i);
    }
    return [...result].sort((a, b) => a - b);
  }
  let next = null;
  for (const expression of pattern.split('|')) {
    const f = expression.trim().split(/\s+/);
    if (f.length !== 5) return null;
    const minutes = field(f[0], 0, 59), hours = field(f[1], 0, 23), dates = field(f[2], 1, 31);
    const months = field(f[3], 1, 12, 'jan feb mar apr may jun jul aug sep oct nov dec'.split(' '));
    const days = field(f[4], 0, 6, 'sun mon tue wed thu fri sat'.split(' '));
    if (!minutes || !hours || !dates || !months || !days) return null;
    const d = new Date(now);
    d.setHours(12, 0, 0, 0);
    search: for (let i = 0; i < 366 * 8; i++, d.setDate(d.getDate() + 1)) {
      if (!months.includes(d.getMonth() + 1) || !dates.includes(d.getDate()) || !days.includes(d.getDay())) continue;
      for (const h of hours) for (const m of minutes) {
        const time = new Date(d);
        time.setHours(h, m, 0, 0);
        if (time <= now || time.getHours() !== h) continue;
        if (!next || time < next) next = time;
        break search;
      }
    }
  }
  return next;
}

// Редактор одного времени заполняем только для расписаний, которые он может воспроизвести.
function tvtPlan(pattern) {
  const simple = pattern.match(/^(\d{1,2})\s+(\d{1,2})\s+\*\s+\*\s+([0-6](?:,[0-6])*|\*)$/);
  if (simple && +simple[1] < 60 && +simple[2] < 24) {
    return {time: simple[2].padStart(2, '0') + ':' + simple[1].padStart(2, '0'), days: simple[3], note: ''};
  }
  const hourly = /^0\s+\*\/3\s+\*\s+\*\s+\*$/.test(pattern);
  return {time: '', days: '', note: hourly ? 'Каждые 3 часа, начиная с полуночи.' : pattern ? 'Действует расписание cron.' : ''};
}

function tvtCard(r, event = 'TvT') {
  const {title, note, group} = PVP_EVENTS[event];
  const labels = {
    RegistrationMinutes: 'Запись, мин', FightMinutes: 'Бой, мин',
    MinLevel: 'Уровень от', MaxLevel: 'Уровень до', LevelGap: 'Разброс уровней (0 — любой)',
    MinParticipants: 'Минимум участников', MaxParticipants: 'Всего мест',
    MinLive: 'Нужно игроков для старта', ReservedSlots: 'Резерв для игроков', HunterMax: 'Предел добора пешек',
    WinnerAdena: 'Адена победителю', RewardMobs: 'Награда за 20 мин, в мобах',
    RewardWinnerFactor: 'Множитель победы', RewardMedals: 'Медали за 20 мин', RewardScrolls: 'Свитки заточки',
  };
  const fields = (...keys) => keys.map(name => {
    const k = event + name, scrolls = name === 'RewardScrolls';
    const [low, high, parent] = r.tvt.fields[k];
    // Сервер принимает «true» в любом регистре и число со знаком «+»: показываем их в виде, который понимает поле.
    const stored = r.pvp[k].value;
    const value = esc(scrolls ? (/^true$/i.test(stored) ? 'True' : /^false$/i.test(stored) ? 'False' : '')
      : /^\+?\d+$/.test(stored) ? String(Number(stored)) : stored);
    const attrs = `class="field cal-in" data-cal="${k}" data-was="${value}"`;
    const input = scrolls
      ? `<select ${attrs}><option value="">По общим правилам</option><option value="True" ${value === 'True' ? 'selected' : ''}>Да</option><option value="False" ${value === 'False' ? 'selected' : ''}>Нет</option></select>`
      : `<input ${attrs} type="number" value="${value}" min="${low}" max="${high}" ${parent ? '' : 'required'}>`;
    return `<label><span>${labels[name]}</span>${input}</label>`;
  }).join('');
  return `<details class="tvt" data-event="${event}">
    <summary><strong>${title}</strong> · ${event}<div class="tvt-stats" data-out="summary"></div></summary>
    <div class="tvt-status phint" data-out="status"></div>
    <div class="tvt-stats" data-out="overlap"></div>
    <p class="phint">${note}</p>
    <div class="tvt-group">Дни и время записи</div>
    <p class="phint" data-out="pattern"></p>
    <div class="tvt-days">${['Пн','Вт','Ср','Чт','Пт','Сб','Вс'].map((day,i) => `<label><input type="checkbox" value="${(i+1)%7}"><span>${day}</span></label>`).join('')}
      <input class="field" aria-label="Время записи" type="time">
      <button class="sbtn mini" type="button" data-plan disabled>Задать время</button></div>
    <div class="tvt-grid"><label><span>Расписание cron</span><input class="field cal-in" data-cal="${event}" data-was="${esc(r.pvp[event].value)}" value="${esc(r.pvp[event].value)}" placeholder="не проводить"></label>
      ${fields('RegistrationMinutes','FightMinutes')}</div>
    <div class="tvt-group">${group}</div>
    <div class="tvt-grid">${fields('MinParticipants','MaxParticipants','MinLive','ReservedSlots','HunterMax','LevelGap','MinLevel','MaxLevel')}</div>
    <p class="phint">Резерв ограничивает пешек. Для старта считаются только игроки, которые записались в бой. Условие присутствия в мире проверяется отдельно.</p>
    <div class="tvt-group">Награды</div>
    <div class="tvt-grid">${fields('WinnerAdena','RewardMobs','RewardWinnerFactor','RewardMedals','RewardScrolls')}</div>
    <p class="phint">Адена победителю выдаётся отдельно. От уровня и рейтов зависят адена, опыт и SP за участие. Пешки получают только адену. В мире x10 коины заменяют медали.</p>
    <div class="tvt-stats" data-out="rewards"></div><p class="phint" data-out="scrolls"></p>
    <section class="tvt-preview"><div class="tvt-group">Прогноз состава</div>
      <div class="tvt-grid">
        <label><span>Кто играет</span><select class="field" data-sim="mode"><option value="solo">Я один</option><option value="party">С друзьями</option></select></label>
        <label><span>Игроков, включая меня</span><input class="field" data-sim="people" type="number" min="2" max="200" value="2"></label>
        <label><span data-out="level"></span><input class="field" data-sim="lowest" type="number" min="1" max="85" value="80"></label>
        <label><span>Высший уровень</span><input class="field" data-sim="highest" type="number" min="1" max="85" value="80"></label>
        <label><span>Подходящих пешек</span><input class="field" data-sim="manual" type="number" min="0" max="9999" value="0"></label>
      </div>
      <p class="phint" data-out="source"></p><div aria-live="polite" data-out="result"></div>
    </section>
    <p class="phint">Прогноз ничего не меняет. Сохранение создаст резервную копию. Настройки вступят в силу после перезапуска сервера.</p>
  </details>`;
}

// Раскрыта ли карточка и что введено в прогнозе: страница перерисовывается после сохранения.
const tvtView = {};

// Карточки всех ивентов; возвращает функцию, которая пересчитывает их после правки любого поля.
function bindTvt(card, r, id) {
  const updates = [...card.querySelectorAll('.tvt')].map(root => bindPvpEvent(card, root, r, id));
  return updates.length ? () => updates.forEach(update => update()) : null;
}

function bindPvpEvent(card, root, r, id) {
  const event = root.dataset.event;
  const view = (tvtView[id] ||= {})[event] ||= {open: false, sim: {}};
  // Значение из файла, которое поле показать не может, правкой не считаем: исходным остаётся то, что на экране.
  for (const i of root.querySelectorAll('[data-cal]')) if (i.value.trim() !== i.dataset.was) i.dataset.was = i.value.trim();
  const cal = key => card.querySelector(`[data-cal="${key}"]`);
  const sim = key => root.querySelector(`[data-sim="${key}"]`);
  const raw = key => cal(key)?.value.trim() ?? r.pvp[key]?.value ?? r.tvt.hunters[key];
  const value = key => {
    if (raw(key)) return raw(key);
    const [low, high, parent] = r.tvt.fields[key];
    const inherited = raw(parent);
    if (key.endsWith('RewardScrolls')) return yes(parent) ? 'True' : 'False';
    if (key.endsWith('MinLevel')) return Math.max(1, +inherited);
    return Math.max(low, Math.min(high, +inherited));
  };
  const number = (key, of = event) => Number(value(of + key));
  const yes = key => String(raw(key)).toLowerCase() === 'true';
  const show = (key, text) => { root.querySelector(`[data-out="${key}"]`).textContent = text; };
  const days = [...root.querySelectorAll('[type=checkbox]')], clock = root.querySelector('[type=time]');
  const plan = root.querySelector('[data-plan]');
  const time = d => new Intl.DateTimeFormat(window.L2I18N?.lang === 'en' ? 'en-GB' : 'ru-RU', {
    day: '2-digit', month: '2-digit', hour: '2-digit', minute: '2-digit', hourCycle: 'h23',
  }).format(d);
  const rows = (key, pairs) => {
    const node = root.querySelector(`[data-out="${key}"]`);
    node.replaceChildren(...pairs.map(([title, result]) => {
      const line = document.createElement('div');
      const label = document.createElement('span'), text = document.createElement('b');
      label.textContent = title;
      text.textContent = result;
      line.append(label, text);
      return line;
    }));
  };
  const check = () => { plan.disabled = !days.some(d => d.checked) || !clock.value; };
  for (const i of [...days, clock]) i.oninput = check;
  plan.onclick = () => {
    if (plan.disabled) return;
    const [h, m] = clock.value.split(':').map(Number);
    const selected = days.filter(day => day.checked).map(day => day.value);
    cal(event).value = `${m} ${h} * * ${selected.length === 7 ? '*' : selected.join(',')}`;
    cal(event).dispatchEvent(new Event('input'));
  };
  let lastPattern;
  function preview() {
    if (root.querySelector('[data-cal]:invalid')) {
      show('result', 'Проверьте выделенные поля.');
      return;
    }
    const solo = sim('mode').value === 'solo';
    const party = {people: solo ? 1 : +sim('people').value, lowest: +sim('lowest').value,
      highest: +(solo ? sim('lowest') : sim('highest')).value, manual: +sim('manual').value};
    const rules = {min: number('MinParticipants'), max: number('MaxParticipants'), cap: number('HunterMax'),
      floor: number('MinLevel'), ceiling: number('MaxLevel'), gap: number('LevelGap'), required: number('MinLive'),
      reserve: number('ReservedSlots'), hunters: yes('HunterPvpEvents') && +raw('HunterPvpEventChance') > 0};
    const forecast = tvtEstimate(rules, party, r.tvt.snapshot);
    sim('people').parentElement.hidden = sim('highest').parentElement.hidden = solo;
    sim('manual').parentElement.hidden = !!forecast.fresh;
    show('level', solo ? 'Мой уровень' : 'Низший уровень');
    show('source', forecast.fresh ? 'По снимку свободных пешек за последнюю минуту. Участники рейдов, Олимпиады и других событий исключены.'
      : 'Свежего снимка нет. Введите число свободных пешек подходящего уровня без участников рейдов, Олимпиады и других событий.');
    if ([...root.querySelectorAll('input[data-sim]')].some(i => !i.parentElement.hidden && (!i.value || !i.validity.valid))) {
      show('result', 'Проверьте число игроков, уровни и количество пешек.');
      return;
    }
    rows('result', [['Уровни пешек', forecast.low <= Math.min(85, forecast.high) ? `${forecast.low}–${Math.min(85, forecast.high)}` : '—'],
      ['Подходят', forecast.available], ['Нужно добрать', forecast.need], ['Можно добрать', forecast.fill]]);
    const message = document.createElement('p');
    message.textContent = forecast.reason;
    root.querySelector('[data-out=result]').append(message);
  }
  root.querySelectorAll('[data-sim]').forEach(i => {
    if (i.dataset.sim in view.sim) i.value = view.sim[i.dataset.sim];
    i.oninput = () => { view.sim[i.dataset.sim] = i.value; preview(); };
  });
  // Обновляем только оценку. Введённые значения остаются в календаре до сохранения.
  let timer, generation = 0;
  async function refresh(run) {
    if (!root.isConnected || !root.open || run !== generation) return;
    const fresh = await api.event_calendar(id).catch(() => null);
    if (!root.isConnected || !root.open || run !== generation) return;
    r.tvt.snapshot = fresh?.tvt?.snapshot;
    update();
    timer = setTimeout(() => refresh(run), 30000);
  }
  root.ontoggle = () => {
    clearTimeout(timer);
    const run = ++generation;
    view.open = root.open;
    if (root.open) {
      update();
      refresh(run);  // снимок пешек берём сразу: тот, что пришёл со страницей, мог устареть
    }
  };
  function update() {
    const pattern = raw(event);
    if (lastPattern !== pattern) {
      const {time, days: selected, note} = tvtPlan(pattern);
      show('pattern', note);
      clock.value = time;
      for (const day of days) day.checked = selected === '*' || selected.split(',').includes(day.value);
      plan.textContent = note ? 'Заменить расписание' : 'Задать время';
      lastPattern = pattern;
      check();
    }
    for (const [key, [, , parent]] of Object.entries(r.tvt.fields)) {
      if (parent && key.startsWith(event) && !key.endsWith('RewardScrolls')) cal(key).placeholder = value(key);
    }
    if (root.querySelector('[data-cal]:invalid')) {
      show('summary', 'Проверьте выделенные поля.');
      for (const key of ['status', 'rewards', 'scrolls', 'overlap']) show(key, '');
      preview();
      return;
    }
    const next = pattern && tvtNext(pattern);
    // Расширения Mobius («L», сдвиги «~N:» и «+N:», шестое поле) окно не считает, но сервер их понимает.
    const extended = /[~+]\d+:|(?:^|[\s,-])l(?:$|[\s,\/-])|\s\+\d+\s*(?:\||$)/i.test(pattern);
    const enabled = yes('PvpEvents');
    const fight = next && new Date(+next + (number('RegistrationMinutes') + PVP_EVENTS[event].wait) * 60000);
    const adena = number('WinnerAdena');
    rows('summary', [['Запись', !enabled ? 'PvP выключено' : !pattern ? 'Нет расписания' : next ? time(next) : extended ? 'Действует расписание cron.' : 'Проверьте cron'],
      ['Начало боя', enabled && fight && Number.isFinite(+fight) ? time(fight) : '—'],
      ['Участники', number('MinParticipants') === number('MaxParticipants') ? number('MaxParticipants') : `${number('MinParticipants')}–${number('MaxParticipants')}`],
      ['Адена победителю', adena.toLocaleString(window.L2I18N?.lang === 'en' ? 'en-US' : 'ru-RU')] ]);
    show('status', !enabled ? 'Чтобы применить правила, включите PvP-ивенты по расписанию.' : !next ? '' : yes('PvpOnlyWithPlayers')
      ? 'Запись откроется при наличии игрока в мире и свободной арене.' : 'Время указано для свободной арены.');
    // Чужая форма может быть недозаполнена: время с NaN просто не даст пересечения.
    const busy = !enabled ? [] : pvpOverlap(next, r.tvt.events.filter(other => other !== event).map(other => ({
      name: PVP_EVENTS[other].title, pattern: raw(other),
      minutes: number('RegistrationMinutes', other) + PVP_EVENTS[other].wait + number('FightMinutes', other) + 1})));
    if (busy.length) rows('overlap', busy.map(name => ['Ещё может идти, и этот старт пропустится', name]));
    else show('overlap', '');
    const scale = number('FightMinutes') / 20, mobs = number('RewardMobs'), factor = number('RewardWinnerFactor');
    const count = mult => number('RewardMedals') ? Math.max(1, Math.round(number('RewardMedals') * scale * mult)) : 0;
    const amount = mult => `${+(mobs * scale * mult).toFixed(2)} / ${count(mult)}`;
    if (mobs) {
      rows('rewards', [['За участие · мобы / медали', amount(1)], ['За победу · мобы / медали', amount(factor)]]);
    } else show('rewards', 'Дополнительные награды отключены.');
    show('scrolls', mobs && value(event + 'RewardScrolls') === 'True'
      ? 'Свиток брони получит победитель, свиток оружия — лучший по убийствам. Грейд зависит от уровня.' : '');
    preview();
  }
  // Ошибку в свёрнутой карточке не видно, а она не даёт сохранить весь календарь.
  if (view.open || root.querySelector('[data-cal]:invalid')) root.open = true;
  return update;
}
