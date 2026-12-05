---
name: Quervia
description: Ein Liniennetzplan, der erst Farbe bekommt, wenn etwas fährt
colors:
  accent: "#111418"
  on-accent: "#ffffff"
  banner: "#111418"
  ground: "#efefeb"
  surface: "#ffffff"
  text: "#111418"
  muted: "#5a6068"
  line: "#e0e1dd"
  edge: "#c3c6c1"
  control: "#81868d"
  track: "#eeefeb"
  walk: "#8e9399"
  live: "#0a6b35"
  warn: "#b42318"
  warn-surface: "#fbeceb"
  transfer: "#8a4b00"
  transfer-surface: "#fff1dc"
  stop-disc: "#f7d117"
  stop-glyph: "#0a7a3b"
  line-long-distance: "#a3122a"
  line-suburban: "#1f7a3a"
  line-rail: "#006e7a"
  line-subway: "#1456b8"
  line-tram: "#d4007a"
  line-bus: "#7a3fa0"
  line-ferry: "#0a75a3"
  line-other: "#5a6068"
  accent-dark: "#f1f2f3"
  on-accent-dark: "#101316"
  banner-dark: "#2c323a"
  ground-dark: "#101316"
  surface-dark: "#20252b"
  text-dark: "#f1f2f3"
  muted-dark: "#a3a9b0"
  line-dark: "#363c44"
  edge-dark: "#4a515b"
  control-dark: "#6f7680"
  track-dark: "#171b1f"
  walk-dark: "#7d848c"
  live-dark: "#6fd49a"
  warn-dark: "#ff8a7a"
  warn-surface-dark: "#3a2220"
  transfer-dark: "#f5b25a"
  transfer-surface-dark: "#33281a"
typography:
  display-wide:
    fontFamily: "Barlow, system-ui, sans-serif"
    fontSize: "45px"
    fontWeight: 700
    lineHeight: 1.16
    letterSpacing: "0px"
    fontFeature: "tnum"
  display:
    fontFamily: "Barlow, system-ui, sans-serif"
    fontSize: "36px"
    fontWeight: 700
    lineHeight: 1.22
    letterSpacing: "0px"
    fontFeature: "tnum"
  headline:
    fontFamily: "Barlow, system-ui, sans-serif"
    fontSize: "28px"
    fontWeight: 700
    lineHeight: 1.07
    letterSpacing: "0px"
    fontFeature: "tnum"
  headline-small:
    fontFamily: "Barlow, system-ui, sans-serif"
    fontSize: "24px"
    fontWeight: 700
    letterSpacing: "0px"
    fontFeature: "tnum"
  place-name:
    fontFamily: "Barlow, system-ui, sans-serif"
    fontSize: "22px"
    fontWeight: 700
    lineHeight: 1.18
    letterSpacing: "0px"
    fontFeature: "tnum"
  time:
    fontFamily: "Barlow, system-ui, sans-serif"
    fontSize: "18px"
    fontWeight: 700
    letterSpacing: "0px"
    fontFeature: "tnum"
  title:
    fontFamily: "Barlow, system-ui, sans-serif"
    fontSize: "16px"
    fontWeight: 600
    lineHeight: 1.5
    letterSpacing: "0px"
    fontFeature: "tnum"
  body:
    fontFamily: "Barlow, system-ui, sans-serif"
    fontSize: "15px"
    fontWeight: 400
    letterSpacing: "0px"
    fontFeature: "tnum"
  body-small:
    fontFamily: "Barlow, system-ui, sans-serif"
    fontSize: "14px"
    fontWeight: 400
    lineHeight: 1.43
    letterSpacing: "0px"
    fontFeature: "tnum"
  note:
    fontFamily: "Barlow, system-ui, sans-serif"
    fontSize: "13px"
    fontWeight: 400
    letterSpacing: "0px"
    fontFeature: "tnum"
  label:
    fontFamily: "Barlow, system-ui, sans-serif"
    fontSize: "12px"
    fontWeight: 400
    lineHeight: 1.33
    letterSpacing: "0px"
    fontFeature: "tnum"
  line-number:
    fontFamily: "Barlow Semi Condensed, Barlow, system-ui, sans-serif"
    fontSize: "13px"
    fontWeight: 700
    letterSpacing: "0px"
  line-badge:
    fontFamily: "Barlow Semi Condensed, Barlow, system-ui, sans-serif"
    fontSize: "14px"
    fontWeight: 700
    letterSpacing: "0px"
rounded:
  badge: "6px"
  field: "12px"
  here: "14px"
  notice: "18px"
  chip: "20px"
  sheet: "24px"
  button: "26px"
  pill: "999px"
spacing:
  band-gap: "3px"
  xs: "4px"
  sm: "8px"
  md: "12px"
  lg: "16px"
