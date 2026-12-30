"""What NRW's publication of the works off its motorways says about a site, for traffic.py: whether it closes the road, whether it
concerns cars at all, and its text. The publication marks a road closed on one side like one closed altogether, so a
closure also needs the text to say so in a known form, or no lane left. The patterns are read off its delivery of 30.12.2026."""

import math
import re
from datetime import UTC, datetime
from typing import NamedTuple

VOLLSPERRUNG = re.compile(r"vollsperr|\bvsp\b", re.I)
# The towns and municipalities of NRW: a place cannot be told by its form from a word that limits a closure.
PLACE = (
    r"Aachen|Ahaus|Ahlen|Aldenhoven|Alfter|Alpen|Alsdorf|Altena|Altenbeken|Altenberge|Anröchte|Arnsberg|Ascheberg|"
    r"Attendorn|Augustdorf|Bad Berleburg|Bad Driburg|Bad Honnef|Bad Laasphe|Bad Lippspringe|Bad Münstereifel|"
    r"Bad Oeynhausen|Bad Salzuflen|Bad Sassendorf|Bad Wünnenberg|Baesweiler|Balve|Barntrup|Beckum|Bedburg|Bedburg-Hau|"
    r"Beelen|Bergheim|Bergisch Gladbach|Bergkamen|Bergneustadt|Bestwig|Beverungen|Bielefeld|Billerbeck|Blankenheim|"
    r"Blomberg|Bocholt|Bochum|Bonn|Borchen|Borgentreich|Borgholzhausen|Borken|Bornheim|Bottrop|Brakel|Breckerfeld|"
    r"Brilon|Brüggen|Brühl|Burbach|Burscheid|Bönen|Bünde|Büren|Castrop-Rauxel|Coesfeld|Dahlem|Datteln|Delbrück|"
    r"Detmold|Dinslaken|Dormagen|Dorsten|Dortmund|Drensteinfurt|Drolshagen|Duisburg|Dörentrup|Dülmen|Düren|Düsseldorf|"
    r"Eitorf|Elsdorf|Emmerich|Emsdetten|Engelskirchen|Enger|Ennepetal|Ennigerloh|Ense|Erftstadt|Erkelenz|Erkrath|"
    r"Erndtebrück|Erwitte|Eschweiler|Eslohe|Espelkamp|Essen|Euskirchen|Everswinkel|Extertal|Finnentrop|Frechen|"
    r"Freudenberg|Fröndenberg|Gangelt|Geilenkirchen|Geldern|Gelsenkirchen|Gescher|Geseke|Gevelsberg|Gladbeck|Goch|"
    r"Grefrath|Greven|Grevenbroich|Gronau|Gummersbach|Gütersloh|Haan|Hagen|Halle|Hallenberg|Haltern am See|Halver|Hamm|"
    r"Hamminkeln|Harsewinkel|Hattingen|Havixbeck|Heek|Heiden|Heiligenhaus|Heimbach|Heinsberg|Hellenthal|Hemer|Hennef|"
    r"Herdecke|Herford|Herne|Herscheid|Herten|Herzebrock-Clarholz|Herzogenrath|Hiddenhausen|Hilchenbach|Hilden|Hille|"
    r"Holzwickede|Hopsten|Horn-Bad Meinberg|Horstmar|Hörstel|Hövelhof|Höxter|Hückelhoven|Hückeswagen|Hüllhorst|Hünxe|"
    r"Hürtgenwald|Hürth|Ibbenbüren|Inden|Iserlohn|Isselburg|Issum|Jüchen|Jülich|Kaarst|Kalkar|Kall|Kalletal|Kamen|"
    r"Kamp-Lintfort|Kempen|Kerken|Kerpen|Kevelaer|Kierspe|Kirchhundem|Kirchlengern|Kleve|Korschenbroich|Kranenburg|"
    r"Krefeld|Kreuzau|Kreuztal|Köln|Königswinter|Kürten|Ladbergen|Laer|Lage|Langenberg|Langenfeld|Langerwehe|Legden|"
    r"Leichlingen|Lemgo|Lengerich|Lennestadt|Leopoldshöhe|Leverkusen|Lichtenau|Lienen|Lindlar|Linnich|Lippetal|"
    r"Lippstadt|Lohmar|Lotte|Löhne|Lübbecke|Lüdenscheid|Lüdinghausen|Lügde|Lünen|Marienheide|Marienmünster|Marl|"
    r"Marsberg|Mechernich|Meckenheim|Medebach|Meerbusch|Meinerzhagen|Menden|Merzenich|Meschede|Metelen|Mettingen|"
    r"Mettmann|Minden|Moers|Monheim|Monschau|Morsbach|Much|Möhnesee|Mönchengladbach|Mülheim an der Ruhr|Münster|"
    r"Nachrodt-Wiblingwerde|Netphen|Nettersheim|Nettetal|Neuenkirchen|Neuenrade|Neukirchen-Vluyn|Neunkirchen|"
    r"Neunkirchen-Seelscheid|Neuss|Nideggen|Niederkassel|Niederkrüchten|Niederzier|Nieheim|Nordkirchen|Nordwalde|Nottuln|"
    r"Nörvenich|Nümbrecht|Oberhausen|Ochtrup|Odenthal|Oelde|Oer-Erkenschwick|Oerlinghausen|Olfen|Olpe|Olsberg|Ostbevern|"
    r"Overath|Paderborn|Petershagen|Plettenberg|Porta Westfalica|Preußisch Oldendorf|Pulheim|Radevormwald|Raesfeld|Rahden|"
    r"Ratingen|Recke|Recklinghausen|Rees|Reichshof|Reken|Remscheid|Rheda-Wiedenbrück|Rhede|Rheinbach|Rheinberg|Rheine|"
    r"Rheurdt|Rietberg|Roetgen|Rommerskirchen|Rosendahl|Ruppichteroth|Rödinghausen|Rösrath|Rüthen|Saerbeck|Salzkotten|"
    r"Sankt Augustin|Sassenberg|Schalksmühle|Schermbeck|Schieder-Schwalenberg|Schlangen|Schleiden|Schloß Holte-Stukenbrock|"
    r"Schmallenberg|Schwalmtal|Schwelm|Schwerte|Schöppingen|Selfkant|Selm|Senden|Sendenhorst|Siegburg|Siegen|Simmerath|"
    r"Soest|Solingen|Sonsbeck|Spenge|Sprockhövel|Stadtlohn|Steinfurt|Steinhagen|Steinheim|Stemwede|Stolberg|Straelen|"
    r"Sundern|Swisttal|Südlohn|Tecklenburg|Telgte|Titz|Troisdorf|Tönisvorst|Uedem|Unna|Velbert|Velen|Verl|Versmold|"
    r"Vettweiß|Viersen|Vlotho|Voerde|Vreden|Wachtberg|Wachtendonk|Wadersloh|Waldbröl|Waldfeucht|Waltrop|Warburg|"
    r"Warendorf|Warstein|Wassenberg|Weeze|Wegberg|Weilerswist|Welver|Wenden|Werdohl|Werl|Wermelskirchen|Werne|Werther|"
    r"Wesel|Wesseling|Westerkappeln|Wetter|Wettringen|Wickede|Wiehl|Willebadessen|Willich|Wilnsdorf|Windeck|Winterberg|"
    r"Wipperfürth|Witten|Wuppertal|Wülfrath|Würselen|Xanten|Zülpich|Übach-Palenberg"
)
NUMBER = r"[BLK] ?\d+n?"
# Names that end like a street's but are of something beside the road or of one direction are left out.
STREET = (
    r"(?!(?i:fahr|zufahrt|velo|einb|neben|seiten|park|spiel|anlieger|umleitung|gegen|privat|bus(?!ch)|[\w-]*(?:rad|schnell|geh|fuß|über|reit|wander)weg))"
    r"(?:(?:Alte|Neue|Untere|Obere|Große|Kleine) )?"
    r"(?:[A-ZÄÖÜ][\w-]*(?:[Ss]traße|[Ss]tr\.|[Aa]llee|[Gg]asse|[Ww]eg)|(?:[A-ZÄÖÜ]\w*er )?(?:Straße|Str\.|Allee|Gasse|Weg))"
)
OF = r"(?: (?:der|des|einer|eines))?"
WORKS = (
    r"(?i:(?:(?:straßen|brücken?|bauwerks|fahrbahn(?=\w)|decken|kanal(?:isations)?|(?:trink)?wasser|gas|strom|leitung(?:s|en)?|versorgungs"
    r"|haus|anschlüssen?|unterhaltungs|not|kreisverkehrs?|berg|voll|(?:um|aus|neu|ersatzneu|tief)?bau(?:s|es)?|arbeiten|sanierung"
    r"|erneuerung|instandsetzung|umgestaltung|maßnahme|schaden|schäden)-?)+)"
)
# All that a text may consist of when a road is taken as closed. Whatever is not known here may limit the closure.
KNOWN = re.compile(
    r"(?<!\w)(?:"
    rf"(?:unter )?(?:Vollsperrung|VOLLSPERRUNG|vsp\.)(?: der| des)?|{NUMBER}|\({NUMBER}\)|{STREET}|(?:in )?(?:{PLACE})|OD [A-ZÄÖÜ]\w+"
    r"|(?:BA|Bauabschnitt|Abs\.) ?\d+|\d+\. ?(?:BA|Bauabschnitt)"
    r"|(?:ENB )?Brücke über (?:die|den) [A-ZÄÖÜ]\w+|Erneuerung der Fahrbahn"
    rf"|(?:[Gg]rundhafte )?{WORKS}(?: an)?{OF}"
    rf"|(?:wg\.|wegen|aufgrund(?: von)?|infolge){OF}|und|neu verlegen für die Stadtwerke"
    r"|Arbeiten der öffentlichen Versorgungsbetriebe|Arbeiten an Schutzeinrichtungen|Bodenuntersuchungen|Sonstiges)(?!\w)"
)
NAMES_ROAD = re.compile(rf"(?<!\w)(?:{NUMBER}|{STREET})(?!\w)")
# What the road authority adds to the name of a measure: its office or file number.
OFFICE = re.compile(r" +- (?:(?:SM|RNL|Straßen\. ?NRW)(?: RNL)?(?:[ -][A-ZÄÖÜ]\w+){0,2}|\d\d-\d{4}(?:_\w+)?)$")
WEIGHT = re.compile(r"\blkw|\d ?(t|to|tonnen)\b|ablastung", re.I)
# Neither works on the road nor of use to a car.
IDLE = re.compile(r"in planun?g|winterpause", re.I)
# A lane layout in numbers ("1n + 0": one narrowed lane this way, none the other), unlike the name of a standard plan ("C I/5").
LANES_LEFT = re.compile(r"\d")
# An end this many seconds after the report was last written is a placeholder (up to ten years, 30.12.2026).
PLACEHOLDER = 2 * 365 * 24 * 3600
# Shorter names ("Vollsperrung", "2. BA") say too little without the name of the whole measure.
NAMED = 30
# Kinds of works longer than this are notes with names and telephone numbers.
SORT = 60


