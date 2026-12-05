import { resolve } from 'node:path'

import { checkLogDirectory } from './check-log-directory.js'

const DEFAULT_LOG_DIRECTORY = '../../target/ecs-logs'

const logDirectoryFrom = (args) => {
  const flag = args.indexOf('--logs')
  return resolve(flag === -1 ? DEFAULT_LOG_DIRECTORY : args[flag + 1])
}

const { exitCode, messages } = checkLogDirectory(
  logDirectoryFrom(process.argv.slice(2))
)
const output = exitCode === 0 ? process.stdout : process.stderr

output.write(`${messages.join('\n')}\n`)
process.exit(exitCode)