components:
  button-primary:
    backgroundColor: "{colors.accent}"
    textColor: "{colors.on-accent}"
    typography: "{typography.title}"
    rounded: "{rounded.button}"
    height: "52px"
  button-outlined:
    backgroundColor: "{colors.surface}"
    textColor: "{colors.text}"
    rounded: "{rounded.button}"
    height: "52px"
  button-edge:
    backgroundColor: "{colors.surface}"
    textColor: "{colors.text}"
    rounded: "{rounded.chip}"
    padding: "0 14px"
    height: "40px"
  button-round:
    backgroundColor: "{colors.surface}"
    textColor: "{colors.text}"
    rounded: "{rounded.pill}"
    size: "48px"
  locate-button:
    backgroundColor: "{colors.surface}"
    textColor: "{colors.accent}"
    rounded: "{rounded.button}"
    size: "52px"
  chip-quick:
    backgroundColor: "{colors.surface}"
    textColor: "{colors.text}"
    rounded: "{rounded.chip}"
    padding: "10px 14px"
    height: "44px"
  mode-field:
    backgroundColor: "{colors.surface}"
    textColor: "{colors.text}"
    rounded: "{rounded.field}"
    padding: "6px 4px"
    height: "48px"
  mode-field-selected:
    backgroundColor: "{colors.accent}"
    textColor: "{colors.on-accent}"
    rounded: "{rounded.field}"
    height: "48px"
  saved-field:
    backgroundColor: "{colors.surface}"
    textColor: "{colors.text}"
    rounded: "{rounded.field}"
    padding: "6px 14px"
    height: "48px"
  top-bar:
    backgroundColor: "{colors.surface}"
    textColor: "{colors.text}"
    typography: "{typography.title}"
    height: "64px"
  connection-row:
    backgroundColor: "{colors.surface}"
    textColor: "{colors.text}"
    typography: "{typography.time}"
    padding: "10px 16px 12px"
  connection-row-shown:
    backgroundColor: "{colors.track}"
    textColor: "{colors.text}"
    padding: "10px 16px 12px"
  line-pill:
    backgroundColor: "{colors.line-tram}"
    textColor: "#ffffff"
    typography: "{typography.line-number}"
    rounded: "{rounded.pill}"
    padding: "1px 8px"
    height: "22px"
  line-pill-cycle:
    backgroundColor: "{colors.text}"
    textColor: "{colors.surface}"
    typography: "{typography.line-number}"
    rounded: "{rounded.pill}"
    padding: "1px 8px"
    height: "22px"
  line-badge:
    backgroundColor: "{colors.line-tram}"
    textColor: "#ffffff"
    typography: "{typography.line-badge}"
    rounded: "{rounded.badge}"
    padding: "3px 7px"
    height: "24px"
  trip-head:
    backgroundColor: "{colors.line-tram}"
    textColor: "#ffffff"
    padding: "12px 16px 14px"
  guidance-head:
    backgroundColor: "{colors.banner}"
    textColor: "#ffffff"
    typography: "{typography.display}"
    padding: "12px 16px 14px"
  guidance-row:
    backgroundColor: "{colors.surface}"
    textColor: "{colors.text}"
    padding: "8px 16px"
    height: "40px"
  guidance-row-transfer:
    backgroundColor: "{colors.transfer-surface}"
    textColor: "{colors.transfer}"
    padding: "8px 16px"
    height: "40px"
  guidance-message-certain:
    backgroundColor: "{colors.warn-surface}"
    textColor: "{colors.warn}"
    typography: "{typography.title}"
  here-marker:
    backgroundColor: "{colors.accent}"
    textColor: "{colors.on-accent}"
    rounded: "{rounded.here}"
    padding: "6px 10px"
  notice-panel:
    backgroundColor: "{colors.surface}"
    textColor: "{colors.text}"
    rounded: "{rounded.notice}"
  timeline-sheet:
    backgroundColor: "{colors.surface}"
    textColor: "{colors.text}"
    rounded: "{rounded.sheet}"
---

# Design System: Quervia

<!-- Aus dem ausgelieferten Stand gelesen am 02.12.2026 mit `/impeccable document`. Diese Datei ersetzt die Bestandsaufnahme des alten Aussehens (grüner Akzent, Systemschrift) vom 01.12.2026 vollständig. Die Quelle der Werte sind `app/src/main/java/de/quervia/app/ui/Theme.kt` und `LineColors.kt`, für die Website `web/src/theme.css`. Alle px-Angaben im Kopf sind in der App dp bzw. sp. Die Farben mit `-dark` sind die dunklen Gegenstücke derselben Rolle. Die Kartenfarben stehen nur im Kotlin-Code (`WorldStyle.kt`) und im daraus erzeugten `web/src/generated/map-style.json` und deshalb im Text. Am 03.12.2026 mit dem freigegebenen Stand (main d0e74d4) abgeglichen: Schriftstufen, Spalte quer, Begleitung quer, ausgefallene Fahrt, Karte. -->

## Overview

**Creative North Star: "Der Liniennetzplan, der erst Farbe bekommt, wenn du fährst"**

Quervia sieht aus wie ein Netzplan an der Haltestelle: Kartengrau, weiße Flächen, Tinte. Eine Markenfarbe gibt es nicht. Farbe gehört allein dem, was fährt. Solange kein Weg gewählt ist, schweigt die Karte und zeigt nur den eigenen Standort, den Ring für fünf Minuten zu Fuß und die Haltestellen darin als gelbes Schild mit grünem H. Erst die gewählte Verbindung bringt ihre Linienfarben mit, und zwar überall gleich: als Band in der Liste, als Schiene im Verlauf, als Strecke auf der Karte und als Kopf der Begleitung.

Die Flächen liegen nicht über der Karte, sie stehen neben ihr. Oben eine Leiste, unten Liste oder Tafel und der Schalter für die drei Verkehrsmittel am Daumen. Die Karte bekommt den Platz dazwischen und wird nie von einer Fläche verdeckt. Schichten unterscheiden sich durch den Ton und eine Haarlinie, nie durch einen Schatten.

Die Stimmung ist nüchtern und verlässlich wie ein Fahrplanaushang. Zeiten stehen fett und in Tabellenziffern untereinander, Liniennummern in der schmalen fetten Schrift der Schilder. Was nicht fährt und nichts meldet, bleibt Tinte oder Grau.

**Key Characteristics:**
- Kein Markenakzent: `accent` ist die Tinte, in der Bedienelemente gezeichnet sind.
- Farbe nur für Linien, das Haltestellen-H und drei Zustände (pünktlich, Störung, Umstieg).
- Dieselbe Verbindung sieht in Liste, Verlauf, Karte und Begleitung gleich aus.
- Zeilen mit Haarlinien statt Karten, Flächen ohne Schatten.
- Barlow für alles, Barlow Semi Condensed für Liniennummern, Tabellenziffern überall.
- Die Karte liegt neben den Flächen, hochkant dazwischen, quer rechts von einer Spalte.
- Hell und dunkel sind gleichwertig; die Linienfarben bleiben in beiden dieselben.

## Colors

Kartengrau, Weiß und Tinte; dazu kommen nur die Farben der Linien, das Gelb und Grün des Haltestellenschilds und drei Zustandsfarben.

