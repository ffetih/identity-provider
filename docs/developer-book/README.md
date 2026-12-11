# identity-provider: A Brain-Friendly Developer Guide

AsciiDoc developer book: a conversational mental model of the system for contributors.

Read it on the documentation site (`npm run docs`, then the *Developer book* module): that's where
its Mermaid diagrams are drawn and its links to the other modules work. The standalone build below
is an offline or PDF copy; there the diagrams show as their text and cross-module links don't
resolve.

## Render HTML

Requires [Asciidoctor](https://asciidoctor.org/) on your `PATH`:

```bash
# Ruby gem
gem install asciidoctor

# from repo root
asciidoctor -D docs/developer-book/dist docs/developer-book/book.adoc
```

Open `docs/developer-book/dist/book.html`.

### Optional PDF

```bash
gem install asciidoctor-pdf
asciidoctor-pdf -D docs/developer-book/dist docs/developer-book/book.adoc
```

## Layout

```text
book.adoc                 # master document: includes the chapters as one book
README.md                 # this file
../modules/developer-book/pages/    # the chapters, also pages of the documentation site (Antora)
../modules/developer-book/images/   # cover: two planes reaching one identity engine
```

`dist/` is generated output — keep it out of Git if you render locally
(already covered by typical `target/`-style ignores; add `docs/developer-book/dist/`
to `.gitignore` if you want belt-and-suspenders).

## Editing tips

- Prefer short chapters with **Bullet Points** at the end.
- Cross-link ADRs/plan with relative paths from the repo when useful.
- Keep the voice conversational; put normative contracts in the plan (`docs/modules/project/pages/plan.adoc`) and the ADRs.
