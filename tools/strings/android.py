"""Строки телефона: пишет android/app/src/main/res/values/strings.xml (en) и
values-ru/strings.xml (ru) из strings.py. Запуск из корня репозитория:

    python3 tools/strings/android.py            # записать
    python3 tools/strings/android.py --check    # только сверить
"""
import sys
from pathlib import Path
from xml.sax.saxutils import escape

sys.path.insert(0, str(Path(__file__).resolve().parent))
from strings import PLURALS, S  # noqa: E402

RES = Path(__file__).resolve().parents[2] / "android" / "app" / "src" / "main" / "res"

def android_escape(text):
    text = escape(text)
    text = text.replace("\\", "\\\\").replace("'", "\\'").replace('"', '\\"')
    if text[:1] in ("@", "?"):
        text = "\\" + text
    return text

def render(lang_index, with_app_name):
    out = ['<?xml version="1.0" encoding="utf-8"?>', "<resources>"]
    if with_app_name:
        out.append('    <string name="app_name" translatable="false">forgetmenot</string>')
    for key in sorted(S):
        out.append(f'    <string name="{key}">{android_escape(S[key][lang_index])}</string>')
    for key in sorted(PLURALS):
        out.append(f'    <plurals name="{key}">')
        for quantity, text in PLURALS[key][lang_index].items():
            out.append(f'        <item quantity="{quantity}">{android_escape(text)}</item>')
        out.append("    </plurals>")
    out.append("</resources>")
    return "\n".join(out) + "\n"

if __name__ == "__main__":
    en, ru = render(0, True), render(1, False)
    if "--check" in sys.argv:
        same = (RES / "values" / "strings.xml").read_text(encoding="utf-8") == en and (RES / "values-ru" / "strings.xml").read_text(encoding="utf-8") == ru
        print("совпадают" if same else "РАСХОДЯТСЯ — запустите без --check")
        sys.exit(0 if same else 1)
    else:
        (RES / "values" / "strings.xml").write_text(en, encoding="utf-8", newline="\n")
        (RES / "values-ru" / "strings.xml").write_text(ru, encoding="utf-8", newline="\n")
        print("written:", len(S), "strings,", len(PLURALS), "plurals")
