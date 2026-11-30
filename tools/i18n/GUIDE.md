# Translating Luma

Luma is a home screen (launcher) for Android TV and Google TV: calm, fast, no ads, no tracking. People use it from the
sofa with a TV remote (D-pad: Up/Down/Left/Right, OK, Back, Home) and, optionally, their phone as a remote (a web
page with a touchpad). The design language is Apple-like (tvOS): short, warm, plain sentences, no exclamation marks,
no jargon, no "please", no ALL CAPS except the app taglines that are already in capitals.

`en.json` holds every English text. The key is the English text itself; `where` says where it appears, `code` shows
the line of code, `note` gives the context or a length limit, `one` (on plural entries) is the English singular.
A translation file `<code>.json` maps the same keys to translations:

```json
{
  "Settings": "Einstellungen",
  "{0} days until Christmas": {"one": "Noch {0} Tag bis Weihnachten", "other": "Noch {0} Tage bis Weihnachten"}
}
```

## Rules

1. **Placeholders** `{0}`, `{1}` must all stay, exactly once each; move them where your grammar needs them.
2. **Plurals**: entries with a `one` field take an object with your language's CLDR categories for whole numbers:
   - one/other: de, nl, it, es, pt-PT, pt-BR, fr, el, tr, hi (fr, pt-BR, hi: "one" covers 0 and 1)
   - cs: one, few, other · pl, ru, uk: one, few, many · ar: zero, one, two, few, many, other
   - ja, zh-CN, th: other only
   Every form keeps `{0}` (Arabic may write the number words for one/two if it reads better, but keep `{0}` in
   few/many/other). Keys whose English has no `{0}` in the singular still need `{0}` in your plural forms when the
   number varies.
3. **Length**: this is a TV interface with fixed boxes; text that is too long is cut with "…". Keep labels, menu
   items, statuses and buttons about as long as the English (+20% at most); descriptions may run a little longer
   (+30%). When a note gives a limit in characters, respect it. Prefer the shorter natural phrasing.
4. **Android TV's own words**: when a text names a place in the TV's settings ("Settings → Device Preferences →
   About", "Developer options", "USB debugging", "Network debugging", "Accessibility", "Default apps", "Always allow",
   "Allow", "Build"), use the exact names Android TV / Google TV shows in your language, so people can find them.
   Same for Google ("Continue watching", "Google Assistant"), Apple (Safari's certificate page) and Chrome wording.
5. **Names that stay**: Luma, Luma TV, House Control TV, House Control, Smart Life, YouTube, Netflix, Claude,
   Anthropic, console.anthropic.com, Android TV, Google TV, Wi-Fi, HDMI, HDR, 4K, Bluetooth, iPhone, Android, OK (the
   remote's OK button), ./luma.sh home and ./luma.sh restore (commands typed on a computer: copy them exactly, with
   the two spaces around them).
6. **Tone**: address people the way Google's Android TV / Google TV interface does in your language (for example
   German "Sie" or neutral forms as Google uses them, French "vous", Russian «вы» in lower case), and keep it the same
   in every text.
7. **Quotation marks and punctuation** of your language: „…“ (de, cs), « … » (fr), «…» (ru, uk, es, pt-PT, el, it
   may use “…” — follow your usual software style), 「…」 (ja), “…” (zh-CN), "…" (tr, nl, pl uses „…”). Keep the
   ellipsis character "…" where the English has it. "·" is a separator dot: keep it. "→" between menu names: keep it
   (Arabic: use "←", since the reading direction is mirrored).
8. **Voice commands**: quoted phrases that people say to Luma (“Play the latest video from MKBHD”, “Open Netflix”,
   “Louder”, “Pause”, “Volume 20”) must stay in English, inside your quotation marks: Luma's voice understands
   English (and Russian). Russian translations use the Russian commands given in the notes.
9. **Arabic**: the whole interface is mirrored (right to left). "top-right corner" becomes "top-left corner";
   "Move left" moves an app towards the start of the row (right). Use Modern Standard Arabic, Western digits stay as
   they are in placeholders.
10. **Chinese** is Simplified Chinese (zh-CN). **Portuguese** comes twice: pt-BR (Brazil: "tela", "celular",
    "você") and pt-PT (Portugal: "ecrã", "telemóvel", "aplicação", no gerund).
11. Christmas texts: some households celebrate Christmas on January 7 (Orthodox); the texts already handle it. Keep
    the warm, simple holiday tone ("Merry Christmas", "Happy New Year" in your usual greeting forms).
12. Do not translate a key that starts with `@` literally: translate its `english` field.

Run `python3 tools/i18n.py check` after editing: it lists missing texts, broken placeholders and plural forms.
