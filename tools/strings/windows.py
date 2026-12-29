"""Строки компьютера: пишет windows/src/lib/strings.ts из strings.py (общих с
телефоном) с заменой «телефона» на «компьютер» и строками, которые есть только
на компьютере. Запуск из корня репозитория:

    python3 tools/strings/windows.py            # записать
    python3 tools/strings/windows.py --check    # только сверить
"""
import json
import re
import sys
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent))
import strings  # noqa: E402

S = dict(strings.S)
P = dict(strings.PLURALS)
TARGET = Path(__file__).resolve().parents[2] / "windows" / "src" / "lib" / "strings.ts"

# Тексты про телефон — на компьютере говорят о компьютере.
OVERRIDES = {
 "theme_mode_hint": ("“System” follows Windows: the dark theme when Windows is dark, the light one when it is light. Clicking a theme turns it on right away.", "«Как в системе» — вслед за Windows: тёмная тема, когда в Windows тёмная, и светлая — когда светлая. Щелчок по теме сразу её включает."),
 "theme_standby_dark": ("When Windows is dark", "Когда Windows тёмная"),
 "theme_standby_light": ("When Windows is light", "Когда Windows светлая"),
 "settings_general_hint": ("Start screen, language, panel and startup", "Экран при запуске, язык, панель и автозапуск"),
 "start_screen_hint": ("What the main window opens first when the program starts. The panel always opens on Today — with the quick entry field.", "Что откроет главное окно при запуске программы. Панель всегда открывается на «Сегодня» — с полем быстрой записи."),
 "settings_notifications_hint": ("Sound, ringing and quiet hours", "Звук, звонок и тихие часы"),
 "settings_integrations_hint": ("Calendar feed, moving from the payments bot", "Лента календаря, перенос из платёжного бота"),
 "about_offline": ("Tasks live on this computer and work without internet. The server keeps them on all your devices.", "Задачи хранятся на компьютере и работают без интернета. Сервер нужен, чтобы они были на всех ваших устройствах."),
 "account_intro": ("Connect your forgetmenot server to have your tasks on all your devices. Either way, tasks stay on this computer and ring without internet.", "Подключите свой сервер forgetmenot, чтобы задачи были на всех ваших устройствах. Задачи в любом случае остаются на компьютере и звонят без интернета."),
 "account_device_hint": ("This is how the computer will appear in the list of devices.", "Так компьютер будет подписан в списке устройств."),
 "account_password_hint": ("The password is not stored on the computer. The computer gets its own access key, kept in Windows Credential Manager; it can be revoked from another device.", "Пароль на компьютере не хранится. Компьютер получает свой ключ доступа — он лежит в диспетчере учётных данных Windows, его можно отозвать с другого устройства."),
 "account_needs_login": ("The server no longer accepts this computer: the sign-in expired or the computer was disconnected from another device. Sign in again — nothing on the computer is lost.", "Сервер больше не принимает этот компьютер: вход истёк или компьютер отключили с другого устройства. Войдите заново — на компьютере ничего не потеряно."),
 "account_this_device": ("This computer: %1$s", "Этот компьютер: %1$s"),
 "account_sign_out": ("Sign out on this computer", "Выйти на этом компьютере"),
 "device_current": ("this computer", "этот компьютер"),
 "conflict_this_phone": ("This computer · %1$s", "Этот компьютер · %1$s"),
 "sign_out_text": ("Tasks stay on the computer and keep ringing. Syncing stops until you sign in again.", "Задачи останутся на компьютере и будут звонить. Синхронизация остановится, пока вы снова не войдёте."),
 "sync_not_connected_text": ("Tasks are only on this computer.", "Задачи только на этом компьютере."),
 "item_missing": ("This entry no longer exists.", "Этой записи больше нет."),
 "alert_quiet_hint": ("The reminder window shows up without sound.", "Окно напоминания появится без звука."),
 "update_installing": ("Installing — the program will restart", "Устанавливаю — программа перезапустится"),
 "update_hint": ("Updates come from your forgetmenot server and install over the current version: tasks and settings stay. The program checks the update's signature with its built-in key and installs nothing else.", "Обновления приходят с вашего сервера forgetmenot и ставятся поверх: задачи и настройки остаются. Программа проверяет подпись обновления встроенным ключом и ничего другого не ставит."),
}
DESKTOP = {
 # 0.5.1: своя полоса заголовка главного окна и масштаб программы
 "window_minimize": ("Minimize", "Свернуть"),
 "window_maximize": ("Maximize", "Развернуть"),
 "window_restore": ("Restore", "Восстановить"),
 "window_close": ("Close", "Закрыть"),
 "zoom_title": ("Scale", "Масштаб"),
 "zoom_in": ("Larger", "Крупнее"),
 "zoom_out": ("Smaller", "Мельче"),
 "zoom_reset": ("100 %", "100 %"),
 "zoom_hint": ("For all windows of the program, on top of the Windows scale. Also Ctrl + mouse wheel and Ctrl + plus / minus; Ctrl + 0 — back to 100 %.", "Для всех окон программы, поверх масштаба Windows. Ещё — Ctrl + колесо мыши и Ctrl + плюс / минус; Ctrl + 0 — снова 100 %."),
 "quick_placeholder": ("What needs doing? Enter to add", "Что сделать? Enter — записать"),
 "quick_more": ("More…", "Подробнее…"),
 "quick_added": ("Added: %1$s", "Записано: %1$s"),
 "pin": ("Pin the panel", "Закрепить панель"),
 "unpin": ("Unpin the panel", "Открепить панель"),
 "hide_panel": ("Hide", "Спрятать"),
 "quit_app": ("Quit forgetmenot", "Выйти из forgetmenot"),
 "postpone_day_hint": ("Postpone a day", "На день позже"),
 "settings_panel": ("Panel", "Панель"),
 "hotkey": ("Hotkey", "Горячая клавиша"),
 "hotkey_hint": ("Opens the panel with a new-entry field from any program.", "Открывает панель с полем новой записи из любой программы."),
 "hotkey_record": ("Press a combination…", "Нажмите сочетание…"),
 "hotkey_change": ("Change", "Изменить"),
 "hotkey_none": ("none", "нет"),
 "hotkey_clear": ("Remove", "Убрать"),
 "hotkey_taken": ("This combination is taken by another program or cannot be used.", "Это сочетание занято другой программой или не подходит."),
 "hotkey_need_modifier": ("Use Ctrl, Alt or Win together with a key.", "Нужна клавиша вместе с Ctrl, Alt или Win."),
 "hot_edge": ("Slide out when the mouse touches the right edge", "Выезжать, если подвести мышь к правому краю"),
 "hot_edge_hint": ("The mouse has to rest at the edge for a moment. The panel does not slide out near screen corners, while a mouse button is held, or over full-screen programs.", "Мышь должна на мгновение задержаться у края. У углов экрана, с зажатой кнопкой мыши и поверх полноэкранных программ панель не выезжает."),
 "reminder_corner": ("Reminder window", "Окно напоминания"),
 "corner_bottom-right": ("bottom right", "справа внизу"),
 "corner_top-right": ("top right", "справа вверху"),
 "corner_bottom-left": ("bottom left", "слева внизу"),
 "corner_top-left": ("top left", "слева вверху"),
 "autostart": ("Start with Windows", "Запускать вместе с Windows"),
 "autostart_hint": ("At sign-in forgetmenot starts in the tray, so reminders ring even if you never open it.", "При входе в Windows forgetmenot запускается в трее — напоминания звонят, даже если его не открывать."),
 "sound_windows": ("Standard Windows alarm", "Стандартный будильник Windows"),
 "sound_file": ("Choose a file…", "Выбрать файл…"),
 "sound_file_named": ("File: %1$s", "Файл: %1$s"),
 "sound_silent": ("Window only, no sound", "Только окно, без звука"),
 "sound_hint": ("Sound plays through the computer's speakers. If sound is muted in Windows, only the window remains.", "Звук идёт через колонки компьютера. Если звук в Windows выключен, останется только окно."),
 "ring_dismiss": ("Close", "Закрыть"),
 "ring_silent": ("Quiet hours — no sound", "Тихие часы — без звука"),
 "pick_date": ("Date and time", "Дата и время"),
 "apply": ("Apply", "Применить"),
 "open_settings_short": ("Settings", "Настройки"),
 "about_data_pc": ("Data is stored in the forgetmenot folder in AppData; the device key is in Windows Credential Manager.", "Данные лежат в папке forgetmenot в AppData, ключ устройства — в диспетчере учётных данных Windows."),
 "save_failed": ("Could not save: %1$s", "Не сохранилось: %1$s"),
 "keyboard_hint": ("Esc — back · Ctrl+Enter — save", "Esc — назад · Ctrl+Enter — сохранить"),
 "about_version_pc": ("Version %1$s", "Версия %1$s"),
 "pick_time": ("Time", "Время"),
 "time_hint": ("24-hour format, Moscow time. ↑ ↓ change it by 15 minutes.", "24 часа, по Москве. Стрелки ↑ ↓ меняют на 15 минут."),
 "main_window": ("Main window", "Главное окно"),
 "drop_here": ("Drop files to attach them to the task", "Отпустите — файлы прикрепятся к задаче"),
 "drop_no_item": ("Open a task to attach files to it.", "Откройте задачу, чтобы прикрепить к ней файлы."),
 "attached_n": ("Attached: %1$d", "Прикреплено: %1$d"),
 "attachment_revealed": ("Programs do not start from tasks — the file is shown in its folder.", "Программы из задач не запускаются — файл показан в папке."),
 "select_item": ("Choose a task in the list", "Выберите задачу в списке"),
 "storage_section": ("Storage", "Хранилище"),
 "new_entry": ("New entry", "Новая запись"),
 "close": ("Close", "Закрыть"),
 "nav_all": ("All entries", "Все записи"),
 "discard_title": ("Discard changes?", "Не сохранять изменения?"),
 "discard_text": ("The entry you are editing has unsaved changes.", "В записи, которую вы правите, есть несохранённые изменения."),
 "discard_confirm": ("Discard", "Не сохранять"),
 "main_hint": ("Ctrl+N — new entry · Ctrl+F — search · Esc — close the card", "Ctrl+N — новая запись · Ctrl+F — поиск · Esc — закрыть карточку"),
 # Этап 6: перенос из платёжного бота — только на компьютере
 "import_title": ("Move from the payments bot", "Перенос из платёжного бота"),
 "import_hint": ("Send /export to the bot: it replies with two CSV files. Choose both — payments and expenses move here, and the bot can be switched off.", "Отправьте боту /export: он пришлёт два файла CSV. Выберите оба — платежи и траты переедут сюда, а бота можно выключать."),
 "import_pick": ("Choose files…", "Выбрать файлы…"),
 "import_done": ("Moved: payments %1$d, expenses %2$d. Already here or closed in the bot: %3$d.", "Перенесено: платежей %1$d, трат %2$d. Уже были или закрыты в боте: %3$d."),
 "import_problems": ("Rows with errors, not moved: %1$d", "Не перенесено строк с ошибками: %1$d"),
 "import_need_both": ("Choose both files: payments-… and expenses-….", "Нужны оба файла: payments-… и expenses-…."),
 "import_too_big": ("The file is too big for a bot export.", "Файл слишком большой для выгрузки бота."),
 "import_unreadable": ("Could not read the file.", "Не удалось прочитать файл."),
 "update_off": ("This build has no one-click updates: install new versions manually.", "В этой сборке нет обновления по кнопке — новые версии ставьте вручную."),
 # 0.10.0
 "settings_hotkeys": ("Keyboard shortcuts", "Горячие клавиши"),
 "settings_hotkeys_hint": ("The panel key and the window keys", "Клавиша панели и клавиши окна"),
 "hotkeys_window": ("In the main window", "В главном окне"),
 "hotkey_new": ("New entry", "Новая запись"),
 "hotkey_search": ("Search", "Поиск"),
 "hotkey_close": ("Close the card", "Закрыть карточку"),
 "hotkey_save": ("Save in the editor", "Сохранить в редакторе"),
 "hotkey_zoom": ("Zoom", "Масштаб"),
 "hotkey_zoom_keys": ("Ctrl + wheel, Ctrl+plus / minus, Ctrl+0", "Ctrl + колесо, Ctrl+плюс / минус, Ctrl+0"),
 "accent_pick": ("Pick…", "Выбрать…"),
 "summary_done_today": ("Done %1$d of %2$d today", "Сегодня сделано %1$d из %2$d"),
 "summary_nothing_today": ("Nothing is due today", "На сегодня сроков нет"),
 "summary_tomorrow_none": ("Nothing planned for tomorrow yet", "На завтра пока ничего"),
 "summary_payments_total": ("%1$s within 30 days", "%1$s за 30 дней"),
 "summary_payments_none": ("No payments within 30 days", "Платежей в ближайшие 30 дней нет"),
 "summary_hint": ("Choose an entry in the list to see its card.", "Выберите запись в списке — здесь откроется её карточка."),
 "summary_next_none": ("No deadlines ahead", "Впереди сроков нет"),
}
S.update(OVERRIDES)
for k, v in DESKTOP.items():
    assert k not in S, k
    S[k] = v