### Primary
- **Tinte** (`accent`, `text`, dunkel `accent-dark`): die Farbe aller Bedienelemente. Trägt den Hauptknopf „Begleiten“, das gewählte Feld im Verkehrsmittel-Schalter, Textknöpfe, Fokus und Cursor, den eigenen Standort und seinen Pfeil, die Radstrecke und den Fußweg. Darauf steht `on-accent`. Im dunklen Design kehrt sich das Paar um: helle Tinte, dunkle Schrift.
- **Kopf** (`banner`, dunkel `banner-dark`): die Fläche des Kopfes, wenn keine Linie ihn färbt, also zu Fuß und mit dem Rad in der Begleitung und über einer Fahrt ohne Fahrzeug. Hell ist sie Tinte, dunkel ein gedämpftes Grau, damit sie nachts nicht blendet. Die Schrift darauf ist immer weiß.

### Secondary
- **Linienfarben**: Wo die Fahrplandaten eine Farbe liefern, gilt diese. Sonst eine Farbe je Fahrzeugart, jede mit weißer Schrift lesbar: Fernverkehr `line-long-distance`, S-Bahn `line-suburban`, übrige Bahn `line-rail`, U-Bahn `line-subway`, Straßenbahn `line-tram`, Bus `line-bus`, Fähre `line-ferry`, alles andere `line-other`. Die Schrift auf einer Linienfarbe ist Weiß oder Tinte, je nachdem, was besser absticht, und hält 4,5:1.
- **Haltestellen-H** (`stop-disc`, `stop-glyph`): gelbe Scheibe mit grünem Rand und grünem H auf der Karte. Tag und Nacht gleich, wie das Schild selbst.

### Tertiary
- **Pünktlich-Grün** (`live`): „pünktlich“ in Liste, Verlauf und Begleitung und der Punkt vor dem Live-Hinweis.
- **Warn-Rot** (`warn` auf `warn-surface`): Verspätung, Ausfall, gestörte Begleitung, abgelaufener Fahrplan. Als Fläche nur hinter einer gescheiterten Planung und hinter einer Störung der Begleitung, die sicher ist (Fahrt fällt aus oder ist verpasst).
- **Umstiegs-Bernstein** (`transfer` auf `transfer-surface`): der knappe oder gefährdete Umstieg und die Umstiegszeile der Begleitung.

### Neutral
- **Kartengrau** (`ground`): der Grund der Karte und der Hintergrund hinter allem.
- **Fläche** (`surface`): Leisten, Listen, Tafeln, die Spalte. Dieselbe Farbe umrandet Strecke, Standort und Halte auf der Karte.
- **Gedämpft** (`muted`): Nebenangaben, Hinweise, Quellen, nicht gewählte Felder, vergangene Halte.
- **Linie** (`line`): die Haarlinie zwischen Zeilen und unter Leisten (1 dp), der Griff des Verlaufs.
- **Kante** (`edge`): der Umriss einer Fläche, die doch einmal auf der Karte liegt (Hinweis, Verlauf), und der feine Rand um eine sehr helle Linienfarbe.
- **Bedienkante** (`control`): der Rand von allem, was man antippt und das nicht gefüllt ist: Felder des Schalters, gespeicherte Ziele, Chips, umrandete Knöpfe, runde Knöpfe. Mindestens 3:1 gegen die Fläche, anders als `line` und `edge`, die nur gliedern.
- **Spur** (`track`): die ruhige Tönung der Zeile, deren Verbindung der Kartenstreifen zeigt, und die Spur der Fortschrittsanzeige.
- **Fußweg-Grau** (`walk`): der Punkt vor dem Hinweis „keine Live-Daten“.

### Karte
Die Karte bleibt nahe an einem Grau (`WorldStyle.kt`): Grund wie `ground`, Gebäude #dddfd9, Straßen fast weiß (#fdfdfc, Hauptstraßen #fafaf6 mit Kante #c6c9c3), Wasser #b8d2e1, Parks #dde6d5, Wald #e0e6d9. Ortsnamen stehen in Tinte mit weißem Hof, Schrift Noto Sans. Ortssymbole sind alle im selben Grau (#737980, Name #4f555c); das Symbol unterscheidet die Art, nicht die Farbe. Blaue Namen gehören Wasser, das als Fläche zu sehen ist; der Name eines Brunnens kommt erst ab Zoom 17 und im Grau der Ortsnamen. Für die Nacht wird jede Farbe einzeln durch ihr dunkles Gegenstück ersetzt (`NIGHT`). Die Website nutzt denselben Stil, erzeugt aus der App.

### Named Rules
**Die Fahr-Farbe-Regel.** Bunt ist nur, was fährt: eine Linie in ihrer Farbe. Dazu das Haltestellen-H und die drei Zustände. Ein Knopf, eine Überschrift oder eine Zierfläche ist nie bunt.

**Die Kanten-Regel.** Eine Linienfarbe, die auf der Fläche verschwinden würde, bekommt eine feine Kante in `edge`: hell unter 3:1 gegen Weiß, dunkel unter 1,5:1 gegen `surface-dark`. Als Schiene oder Halt wird sie dann in Tinte gezeichnet.

**Die Zustand-neben-Linie-Regel.** Auf einer Linienfarbe gibt es kein Rot: Dort wäre es nur eine weitere Linienfarbe. Im farbigen Kopf steht eine Verspätung fett, nicht rot. Rot, Bernstein und Grün stehen auf der Fläche, in einer eigenen Zeile.

**Die Zwei-Designs-Regel.** Jede Rolle hat ein helles und ein dunkles Gegenstück. Farben kommen nur über die Palette (`OpenMaps.colors` in der App, `var(--…)` im Web), nie als fester Wert im Bauteil. Ausnahmen sind die Linienfarben aus den Daten und das Haltestellen-H.

## Typography

**Display Font:** Barlow (mit der App ausgeliefert, im Web vom eigenen Ursprung; Rückfall `system-ui`)
**Body Font:** Barlow, Schnitte 400, 500, 600, 700
**Label/Mono Font:** Barlow Semi Condensed Bold, nur für Liniennummern
**Kartenbeschriftung:** Noto Sans, als Glyphen mit der App ausgeliefert

**Character:** Die Schrift der Verkehrsschilder: schmal, klar, mit Ziffern, die untereinander stehen. Der Ausdruck kommt aus Gewicht und Größe, nicht aus einer zweiten Schriftart.

