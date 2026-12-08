# Quervia logo guidelines

## Idea
A transit line starts at a stop, makes a loop and branches off across („quer“). Together this forms a Q. The mark speaks the language of network maps: a single stroke weight, a stop dot, a 45° branch.

## Parts
| File (under `docs/brand/`) | Use |
|---|---|
| `svg/quervia-horizontal.svg` | Main logo: green symbol, dark wordmark |
| `svg/quervia-stacked.svg` | Stacked, for square areas |
| `svg/quervia-symbol.svg` | Symbol alone, from 48 px |
| `svg/quervia-symbol-small.svg` | Small version with a heavier line, for 16–32 px (favicon, launcher) |
| `svg/quervia-wordmark.svg` | Wordmark alone |
| `*-white*.svg` | On dark ground or on green; the white symbol variant has a slightly thinner line |
| `*-black*.svg` | Single colour: stamp, engraving, fax, black-and-white print |

## Colours
| Name | HEX | RGB | CMYK (approx.) | Use |
|---|---|---|---|---|
| Quervia green | `#1F6B4A` | 31 107 74 | 71 0 31 58 | Main colour, app accent light |
| Mint | `#5FC28F` | 95 194 143 | 51 0 26 24 | Symbol on dark ground, app accent dark |
| Ink | `#1B1F1C` | 27 31 28 | 13 0 10 88 | Wordmark, text |
| Deep green | `#174D36` | 23 77 54 | 70 0 30 70 | Dark areas |

The values come from `app/src/main/java/de/quervia/app/ui/Theme.kt`. The CMYK values are calculated only. For print, make a proof and match a Pantone colour with a swatch book.

Contrast (WCAG): green on white 6.4 : 1 · green on `#F6F5F1` 5.9 : 1 · mint on `#121513` 8.4 : 1 · mint on white only 2.2 : 1 (do not use there).

## Clear space
Around the logo keep at least as much space free as the stop dot is wide (≈ 18 % of the symbol height).

## Minimum sizes
- Symbol: 16 px, below 48 px use the small version
- Horizontal: 100 px or 25 mm wide
- Stacked: 64 px or 16 mm wide

## Allowed backgrounds
White, `#F6F5F1`, Quervia green (logo white), deep green and black (logo white or mint). On photos only on calm, sufficiently dark or light areas.

## Not allowed
- Green symbol on black or dark ground (too little contrast; use white or mint instead)
- Distorting, rotating or mirroring (rotated it no longer reads as a Q)
- Outlines, shadows, gradients
- Setting the wordmark in another typeface or moving letters individually
- Changing spacing or proportions in the lockup
- Removing or recolouring the stop dot

## App icon (Android)
- The app uses the adaptive icon (`app/src/main/res/mipmap-anydpi-v26/ic_launcher.xml` with `drawable/ic_launcher_foreground.xml` and `ic_launcher_background.xml`), including `monochrome` for themed icons from Android 13.
- `drawable/ic_launcher.xml` (background and symbol in one) stays for Android Auto.
- The symbol sits inside the 66 dp safe zone.

## Web
`web/public/` holds `favicon.ico`, `favicon.svg` and `apple-touch-icon.png`; the pages include them in the `<head>`. The Play icon (512 px) and feature graphic (1024 × 500) are kept in the project folder under `google-play/`, see [play.md](../play.md).

## Type
The wordmark is built from geometric forms (circles, arcs, lines with round caps). It uses no licensed typeface and can be used freely. For body text a calm grotesque fits, for example the app's system font.

## Open points
- Trademark search (DPMA, EUIPO) and an image search for similar marks have not been done yet.
- Whether the icon looks good on real devices has not been checked yet.
- The tagline „Fahrrad und ÖPNV, ohne Umwege über Google“ in the presentation is a placeholder.
