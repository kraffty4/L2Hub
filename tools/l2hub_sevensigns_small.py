# L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
# SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0
"""Патч «Семь печатей малого мира» для хроники Mobius: patches/<id>/0026-sevensigns-small-world.patch.

Семь печатей у Mobius рассчитаны на сервер, где за Рассвет и Закат голосуют сотни игроков. Одиночке они закрывают
полмира: в неделю проверки печатей в катакомбы пускают только победителей и только при Печати Гнозиса, в некрополи —
при Печати Алчности, а один игрок голосует за одну печать (и за пределами соревнования без стороны не пустят вовсе);
на Фестиваль тьмы — пати от пяти. В dist/game/config/Feature.ini:
  AltOpenCatacumbs True, AltOpenNecropolis True — катакомбы и некрополи открыты всем, всегда, без стороны;
  AltFestivalMinPlayer 2 — Фестиваль тьмы для игрока с напарником (без пати Mobius не пускает, пати — от двоих).
Над каждой изменённой строкой — комментарий, что было у Mobius. Чего у хроники нет (у Classic и Essence печатей нет) —
менять нечего. Купец и Кузнец Маммона по-прежнему приходят только при Печатях Алчности и Гнозиса у победителя:
это голоса охотников (ядро фантомов, epilogue-h5), не настройка. Разбор — docs/INTERLUDE.md, «Семь печатей малого мира».

    python -X utf8 tools/l2hub_sevensigns_small.py <id>           — только собрать и проверить патч (в дерево не пишет)
    python -X utf8 tools/l2hub_sevensigns_small.py <id> --write   — собрать патч в patches/<id>/ и наложить на дерево
Наложен прежний patches/<id>/0026 — он снимается с копии дерева, и патч собирается заново (tools/patch_layers.py).
"""
import l2hub_olympiad_small as small

NAME = "0026-sevensigns-small-world.patch"
INI = "dist/game/config/Feature.ini"
VALUES = {  # ключ → (значение, почему)
    "AltOpenCatacumbs": ("True", "катакомбы открыты всем: одиночке не набрать голосов за Печать Гнозиса"),
    "AltOpenNecropolis": ("True", "некрополи открыты всем: одиночке не набрать голосов за Печать Алчности"),
    "AltFestivalMinPlayer": ("2", "Фестиваль тьмы для игрока с напарником (без пати не пускают)"),
}

if __name__ == "__main__":
    small.run(__doc__, INI, NAME, VALUES)
