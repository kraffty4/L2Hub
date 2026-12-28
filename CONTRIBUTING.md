# Как помочь проекту

*English version below.*

## Что где лежит

| Папка | Что внутри |
|---|---|
| `launcher/l2hub/` | программа: Python и окно (`ui/`) |
| `launcher/tests/` | тесты |
| `phantoms/` | пешки: общий код `core/` и данные каждой хроники |
| `patches/<хроника>/` | правки к исходникам L2J Mobius, накладываются по порядку номеров |
| `tools/` | генераторы и утилиты |
| `profiles/` | профили хроник |

## Запуск, тесты, сборка

Нужны Python 3.12 и [uv](https://docs.astral.sh/uv/), команды — из папки `launcher`:

```
uv sync
uv run python -m l2hub                                  # окно
uv run python -m unittest discover -s tests             # все тесты
uv run python -m l2hub.cli build ct26_highfive          # сервер хроники
uv run python -X utf8 packaging/build.py --installer    # exe и установщик
```

Части тестов нужны Java и собранный сервер: без них они пропускаются.

## Как предложить правку

- Сначала напиши в Issues, что хочешь сделать: возможно, это уже в работе.
- Одна правка — один pull request: что изменилось для игрока и как ты это проверил.
- Баланс (цены, рейты, число пешек) меняем только настройкой, значение по умолчанию остаётся прежним.
- Не клади в репозиторий клиент игры и его файлы, ключи и пароли.
- Новому файлу кода нужна шапка с лицензией: `python -X utf8 tools/license_headers.py --write`.

Правка в `patches/` и `phantoms/` принимается под GPL-3.0, во всём остальном — под PolyForm Noncommercial 1.0.0, как и сам проект ([LICENSE](LICENSE)). Автор правки попадает в историю выпуска и соавторы коммита.

В комментариях кода встречаются ссылки на внутренние документы (`docs/PHANTOMS.md` и другие). Наружу мы их не выкладываем. Неясно, почему сделано именно так, — спроси в Issues.

---

# Contributing

## Layout

| Folder | What is inside |
|---|---|
| `launcher/l2hub/` | the app: Python and the window (`ui/`) |
| `launcher/tests/` | tests |
| `phantoms/` | pawns: shared code in `core/` and data for each chronicle |
| `patches/<chronicle>/` | changes to the L2J Mobius sources, applied in numeric order |
| `tools/` | generators and utilities |
| `profiles/` | chronicle profiles |

## Run, test, build

You need Python 3.12 and [uv](https://docs.astral.sh/uv/). Run the commands above from the `launcher` folder. Some tests need Java and a built server and are skipped without them.

## Proposing a change

- Open an issue first and say what you want to do: it may already be in progress.
- One change per pull request: what is different for the player and how you checked it.
- Balance (prices, rates, pawn numbers) changes only through a setting whose default keeps the current behaviour.
- Do not add the game client or its files, keys or passwords.
- A new source file needs a license header: `python -X utf8 tools/license_headers.py --write`.

Changes to `patches/` and `phantoms/` are accepted under GPL-3.0, everything else under PolyForm Noncommercial 1.0.0, like the project itself ([LICENSE](LICENSE)). You are credited in the release notes and as a commit co-author.

Code comments sometimes mention internal documents (`docs/PHANTOMS.md` and others). We do not publish them. If a decision is unclear, ask in Issues.
