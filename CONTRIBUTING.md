# Contributing to Quervia

Thank you for helping. Bug reports, ideas and pull requests are welcome, in English or German.

## Before you start

- **Bugs:** open an issue with what you did, what you expected and what happened; for routes, the start, destination
  and time. Screenshots help.
- **Larger changes:** open an issue first, so we can agree on the approach before you spend time on it. Quervia has a
  clear product line (see [PRODUCT.md](PRODUCT.md) and [DESIGN.md](DESIGN.md), German): privacy first, own services
  only, no tracking, no accounts.
- **Security problems:** never in a public issue; see [SECURITY.md](SECURITY.md).

## Pull requests

1. Fork, branch from `main`, keep the change focused on one thing.
2. Run the checks that your change touches (see "Checks" in the [README](README.md)); CI runs them again.
3. Changes to the UI or to one of the critical flows in [docs/feature-map.md](docs/feature-map.md) need a test that
   checks what the user sees, and a screenshot in the pull request.
4. Sign off every commit (see below) and open the pull request against `main`.

Tests check behaviour, not just that something loads. Please do not skip or loosen a test to get it green; if a test
is wrong, say why in the pull request.

## Developer Certificate of Origin

Every commit needs a `Signed-off-by` line with your name and e-mail, which `git commit -s` adds. With it you confirm
the [Developer Certificate of Origin 1.1](https://developercertificate.org/): that you wrote the change or may
contribute it, and that it is published under the project's licence (AGPL-3.0).

## How a pull request gets merged

Quervia is developed in an internal repository, and this one is a mirror of it. An accepted pull request is applied
there with you as the author, goes through the internal checks, and comes back here with the next sync, usually
within a day. The pull request is then closed with a link to the commit that contains it. Your authorship stays in
the commit.

## Style

- The formatters decide the layout: ktlint for Kotlin (`./gradlew :app:ktlintFormat`), Biome for the website
  (`npm --prefix web run format`), ruff for Python (`ruff format`). CI checks it, along with their linters and detekt, and runs `mypy` on the gateway modules (`mypy.ini`).
- detekt's baseline (`config/detekt-baseline.xml`) holds findings from before detekt came in. New code passes without
  it; never add a finding there to get a change through.
- Comments in English, user-facing text in German.
- Write a comment only where the code cannot show how or why something is done: a reason, a constraint from outside
  (Android, MapLibre, a data source), a trap that a test once caught. No comments that repeat the code, tell its
  history or point to a ticket.
- Text sizes in the app come from the type steps in `Theme.kt`, colours from the theme, never fixed values.