class Site(NamedTuple):
    """One site of a measure, as published."""

    own: str | None  # its name
    whole: str | None  # the name of the whole measure
    only: bool  # whether the measure has no other site
    sort: str | None  # the kind of works
    layout: str  # the lanes left in both directions
    lanes: str  # a letter per lane from side to side: x closed, u and o open one and the other way, w open to both in turns
    shut: bool  # whether a direction is given as closed for all of its time
    disputed: bool  # whether that is given, but only for another time or without a place
    start: float
    end: float
    written: float  # when the report was last written; these three in epoch seconds

    @property
    def said(self) -> str:
        """What is said of it. The name of the whole measure holds for a site only when there is no other."""
        return ", ".join(name for name in (self.own, self.whole if self.only else None) if name)

    def for_cars(self) -> bool:
        """Whether there are works now that a car may meet, not only a limit for lorries while the lanes stay open."""
        lorries = WEIGHT.search(self.said) and not VOLLSPERRUNG.search(self.said) and not re.search("[xw]", self.lanes)
        return not lorries and not IDLE.search(self.said)

    def closes(self, now: float) -> bool:
        """Whether the site surely closes the road: a direction is given as closed or no lane is left, nothing speaks against it, and
        its name calls it closed; without such a word both must be so. Every text must be known as a whole, also those that do not
        close it. A road wrongly taken as closed is worse than a closure given as a notice."""
        layout, names = self.layout, (self.own, self.whole and OFFICE.sub("", self.whole))
        none_left = layout == "0 + 0" or (not LANES_LEFT.match(layout) and re.fullmatch("[x2]+", self.lanes) is not None)
        if re.search("[uow]", self.lanes) or (LANES_LEFT.match(layout) and layout != "0 + 0") or not (self.shut or none_left):
            return False
        if self.disputed or not all(known(text) for text in (*names, self.sort) if text):
            return False
        placeholder = self.end - self.written > PLACEHOLDER
        if VOLLSPERRUNG.search(self.said):
            return not placeholder or now - self.written <= PLACEHOLDER
        named = NAMES_ROAD.search(self.said) is not None
        return named and self.shut and layout == "0 + 0" and not placeholder and not whole_year(self.start, self.end)

    def text(self, closed: bool) -> str | None:
        """Its own name, and when that is short also the name of the whole measure and the kind of works, unless one is part of
        another. Of a closed road it is the name that says so. The name of a measure with more sites may be another's."""
        own, sort = self.own, self.sort
        whole = self.whole if self.only or not own else None
        if own and whole and closed and len(own) >= NAMED and VOLLSPERRUNG.search(whole) and not VOLLSPERRUNG.search(own):
            return whole
        parts: list[str] = []
        for part in (own, whole, sort if sort and len(sort) <= SORT and sort != "Sonstiges" else None):
            said = ", ".join(parts)
            if part is None or not re.search("[^\\W\\d]", part) or part.lower() in said.lower():
                continue
            if len(said) < NAMED:
                parts = [*(earlier for earlier in parts if earlier.lower() not in part.lower()), part]
        return ", ".join(parts) or None


def known(text: str) -> bool:
    """Whether the text consists only of what is known to leave a closure whole, and calls no more than one road closed."""
    text = " ".join(text.split())
    return len(VOLLSPERRUNG.findall(text)) <= 1 and re.fullmatch('[ ,;:/."-]*', KNOWN.sub(" ", text)) is not None


def whole_year(start: float, end: float) -> bool:
    """Whether it lasts from New Year to New Year's Eve, as measures do that are only planned for some time in that year."""
    if math.inf in (-start, end):
        return False
    # In winter the clocks are an hour ahead of UTC.
    first, last = (datetime.fromtimestamp(value + 3600, UTC) for value in (start, end - 1))
    return (first.month, first.day) == (1, 1) and (last.month, last.day) == (12, 31)
