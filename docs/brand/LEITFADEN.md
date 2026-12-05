# Quervia – Logo-Leitfaden

## Idee
Eine Fahrlinie startet an einer Haltestelle, dreht eine Runde und biegt quer ab. Zusammen ergibt das ein Q. Das Zeichen spricht die Sprache von Liniennetzplänen: eine einzige Strichstärke, ein Haltestellenpunkt, ein 45°-Abzweig.

## Bestandteile
| Datei (unter `docs/brand/`) | Einsatz |
|---|---|
| `svg/quervia-horizontal.svg` | Hauptlogo: Symbol grün, Schriftzug dunkel |
| `svg/quervia-stacked.svg` | Gestapelt, für quadratische Flächen |
| `svg/quervia-symbol.svg` | Symbol allein, ab 48 px |
| `svg/quervia-symbol-small.svg` | Kleinfassung mit kräftigerer Linie, für 16–32 px (Favicon, Launcher) |
| `svg/quervia-wordmark.svg` | Schriftzug allein |
| `*-white*.svg` | Auf dunklem Grund oder auf Grün; die weiße Symbolvariante hat eine leicht dünnere Linie |
| `*-black*.svg` | Einfarbig: Stempel, Gravur, Fax, Schwarz-Weiß-Druck |

## Farben
| Name | HEX | RGB | CMYK (Richtwert) | Einsatz |
|---|---|---|---|---|
| Quervia-Grün | `#1F6B4A` | 31 107 74 | 71 0 31 58 | Hauptfarbe, App-Akzent hell |
| Minze | `#5FC28F` | 95 194 143 | 51 0 26 24 | Symbol auf dunklem Grund, App-Akzent dunkel |
| Tinte | `#1B1F1C` | 27 31 28 | 13 0 10 88 | Schriftzug, Text |
| Tiefgrün | `#174D36` | 23 77 54 | 70 0 30 70 | Dunkle Flächen |

Die Werte stammen aus `app/src/main/java/de/quervia/app/ui/Theme.kt`. Die CMYK-Werte sind rein rechnerisch ermittelt. Für den Druck einen Proof machen und eine Pantone-Farbe mit dem Farbfächer abgleichen.

Kontrast (WCAG): Grün auf Weiß 6,4 : 1 · Grün auf `#F6F5F1` 5,9 : 1 · Minze auf `#121513` 8,4 : 1 · Minze auf Weiß nur 2,2 : 1 (dort nicht verwenden).

## Schutzzone
Rund um das Logo bleibt mindestens so viel Platz frei, wie der Haltestellenpunkt breit ist (≈ 18 % der Symbolhöhe).

## Mindestgrößen
- Symbol: 16 px, unter 48 px die Kleinfassung verwenden
- Horizontal: 100 px bzw. 25 mm breit
- Gestapelt: 64 px bzw. 16 mm breit

## Erlaubte Hintergründe
Weiß, `#F6F5F1`, Quervia-Grün (Logo weiß), Tiefgrün und Schwarz (Logo weiß oder Minze). Auf Fotos nur auf ruhigen, ausreichend dunklen oder hellen Flächen.

## Nicht erlaubt
- Grünes Symbol auf Schwarz oder dunklem Grund (zu wenig Kontrast; stattdessen Weiß oder Minze)
- Verzerren, drehen oder spiegeln (gedreht liest es sich nicht mehr als Q)
- Konturen, Schatten, Verläufe
- Den Schriftzug in einer anderen Schrift setzen oder Buchstaben einzeln verschieben
- Abstände oder Größenverhältnisse im Lockup ändern
- Den Haltestellenpunkt entfernen oder einfärben

## App-Icon (Android)
- Die App nutzt das adaptive Icon (`app/src/main/res/mipmap-anydpi-v26/ic_launcher.xml` mit `drawable/ic_launcher_foreground.xml` und `ic_launcher_background.xml`), inklusive `monochrome` für Themed Icons ab Android 13.
- `drawable/ic_launcher.xml` (Hintergrund und Symbol in einem) bleibt für Android Auto.
- Das Symbol liegt innerhalb der 66-dp-Schutzzone.

## Web
`web/public/` enthält `favicon.ico`, `favicon.svg` und `apple-touch-icon.png`; die Seiten binden sie im `<head>` ein. Play-Symbol (512 px) und Vorstellungsgrafik (1024 × 500) liegen im Projektordner unter `google-play/`, siehe [play.md](../play.md).

## Schrift
Der Schriftzug ist aus geometrischen Formen gebaut (Kreise, Bögen, Linien mit runden Enden). Er nutzt keine lizenzierte Schrift und lässt sich frei verwenden. Für Fließtext passt eine ruhige Grotesk, zum Beispiel die Systemschrift der App.

## Offene Punkte
- Markenrecherche (DPMA, EUIPO) und eine Bildersuche nach ähnlichen Zeichen sind noch nicht gemacht.
- Ob das Icon auf echten Geräten gut aussieht, ist noch nicht geprüft.
- Der Claim „Fahrrad und ÖPNV, ohne Umwege über Google“ in der Präsentation ist ein Platzhalter.
