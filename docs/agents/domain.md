# Domain docs

Single context: one `CONTEXT.md` (glossary) and `docs/adr/` at the repo root, for app, backend and website together.

- Before exploring an area, read `CONTEXT.md` and the ADRs that touch it. Missing files: proceed silently; `/domain-modeling` creates them when a term or decision is resolved.
- Name domain concepts (issue titles, proposals, test names) with the glossary's terms, not synonyms it avoids. A needed concept missing from the glossary is either invented language or a gap to note for `/domain-modeling`.
- If your output contradicts an ADR, say so explicitly ("Contradicts ADR-0001 …, but …") instead of silently overriding it.
- `PRODUCT.md`, `web/PRODUCT.md` and `DESIGN.md` are product and design docs for the `impeccable` skill: read them for product or UI questions, but put no glossary terms or ADRs there.
