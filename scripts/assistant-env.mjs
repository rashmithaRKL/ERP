import { readFileSync } from 'node:fs';
import { parseEnv } from 'node:util';

const apiOptions = [
  'OPENROUTER_API_KEY',
  'APP_ASSISTANT_MODEL',
  'APP_ASSISTANT_ENABLED',
  'APP_ASSISTANT_LIVE_TENANTS',
];

/** Load only assistant settings for the API. Explicit process values take precedence. */
export function assistantApiEnv(file, inherited = process.env) {
  const env = { ...inherited };
  let settings;
  try {
    settings = parseEnv(readFileSync(file, 'utf8'));
  } catch (error) {
    if (error.code !== 'ENOENT')
      console.warn('The API could not read assistant settings from the local .env file.');
    return env;
  }
  for (const option of apiOptions) {
    if (env[option] === undefined && settings[option] !== undefined) env[option] = settings[option];
  }
  return env;
}
