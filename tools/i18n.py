#!/usr/bin/env python3
"""Luma's translations.

  python3 tools/i18n.py extract   finds the English text in src/ and res/raw/remote.html and writes tools/i18n/en.json
                                  (each text with where it appears); translations are tools/i18n/<code>.json
  python3 tools/i18n.py check     lists texts a translation misses, and placeholders or plural forms that don't match
  python3 tools/i18n.py build     writes build/overlay/raw/i18n_<code>.txt (read by Lang), raw/remote_words.txt and
                                  values-<code>/strings.xml (the names Android itself shows); build.sh runs it

English is the key: the code shows L.t("Settings"), and a missing translation falls back to the English text.
"""
import glob, html, json, os, re, sys

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
DIR = os.path.join(ROOT, "tools", "i18n")
CODES = ["cs", "de", "es", "fr", "it", "nl", "pl", "pt-BR", "pt-PT", "tr", "el", "ru", "uk", "ar", "hi", "th", "ja", "zh-CN"]
# CLDR plural categories used for whole numbers.
PLURALS = {"cs": ["one", "few", "other"], "pl": ["one", "few", "many"], "ru": ["one", "few", "many"], "uk": ["one", "few", "many"],
           "ar": ["zero", "one", "two", "few", "many", "other"], "ja": ["other"], "zh-CN": ["other"], "th": ["other"]}
LIT = re.compile(r'"((?:[^"\\\n]|\\.)*)"')
# Text never shown to people: keys, ids, patterns, formats, brand and product names.
TECH = re.compile(r'^(|[a-z0-9_.:/@\-]+|[A-Z0-9_]+|sans-serif.*|monospace|%.*|#.*|https?://.*|[^A-Za-z]*|.*\\[sdwpDbS].*|.*\$\{.*)$')
SKIP = set("""Luma|Luma TV|YouTube|YouTube Music|Netflix|Claude|Google Assistant|Anthropic|PlayStation|PlayStation 5|PlayStation 4|PlayStation 3
Xbox|Xbox One|Xbox Series X|Xbox Series S|Xbox Series X|S|Nintendo Switch|Nintendo Switch 2|Steam Deck|NVIDIA SHIELD|Apple TV|Chromecast|Google TV Streamer
Fire TV|PS5|NintendoSwitch|HH:mm|EEEE, MMMM d|EEE|Miami|Under the Milky Way|Calm Sea, 4K|First Light|Golden Hour|Nova Lane|4K|1440p|1080p|720p|LumaTV
Luma remote|Luma remote writer|Luma remote https|Luma remote keys|Luma remote client|Luma scenery|Luma widgets|Luma pointer|Luma Claude key|HouseWidget
Luma Remote|TV Remote|OK|HDMI|Ethernet|sk-ant-…|MKBHD|EEEEMMMMd|lastPoll|UTF-8|en fr es pt-BR pt-PT it de nl pl cs tr|Play the latest video from MKBHD|Search YouTube for cats|Open Netflix|Go home|Louder|Pause""".replace("\n", "|").split("|"))
# Files whose strings are not interface text (protocols, demo films, device ids, tests).
SKIP_FILES = {"Adb.java", "Tls.java", "Qr.java", "ShellInput.java", "HomeArtCache.java", "L.java", "Lang.java", "Devices.java",
              "Claude.java", "Commands.java", "YouTube.java", "Installer.java", "Diag.java"}
# Files with protocol text: only what goes through L or to the phone (notice) counts.
EXPLICIT_ONLY = {"Promo.java", "Remote.java", "RemoteControl.java", "Voice.java", "VoicePanel.java", "Updater.java", "Reports.java"}
NOT_UI_CALL = re.compile(r'(Log\.[dewiv]|Diag\.(?:log|warn)|getString|putString|getBoolean|putBoolean|getInt|putInt|getLong|putLong|optString|optInt|optBoolean|optJSON|getJSON|\.put|\.has|\.equals|\.contains|\.startsWith|\.endsWith|getStringExtra|evaluateJavascript|setRequestProperty|getIdentifier|\.matches|\.split|\.replace\w*|new Thread|HandlerThread|getMethod|setComponent|ComponentName|Intent\(|\.indexOf|\.get|Exception|send|case)\s*\(?\s*$')

def unescape(s):
    return bytes(s, "utf-8").decode("unicode_escape").encode("latin-1").decode("utf-8") if "\\" in s else s

