# Localization checklist

Texts live in `app/src/main/res/values/strings.xml` (English) and `values-in/strings.xml` (Bahasa Indonesia).

## Checked by tests on every build

| Check | Where |
| --- | --- |
| Both languages have the same keys | `LocalizationTest`, lint `MissingTranslation` / `ExtraTranslation` |
| No text is empty | `LocalizationTest` |
| Placeholders match in number and type | `LocalizationTest`, lint `StringFormatMatches` |
| Longer texts are not left in English | `LocalizationTest` |
| Every text is used, none is hardcoded in the interface | `LocalizationTest`, lint `HardcodedText` |
| All main screens render in both languages | `ScreensTest`, pictures in `app/build/screenshots` |
| Choosing Indonesian in settings applies the locale | `AppTest`, `AppFlowTest` |

## Check by hand on a phone after changing texts

- [ ] Radio, Devices, Channels, Settings, Diagnostics, Licenses, QR scan and first-run screens in both languages
- [ ] Every dialog and picker
- [ ] Switching the language while the radio is on changes screen and notification
- [ ] The language is kept after closing the app and restarting the phone
- [ ] "System default" follows the phone language; a third language falls back to English
- [ ] Error cards: microphone denied, Wi-Fi off, Bluetooth off, wrong password, channel full
- [ ] Largest font size: nothing important is cut off
- [ ] TalkBack reads the talk button, its state and the member list in the right language

## Adding a language

Add `values-<code>/strings.xml`, list the code in `res/xml/locales_config.xml` and in `localeFilters` in `app/build.gradle.kts`, and add it to the language picker in `SettingsScreen.kt`.
