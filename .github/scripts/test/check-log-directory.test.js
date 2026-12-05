import assert from 'node:assert/strict'
import { mkdtempSync, rmSync, writeFileSync } from 'node:fs'
import { tmpdir } from 'node:os'
import { join } from 'node:path'
import { describe, test } from 'node:test'
import { fileURLToPath } from 'node:url'

import { checkLogDirectory } from '../src/check-log-directory.js'

const KEPT_LINE = JSON.stringify({
  '@timestamp': '2026-12-04T10:00:00.000Z',
  'log.level': 'INFO',
  message: 'Request received',
  'ecs.version': '1.2.0',
  'service.name': 'trade-imports-animals-backend',
  'event.dataset': 'trade-imports-animals-backend',
  url: { path: '/notifications' }
})

const FLAT_KEY_LINE = JSON.stringify({
  ...JSON.parse(KEPT_LINE),
  'http.request.method': 'GET'
})

const directoryHolding = (t, files) => {
  const directory = mkdtempSync(join(tmpdir(), 'ecs-logs-'))
  t.after(() => rmSync(directory, { recursive: true, force: true }))
  for (const [name, text] of Object.entries(files)) {
    writeFileSync(join(directory, name), text)
  }
  return directory
}

describe('checkLogDirectory', () => {
  test('Should pass a directory whose lines CDP keeps whole', (t) => {
    const result = checkLogDirectory(
      directoryHolding(t, { 'unit.log': `${KEPT_LINE}\n` })
    )

    assert.deepEqual(result, {
      exitCode: 0,
      messages: ["1 log lines kept whole by CDP's log pipeline"]
    })
  })

  test('Should fail and name the flat key in the flat-key fixture', () => {
    const fixtures = fileURLToPath(
      new URL('./fixtures/flat-key', import.meta.url)
    )

    const result = checkLogDirectory(fixtures)

    assert.deepEqual(result, {
      exitCode: 1,
      messages: ['flat-key.log:1 "Request received": dropped http.request.method']
    })
  })

  test('Should read only the .log files in the directory', (t) => {
    const directory = directoryHolding(t, {
      'unit.log': `${KEPT_LINE}\n`,
      'notes.txt': `${FLAT_KEY_LINE}\nnot json\n`
    })

    assert.deepEqual(checkLogDirectory(directory), {
      exitCode: 0,
      messages: ["1 log lines kept whole by CDP's log pipeline"]
    })
  })

  test('Should name every failing file in name order', (t) => {
    const directory = directoryHolding(t, {
      'b.log': `${FLAT_KEY_LINE}\n`,
      'a.log': `${FLAT_KEY_LINE}\n`
    })

    assert.deepEqual(checkLogDirectory(directory), {
      exitCode: 1,
      messages: [
        'a.log:1 "Request received": dropped http.request.method',
        'b.log:1 "Request received": dropped http.request.method'
      ]
    })
  })

  test('Should fail when the directory holds no log lines', (t) => {
    const directory = directoryHolding(t, { 'unit.log': '\n' })

    assert.deepEqual(checkLogDirectory(directory), {
      exitCode: 1,
      messages: [`No log lines found in ${directory}`]
    })
  })

  test('Should fail when the directory does not exist', () => {
    const result = checkLogDirectory('/nonexistent/ecs-logs')

    assert.deepEqual(result, {
      exitCode: 1,
      messages: ['No log directory at /nonexistent/ecs-logs']
    })
  })
})