def conv(text):
    text = re.sub(r"%(\d)\$[sd]", lambda m: "{" + str(int(m.group(1)) - 1) + "}", text)
    return text.replace("%d", "{0}")

keys = sorted(S)
out = ["// Строки экрана. Общие с телефоном взяты из android/app/src/main/res/values*/strings.xml;",
       "// тексты про «телефон» заменены на «компьютер», добавлены строки компьютера.",
       "// Подстановки: {0}, {1}…", ""]
for lang_index, lang in ((1, "ru"), (0, "en")):
    out.append(f"export const {lang} = {{")
    for k in keys:
        out.append(f"  {json.dumps(k, ensure_ascii=False)}: {json.dumps(conv(S[k][lang_index]), ensure_ascii=False)},")
    out.append("} as const;")
    out.append("")
    out.append(f"export const {lang}Plurals = {{")
    for k in sorted(P):
        forms = {q: conv(t) for q, t in P[k][lang_index].items()}
        out.append(f"  {json.dumps(k)}: {json.dumps(forms, ensure_ascii=False)},")
    out.append("} as const;")
    out.append("")
out.append("export type StringKey = keyof typeof ru;")
out.append("export type PluralKey = keyof typeof ruPlurals;")
text = "\n".join(out) + "\n"
if "--check" in sys.argv:
    same = TARGET.read_text(encoding="utf-8") == text
    print("совпадают" if same else "РАСХОДЯТСЯ — запустите без --check")
    sys.exit(0 if same else 1)
TARGET.write_text(text, encoding="utf-8", newline="\n")
print(len(keys), "strings,", len(P), "plurals")
