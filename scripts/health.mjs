import { setTimeout as delay } from 'node:timers/promises';
import { parseArgs } from 'node:util';

const usage = `Usage: node scripts/health.mjs --url <health-url> [--timeout-ms <ms>]
       node scripts/health.mjs --url <health-url> --watch [--timeout-ms <ms>]
                              [--interval-ms <ms>] [--failures <count>]

Check the ERP /api/health endpoint and write JSON to stdout.
Default timeout: 5000 ms. In watch mode, check every 30000 ms after each
response and report an outage after 3 consecutive failures.`;

function positiveInteger(value, name, max) {
  const integer = Number(value);
  if (!/^\d+$/.test(value) || integer < 1 || integer > max) {
    throw new Error(`${name} must be an integer from 1 to ${max}.`);
  }
  return integer;
}

function readOptions() {
  let values;
  try {
    ({ values } = parseArgs({
      options: {
        url: { type: 'string' },
        watch: { type: 'boolean', default: false },
        'timeout-ms': { type: 'string', default: '5000' },
        'interval-ms': { type: 'string' },
        failures: { type: 'string' },
        help: { type: 'boolean', default: false },
      },
    }));
  } catch {
    throw new Error('Invalid command-line options.');
  }
  if (values.help) return { help: true };

  const target = URL.parse(values.url ?? '');
  if (
    !target ||
    !['http:', 'https:'].includes(target.protocol) ||
    target.username ||
    target.password ||
    target.href.includes('?') ||
    target.href.includes('#')
  ) {
    throw new Error('--url requires an HTTP(S) URL without credentials, query or fragment.');
  }
  if (!values.watch && (values['interval-ms'] !== undefined || values.failures !== undefined)) {
    throw new Error('--interval-ms and --failures require --watch.');
  }
  return {
    target,
    watch: values.watch,
    timeoutMs: positiveInteger(values['timeout-ms'], '--timeout-ms', 300_000),
    intervalMs: positiveInteger(values['interval-ms'] ?? '30000', '--interval-ms', 3_600_000),
    failureThreshold: positiveInteger(values.failures ?? '3', '--failures', 100),
  };
}

async function checkHealth(target, timeoutMs) {
  const start = performance.now();
  const result = (status, details) => ({
    status,
    durationMs: Math.round(performance.now() - start),
    ...details,
  });
  const signal = AbortSignal.timeout(timeoutMs);

  try {
    const response = await fetch(target, {
      headers: { Accept: 'application/json', 'Cache-Control': 'no-cache' },
      redirect: 'manual',
      signal,
    });
    if (response.status !== 200) {
      await response.body?.cancel();
      return result('down', { reason: 'http_status', httpStatus: response.status });
    }
    if (!response.body) return result('down', { reason: 'invalid_response' });

    const decoder = new TextDecoder();
    let size = 0;
    let body = '';
    for await (const chunk of response.body) {
      size += chunk.byteLength;
      if (size > 4096) return result('down', { reason: 'invalid_response' });
      body += decoder.decode(chunk, { stream: true });
    }

    let payload;
    try {
      payload = JSON.parse(body + decoder.decode());
    } catch {
      return result('down', { reason: 'invalid_response' });
    }
    if (typeof payload?.status !== 'string') return result('down', { reason: 'invalid_response' });
    if (payload.status === 'UP') return result('up');
    return result('down', { reason: 'unhealthy_status' });
  } catch {
    return result('down', { reason: signal.aborted ? 'timeout' : 'unavailable' });
  }
}

function emit(event, sample, details) {
  console.log(JSON.stringify({ timestamp: new Date().toISOString(), event, ...sample, ...details }));
}

async function watchHealth({ target, timeoutMs, intervalMs, failureThreshold }) {
  let reportedStatus;
  let failures = 0;
  for (;;) {
    const sample = await checkHealth(target, timeoutMs);
    if (sample.status === 'up') {
      failures = 0;
      if (reportedStatus !== 'up') {
        emit(reportedStatus === 'down' ? 'recovery' : 'ready', sample);
        reportedStatus = 'up';
      }
    } else {
      failures += 1;
      if (failures >= failureThreshold && reportedStatus !== 'down') {
        emit('outage', sample, { consecutiveFailures: failures });
        reportedStatus = 'down';
      }
    }
    await delay(intervalMs);
  }
}

let options;
try {
  options = readOptions();
} catch (error) {
  console.error(`${error.message}\n${usage}`);
  process.exitCode = 2;
}

if (options?.help) {
  console.log(usage);
} else if (options?.watch) {
  await watchHealth(options);
} else if (options) {
  const sample = await checkHealth(options.target, options.timeoutMs);
  emit('check', sample);
  process.exitCode = sample.status === 'up' ? 0 : 1;
}
