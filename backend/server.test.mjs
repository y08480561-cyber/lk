import test from 'node:test';
import assert from 'node:assert/strict';
import { spawn } from 'node:child_process';

function startProxy(extraEnv = {}) {
  const port = 18780 + Math.floor(Math.random() * 1000);
  const child = spawn('node', ['server.mjs'], {
    cwd: new URL('.', import.meta.url),
    env: {
      ...process.env,
      PORT: String(port),
      APP_ACCESS_PASSCODE: 'test-passcode-123',
      SESSION_SIGNING_SECRET: 'test-signing-secret-xyz',
      RATE_LIMIT_WINDOW_MS: '60000',
      RATE_LIMIT_MAX_REQUESTS: '2',
      ...extraEnv,
    },
    stdio: ['ignore', 'pipe', 'pipe'],
  });

  return new Promise((resolve, reject) => {
    const timer = setTimeout(() => reject(new Error('Proxy startup timed out')), 5000);
    child.stdout.on('data', (chunk) => {
      if (chunk.toString().includes('listening')) {
        clearTimeout(timer);
        resolve({ child, baseUrl: `http://127.0.0.1:${port}` });
      }
    });
    child.stderr.on('data', (chunk) => {
      // keep stderr drained
      void chunk;
    });
    child.on('exit', (code) => {
      clearTimeout(timer);
      reject(new Error(`Proxy exited early with code ${code}`));
    });
  });
}

test('TAK1 Backend Proxy enforces auth, unconfigured provider 503, and rate limiting', async () => {
  const { child, baseUrl } = await startProxy({
    GROQ_API_KEY: '',
    OPENROUTER_API_KEY: '',
    OPENAI_API_KEY: '',
    OLLAMA_BASE_URL: '',
    GEMINI_API_KEY: '',
  });

  try {
    // 1. Health reports UNCONFIGURED (503) when no server LLM keys exist
    const healthRes = await fetch(`${baseUrl}/v1/ai/health`);
    assert.equal(healthRes.status, 503);
    const healthBody = await healthRes.json();
    assert.equal(healthBody.status, 'UNCONFIGURED');

    // 2. Unauthenticated chat request -> 401
    const unauthRes = await fetch(`${baseUrl}/v1/ai/chat`, {
      method: 'POST',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify({ provider: 'groq', prompt: 'سلام' }),
    });
    assert.equal(unauthRes.status, 401);

    // 3. Exchange passcode for signed session token
    const badLogin = await fetch(`${baseUrl}/v1/auth/session`, {
      method: 'POST',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify({ passcode: 'wrong' }),
    });
    assert.equal(badLogin.status, 401);

    const loginRes = await fetch(`${baseUrl}/v1/auth/session`, {
      method: 'POST',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify({ passcode: 'test-passcode-123', deviceId: 'test-device' }),
    });
    assert.equal(loginRes.status, 200);
    const { token } = await loginRes.json();
    assert.ok(token && token.includes('.'));

    // 4. Authenticated chat with unconfigured server provider -> 503 SERVER_PROVIDER_UNCONFIGURED
    const req1 = await fetch(`${baseUrl}/v1/ai/chat`, {
      method: 'POST',
      headers: {
        'Content-Type': 'application/json',
        Authorization: `Bearer ${token}`,
      },
      body: JSON.stringify({ provider: 'groq', model: 'llama-3.3-70b-versatile', prompt: 'سلام' }),
    });
    assert.equal(req1.status, 503);
    const body1 = await req1.json();
    assert.equal(body1.error, 'SERVER_PROVIDER_UNCONFIGURED');

    // 5. Second request hits 503 (count=2), third request triggers 429 RATE_LIMITED
    const req2 = await fetch(`${baseUrl}/v1/ai/chat`, {
      method: 'POST',
      headers: {
        'Content-Type': 'application/json',
        Authorization: `Bearer ${token}`,
      },
      body: JSON.stringify({ provider: 'groq', prompt: 'سوال دوم' }),
    });
    assert.equal(req2.status, 503);

    const req3 = await fetch(`${baseUrl}/v1/ai/chat`, {
      method: 'POST',
      headers: {
        'Content-Type': 'application/json',
        Authorization: `Bearer ${token}`,
      },
      body: JSON.stringify({ provider: 'groq', prompt: 'سوال سوم' }),
    });
    assert.equal(req3.status, 429);
    assert.ok(req3.headers.get('retry-after'));
  } finally {
    child.kill('SIGTERM');
  }
});
