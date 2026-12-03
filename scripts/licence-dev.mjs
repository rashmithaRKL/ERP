// Development licence tool: `npm run licence:dev -- <keygen|sign|inspect> [options]`.
// Runs lk.dexlanka.erp.licensing.DevLicenceTool (test source set, never shipped) through spring-boot:test-run with the
// test classpath. Keys and licence files go to the git-ignored dev-licensing/ folder at the repository root.
// Development keys only: production installations never trust them. The arguments travel as a JSON array in the
// DEXLANKA_LICENCE_TOOL_ARGS environment variable, so values with spaces need no shell quoting tricks.
import { resolve } from 'node:path';
import { root, spawnMaven } from './maven.mjs';

const args = process.argv.slice(2);
if (!args.includes('--dir')) args.push('--dir', resolve(root, 'dev-licensing'));
const child = spawnMaven(
  [
    '-q',
    '-f',
    'services/erp-api/pom.xml',
    'spring-boot:test-run',
    '-Dspring-boot.run.main-class=lk.dexlanka.erp.licensing.DevLicenceTool',
  ],
  { env: { ...process.env, DEXLANKA_LICENCE_TOOL_ARGS: JSON.stringify(args) } },
);
child.on('error', error => {
  console.error(error.message);
  process.exitCode = 1;
});
child.on('exit', (code, signal) => {
  process.exitCode = code ?? (signal ? 1 : 0);
});