def java_strings():
    found = {}
    for path in sorted(glob.glob(os.path.join(ROOT, "src", "dev", "luma", "tv", "*.java"))):
        name = os.path.basename(path)
        if name in SKIP_FILES: continue
        for no, line in enumerate(open(path, encoding="utf-8"), 1):
            code = line.strip()
            if code.startswith(("//", "*", "/*", "import", "@")): continue
            for m in LIT.finditer(line):
                text = unescape(m.group(1))
                before = line[max(0, m.start() - 60):m.start()]
                if TECH.match(text) or text in SKIP: continue
                explicit = re.search(r'L\.[tfp]\((?:[^"]*,)?\s*$|Lang\.toast\([^,]*,\s*$|notice\([^,]*,\s*$|(?<![\w.])t\(\s*$|(?<![\w.])say\(\s*$', before)
                if name in EXPLICIT_ONLY and not explicit: continue
                if "Arrays.asList(" in line and ".contains(" in line or "JANUARY_ZONES" in line: continue
                if re.search(r"^&|=$|^\s+\w+=|^Luma [\w ]+: |^[A-Z][a-z]+/[A-Za-z_-]+$|^[yMdHhmsEa' T:-]+$|^dev\.|^com\.|^android\.|^\s|\s$", text) and not explicit: continue
                if not explicit and NOT_UI_CALL.search(before.rstrip(" ,")): continue
                if not re.search(r"[A-Za-z]{2}", text) and not explicit: continue
                if re.fullmatch(r"[a-z_]+(\.[a-z_]+)*", text): continue
                if re.search(r"[Ѐ-ӿ]", text): continue  # already Russian (voice examples)
                where = f"{name}:{no}"
                found.setdefault(text, []).append((where, code[:220]))
    return found

def plurals_in_code():
    """L.p(n, "one", "other"…): the other form is the key, with the English one beside it."""
    out = {}
    for path in glob.glob(os.path.join(ROOT, "src", "dev", "luma", "tv", "*.java")):
        for m in re.finditer(r'L\.p\([^,]+,\s*"((?:[^"\\]|\\.)*)"\s*,\s*"((?:[^"\\]|\\.)*)"', open(path, encoding="utf-8").read()):
            out[unescape(m.group(2))] = unescape(m.group(1))
    return out

def page_strings():
    s = open(os.path.join(ROOT, "res", "raw", "remote.html"), encoding="utf-8").read()
    body = re.sub(r"<script.*?</script>|<style.*?</style>", "", s, flags=re.S)
    out = []
    for t in re.findall(r">([^<>]+)<", body):
        t = html.unescape(t).strip()
        if re.search(r"[A-Za-z]{2}", t) and t not in SKIP: out.append(t)
    out += [html.unescape(a) for a in re.findall(r'(?:aria-label|title|placeholder)="([^"]+)"', s)]
    js = "\n".join(re.findall(r"<script[^>]*>(.*?)</script>", s, flags=re.S))
    js = re.sub(r"/\*.*?\*/", "", js, flags=re.S); js = re.sub(r"(?m)//[^\n]*$", "", js)
    for m in re.finditer(r"'((?:[^'\\\n]|\\.)*)'", js):
        x = m.group(1).encode().decode("unicode_escape") if "\\u" in m.group(1) else m.group(1)
        if re.search(r"[A-Z][a-z]", x) and (" " in x or x.endswith("…")) or x in ("Connected", "Search", "Enter"):
            if not re.search(r"[Ѐ-ӿ]|[#\[(=]", x): out.append(x)
    out += ["Opening {0}", "Type in “{0}”"]
    out += re.findall(r"\bT\('((?:[^'\\]|\\.)*)'", js)
    for part in list(out):
        if "<br>" in part: out.remove(part); out += [p.strip() for p in part.split("<br>")]
    return [x for x in dict.fromkeys(out) if x not in SKIP and x not in ("Opening ", "Type in “", "”")]

def extract():
    java = java_strings(); plural = plurals_in_code(); page = page_strings()
    page_html = open(os.path.join(ROOT, "res", "raw", "remote.html"), encoding="utf-8").read()
    page_plurals = {m.group(2): m.group(1) for m in re.finditer(r"TP\([^,]+,\s*'([^']*)'\s*,\s*'([^']*)'", page_html)}
    page = [p for p in page if p not in page_plurals.values()]
    old = load("en")
    cat = {}
    for text, places in java.items():
        if text in plural.values() and text not in plural: continue   # an English singular, not a key
        e = {"where": [p for p, _ in places[:4]], "code": places[0][1]}
        if text in plural: e["one"] = plural[text]
        cat[text] = e
    for text, one in plural.items(): cat.setdefault(text, {"where": ["L.p"], "one": one})
    for text, one in page_plurals.items():
        cat[text] = {"where": ["remote.html (phone page)"], "one": one, "phone": True}
    for text in page:
        e = cat.setdefault(text, {"where": []}); e["where"] = e["where"] + ["remote.html (phone page)"]; e["phone"] = True
    for k, v in old.items():
        if k in cat and isinstance(v, dict) and v.get("note"): cat[k]["note"] = v["note"]
    # Android shows these itself (Accessibility settings): res/values/strings.xml.
    strings = open(os.path.join(ROOT, "res", "values", "strings.xml"), encoding="utf-8").read()
    about = html.unescape(re.search(r'name="remote_service_description">(.*?)<', strings, re.S).group(1))
    cat["Luma Phone Remote"] = cat.get("Luma Phone Remote", {"where": []}); cat["Luma Phone Remote"]["where"] = ["Android Accessibility settings: the service name"] + cat["Luma Phone Remote"]["where"]
    for line in open(os.path.join(ROOT, "res", "raw", "support.txt"), encoding="utf-8"):
        parts = [p.strip() for p in line.split("|")]
        if line.startswith("#") or len(parts) < 2 or not parts[1]: continue
        cat.setdefault(parts[1], {"where": ["Settings → Support the author: the note on a crypto coin's card (res/raw/support.txt)"], "note": "Small print under the coin name, two short lines at most. Keep coin, token and network names."})
    for k, n in (("{0}, {1}", "Joins items of a list: \"Up Next, Weather\". Use your language's list comma."), ("{0} and {1}", "Joins the last two items of a list: \"Now Playing and Control\".")):
        cat.setdefault(k, {"where": ["L.list (lists of widget names)"], "note": n})
    cat["Hello"] = {"where": ["Home: the greeting when no name is set (res/values/strings.xml greeting)"], "note": "The large greeting on Home, the first word people see."}
    cat["@remote_service_description"] = {"where": ["Android Accessibility settings: the description under Luma Phone Remote"], "english": about}
    save("en", cat)
    print(len(cat), "texts;", sum(1 for v in cat.values() if v.get("phone")), "on the phone page;", len(plural), "plurals")

