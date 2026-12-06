import assert from 'node:assert/strict';
import { mkdtemp, rm, writeFile } from 'node:fs/promises';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import { test } from 'node:test';
import { assistantApiEnv } from './assistant-env.mjs';

test('reads quoted assistant options while isolating unrelated .env values', async (t) => {
  const directory = await mkdtemp(join(tmpdir(), 'erp-assistant-env-'));
  t.after(() => rm(directory, { recursive: true, force: true }));
  const file = join(directory, '.env');
  await writeFile(
    file,
    'OPENROUTER_API_KEY="fake-local-key"\nAPP_ASSISTANT_MODEL=google/gemma-4-31b-it:free\nDATABASE_PASSWORD=unrelated\n',
  );
  assert.deepEqual(assistantApiEnv(file, { PATH: 'original' }), {
    PATH: 'original',
    OPENROUTER_API_KEY: 'fake-local-key',
    APP_ASSISTANT_MODEL: 'google/gemma-4-31b-it:free',
  });
  assert.equal(assistantApiEnv(file, { OPENROUTER_API_KEY: '' }).OPENROUTER_API_KEY, '');
  assert.deepEqual(assistantApiEnv(join(directory, 'missing'), { PATH: 'original' }), { PATH: 'original' });
});
