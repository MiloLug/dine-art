ICU4J 58.2 as Android 8.1 has it, with newer time zone data: `zoneinfo64.res`, `windowsZones.res`, `timezoneTypes.res`
and `metaZones.res` in `android_icu4j/resources/android/icu/impl/data/icudt58b/` are IANA `2026f`, unmodified, from
<https://github.com/unicode-org/icu-data> at `6eac2f4d349d9f4a0825103bb41845d8e5ab7add`, `tzdata/icunew/2026f/44/be/`
(the folder for ICU 4.4 and newer, big-endian as ICU4J's other data). License: Unicode License V3,
`LICENSE.icu-data`.

| File | SHA-256 |
|---|---|
| `metaZones.res` | `10aeed3fba732fa72dbdc9749d5aff49b693ee67d99cc886f47e56b8599bcac5` |
| `timezoneTypes.res` | `45b047c31724bb750d6855cb6deef7181f27f045b605f8211bb908b545636e48` |
| `windowsZones.res` | `c636d3e9eeba27545b5e3ec873224ed53d1487233f218c48e482567ab96b0c8e` |
| `zoneinfo64.res` | `5c54fde4fee978f2d21b2c375edbf1fae8c2b7d520f9b09c7944a8cedc13c655` |

To update: take the same four files of a newer version folder, all from one commit, change this file, then
`tools/dine linux build art` and `tools/dine ios build-art` in the superproject. The four belong together. ICU's own page:
<https://unicode-org.github.io/icu/userguide/datetime/timezone/>, "Updating the Time Zone Data".
