# L2Hub · Copyright (c) 2026 Kraffty and the L2Hub contributors · https://github.com/kraffty4/L2Hub
# SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0
"""Окно лаунчера: python -m l2hub (или run.cmd). С --debug открываются инструменты разработчика.

L2Hub живёт одной копией: повторный запуск не открывает второе окно, а показывает первое — в том числе из трея.
Место и размер окна запоминаются в data/launcher.json (l2hub.appsettings).
Служебный --hidden запускает тот же UI/API без показа, трея и сохранения геометрии; чужую копию не показывает.
"""

import ctypes
import sys
import threading
import time

import webview

from . import __version__, appsettings, i18n, paths, winframe
from .api import Api

MUTEX = "L2Hub.Launcher.Instance"
SHOW_EVENT = "L2Hub.Launcher.Show"
MIN_SIZE = (1100, 720)
k32 = ctypes.WinDLL("kernel32", use_last_error=True)
k32.CreateMutexW.restype = k32.CreateEventW.restype = k32.OpenEventW.restype = ctypes.c_void_p
k32.SetEvent.argtypes = [ctypes.c_void_p]
k32.WaitForSingleObject.argtypes = [ctypes.c_void_p, ctypes.c_uint32]


def ui_version() -> int:
    """Время последней правки файлов интерфейса. WebView2 с постоянным профилем (private_mode=False) кэширует
    styles.css и app.js — pywebview теряет свои заголовки no-cache, — поэтому версия идёт в адрес окна,
    а index.html подключает файлы с ней же: поменялся интерфейс — новый адрес, мимо кэша."""
    return int(max(f.stat().st_mtime for f in paths.UI.glob("*.*")))


def single_instance(hidden: bool = False):
    """Событие первой копии; None — она уже есть. hidden не посылает ей команду показа."""
    k32.CreateMutexW(None, False, MUTEX)  # хэндл живёт до конца процесса — этого и надо
    if ctypes.get_last_error() == 183:  # ERROR_ALREADY_EXISTS
        if hidden:
            return None  # служебная проверка не показывает уже открытое пользовательское окно
        ev = k32.OpenEventW(0x0002, False, SHOW_EVENT)  # EVENT_MODIFY_STATE
        if ev:
            k32.SetEvent(ev)
            return None
    return k32.CreateEventW(None, False, False, SHOW_EVENT)


def wait_show(show_event, api) -> None:
    while True:
        k32.WaitForSingleObject(show_event, 0xFFFFFFFF)
        api._leaving = None
        if api._tray:
            api._tray.show_window()


def initial_geometry() -> dict:
    """Где открыть окно: как в прошлый раз, если то место ещё на экране (монитор могли отключить)."""
    s = appsettings.load()
    g = s.get("window") if s["rememberWindow"] else None
    size = {"width": 1320, "height": 860}
    if not g:
        return size
    size = {"width": max(MIN_SIZE[0], int(g["width"])), "height": max(MIN_SIZE[1], int(g["height"]))}
    metric = ctypes.windll.user32.GetSystemMetrics
    vx, vy, vw, vh = metric(76), metric(77), metric(78), metric(79)  # виртуальный экран: все мониторы
    if vx - size["width"] // 2 < g["x"] < vx + vw - 120 and vy - 8 < g["y"] < vy + vh - 80:
        return {**size, "x": int(g["x"]), "y": int(g["y"]), "maximized": bool(g.get("maximized"))}
    return size


