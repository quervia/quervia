#!/usr/bin/env bash
# Inner loop while iterating: only the changed files, in seconds (Kotlin about half a minute with a warm Gradle daemon).
# Backend: syntax, code style (ruff), types (mypy) and only the test modules that use the changed files. Android: code style (ktlint,
# detekt), compile and the unit tests of the changed classes. Website: code style (Biome), TypeScript types and unit tests.
# Plus the cheap guards of verify.sh (feature map, weakened tests).
# It never replaces .claude/verify.sh before a commit. Same as .claude/verify.sh --fast.
exec "$(dirname "$0")/verify.sh" --fast "$@"
