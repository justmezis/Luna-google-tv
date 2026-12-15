# Luna TV

Nieoficjalna aplikacja Android TV / Google TV dla Amazon Luna. Uruchamia oficjalnego webowego
klienta Luny (`luna.amazon.pl`) na pełnym ekranie, z obsługą pada, odpornością na awarie
i automatycznymi aktualizacjami z GitHub Releases.

Nie zawiera kodu Amazona. Logujesz się zwykłym kontem Amazon na oficjalnej stronie.

## Obsługa

| Przycisk | Działanie |
|---|---|
| Wstecz (pilot) | otwiera menu aplikacji (bezpieczne w trakcie gry). Można to zmienić w menu |
| Wstecz przytrzymany | zawsze otwiera menu |
| Menu (jeśli pilot ma) | otwiera menu |
| Pad (DualSense/DualShock/Xbox) | trafia bezpośrednio do Luny (Gamepad API) |

Menu: powrót, odświeżenie, **kursor pilota** (przydatny przy logowaniu), region
(pl/de/uk/…), tryb przeglądarki, sprawdzanie aktualizacji, diagnostyka, wylogowanie.

## Co poprawia stabilność

- Podłączenie lub rozłączenie pada nie restartuje aplikacji (`configChanges`).
- Gdy silnik strony padnie albo system go ubije, WebView jest odtwarzany i wczytuje bieżącą stronę.
  Cała aplikacja się nie zamyka.
- Renderer ma wysoki priorytet pamięci, `largeHeap`, ekran nie gaśnie w trakcie gry.
- Po utracie sieci strona przeładowuje się sama, gdy połączenie wróci.
- Dziennik zdarzeń jest dostępny w menu > Diagnostyka (i w `adb logcat -s LunaTV`).

## Budowanie

Wymagane: Android Studio (JDK i SDK). Polecenie:

```powershell
.\build.ps1                      # bieżąca wersja -> dist\<wersja>\
.\build.ps1 -VersionName 1.1.0   # nowa wersja (versionCode +1)
```

Przy pierwszym uruchomieniu skrypt tworzy klucz podpisu `keystore\release.jks` i plik `keystore.properties`.
**Zrób ich kopię zapasową.** Bez tego klucza nie da się wydać aktualizacji, którą Android
zainstaluje na istniejącą aplikację.

## Aktualizacje

1. W `gradle.properties` ustaw `lunatv.updateRepo=wlasciciel/repozytorium`.
2. Zbuduj nową wersję: `.\build.ps1 -VersionName X.Y.Z`.
3. Na GitHubie utwórz release (tag `vX.Y.Z`) i dołącz `luna-tv-X.Y.Z.apk` oraz `update.json` z `dist\X.Y.Z\`.

Aplikacja sprawdza wydania przy starcie i po powrocie do niej (najczęściej co 12 h). Nie robi tego
w trakcie gry na pełnym ekranie. Przy pierwszej aktualizacji Android poprosi o zgodę na instalowanie
z nieznanych źródeł.

## Instalacja na TV (ADB)

```powershell
adb connect <IP_TV>:5555
adb install -r dist\1.0.0\luna-tv-1.0.0.apk
```