def load(code):
    path = os.path.join(DIR, code + ".json")
    return json.load(open(path, encoding="utf-8")) if os.path.exists(path) else {}

def save(code, data):
    with open(os.path.join(DIR, code + ".json"), "w", encoding="utf-8") as f:
        json.dump(data, f, ensure_ascii=False, indent=1, sort_keys=False); f.write("\n")

def holes(s): return sorted(re.findall(r"\{\d\}", s))

def check(quiet=False):
    en = load("en"); problems = 0
    for code in CODES:
        tr = load(code); cats = PLURALS.get(code, ["one", "other"])
        missing = [k for k in en if k not in tr]
        extra = [k for k in tr if k not in en]
        bad = []
        for k, v in tr.items():
            if k not in en: continue
            if "one" in en[k]:
                if not isinstance(v, dict) or any(c not in v for c in cats): bad.append(("plural forms", k)); continue
                for c, t in v.items():
                    if not t.strip() or holes(t) and set(holes(t)) - set(holes(k)): bad.append(("placeholders", k))
            elif not isinstance(v, str) or holes(v) != holes(k): bad.append(("placeholders", k))
            elif not v.strip(): bad.append(("empty", k))
        problems += len(missing) + len(bad)
        if not quiet or missing or bad:
            print(f"{code}: {len(tr)-len(extra)}/{len(en)}" + (f", {len(missing)} missing" if missing else "") + (f", {len(extra)} unused" if extra else "") + (f", {len(bad)} wrong" if bad else ""))
            for why, k in bad[:12]: print("   ", why, ":", k[:90])
            for k in missing[:6]: print("    missing:", k[:90])
    return problems

OUT = os.path.join(ROOT, "build", "overlay")

def build():
    en = load("en")
    os.makedirs(os.path.join(OUT, "raw"), exist_ok=True)
    words = [k for k, v in en.items() if v.get("phone")]
    open(os.path.join(OUT, "raw", "remote_words.txt"), "w", encoding="utf-8").write("\n".join(words) + "\n")
    android = {"remote_service_label": "Luma Phone Remote", "remote_service_description": None}
    for code in CODES:
        tr = load(code); parts = []
        for k, v in tr.items():
            if k not in en: continue
            if isinstance(v, dict): v = "\x1d" + "\x1d".join(f"{c}\x1c{t}" for c, t in v.items())
            parts.append(k + "\x1f" + v)
        name = "i18n_" + code.lower().replace("-", "_")
        open(os.path.join(OUT, "raw", name + ".txt"), "w", encoding="utf-8").write("\x1e".join(parts))
        # Android's own names for Luma's services, as real resources.
        q = code.replace("-", "-r") if "-" in code else code
        folder = os.path.join(OUT, "values-" + q); os.makedirs(folder, exist_ok=True)
        label, about = tr.get("Luma Phone Remote"), tr.get("@remote_service_description")
        rows = []
        if label: rows.append(f'    <string name="remote_service_label">{xml(label)}</string>')
        if about: rows.append(f'    <string name="remote_service_description">{xml(about)}</string>')
        open(os.path.join(folder, "strings.xml"), "w", encoding="utf-8").write("<resources>\n" + "\n".join(rows) + "\n</resources>\n")
    print("built", len(CODES), "languages,", len(words), "phone page words")

def xml(s):
    s = html.escape(s, quote=False)
    for a, b in (("\\", "\\\\"), ("'", "\\'"), ('"', '\\"'), ("@", "\\@"), ("?", "\\?")): s = s.replace(a, b) if not (a in "@?" and not s.startswith(a)) else s.replace(a, b, 1)
    return s

if __name__ == "__main__":
    {"extract": extract, "check": lambda: sys.exit(1 if check() else 0), "build": build}[sys.argv[1] if len(sys.argv) > 1 else "check"]()
