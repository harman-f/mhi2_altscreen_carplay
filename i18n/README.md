# i18n source files

User-visible texts are kept in German and English everywhere (English is the fallback). The language follows the
platform: the unit menu follows the head-unit language (or the menu override AUTO/de/en), the HTML configurator
follows the browser language unless the user picked one, Home Assistant follows its own language setting.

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
- `en` and `de` are required for every key; further languages are optional.
- Lookup: exact language (`de-AT`), main language (`de`), then `en`.
- `python3 tools/i18n/check_i18n.py` checks these files (and the registries, the catalogs and the configurator
  tables) in CI.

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