### Hierarchy
Die Stufen heißen wie in `Theme.kt` (`OpenMaps.type`). Eine Stufe bringt Schrift und Größe; das Gewicht setzt das Bauteil.
- **Display** (`display`, 700, 36 sp; `displayWide`, 45 sp, in der Spalte quer, wo es in eine Zeile passt): die eine Angabe, die jetzt zählt. Dauer der Rad- oder Autoroute, im Kopf der Begleitung die Entfernung bis zur Abbiegung, „in 4 Min.“, „Noch 3 Halte“, „Jetzt aussteigen“.
- **Headline** (`headline`, 700, 28 sp mit 30 sp Zeilenhöhe; `headlineSmall`, 24 sp): Ankunftszeit im Fuß der Begleitung und „Ziel erreicht“ (28 sp), die Zeiten im Kopf der gewählten Fahrt (24 sp).
- **Place name** (`placeName`, 700, 22 sp mit 26 sp Zeilenhöhe): der Name eines Ortes auf seiner Tafel.
- **Time** (`time`, 18 sp): Abfahrt und Ankunft einer Verbindung in der Liste (700); die Zeile unter der großen Angabe im Kopf der Begleitung (500); „Verlauf“; „Ankunft offen“ im Fuß (600, gedämpft).
- **Title** (`title`, 16 sp): die Beschriftung der großen Knöpfe, „Früher“ und „Später“ (600), Halt und Zeit im Verlauf (Zeit 600, Zeilenhöhe 22 sp), die Meldung einer sicheren Störung in der Begleitung (600). Das Ziel in der oberen Leiste hat dieselbe Größe über die Material-Rolle.
- **Body** (`body`, 15 sp, 400 bis 700): Zeilen der Begleitung (500), Ortsnamen in der Suche (600), die erste Linie im Kopf der Fahrt (600), die Meldung einer nur absehbaren Störung (600). Entfernung und Ankunft unter der Dauer auf der Tafel stehen in 16 sp, gedämpft, über die Material-Rolle.
- **Body small** (`bodySmall`, 14 sp): die Arbeitsgröße für Dichtes. Dauer rechts in der Zeile (600), „pünktlich“ und „+12 Min.“ (700), Chips (500), kleine Knöpfe (600), „noch 12 Min.“.
- **Note** (`note`, 13 sp): Hinweise und Warnungen unter einer Zeile, Listenüberschriften, Art und Entfernung eines Treffers.
- **Label** (`label`, 12 sp): Quellen und Fahrplanstand, die Namen im kurzen Halteband. Das Wort im Feld des Schalters („Bahn“, 600, gedämpft) über seiner Dauer (14 sp, 700) und „von Mein Standort“ haben diese Größe über die Material-Rollen. Die Quellenangabe auf der Karte ist mit 10 sp die kleinste Schrift und die einzige Größe, die an der Stelle steht.
- **Line number** (`lineNumber`, Barlow Semi Condensed 700, 13 sp; `lineBadge`, 14 sp im Abzeichen): die Nummer einer Linie auf ihrer Farbe.

### Named Rules
**Die Tabellenziffern-Regel.** Ziffern sind überall gleich breit (`tnum`), denn Zeiten stehen in Listen untereinander. Die Laufweite ist überall 0.

**Die Schild-Regel.** Barlow Semi Condensed steht nur auf einer Linienfarbe oder der Rad-Pille. Kein Fließtext, keine Überschrift, kein Knopf.

**Die Mitwachsen-Regel.** Größen sind sp in der App und rem im Web. Feste Spalten für Zeiten und „pünktlich“ werden in der eigenen Schrift gemessen, nicht in sp oder dp gesetzt, weil Android große Schrift nicht linear vergrößert. Bis Schriftgröße 1,3 bricht alles um oder scrollt; nichts wird abgeschnitten.

**Die Kein-Punkt-am-Zeilenanfang-Regel.** Teile einer Zeile trennt „ · “. Der Leerraum vor dem Punkt bricht nie um, also beginnt keine Zeile mit einem Trennpunkt. Auch „Gleis 2“, „in 6 Min.“, „+1 Min.“ und „1 Umstieg“ brechen nicht in sich um.

