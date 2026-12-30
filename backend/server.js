"use strict";

const http = require("node:http");

const MAX_BODY_BYTES = 16 * 1024;
const MAX_AUDIO_BYTES = 8 * 1024 * 1024;
const WINDOW_MS = 60_000;
const REQUESTS_PER_WINDOW = 60;

function sendJson(response, status, value) {
  response.writeHead(status, {
    "content-type": "application/json; charset=utf-8",
    "cache-control": "no-store",
    "x-content-type-options": "nosniff",
  });
  response.end(JSON.stringify(value));
}

async function readJson(request) {
  const chunks = [];
  let size = 0;
  for await (const chunk of request) {
    size += chunk.length;
    if (size > MAX_BODY_BYTES) {
      const error = new Error("Request body too large");
      error.statusCode = 413;
      throw error;
    }
    chunks.push(chunk);
  }
  let value;
  try {
    value = JSON.parse(Buffer.concat(chunks).toString("utf8"));
  } catch {
    const error = new Error("Invalid JSON");
    error.statusCode = 400;
    throw error;
  }
  if (!value || typeof value !== "object" || Array.isArray(value)) {
    const error = new Error("Expected a JSON object");
    error.statusCode = 400;
    throw error;
  }
  return value;
}

function createServer({ env = process.env, fetchImpl = fetch } = {}) {
  const requests = new Map();
  return http.createServer(async (request, response) => {
    const url = new URL(request.url, "http://localhost");
    if (request.method === "GET" && url.pathname === "/healthz") {
      return sendJson(response, 200, { status: "ok" });
    }
    if (
      request.method !== "POST" ||
      !["/api/chat", "/api/tts"].includes(url.pathname)
    ) {
      return sendJson(response, 404, { error: "Not found" });
    }
    const now = Date.now();
    const clientIp = request.socket.remoteAddress || "unknown";
    const recent = (requests.get(clientIp) || []).filter(
      (timestamp) => now - timestamp < WINDOW_MS,
    );
    if (recent.length >= REQUESTS_PER_WINDOW) {
      return sendJson(response, 429, { error: "Too many requests" });
    }
    recent.push(now);
    requests.set(clientIp, recent);

    try {
      const input = await readJson(request);
      if (url.pathname === "/api/chat") {
        return await handleChat(response, input, env, fetchImpl);
      }
      return await handleSpeech(response, input, env, fetchImpl);
    } catch (error) {
      if (error.statusCode) {
        return sendJson(response, error.statusCode, { error: error.message });
      }
      console.error("Backend request failed:", error.message);
      if (!response.headersSent) {
        return sendJson(response, 502, { error: "Upstream service unavailable" });
      }
      response.destroy();
    }
  });
}

async function handleChat(response, input, env, fetchImpl) {
  if (!env.AI_API_KEY) {
    return sendJson(response, 503, { error: "AI service is not configured" });
  }
  if (
    !Array.isArray(input.messages) ||
    input.messages.length < 1 ||
    input.messages.length > 20
  ) {
    return sendJson(response, 400, { error: "messages must contain 1 to 20 items" });
  }
  const messages = [];
  for (const message of input.messages) {
    if (
      !message ||
      !["user", "assistant"].includes(message.role) ||
      typeof message.content !== "string" ||
      message.content.trim().length === 0 ||
      message.content.length > 5000
    ) {
      return sendJson(response, 400, { error: "Invalid message" });
    }
    messages.push({ role: message.role, content: message.content.trim() });
  }

  const baseUrl = (env.AI_BASE_URL || "https://api.openai.com/v1").replace(/\/+$/, "");
  const upstream = await fetchImpl(`${baseUrl}/chat/completions`, {
    method: "POST",
    headers: {
      authorization: `Bearer ${env.AI_API_KEY}`,
      "content-type": "application/json",
    },
    body: JSON.stringify({
      model: env.AI_MODEL || "gpt-4o-mini",
      messages: [
        {
          role: "system",
          content: "Ты Kris, персональный русскоязычный голосовой помощник. Отвечай ясно и по существу.",
        },
        ...messages,
      ],
    }),
    signal: AbortSignal.timeout(30_000),
  });
  if (!upstream.ok) {
    console.error("AI provider returned status", upstream.status);
    return sendJson(response, 502, { error: "AI service returned an error" });
  }
  const result = await upstream.json();
  const reply = result?.choices?.[0]?.message?.content;
  if (typeof reply !== "string" || !reply.trim()) {
    return sendJson(response, 502, { error: "AI service returned an invalid response" });
  }
  return sendJson(response, 200, { reply: reply.trim() });
}

async function handleSpeech(response, input, env, fetchImpl) {
  if (!env.FISH_AUDIO_API_KEY || !env.FISH_AUDIO_VOICE_ID) {
    return sendJson(response, 503, { error: "Fish Audio is not configured" });
  }
  if (typeof input.text !== "string" || !input.text.trim() || input.text.length > 5000) {
    return sendJson(response, 400, { error: "text must be 1 to 5000 characters" });
  }

  const upstream = await fetchImpl(
    env.FISH_AUDIO_API_URL || "https://api.fish.audio/v1/tts",
    {
      method: "POST",
      headers: {
        authorization: `Bearer ${env.FISH_AUDIO_API_KEY}`,
        "content-type": "application/json",
        accept: "audio/mpeg",
      },
      body: JSON.stringify({
        text: input.text.trim(),
        reference_id: env.FISH_AUDIO_VOICE_ID,
        format: "mp3",
        mp3_bitrate: 128,
        latency: "normal",
      }),
      signal: AbortSignal.timeout(30_000),
    },
  );
  if (!upstream.ok) {
    console.error("Fish Audio returned status", upstream.status);
    return sendJson(response, 502, { error: "Speech service returned an error" });
  }
  const audio = Buffer.from(await upstream.arrayBuffer());
  if (audio.length === 0 || audio.length > MAX_AUDIO_BYTES) {
    return sendJson(response, 502, { error: "Speech service returned invalid audio" });
  }
  response.writeHead(200, {
    "content-type": "audio/mpeg",
    "content-length": audio.length,
    "cache-control": "no-store",
    "x-content-type-options": "nosniff",
  });
  response.end(audio);
}

if (require.main === module) {
  const port = Number(process.env.PORT || 3000);
  createServer().listen(port, "0.0.0.0", () => {
    console.log(`Kris backend listening on port ${port}`);
  });
}

module.exports = { createServer };