def main() -> None:
    hidden = "--hidden" in sys.argv  # служебная проверка штатного UI без захвата фокуса
    show_event = single_instance(hidden=hidden)
    if show_event is None:
        return
    # Свой AppUserModelID до создания окна: иначе панель задач склеивает окно с python.exe и берёт его иконку.
    ctypes.windll.shell32.SetCurrentProcessExplicitAppUserModelID("L2Hub.Launcher")
    api = Api()
    geo = {"width": 1320, "height": 860} if hidden else initial_geometry()
    window = webview.create_window(
        f"L2Hub {__version__}",
        url=f"{paths.UI / 'index.html'}?v={ui_version()}&lang={i18n.lang()}",
        js_api=api,
        hidden=hidden,
        min_size=MIN_SIZE,
        frameless=True,
        easy_drag=False,
        zoomable=True,  # Ctrl+колесо мыши — масштаб окна (по отзыву: мелкий текст); после перезапуска сбрасывается
        background_color=appsettings.THEMES.get(appsettings.load()["theme"], appsettings.THEMES["gold"]),
        **geo,
    )
    api._window = window

    if hidden:
        # Тот же UI/API, но без shown, трея, уведомлений и обработчиков сохранения геометрии.
        # Не закрываем окно по таймеру: проверяющий завершает только свой процесс отдельно.
        def after_hidden_start():
            window.events.loaded.wait()

        webview.start(after_hidden_start, debug=False, private_mode=True,
                      storage_path=str(paths.DATA / "webview-hidden"), icon=str(paths.UI / "assets" / "icon.ico"))
        return

    def remember(*_):
        # Только «обычное» состояние: развёрнутое и свёрнутое окно своё место не перезаписывает.
        if api._window_state() == "Normal" and not (api._tray and api._tray.hidden):
            api._geometry = {"x": window.x, "y": window.y, "width": window.width, "height": window.height}

    def on_closing():
        # Alt+F4 и «Закрыть» с панели задач идут мимо крестика: незаконченную задачу не обрываем.
        if not api._closing and api.unfinished():
            threading.Thread(target=window.evaluate_js, args=("window.askClose && window.askClose()",), daemon=True).start()
            return False
        if not api._closing and api.finishing():
            threading.Thread(target=api.close, daemon=True).start()
            return False
        api._save_window()
        if api._tray:
            api._tray.dispose()

    def frame_state(*_):
        # После развёртывания и восстановления WinForms может пересобрать стили — вернуть свои; интерфейс прячет края.
        winframe.fix_styles(window)
        maxed = api._window_state() == "Maximized"
        window.evaluate_js(f"document.body.classList.toggle('maxed', {'true' if maxed else 'false'})")

    last_fit = [0.0]

    def on_moved(*args):
        remember(*args)
        if time.monotonic() - last_fit[0] > 1:  # окно могли перетащить на другой монитор — рабочая область своя
            last_fit[0] = time.monotonic()
            winframe.fit_maximized(window)

    def after_start():
        window.events.shown.wait(30)
        # Безрамочная форма pywebview вычитает из заданного размера системную рамку, которой у неё нет
        # (1320×860 → 1304×821 при 100 %), и окно худело бы с каждым запуском. Ставим размер ещё раз — уже точный.
        if not geo.get("maximized") and (window.width, window.height) != (geo["width"], geo["height"]):
            window.resize(geo["width"], geo["height"])
        # Сворачивание по значку на панели задач, Win+стрелки, развёрнутое — по рабочей области (winframe).
        winframe.fit_maximized(window)
        if geo.get("maximized"):
            window.restore()
            window.maximize()
        frame_state()
        remember()
        window.events.moved += on_moved
        window.events.resized += remember
        window.events.maximized += frame_state
        window.events.restored += frame_state
        window.events.closing += on_closing
        from .tray import Tray  # pythonnet и WinForms — только в окне, не в devserver
        api._tray = Tray(window, api)
        api._tray.start()
        # Повторный запуск L2Hub дёргает событие — показываем окно. Поток фоновый: иначе после закрытия окна
        # процесс не выходит, мьютекс живёт, и следующий run.cmd «показывает» уже уничтоженное окно.
        threading.Thread(target=wait_show, args=(show_event, api), daemon=True).start()

    # icon в докстринге pywebview помечен «только GTK/QT», но WinForms 6.2.1 тоже ставит её форме (_state['icon']).
    webview.start(after_start, debug="--debug" in sys.argv, private_mode=False, icon=str(paths.UI / "assets" / "icon.ico"))


if __name__ == "__main__":
    main()