Stand heute (#285): Die Stufen stehen als benannte Stile in `Theme.kt` (`OpenMaps.type`: `display`, `displayWide`, `headline`, `headlineSmall`, `placeName` für den Namen auf der Tafel mit 22 sp, `time`, `title`, `body`, `bodySmall` für 14 sp, `note` für 13 sp, `label`, `lineNumber`, `lineBadge`). Leisten, Tafel, Schalter und die Wartezustände im Kopf der Begleitung lesen die Material-Rollen, die `Theme.kt` ebenfalls auf Barlow setzt. Eine Größe an der Stelle steht nur noch in der Quellenangabe der Karte; `TypeStepsTest` hält das fest.

## Layout

Hochkant stehen die Teile übereinander und teilen sich die Höhe, statt sich zu überdecken:

- **Oben** eine Leiste auf `surface`, mindestens 64 dp, mit Haarlinie darunter. Am Start die Suche „Wohin?“ mit Lupe. Nach der Wahl eines Ziels am selben Platz: zurück, das Ziel mit „von …“ darunter, Stern, Tauschen.
- **Dazwischen** die Karte. Am Start und bei Rad und Auto nimmt sie die ganze freie Höhe. Bei Bus und Bahn führt die Liste, und die Karte ist ein Streifen von 160 dp über ihr. Über der gewählten Fahrt bekommt sie etwa 40 % der Höhe.
- **Darunter** die Antwort: die Liste der Verbindungen, oder für Rad und Auto eine Tafel mit Dauer, Entfernung, Ankunft und „Begleiten“ (höchstens 55 % der Höhe).
- **Ganz unten** der Schalter mit drei Feldern, Bahn, Rad, Auto, jedes mit seiner Dauer. Am Start steht an seiner Stelle die Reihe der gespeicherten Ziele in derselben Form.
- **Auf der Karte** liegt nur wenig: rechts unten „Zur Position“ (16 dp vom Rand), links unten die Quellenangabe, am Start eine Zeile Chips.

Quer und breit (ab 600 dp Fensterbreite) steht alles in einer Spalte von 360 dp links, mit senkrechter Haarlinie, und die Karte rechts behält die volle Höhe. Die Spalte hat denselben Aufbau wie das Handy hochkant: Leiste, Inhalt, Schalter. Nur die Suche öffnet sich über die ganze Breite. In der Spalte ist die Höhe knapp, deshalb gilt dort: Die obere Leiste hat genau zwei Zeilen, bei jeder Schriftgröße, das Ziel und darunter „von … · Zustand“ des Ortes; eine eigene Zeile für den Ort gibt es nicht, ein „i“ vor dem Stern öffnet ihn. Die Zeile mit Zeit, „Nur Nahverkehr“ und „Früher“ bleibt eine Zeile und rückt dicht unter die Leiste. Zugesagt ist quer: zwei ganze Verbindungen und die dritte angeschnitten, damit man sieht, dass es weitergeht. Auf einem niedrigen Bildschirm ohne Spalte schrumpft der Kartenstreifen auf 96 dp und die Tafel auf ein Viertel der Höhe.

Die Begleitung hat dieselben drei Zonen: Kopf oben, Zeilen darunter, Fuß unten, die Karte dazwischen. Quer stehen Kopf, Zeilen und Fuß in der Spalte, die Zeilen scrollen zwischen Kopf und Fuß. Kopf und Fuß werden zuerst gemessen und stehen immer ganz; eine Meldung steht fest unter dem Kopf und schiebt den Fuß nie vom Bildschirm. Was dazwischen keinen Platz hat, weicht ganz: keine Zeile bleibt halb zu sehen.

Abstände: 16 dp zum Rand, in Zeilen 10 dp oben und 12 dp unten, 8 dp zwischen Nachbarn, 6 dp zwischen den Feldern des Schalters, 3 dp zwischen den Stücken eines Linienbands. Tippflächen sind mindestens 44 dp hoch, Felder und runde Knöpfe 48 dp, die Hauptknöpfe 52 dp. Eine Zeile, die später lädt (Rad + Bahn), hält ihren Platz in voller Höhe frei, damit die Liste nicht springt. Was auf Antippen aufklappt („Hinweise“), scrollt sich selbst ins Bild, auch quer in der niedrigen Tafel.

Im Web ist es derselbe Aufbau: ab 700 px eine feste Spalte links (23,75 rem, höchstens die halbe Breite) mit der Karte daneben, darunter wie die App hochkant mit Leiste oben, Inhalt und Schalter unten und einem Kartenstreifen von 160 px über den Verbindungen.

## Elevation & Depth

Es gibt keine Schatten, weder in der App noch im Web. Tiefe hat nur zwei Mittel: den Ton (Kartengrau gegen weiße Fläche, `track` für die gezeigte Zeile) und die Linie. Eine Fläche am Bildschirmrand trennt eine Haarlinie in `line` von dem, was an sie grenzt. Eine Fläche, die doch auf der Karte liegt, bekommt einen Umriss von 1 dp in `edge`. Ein Bedienelement auf der Karte bekommt den Rand in `control`.

### Named Rules
**Die Ton-und-Haarlinie-Regel.** Schichten trennen sich durch Ton und eine Linie von 1 dp. Ein Schatten, ein Farbverlauf als Fläche oder eine Unschärfe kommt nicht vor. Die einzige Blende ist das Ausblenden einer Reihe, die seitlich weiterscrollt (die Chips vor „Früher“, 24 dp): Sie zeigt, dass es weitergeht, und trennt keine Schichten. Auch die Zoom-Knöpfe von MapLibre im Web sind dafür auf `box-shadow: none` gesetzt.

**Die Neben-statt-über-Regel.** Inhalt bekommt eine eigene Zone neben der Karte. Auf der Karte liegen nur der Knopf „Zur Position“, die Quellenangabe, am Start die Chips und ein kurzer Hinweis.

## Shapes

Zwei Formen tragen das System. Was fährt, ist eine Pille mit ganz runden Enden: das Stück im Linienband, die Nummer im Kopf. Was man antippt, ist entweder ein Feld mit 12 dp Rundung und Rand (Schalter, gespeicherte Ziele) oder ein Knopf mit ganz runden Enden (Hauptknopf 26 dp bei 52 dp Höhe, Chips und kleine Knöpfe 20 dp bei 40 bis 44 dp, runde Knöpfe 48 und 52 dp). Leisten, Zeilen, Köpfe und die Zeilen der Begleitung sind eckig und reichen über die volle Breite.

Rundungen an Flächen sind die Ausnahme: der Hinweis auf der Karte (18 dp), die Marke „Du bist hier“ (14 dp), das Linienabzeichen und die Quellenangabe (6 dp), der Verlauf in der Begleitung (oben 24 dp, mit Griff 36 × 4 dp).

Symbole sind eigene Linienzeichnungen auf einem 24er-Raster mit 2 Einheiten Strichstärke und runden Enden und Ecken (`Glyphs.kt`), ohne Füllung. Gefüllt ist nur der Stern eines Favoriten. Die App lädt keine Symbolschrift und keine Symbolbibliothek. Die Ortssymbole der Karte liegen auf demselben Raster.

### Named Rules
**Die Band-Regel.** Eine Fahrt ist eine Pille oder ein Balken in ihrer Linienfarbe, eine Radstrecke dasselbe in Tinte, ein Fußweg eine Reihe runder Tintenpunkte. Das gilt im Band der Liste, in der Schiene des Verlaufs (Balken 6 dp) und auf der Karte (Strecke 6 breit mit Rand in Flächenfarbe 10 breit, Fußweg gestrichelt 4 breit).

**Die Halt-Regel.** Ein Halt ist ein weißer Punkt mit Ring: auf der Karte in der Linienfarbe, im Verlauf in Tinte. Ein Umstieg ist eine weiße Kapsel mit Tintenrand um den Halt der Ankunft und den der Abfahrt, auf der Karte wie im Verlauf.

**Die Ring-und-Punkt-Regel.** Der Start ist ein hohler Ring, das Ziel ein gefüllter Punkt, in den Eingabefeldern wie auf der Karte und im Web.

**Die Pfeil-Regel.** Der eigene Standort ist ein Punkt in Tinte mit Rand in Flächenfarbe und durchscheinendem Hof. Sobald es eine Fahrtrichtung gibt, wird daraus ein Pfeil in derselben Farbe mit demselben Rand, flach auf der Karte in Fahrtrichtung gedreht.

**Die Weg-Regel.** Was nicht mehr fährt, ist durchgestrichen und auf 45 % gedämpft (`GONE_ALPHA`): eine ausgefallene Verbindung in der Liste, in der Begleitung die sicher ausgefallene oder verpasste Fahrt samt allem danach, im Band, in der Abfahrtszeile und auf der Karte gleich.

## Components

### Buttons
Ein gefüllter Knopf je Fläche, alles andere hat nur einen Rand.
- **Shape:** ganz runde Enden (26 dp bei mindestens 52 dp Höhe).
- **Primary:** Tinte mit `on-accent`, volle Breite, Symbol 20 dp und Beschriftung 16 sp halbfett („Begleiten“, „Route hierhin“). Er steht am unteren Rand seiner Fläche, von einer Haarlinie abgesetzt.
- **Outlined:** Fläche mit 1 dp Rand in `control`, Text in Tinte („Verbindungen aktualisieren“, „Route neu berechnen“).
- **Edge:** die kleine Form neben einer Meldung, 40 dp hoch, Rundung 20 dp, 14 sp halbfett („Neu berechnen“, „Erneut suchen“). Mehrere stehen nebeneinander, wo sie passen, sonst untereinander über die volle Breite.
- **Text:** nur Tinte, 16 sp halbfett, für Nebenwege („Früher“, „Später“, „Übernehmen“). „Hinweise“ ist gedämpft und klappt Quellen und Stände auf; aufgeklappt scrollen sie ins Bild.
- **Rund:** Kreis mit 1 dp Rand in `control`, 48 dp im Fuß der Begleitung, 52 dp auf der Karte und neben „Route hierhin“. Ist er eingeschaltet (Verlauf offen), werden Rand und Symbol Tinte.
- **Beenden:** ein umrandeter Knopf wie die anderen (48 dp hoch, Rundung 24 dp), nicht rot. Beenden ist keine Gefahr.
- **Focus (Web):** überall ein sichtbarer Umriss von 2 px in Tinte mit 2 px Abstand; `:hover` tönt in `track`.

### Chips
- **Style:** Fläche mit Rand in `control`, Rundung 20 dp, mindestens 44 dp hoch, Symbol 16 dp in Tinte, Text 14 sp mittel. Als Vorschläge am Start („Mein Standort als Start“, Favoriten) und als Zeitwahl („Ab jetzt“ mit Pfeil nach unten). In der Spalte quer stehen Zeitwahl und „Nur Nahverkehr“ in einer Zeile, die seitlich scrollt und vor „Früher“ ausblendet; „Früher“ bleibt rechts stehen.
- **State:** „Nur Nahverkehr“ hat dieselbe Form und zeigt eingeschaltet ein Häkchen; im Web dazu Rand in Tinte auf `track`.

### Verkehrsmittel-Schalter
Drei gleich breite Felder am unteren Rand auf einer Leiste mit Haarlinie (innen 10 dp, Abstand 6 dp). Jedes Feld: Rundung 12 dp, mindestens 48 dp hoch, Rand in `control`, oben das Wort (12 sp, 600, gedämpft), darunter die Dauer (14 sp, 700). Das gewählte Feld ist ganz in Tinte mit `on-accent`. Bis die Antwort da ist, steht „…“, ohne Route „–“; die Dauern dürfen nacheinander erscheinen. Die gespeicherten Ziele am Start haben dieselbe Form, je höchstens 160 dp breit, in einer Reihe, die seitlich scrollt.

### Cards / Containers
- **Leiste:** eckig, `surface`, volle Breite, Haarlinie zur Karte. Oben mindestens 64 dp. Zeile 1 das Ziel (16 sp halbfett), Zeile 2 „von …“ (12 sp, gedämpft). In der Spalte folgt dort nach „ · “ der Zustand des Ortes („Geöffnet“ in `live`, „Bei Ankunft geschlossen“ in `warn`, halbfett) und bleibt immer ganz; wird es eng, verliert zuerst der Start seine Genauigkeit, dann wird er mit „…“ gekürzt. Rechts „i“ (nur in der Spalte, bei einem Ort), Stern, Tauschen.
- **Zeile statt Karte:** Verbindungen, Suchtreffer, gespeicherte Ziele und die Zeilen der Begleitung sind Zeilen über die volle Breite, getrennt durch Haarlinien. In der Suche beginnt die Linie dort, wo der Text beginnt (52 dp).
- **Hinweis auf der Karte:** Fläche, Rundung 18 dp, Umriss in `edge`, Text 13 sp, rechts „OK“.
- **Gescheiterte Planung:** `warn-surface`, Rundung 16 dp, innen 16 dp, Text in `warn`, darunter genau die eine Handlung, die den nächsten Versuch gelingen lässt.
- **Verlauf in der Begleitung:** das einzige Blatt. Oben 24 dp gerundet, Umriss in `edge`, Griff, „Verlauf“ und Schließen-Kreuz, höchstens 55 % der Höhe.

### Inputs / Fields
- **Style:** ohne Rand und ohne Unterstrich in der oberen Leiste; die Beschriftung wandert nach oben („Wohin?“, „Start“, „Ziel · Suche oder Karte“). Vorn Ring für den Start oder Punkt für das Ziel (12 dp), hinten die Lupe. Zwischen den beiden Feldern eine Haarlinie.
- **Focus:** Beschriftung, Cursor und Marke werden Tinte; die Suche öffnet sich als Liste über der Karte.
- **Leer:** Platzhalter „Adresse, Ort oder Haltestelle“; die Lupe ist ausgegraut, bis zwei Zeichen da sind.
- **Über einer Ortsansicht:** Das Feld steht leer („Wohin?“), auch wenn vorher gesucht wurde. Der Name steht einmal, auf der Tafel. Zurück bringt die Suche mit ihren Treffern wieder.
- **Web:** Felder mit Rand in `control` und 12 px Rundung, wo sie nicht in der Leiste stehen.

### Navigation
Es gibt keine Reiterleiste und kein Menü. Zwischen den Verkehrsmitteln wechselt der Schalter am Daumen. Zurück schließt Schicht für Schicht: Ortsansicht, Suche, Felder, Fahrt, Planung, erst dann die App. Der Pfeil zurück steht immer links in der oberen Leiste.

### Verbindungszeile und Linienband
Die Zeile: oben links die Zeiten (18 sp fett), rechts die Dauer (14 sp halbfett); darunter das Linienband und rechts in fester Spalte „pünktlich“ in `live` oder „+12 Min.“ in `warn` (14 sp fett). Darunter bei Bedarf eine Warnung in 13 sp fett: Ausfall in `warn`, gefährdeter Anschluss in `transfer`. Eine ausgefallene Verbindung ist durchgestrichen, ihre Pillen auf 45 % gedämpft. Die Zeile, die der Kartenstreifen zeigt, liegt auf `track`.

Das Band: jede Fahrt eine Pille in ihrer Linienfarbe mit ihrer Nummer (mindestens 22 dp hoch, innen 8 dp), eine Radstrecke eine Tintenpille „Rad“, ein Fußweg runde Tintenpunkte (2,6 dp). Jedes Stück ist so breit wie sein Anteil an der Zeit, eine Pille nie schmaler als ihre Nummer, ein Fußweg nie schmaler als 10 dp, dazwischen 3 dp. Sobald eine Zeile Live-Daten hat, behalten alle die rechte Spalte, damit alle Bänder an derselben Stelle enden. In der Begleitung sitzt auf demselben Band ein Punkt in Tinte mit weißem Ring (16 dp), wo man gerade ist.

### Gewählte Fahrt
Unter der Karte ein Kopf in der Farbe der ersten Linie, eckig, innen 16 dp: die Zeiten (24 sp fett), rechts die Dauer (18 sp fett), darunter „Linie · Richtung“ (15 sp halbfett, hochkant höchstens drei Zeilen, in der Spalte zwei) und eine Zeile, die mit dem Einstieg beginnt: „ab … · 1 Umstieg · pünktlich“ (14 sp). Keine Zeile des Kopfes beginnt mit einem Trennpunkt. Ohne Fahrzeug ist der Kopf `banner`. Darunter der Verlauf als senkrechtes Band: links die Zeiten in einer gemessenen Spalte, in der Mitte die Schiene (28 dp breit, Balken 6 dp, Halt mit Radius 6 dp, Umstiegskapsel), rechts Halt, Gleis und Pünktlichkeit, die Linie als dieselbe Pille wie im Band, Zwischenhalte aufklappbar hinter „3 Halte“. Ein knapper Umstieg steht als Bernstein-Abzeichen (Rundung 6 dp). „Begleiten“ steht fest am unteren Rand. Quer und bei großer Schrift scrollt der Kopf mit dem Band.

### Begleitung
- **Kopf:** eckig über die volle Breite, bis unter die Statusleiste. Zu Fuß und mit dem Rad in `banner` mit einem Symbol (40 dp): die Abbiegung, auf dem Fußweg zur Haltestelle ein gehender Mensch, auf dem Rad das Fahrrad; im Fahrzeug in der Linienfarbe ohne Symbol, denn Farbe und Nummer sagen genug. Groß steht das Eine, das jetzt zählt, darunter in 18 sp, 500 das Wo und Wann, im Fahrzeug mit der Liniennummer als Pille in vertauschten Farben davor. Unter einer sehr hellen Linienfarbe eine Kante in `edge`.
- **Zeilen:** direkt unter dem Kopf, auf der Fläche, mindestens 40 dp, innen 16 × 8 dp, je mit Haarlinie. Was dann kommt („Dann … nach 200 m“, Abfahrt mit Pille und Pünktlichkeit), im Fahrzeug ein kurzes Band der nächsten Halte bis zum Ausstieg (vergangen gefüllt und auf 55 % gedämpft, Ausstieg fett), vor dem Aussteigen die Umstiegszeile auf `transfer-surface`. Eine Fahrt, die sicher ausfällt oder verpasst ist, steht in ihrer Zeile durchgestrichen und gedämpft, ohne Minuten und ohne Pünktlichkeit; ihr Umstieg steht dann auf der Fläche, nicht mehr in Bernstein.
- **Probleme:** stehen immer als eigene Zeile unter dem Kopf, nie im Kopf, mit „Neu berechnen“ daneben. Der Kopf sagt weiter, was zu tun ist. Zwei Stufen: Was sicher ist (Fahrt fällt aus, Anschluss verpasst), steht über die volle Breite auf `warn-surface`, Text in `warn`, 16 sp halbfett; der Knopf daneben bleibt auf der Fläche. Was nur absehbar ist (Verspätung am Ziel, knapper Anschluss), steht auf der Fläche in `warn`, 15 sp halbfett.
- **Fuß:** fest am unteren Rand mit Haarlinie. Über allem das Linienband der ganzen Verbindung mit dem Standort-Punkt, darunter links die Ankunft (28 sp fett) mit „noch 12 Min.“ (14 sp, gedämpft), rechts die runden Knöpfe (Verlauf, Neu berechnen, Ton) und „Beenden“, 8 dp auseinander. Reicht der Platz nicht, brechen die Knöpfe unter die Ankunft um. Solange eine Meldung ihr eigenes „Neu berechnen“ anbietet, lässt der Fuß seines weg: die Handlung steht einmal. Ist eine Fahrt sicher weg, steht statt der Ankunft „Ankunft offen“ (18 sp halbfett, gedämpft, zwei Zeilen), bis eine neue Verbindung übernommen ist, und im Band sind diese Fahrt durchgestrichen und alles danach gedämpft.
- **Karte:** folgt dem Pfeil, geneigt und in Fahrtrichtung gedreht; der Pfeil sitzt im unteren Drittel zwischen Kopf und Fuß. Nach einer Berührung folgt sie erst wieder über „Zur Position“. Solange geführt wird, ist die Karte still: Ortssymbole erscheinen erst ab Zoom 18, Haltestellen bleiben.
- **Quer:** Kopf, Zeilen und Fuß in der Spalte. Eine Meldung steht fest unter dem Kopf, außerhalb der Zeilen, die scrollen; nur wenn sie allein höher ist als ihr Platz, scrollt sie in sich. Wird es eng, weicht zuerst das Linienband im Fuß, wenn dadurch die erste Zeile ganz stehen kann, sonst diese Zeile; Ankunft und „Beenden“ bleiben immer. Die Halte im Fahrzeug stehen dort untereinander an der Schiene mit ihren Zeiten; passen nicht alle, fällt zuerst der vergangene Halt weg, dann falten sich die mittleren zu „4 weitere Halte“, damit nächster Halt und Ausstieg sichtbar bleiben. Eine Haltezeile steht ganz zwischen Kopf (bzw. Meldung) und Fuß oder gar nicht: Bei wenig Platz fallen erst die Halte dazwischen, dann der nächste Halt, zuletzt der Ausstieg weg; der Kopf nennt Ausstieg und Zeit ohnehin.

### Kartenzeichen
Strecke: 6 breit, im Fahrzeug in der Linienfarbe, mit dem Rad und dem Auto in Tinte, mit Rand in Flächenfarbe (10 breit) und runden Enden; Fußwege gestrichelt in Tinte (4 breit). Strecke, Halte und Umstiege liegen unter den Namen der Karte, damit ein Name seine Buchstaben über der Linie behält. Start, Ziel und eigener Standort liegen über allem und halten 12 dp um ihre Mitte frei: Ein Ortsname rückt neben den Punkt oder weicht, statt von ihm angeschnitten zu werden. In der Begleitung stehen eine sicher ausgefallene Fahrt und alles danach mit 45 % Deckkraft, wie im Linienband; der Weg davor bleibt voll. Halte einer Fahrt: weißer Punkt mit Ring in der Linienfarbe. Haltestellen: ab Zoom 14 ein kleiner gelber Punkt, ab Zoom 16 das H (22 dp) mit Namen daneben; die in Gehweite schon ab Zoom 14. Je Haltestelle ein H: Masten, die nach ihrem Steig heißen („Hauptbahnhof A1“), stehen unter dem gemeinsamen Namen. Fünf-Minuten-Ring: 1,5 breit in Tinte bei 35 % Deckkraft, beschriftet „5 Min.“. Ungenauer Standort: Fläche in Tinte bei 12 % statt eines scharfen Punkts.

### Website und Android Auto
- **Website:** dieselbe Palette als `var(--…)`, dieselbe Schrift vom eigenen Ursprung, derselbe Kartenstil, dieselben Bauteile (Schalter, Zeile, Band, Kopf der Fahrt, senkrechtes Band mit Kapsel). Rundungen sind 12 px für Felder und Kästen und ganz rund für Knöpfe und Pillen. Die Website führt nicht, also gibt es dort keinen Kopf und keinen Fuß der Begleitung.
- **Android Auto:** derselbe Kartenstil und dieselbe Palette. Strecke 8 breit mit Rand 12, Ziel als Punkt in Tinte, das Auto als Punkt oder als Pfeil, um die Hälfte größer als auf dem Handy. Haltestellen sind ausgeblendet und Ortssymbole erscheinen erst ab Zoom 18 (dieselbe Schwelle wie in der Begleitung auf dem Handy), damit Straße und Route allein sprechen.

## Do's and Don'ts

### Do:
- **Do** Farbe allein dem geben, was fährt, und sie überall gleich zeigen: Band, Schiene, Strecke, Kopf.
- **Do** Farben nur über die Palette benutzen und jede Fläche hell und dunkel prüfen.
- **Do** Flächen mit Ton und Haarlinie trennen: `line` zwischen Zeilen, `edge` um eine Fläche auf der Karte, `control` um alles, was man antippt.
- **Do** einer sehr hellen oder sehr dunklen Linienfarbe die feine Kante geben und ihre Schrift nach dem besseren Kontrast wählen.
- **Do** neue Inhalte als Zeile, als Zone neben der Karte oder quer in der Spalte unterbringen.
- **Do** je Fläche genau einen gefüllten Knopf in Tinte vorsehen, fest am unteren Rand.
- **Do** Probleme in der Begleitung als eigene Zeile unter den Kopf setzen, mit der einen Handlung daneben.
- **Do** Liniennummern in Barlow Semi Condensed Bold setzen und alle Ziffern als Tabellenziffern.
- **Do** feste Spalten in der eigenen Schrift messen und Platzhalter in voller Zeilenhöhe halten, damit nichts springt und bis Schriftgröße 1,3 nichts abgeschnitten wird.
- **Do** quer jede Zeile ganz zeigen oder gar nicht, und Kopf und Fuß der Begleitung immer ganz.
- **Do** was nicht mehr fährt durchstreichen und auf 45 % dämpfen, in Band, Zeile und Karte gleich.
- **Do** den Leerraum vor einem Trennpunkt und in „Gleis 2“ oder „in 6 Min.“ geschützt setzen.
- **Do** neue Symbole als Linie auf dem 24er-Raster mit 2 Einheiten Strichstärke und runden Enden in `Glyphs.kt` zeichnen.

### Don't:
- **Don't** eine Markenfarbe oder einen bunten Akzent für Knöpfe, Links oder Überschriften einführen.
- **Don't** Schatten, Farbverläufe als Fläche oder Unschärfe verwenden.
- **Don't** Rot, Bernstein oder Pünktlich-Grün auf eine Linienfarbe setzen oder für etwas anderes als ihren Zustand benutzen. „Beenden“ ist nicht rot.
- **Don't** eine Störung in den Kopf der Begleitung schreiben oder eine Ankunftszeit zeigen, die es nicht mehr gibt.
- **Don't** Listen als Karten mit Rundung und Rand bauen.
- **Don't** die Karte mit einer Fläche verdecken oder die Antwort in einer Leiste verstecken, die erst hochgezogen werden muss.
- **Don't** Ortssymbole oder Kartenflächen bunt machen: Die Karte bleibt nahe einem Grau.
- **Don't** Schriften, Symbole, Bilder oder Stile von fremden Servern laden; im Web auch keine Inline-Skripte und Inline-Styles.
