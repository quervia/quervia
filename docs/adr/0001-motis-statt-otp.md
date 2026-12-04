# 0001: ÖPNV nur mit MOTIS, OTP ist entfernt

Stand: 4.12.2026 · Entscheidung: Niels · Ticket: #325 (Architektur-Check #324)

## Entscheidung

Quervia plant ÖPNV ausschließlich mit MOTIS und Fahrrad ausschließlich mit GraphHopper. Der Gateway kennt OpenTripPlanner (OTP) nicht mehr, `data_release.py` baut nur noch Datenstände für MOTIS mit deutschlandweitem Fahrradgraphen, und der Compose-Dienst `otp` ist entfernt.

## Hintergrund

Seit #37/#91 (26.11.2026) laufen alle Datenstände auf MOTIS. Der OTP-Weg blieb nur, damit ein `rollback` auf einen alten Stand möglich war (#95). Er kostete gut 300 Zeilen im Gateway, eine zweite Bauweise der Fahrt-Antwort neben der MOTIS-Bauweise und eigene Tests. Niels hat am 4.12.2026 entschieden, ihn sofort zu entfernen statt nach zwei Wochen.

## Folgen

- `activate` und `rollback` lehnen einen Stand ab, der nicht `"transitRouter": "motis"` und einen Fahrradgraphen hat. Ein Zurückrollen auf einen OTP-Stand geht nicht mehr.
- Ist doch einmal ein solcher Stand aktiv, antwortet der Gateway auf Planungen mit `routing_unavailable`, statt etwas zu raten.
- Alte OTP-Stände auf dem Server löscht nur Niels bzw. ein Agent nach seinem ausdrücklichen OK; `prune` behält wie bisher den aktiven und den vorigen Stand.
- Zukünftige Architektur-Reviews schlagen keinen zweiten ÖPNV-Router als Ausweichweg vor, solange nichts Neues dafür spricht.
