# Nachweise

Hier liegen nur noch Nachweise mit Messwerten, auf die sich Betrieb und offene Tickets stützen (verlinkt aus `docs/hosting.md`). Neue Nachweise stehen in der PR-Beschreibung, Fotos im Projektordner (siehe verify-Skill).

Abnahmen abgeschlossener Features und alle Bildschirmfotos wurden am 26.11.2026 entfernt. Sie liegen in der Git-Historie, letzter Stand `1c4fda6`:

```sh
git show 1c4fda6:docs/evidence/<datei>          # einzelne Datei
git checkout 1c4fda6 -- docs/evidence/<datei>   # wiederherstellen
git ls-tree --name-only 1c4fda6 docs/evidence/  # alle Dateien
```

Entfernte Nachweise:

- `access-protection.md`: Anfragebremse
- `android-bicycle-route.md`: Erster nativer Fahrrad-Durchstich
- `android-place-search.md`: Ortssuche für Start und Ziel
- `android-planning-failures.md`: Fehlgeschlagene Planung verständlich anzeigen und erneut versuchen
- `android-saved-destinations.md`: Favoriten und letzte Ziele
- `data-releases.md`: Datenwechsel und veraltete Fahrpläne
- `design-a.md`: Design-Richtung A „Karte zuerst“
- `endpoints.md`: Start und Ziel auf der Karte
- `map-framing.md`: Kartenausschnitt bei langer Route und Designwechsel
- `navigation-background.md`: Navigation bei ausgeschaltetem Bildschirm
- `navigation-offline.md`: Navigation ohne Netz
- `navigation-reroute.md`: Neuberechnung beim Verlassen der Route
- `navigation-voice.md`: Ansagen und Vibration
- `navigation.md`: Fahrradnavigation mit Abbiegehinweisen
- `own-position.md`: Eigene Position immer als Punkt
- `own-runtime-services.md`: Eigene Karten und Planung ohne fremde Laufzeitdienste
- `private-alpha.md`: Private Android-Alpha – Gesamtabnahme
- `search-suggestions.md`: Suchvorschläge beim Tippen
- `tester-apk.md`: Tester-APK mit eigenem Schlüssel
- `transit-guidance.md`: ÖPNV-Verbindung unterwegs begleiten
