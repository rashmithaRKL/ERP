import assert from 'node:assert/strict';
import { execFile, spawn } from 'node:child_process';
import { once } from 'node:events';
import { createServer } from 'node:http';
import { createInterface } from 'node:readline';
import { test } from 'node:test';
import { promisify } from 'node:util';

const exec = promisify(execFile);
const script = 'scripts/health.mjs';

async function serve(t, handler) {
  const server = createServer(handler);
  server.listen(0, '127.0.0.1');
  t.after(() => {
    server.closeAllConnections();
    return new Promise((resolve) => server.close(resolve));
  });
  await once(server, 'listening');
  return `http://127.0.0.1:${server.address().port}/api/health`;
}

async function run(args) {
  try {
    const { stdout, stderr } = await exec(process.execPath, [script, ...args], { timeout: 5000 });
    return { code: 0, stdout, stderr };
  } catch (error) {
    assert.equal(typeof error.code, 'number', 'expected the CLI to exit before the test timeout');
    return { code: error.code, stdout: error.stdout, stderr: error.stderr };
  }
}

test('one-shot probe accepts an anonymous UP reply', async (t) => {
  let received;
  const target = await serve(t, (request, response) => {
    received = { url: request.url, headers: request.headers };
    response.end('{"status":"UP"}');
  });

  const { code, stdout, stderr } = await run(['--url', target]);
  assert.equal(code, 0);
  assert.equal(stderr, '');
  const result = JSON.parse(stdout);
  assert.equal(result.event, 'check');
  assert.equal(result.status, 'up');
  assert.ok(Number.isFinite(Date.parse(result.timestamp)));
  assert.ok(result.durationMs >= 0);
  assert.equal(received.url, '/api/health');
  assert.equal(received.headers.accept, 'application/json');
  assert.equal(received.headers.cookie, undefined);
  assert.equal(received.headers.authorization, undefined);
});

test('down samples redact replies and do not follow redirects', async (t) => {
  let reply;
  const secret = 'fixture-sensitive-detail';
  const cases = [
    { status: 503, body: secret, reason: 'http_status' },
    { status: 302, body: '', reason: 'http_status' },
    { status: 200, body: '<html>' + secret + '</html>', reason: 'invalid_response' },
    { status: 200, body: 'null', reason: 'invalid_response' },
    { status: 200, body: JSON.stringify({ status: secret }), reason: 'unhealthy_status' },
    {
      status: 200,
      body: JSON.stringify({ status: 'UP', extra: ' '.repeat(4096) }),
      reason: 'invalid_response',
    },
  ];
  let requests = 0;
  const target = await serve(t, (_request, response) => {
    requests += 1;
    if (reply.status === 302) response.setHeader('Location', '/login');
    response.writeHead(reply.status).end(reply.body);
  });

  for (reply of cases) {
    const { code, stdout, stderr } = await run(['--url', target]);
    assert.equal(code, 1);
    assert.equal(stderr, '');
    assert.doesNotMatch(stdout, /fixture-sensitive-detail/);
    const result = JSON.parse(stdout);
    assert.equal(result.status, 'down');
    assert.equal(result.reason, reply.reason);
    assert.equal(result.httpStatus, reply.status === 200 ? undefined : reply.status);
  }
  assert.equal(requests, cases.length);
});

test('the timeout covers receipt of the body and distinguishes transport failure', async (t) => {
  const target = await serve(t, (_request, response) => {
    response.writeHead(200).write('{"status":');
  });
  const timeout = await run(['--url', target, '--timeout-ms', '200']);
  assert.equal(timeout.code, 1);
  assert.equal(JSON.parse(timeout.stdout).reason, 'timeout');

  const refused = await serve(t, (request) => request.socket.destroy());
  const unreachable = await run(['--url', refused]);
  assert.equal(unreachable.code, 1);
  assert.equal(JSON.parse(unreachable.stdout).reason, 'unavailable');
});

test('watch debounces failures and emits one outage and one recovery', { timeout: 10_000 }, async (t) => {
  const replies = ['UP', 'DOWN', 'UP', 'DOWN', 'DOWN', 'DOWN', 'UP'];
  let requests = 0;
  const target = await serve(t, (_request, response) => {
    response.end(JSON.stringify({ status: replies[requests++] ?? 'UP' }));
  });
  const child = spawn(
    process.execPath,
    [script, '--url', target, '--watch', '--interval-ms', '10', '--failures', '2'],
    { stdio: ['ignore', 'pipe', 'inherit'] },
  );
  const closed = once(child, 'close');
  t.after(async () => {
    child.kill();
    await closed;
  });

  const events = [];
  const lines = createInterface({ input: child.stdout });
  for await (const line of lines) {
    const event = JSON.parse(line);
    events.push(event);
    if (event.event === 'recovery') {
      child.kill();
      break;
    }
  }
  assert.deepEqual(
    events.map((result) => result.event),
    ['ready', 'outage', 'recovery'],
  );
  assert.deepEqual(
    events.map((result) => result.status),
    ['up', 'down', 'up'],
  );
  assert.equal(events[1].reason, 'unhealthy_status');
  assert.equal(events[1].consecutiveFailures, 2);
});

test('invalid configuration exits before probing and redacts arguments', async () => {
  const badArgs = [
    ['--url', 'https://user:fixture-sensitive-detail@erp.example.test/api/health'],
    ['--url', 'https://erp.example.test/api/health?fixture-sensitive-detail'],
    ['--fixture-sensitive-detail'],
    ['--url', 'https://erp.example.test/api/health', '--timeout-ms', '0'],
    ['--url', 'https://erp.example.test/api/health', '--failures', '2'],
  ];
  for (const args of badArgs) {
    const { code, stdout, stderr } = await run(args);
    assert.equal(code, 2);
    assert.equal(stdout, '');
    assert.match(stderr, /Usage:/);
    assert.doesNotMatch(stderr, /fixture-sensitive-detail/);
  }
});
