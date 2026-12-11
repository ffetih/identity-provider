// The developer book has two bindings: the site's navigation (docs/modules/developer-book/nav.adoc)
// and the standalone book (docs/developer-book/book.adoc), which includes the same pages. The
// chapters themselves exist once; only the two lists of them can drift apart.
//
// This check fails when a chapter page is missing from the navigation, or when the book's includes
// are not the navigation's pages in the same order.
import { readFileSync, readdirSync } from 'node:fs'

const module = 'docs/modules/developer-book'
const nav = [...readFileSync(`${module}/nav.adoc`, 'utf8').matchAll(/xref:([^[\]]+\.adoc)\[/g)]
  .map((m) => m[1])
const book = [...readFileSync('docs/developer-book/book.adoc', 'utf8')
  .matchAll(/^include::\.\.\/modules\/developer-book\/pages\/([^[\]]+\.adoc)\[/gm)]
  .map((m) => m[1])
const pages = readdirSync(`${module}/pages`).filter((name) => name.endsWith('.adoc')).sort()

const failures = []
for (const page of pages) {
  if (!nav.includes(page)) failures.push(`${module}/pages/${page} is not in nav.adoc`)
}
const length = Math.max(nav.length, book.length)
for (let i = 0; i < length; i++) {
  if (nav[i] !== book[i]) {
    failures.push(`chapter ${i + 1}: nav.adoc has ${nav[i] ?? 'nothing'}, book.adoc includes ${book[i] ?? 'nothing'}`)
    break
  }
}
for (const failure of failures) console.error(failure)
console.log(`${nav.length} chapters in the navigation, ${book.length} in the book, ${failures.length} problems`)
process.exit(failures.length ? 1 : 0)
