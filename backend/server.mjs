import http from 'node:http';
import crypto from 'node:crypto';

const PORT = Number(process.env.PORT || 8787);
const RATE_LIMIT_WINDOW_MS = Number(process.env.RATE_LIMIT_WINDOW_MS || 60_000);
const RATE_LIMIT_MAX_REQUESTS = Number(process.env.RATE_LIMIT_MAX_REQUESTS || 20);
const MAX_BODY_BYTES = 128 * 1024;
const SESSION_TTL_SECONDS = 3600;

// Ephemeral fallback secret for HMAC session tokens if SESSION_SIGNING_SECRET isn't set
const runtimeSessionSecret =
  process.env.SESSION_SIGNING_SECRET?.trim() || crypto.randomBytes(32).toString('hex');

const rateLimitBuckets = new Map();

function redactSecrets(text) {
  if (!text) return '';
  return String(text)
    .replace(/(Bearer\s+)[A-Za-z0-9._~+/=-]+/gi, '$1***REDACTED***')
    .replace(/([?&]key=)[^&\s"']+/gi, '$1***REDACTED***')
    .replace(/\b(AIza[0-9A-Za-z_-]{20,}|sk-[0-9A-Za-z_-]{16,}|gsk_[0-9A-Za-z_-]{16,})\b/g, '***REDACTED***');
}

function timingSafeEquals(a, b) {
  const bufA = Buffer.from(String(a), 'utf8');
  const bufB = Buffer.from(String(b), 'utf8');
  if (bufA.length !== bufB.length || bufA.length === 0) return false;
  return crypto.timingSafeEqual(bufA, bufB);
}

function signSessionToken(subject) {
  const payload = Buffer.from(
    JSON.stringify({
      sub: subject,
      exp: Math.floor(Date.now() / 1000) + SESSION_TTL_SECONDS,
    }),
    'utf8'
  ).toString('base64url');
  const sig = crypto
    .createHmac('sha256', runtimeSessionSecret)
    .update(payload)
    .digest('base64url');
  return `${payload}.${sig}`;
}

function verifySessionToken(token) {
  const parts = String(token).split('.');
  if (parts.length !== 2) return null;
  const [payloadB64, sigB64] = parts;
  const expectedSig = crypto
    .createHmac('sha256', runtimeSessionSecret)
    .update(payloadB64)
    .digest('base64url');
  if (!timingSafeEquals(sigB64, expectedSig)) return null;
  try {
    const parsed = JSON.parse(Buffer.from(payloadB64, 'base64url').toString('utf8'));
    if (!parsed.exp || parsed.exp < Math.floor(Date.now() / 1000)) return null;
    return parsed;
  } catch {
    return null;
  }
}

function authenticateClient(req) {
  const authHeader = req.headers.authorization || '';
  if (!authHeader.startsWith('Bearer ')) {
    return { ok: false, reason: 'Missing Bearer authorization token.' };
  }
  const token = authHeader.slice('Bearer '.length).trim();
  if (!token) {
    return { ok: false, reason: 'Empty Bearer token.' };
  }

  const configuredTokens = (process.env.CLIENT_AUTH_TOKENS || '')
    .split(',')
    .map((t) => t.trim())
    .filter(Boolean);

  if (configuredTokens.some((valid) => timingSafeEquals(token, valid))) {
    return { ok: true, clientId: crypto.createHash('sha256').update(token).digest('hex').slice(0, 12) };
  }

  const session = verifySessionToken(token);
  if (session) {
    return { ok: true, clientId: session.sub || 'session-user' };
  }

  return { ok: false, reason: 'Invalid or expired authorization token.' };
}

function checkRateLimit(clientKey) {
  const now = Date.now();
  const windowStart = now - RATE_LIMIT_WINDOW_MS;
  const timestamps = (rateLimitBuckets.get(clientKey) || []).filter((t) => t > windowStart);
  if (timestamps.length >= RATE_LIMIT_MAX_REQUESTS) {
    const retryAfterSec = Math.max(1, Math.ceil((timestamps[0] + RATE_LIMIT_WINDOW_MS - now) / 1000));
    return { allowed: false, retryAfterSec };
  }
  timestamps.push(now);
  rateLimitBuckets.set(clientKey, timestamps);
  return { allowed: true, remaining: RATE_LIMIT_MAX_REQUESTS - timestamps.length };
}

function getUpstreamConfig(providerId, requestedModel) {
  const p = String(providerId || 'groq').toLowerCase().trim();
  switch (p) {
    case 'groq': {
      const key = (process.env.GROQ_API_KEY || '').trim();
      return {
        id: 'groq',
        configured: Boolean(key),
        url: 'https://api.groq.com/openai/v1/chat/completions',
        apiKey: key,
        model: requestedModel || 'llama-3.3-70b-versatile',
        protocol: 'openai',
      };
    }
    case 'openrouter': {
      const key = (process.env.OPENROUTER_API_KEY || '').trim();
      return {
        id: 'openrouter',
        configured: Boolean(key),
        url: 'https://openrouter.ai/api/v1/chat/completions',
        apiKey: key,
        model: requestedModel || 'meta-llama/llama-3.3-70b-instruct:free',
        protocol: 'openai',
      };
    }
    case 'openai': {
      const key = (process.env.OPENAI_API_KEY || '').trim();
      return {
        id: 'openai',
        configured: Boolean(key),
        url: 'https://api.openai.com/v1/chat/completions',
        apiKey: key,
        model: requestedModel || 'gpt-4o-mini',
        protocol: 'openai',
      };
    }
    case 'ollama': {
      const base = (process.env.OLLAMA_BASE_URL || '').trim().replace(/\/+$/, '');
      return {
        id: 'ollama',
        configured: Boolean(base),
        url: base ? `${base}/v1/chat/completions` : '',
        apiKey: '',
        model: requestedModel || 'qwen2.5:7b',
        protocol: 'openai',
      };
    }
    case 'gemini': {
      const key = (process.env.GEMINI_API_KEY || '').trim();
      const model = requestedModel || 'gemini-2.5-flash';
      return {
        id: 'gemini',
        configured: Boolean(key),
        url: `https://generativelanguage.googleapis.com/v1beta/models/${encodeURIComponent(model)}:generateContent?key=${encodeURIComponent(key)}`,
        apiKey: key,
        model,
        protocol: 'gemini',
      };
    }
    default:
      return null;
  }
}

async function readJsonBody(req) {
  const chunks = [];
  let total = 0;
  for await (const chunk of req) {
    total += chunk.length;
    if (total > MAX_BODY_BYTES) {
      throw new Error('PAYLOAD_TOO_LARGE');
    }
    chunks.push(chunk);
  }
  const raw = Buffer.concat(chunks).toString('utf8');
  return raw ? JSON.parse(raw) : {};
}

function sendJson(res, statusCode, body, extraHeaders = {}) {
  res.writeHead(statusCode, {
    'Content-Type': 'application/json; charset=utf-8',
    'X-Content-Type-Options': 'nosniff',
    'Cache-Control': 'no-store',
    ...extraHeaders,
  });
  res.end(JSON.stringify(body));
}

async function forwardToUpstream(cfg, prompt, jsonMode, temperature) {
  if (cfg.protocol === 'openai') {
    const payload = {
      model: cfg.model,
      messages: [{ role: 'user', content: prompt }],
      temperature,
      ...(jsonMode ? { response_format: { type: 'json_object' } } : {}),
    };
    const headers = {
      'Content-Type': 'application/json',
      ...(cfg.apiKey ? { Authorization: `Bearer ${cfg.apiKey}` } : {}),
    };
    const upstreamRes = await fetch(cfg.url, {
      method: 'POST',
      headers,
      body: JSON.stringify(payload),
    });
    const textBody = await upstreamRes.text();
    if (!upstreamRes.ok) {
      return { ok: false, status: upstreamRes.status, error: redactSecrets(textBody.slice(0, 400)) };
    }
    const parsed = JSON.parse(textBody);
    const content = parsed?.choices?.[0]?.message?.content || '';
    return { ok: true, text: content, model: cfg.model, provider: cfg.id };
  }

  // Gemini upstream on server only
  const geminiPayload = {
    contents: [{ role: 'user', parts: [{ text: prompt }] }],
    generationConfig: {
      temperature,
      ...(jsonMode ? { responseMimeType: 'application/json' } : {}),
    },
  };
  const upstreamRes = await fetch(cfg.url, {
    method: 'POST',
    headers: { 'Content-Type': 'application/json' },
    body: JSON.stringify(geminiPayload),
  });
  const textBody = await upstreamRes.text();
  if (!upstreamRes.ok) {
    return { ok: false, status: upstreamRes.status, error: redactSecrets(textBody.slice(0, 400)) };
  }
  const parsed = JSON.parse(textBody);
  const content = parsed?.candidates?.[0]?.content?.parts?.[0]?.text || '';
  return { ok: true, text: content, model: cfg.model, provider: cfg.id };
}

const server = http.createServer(async (req, res) => {
  try {
    const urlPath = (req.url || '/').split('?')[0];

    if (req.method === 'GET' && urlPath === '/v1/ai/health') {
      const providers = ['groq', 'openrouter', 'openai', 'ollama', 'gemini'].reduce((acc, p) => {
        const cfg = getUpstreamConfig(p, '');
        acc[p] = Boolean(cfg?.configured);
        return acc;
      }, {});
      const anyConfigured = Object.values(providers).some(Boolean);
      return sendJson(res, anyConfigured ? 200 : 503, {
        status: anyConfigured ? 'READY' : 'UNCONFIGURED',
        providersConfigured: providers,
        rateLimit: { windowMs: RATE_LIMIT_WINDOW_MS, maxRequests: RATE_LIMIT_MAX_REQUESTS },
      });
    }

    if (req.method === 'POST' && urlPath === '/v1/auth/session') {
      const expectedPasscode = (process.env.APP_ACCESS_PASSCODE || '').trim();
      if (!expectedPasscode) {
        return sendJson(res, 503, { error: 'AUTH_UNCONFIGURED', message: 'Server passcode is not configured.' });
      }
      const body = await readJsonBody(req);
      if (!timingSafeEquals(body?.passcode || '', expectedPasscode)) {
        return sendJson(res, 401, { error: 'UNAUTHORIZED', message: 'Invalid passcode.' });
      }
      const token = signSessionToken(String(body?.deviceId || 'android-client').slice(0, 64));
      return sendJson(res, 200, { token, expiresInSeconds: SESSION_TTL_SECONDS });
    }

    if (req.method === 'POST' && urlPath === '/v1/ai/chat') {
      const auth = authenticateClient(req);
      if (!auth.ok) {
        return sendJson(res, 401, { error: 'UNAUTHORIZED', message: auth.reason });
      }

      const ip = req.headers['x-forwarded-for']?.toString().split(',')[0]?.trim() || req.socket.remoteAddress || 'unknown';
      const rl = checkRateLimit(`${auth.clientId}:${ip}`);
      if (!rl.allowed) {
        return sendJson(
          res,
          429,
          { error: 'RATE_LIMITED', message: 'Too many requests. Please wait before retrying.' },
          { 'Retry-After': String(rl.retryAfterSec) }
        );
      }

      const body = await readJsonBody(req);
      const prompt = typeof body?.prompt === 'string' ? body.prompt.trim() : '';
      if (!prompt || prompt.length > 32_000) {
        return sendJson(res, 400, { error: 'BAD_REQUEST', message: 'Prompt must be between 1 and 32000 characters.' });
      }

      const providerId = body?.provider || 'groq';
      const model = typeof body?.model === 'string' ? body.model.trim() : '';
      const jsonMode = Boolean(body?.jsonMode);
      const rawTemp = Number(body?.temperature);
      const temperature = Number.isFinite(rawTemp) ? Math.min(1.5, Math.max(0.0, rawTemp)) : jsonMode ? 0.1 : 0.65;

      const cfg = getUpstreamConfig(providerId, model);
      if (!cfg) {
        return sendJson(res, 400, { error: 'INVALID_PROVIDER', message: `Unsupported provider: ${providerId}` });
      }
      if (!cfg.configured) {
        return sendJson(res, 503, {
          error: 'SERVER_PROVIDER_UNCONFIGURED',
          message: `Upstream provider '${cfg.id}' is not configured in server environment variables.`,
        });
      }

      const result = await forwardToUpstream(cfg, prompt, jsonMode, temperature);
      if (!result.ok) {
        return sendJson(res, result.status, {
          error: 'UPSTREAM_ERROR',
          provider: cfg.id,
          model: cfg.model,
          message: result.error,
        });
      }

      return sendJson(res, 200, {
        provider: result.provider,
        model: result.model,
        text: result.text,
      });
    }

    return sendJson(res, 404, { error: 'NOT_FOUND' });
  } catch (err) {
    if (err?.message === 'PAYLOAD_TOO_LARGE') {
      return sendJson(res, 413, { error: 'PAYLOAD_TOO_LARGE' });
    }
    console.error('TAK1 Proxy Error:', redactSecrets(err?.message || err));
    return sendJson(res, 500, { error: 'INTERNAL_SERVER_ERROR' });
  }
});

server.listen(PORT, () => {
  console.log(`TAK1 AI Backend Proxy listening on port ${PORT}`);
});
