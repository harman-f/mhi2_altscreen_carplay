# i18n source files

User-visible texts are kept in German and English everywhere (English is the fallback). The HTML configurators
additionally speak fr, it, nl, pl, cs, sk, hu and sl (see "Configurator languages"). The language follows the
platform: the unit menu follows the head-unit language (or the menu override AUTO/de/en), the HTML configurator
follows the browser language unless the user picked one in the language selector, Home Assistant follows its own
language setting.

## Format `mibr-i18n/1`

One JSON file per module, `i18n/<module>.json`:

```json
{
  "schema": "mibr-i18n/1",
  "module": "connect",
  "languages": ["en", "de"],
  "strings": {
    "fuel.title":       {"en": "Fuel stations nearby", "de": "Tankstellen in der Umgebung"},
    "fuel.updated_min": {"en": "Updated {n} min ago",  "de": "Stand: vor {n} min"},
    "fuel.count.one":   {"en": "{n} station",          "de": "{n} Tankstelle"},
    "fuel.count.other": {"en": "{n} stations",         "de": "{n} Tankstellen"}
  }
}
```

- Keys are language neutral (`area.name`), never the German text.
- Placeholders are `{name}` and identical in every language; plurals use the suffixes `.one` / `.other`.
- `en` and `de` are required for every key; further languages are optional (a missing translation only warns, the
  placeholders and the number of items of `*.values` lists must match in every language).
- Lookup: exact language (`de-AT`), main language (`de`), then `en`.
- `python3 tools/i18n/check_i18n.py` checks these files (and the registries, the catalogs and the configurator
  tables) in CI.

## Configurator languages

`i18n/configurator.json` holds the texts of both HTML configurators (`tools/menu-editor/`) in ten languages:
`en`, `de` (required) and `fr`, `it`, `nl`, `pl`, `cs`, `sk`, `hu`, `sl`. Key scheme: `ui.<S18 key>` (editor texts),
`help.<n>.title` / `help.<n>.p<m>` (quick manual), `root.title`, `brand.note`, `fn.<id>.title|desc|values` and
`kind.<kind>` (menu catalog texts). A text that differs between the two editors has the suffix `.nav` for the
configurator page.

- **The fr/it/nl/pl/cs/sk/hu/sl texts are machine translations and have not been reviewed by native speakers.**
  The file says so in `machine_translated`/`note`. Corrections are welcome as pull requests against this file.
- `en` and `de` are not edited here: they come from the editors (`S18`, `HELP`, ...) and from the embedded menu
  catalog, which is generated from `modules/*/menu.registry.json`. The menu source and the generated catalogs are not
  touched by the extra languages; the overlay is a separate table.
- `python3 tools/i18n/build_configurator_i18n.py` extracts `en`/`de` from the editors (other languages stay, a
  changed English text marks the key as `stale`) and embeds the extra languages into both pages as
  `<script type="application/json" id="i18nData">`. `--check` (CI) verifies that the embedded copies equal the file and
  that `en`/`de` equal the editors; `--accept-all` clears the stale marks after re-translating.
- `fn.<id>.values` has an English list only here as long as the catalog has no `values_en`; the English list is then
  embedded as well.

## Other text sources

- `modules/*/menu.registry.json`: menu row labels and descriptions (`de`/`en`), choice values in `values` or
  `values_text` + `values_text_en`; generates `MibrI18nTable`, `MibrMenuCatalog` and the configurator catalogs.
- `MibrI18n.STATUS_COPY` (menu Java source): status texts as German/English pairs, still maintained in the source.
  A later step can move them to `i18n/menu-status.json` once a generator exists.

## Language for processes outside the menu

The menu publishes the effective language in RAM, only when it changes:

```
/tmp/mibr-hmi-language
MIBR_HMI_LANGUAGE/1
tag=de_DE            raw system tag, or - (override or unreadable)
effective=de         de or en
source=configuration-manager   override | configuration-manager | fallback
```

An absent file means the menu has not published yet; consumers fall back to English.
