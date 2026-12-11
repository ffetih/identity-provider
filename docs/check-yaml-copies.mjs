// The deployment pages show trimmed copies of the YAML in deploy/, with callouts.
// A copy is marked by a block title that is the file's path:
//
//   .deploy/argocd/application.yaml
//   [source,yaml]
//   ----
//   ...
//   ----
//
// This check fails when a copy no longer matches its file: every line of the copy, without its
// callouts (`# <1>`) and without elision lines (`# ...`), must appear in the file, in the same order.
// Lines may be left out of a copy, never changed.
import { readFileSync, readdirSync, statSync } from 'node:fs'
import { join } from 'node:path'

const pages = (dir) => readdirSync(dir).flatMap((name) => {
  const path = join(dir, name)
  return statSync(path).isDirectory() ? pages(path) : path.endsWith('.adoc') ? [path] : []
})

let copies = 0
const failures = []
for (const page of pages('docs/modules')) {
  const lines = readFileSync(page, 'utf8').split('\n')
  for (let i = 0; i < lines.length; i++) {
    const title = lines[i].match(/^\.((?:deploy)\/\S+\.ya?ml)$/)
    if (!title || !/^\[source,yaml/.test(lines[i + 1] ?? '') || lines[i + 2] !== '----') continue
    const end = lines.indexOf('----', i + 3)
    const copy = lines.slice(i + 3, end)
      .map((l) => l.replace(/\s*#?\s*(<\d+>\s*)+$/, '').trimEnd())
      .filter((l) => l !== '' && !/^\s*#\s*\.\.\.$/.test(l))
    const file = readFileSync(title[1], 'utf8').split('\n').map((l) => l.trimEnd())
    let at = 0
    for (const line of copy) {
      const found = file.indexOf(line, at)
      if (found === -1) {
        failures.push(`${page}:${i + 1}: "${line.trim()}" is not in ${title[1]} (in this order)`)
        break
      }
      at = found + 1
    }
    copies++
    i = end
  }
}
for (const failure of failures) console.error(failure)
console.log(`${copies} YAML copies checked, ${failures.length} out of date`)
process.exit(failures.length ? 1 : 0)
