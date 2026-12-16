// The Listen together relay: one room per session, each a Durable Object
// holding the people's WebSockets (hibernating between messages, so a quiet
// room costs nothing). The host's app sends what plays; the relay stamps it
// with its own clock and passes it to everyone else, with the chat. No audio
// goes through here: each listener's app plays the song from YouTube itself.
//
//   GET /            what this is
//   GET /j/<room>    the page Discord's "Listen along" button opens: it hands
//                    the room to the app (native-ytm://join/<room>)
//   GET /ws/<room>   the app's WebSocket into the room
//   GET /d/<account> the app's WebSocket among the other devices signed in to
//                    the same YouTube Music account (<account>: a hash the
//                    apps make of it), to see and control what each plays

import { DurableObject } from "cloudflare:workers";

const ROOM = /^[A-Za-z0-9]{16,32}$/;
const ACCOUNT = /^[a-f0-9]{64}$/;
const VIDEO = /^[A-Za-z0-9_-]{11}$/;
const DOWNLOAD = "https://github.com/WeebRyfried/native-ytm/releases/latest";

/// At most this many in a room, the host among them.
const MOST_PEOPLE = 16;
/// The host may drop out this long (a restart, a network change) before the
/// room closes.
const HOST_GRACE_MS = 60_000;
const CHAT_KEPT = 50;
const CHAT_LONGEST = 500;
/// At most this many devices on one account.
const MOST_DEVICES = 12;
/// What a device plays is passed on up to this size (a song's details).
const STATE_LARGEST = 8_192;

export default {
  async fetch(request, env) {
    const url = new URL(request.url);
    const parts = url.pathname.split("/").filter(Boolean);
    if (parts.length === 0) {
      return new Response("Native YTM's Listen together relay.\n", { headers: { "content-type": "text/plain; charset=utf-8" } });
    }
    const [kind, room] = parts;
    if (parts.length === 2 && kind === "d" && ACCOUNT.test(room)) {
      if (request.headers.get("Upgrade") !== "websocket") {
        return new Response("Expected a WebSocket\n", { status: 426 });
      }
      return env.DEVICES.get(env.DEVICES.idFromName(room)).fetch(request);
    }
    if (parts.length !== 2 || !ROOM.test(room)) {
      return new Response("Not found\n", { status: 404 });
    }
    if (kind === "j") {
      return joinPage(room);
    }
    if (kind === "ws") {
      if (request.headers.get("Upgrade") !== "websocket") {
        return new Response("Expected a WebSocket\n", { status: 426 });
      }
      const stub = env.ROOMS.get(env.ROOMS.idFromName(room));
      return stub.fetch(request);
    }
    return new Response("Not found\n", { status: 404 });
  },
};

function joinPage(room) {
  // `room` is letters and digits only (checked above): safe in the page.
  const app = `native-ytm://join/${room}`;
  const html = `<!doctype html>
<html lang="en"><head><meta charset="utf-8"><meta name="viewport" content="width=device-width,initial-scale=1">
<title>Listen along · Native YTM</title>
<style>
:root{color-scheme:dark;--bg:#0f0f0f;--fg:#f1f1f1;--dim:#aaa;--accent:#ff0033}
body{margin:0;min-height:100vh;display:grid;place-items:center;background:var(--bg);color:var(--fg);font:16px/1.5 system-ui,-apple-system,"Segoe UI",sans-serif}
main{max-width:420px;padding:32px 20px;text-align:center}
h1{font-size:22px;margin:0 0 8px}p{color:var(--dim);margin:0 0 24px}
a.button{display:inline-block;padding:10px 22px;border-radius:999px;background:var(--fg);color:#000;text-decoration:none;font-weight:600;margin:4px}
a.plain{background:transparent;color:var(--fg);border:1px solid #444}
</style></head><body><main>
<h1>Listen along</h1>
<p>Opening Native YTM… If your browser asks, let it open the app.</p>
<a class="button" href="${app}">Open Native YTM</a>
<a class="button plain" href="${DOWNLOAD}">Get Native YTM</a>
<p style="margin-top:24px;font-size:13px">Native YTM is a YouTube Music player for Windows. Once it's installed, this link opens it and joins the session.</p>
</main><script>location.href=${JSON.stringify(app)};</script></body></html>`;
  return new Response(html, { headers: { "content-type": "text/html; charset=utf-8", "cache-control": "no-store" } });
}

/// What a socket carries between messages (it survives hibernation).
/// { id, name, avatar, version, host, status, client, hello, sent: [ms] }

export class Room extends DurableObject {
  async fetch(request) {
    if (this.ctx.getWebSockets().length >= MOST_PEOPLE + 2) {
      return new Response("Full\n", { status: 503 });
    }
    const pair = new WebSocketPair();
    const [client, server] = Object.values(pair);
    this.ctx.acceptWebSocket(server);
    server.serializeAttachment({ id: newId(), hello: false, sent: [] });
    return new Response(null, { status: 101, webSocket: client });
  }

  async webSocketMessage(ws, data) {
    const me = ws.deserializeAttachment();
    if (typeof data !== "string" || data.length > 65_536) {
      return this.refuse(ws, "bad");
    }
    let message;
    try {
      message = JSON.parse(data);
    } catch {
      return this.refuse(ws, "bad");
    }
    // A few messages a second at most; more are dropped.
    const now = Date.now();
    me.sent = (me.sent || []).filter((t) => now - t < 5000);
    if (me.sent.length >= 40) {
      return;
    }
    me.sent.push(now);
    ws.serializeAttachment(me);

    if (!me.hello) {
      if (message.t !== "hello") {
        return this.refuse(ws, "bad");
      }
      return this.hello(ws, me, message);
    }
    switch (message.t) {
      case "ping":
        return send(ws, { t: "pong", c: Number(message.c) || 0, s: Date.now() });
      case "state":
        if (!me.host) return;
        return this.state(message);
      case "queue":
        if (!me.host) return;
        return this.queue(message);
      case "add":
        if (me.host) return;
        return this.add(ws, me, message);
      case "perms":
        if (!me.host) return;
        return this.perms(message);
      case "control":
        if (me.host) return;
        return this.control(ws, me, message);
      case "status":
        me.status = cleanStatus(message.status);
        ws.serializeAttachment(me);
        return this.broadcast({ t: "peer", peer: peerOf(me) });
      case "chat":
        return this.chat(ws, me, message);
      case "kick":
        if (!me.host) return;
        return this.kick(String(message.id || ""));
      case "lock":
        if (!me.host) return;
        await this.ctx.storage.put("locked", !!message.on);
        return this.broadcast({ t: "locked", on: !!message.on });
      case "end":
        if (!me.host) return;
        return this.end("ended");
      default:
        return;
    }
  }

  async hello(ws, me, message) {
    me.name = cleanText(message.name, 32) || "Guest";
    me.avatar = cleanAvatar(message.avatar);
    me.version = cleanVersion(message.version);
    me.client = cleanText(message.client, 64);
    me.status = "joining";
    const hostKey = await this.ctx.storage.get("host_key");
    if (typeof message.host_key === "string" && message.host_key.length >= 16) {
      const hashed = await sha256(message.host_key);
      if (hostKey && hostKey !== hashed) {
        return this.refuse(ws, "taken");
      }
      if (!hostKey) {
        await this.ctx.storage.put("host_key", hashed);
        await this.ctx.storage.put("locked", false);
        await this.ctx.storage.delete("banned");
        await this.ctx.storage.delete("chat");
        await this.ctx.storage.delete("state");
        await this.ctx.storage.delete("queue");
        await this.ctx.storage.delete("perms");
      }
      // Only one host connection: an older one (a dropped connection not
      // yet noticed) goes.
      for (const other of this.people()) {
        if (other.me.host && other.ws !== ws) {
          other.ws.serializeAttachment({ ...other.me, host: false, hello: false });
          try { other.ws.close(4000, "replaced"); } catch {}
        }
      }
      me.host = true;
      me.status = "host";
      await this.ctx.storage.deleteAlarm();
    } else {
      if (!hostKey) {
        return this.refuse(ws, "no_session");
      }
      const banned = (await this.ctx.storage.get("banned")) || [];
      if (me.client && banned.includes(me.client)) {
        return this.refuse(ws, "kicked");
      }
      if (await this.ctx.storage.get("locked")) {
        return this.refuse(ws, "locked");
      }
      if (this.people().length >= MOST_PEOPLE) {
        return this.refuse(ws, "full");
      }
      me.host = false;
    }
    me.hello = true;
    ws.serializeAttachment(me);
    const people = this.people();
    const hostHere = people.some((p) => p.me.host);
    send(ws, {
      t: "welcome",
      you: me.id,
      peers: people.map((p) => peerOf(p.me)),
      state: (await this.ctx.storage.get("state")) || null,
      queue: (await this.ctx.storage.get("queue")) || [],
      perms: (await this.ctx.storage.get("perms")) || null,
      chat: (await this.ctx.storage.get("chat")) || [],
      locked: !!(await this.ctx.storage.get("locked")),
      host_away: !hostHere,
      most: MOST_PEOPLE,
    });
    this.broadcast({ t: "joined", peer: peerOf(me) }, ws);
    if (me.host) {
      this.broadcast({ t: "host_back" }, ws);
    }
  }

  async state(message) {
    const seconds = (v, most) => Math.min(most, Math.max(0, Number(v) || 0));
    const state = {
      track: message.track && typeof message.track === "object" ? message.track : null,
      pos: Math.max(0, Number(message.pos) || 0),
      playing: !!message.playing,
      // The host's crossfade and gap between songs, for listeners to match.
      fade: seconds(message.fade, 12),
      gap: seconds(message.gap, 5),
      at: Date.now(),
    };
    if (JSON.stringify(state).length > 8192) return;
    await this.ctx.storage.put("state", state);
    this.broadcast({ t: "state", ...state });
  }

  /// The host's Up Next as everyone sees it: what plays, then what's next,
  /// each with who added it.
  async queue(message) {
    if (!Array.isArray(message.items)) return;
    const items = message.items.slice(0, 40).filter((i) => i && typeof i === "object" && i.track && typeof i.track === "object").map((i) => ({
      uid: Number.isSafeInteger(i.uid) && i.uid >= 0 ? i.uid : 0,
      track: i.track,
      added_by: cleanText(i.added_by, 32) || null,
      current: !!i.current,
    }));
    if (JSON.stringify(items).length > 48_000) return;
    await this.ctx.storage.put("queue", items);
    this.broadcast({ t: "queue", items });
  }

  /// A listener's song for the host's queue: to the host alone, who adds it.
  async add(ws, me, message) {
    const track = message.track;
    if (!track || typeof track !== "object" || !VIDEO.test(String(track.video_id || "")) || JSON.stringify(track).length > 4096) {
      return;
    }
    const now = Date.now();
    me.adds = (me.adds || []).filter((t) => now - t < 10_000);
    // An album at a time, no more.
    if (me.adds.length >= 30) {
      return send(ws, { t: "error", text: "Slow down a little" });
    }
    me.adds.push(now);
    ws.serializeAttachment(me);
    const out = { t: "add", from: { id: me.id, name: me.name, avatar: me.avatar }, track, next: !!message.next };
    for (const p of this.people()) {
      if (p.me.host) send(p.ws, out);
    }
  }

  /// What the host lets listeners do, for everyone (and latecomers).
  async perms(message) {
    const p = message.perms || {};
    const perms = { add: !!p.add, playback: !!p.playback, queue: !!p.queue };
    await this.ctx.storage.put("perms", perms);
    this.broadcast({ t: "perms", perms });
  }

  /// A listener's command for the host's player: to the host alone, whose
  /// app does it if the listener may.
  async control(ws, me, message) {
    const c = message.cmd || {};
    let cmd;
    if (["play_pause", "next", "previous"].includes(c.do)) cmd = { do: c.do };
    else if (c.do === "seek" && Number.isFinite(c.to) && c.to >= 0) cmd = { do: "seek", to: c.to };
    else if ((c.do === "play" || c.do === "remove") && Number.isSafeInteger(c.uid) && c.uid >= 0) cmd = { do: c.do, uid: c.uid };
    else if (c.do === "move" && Number.isSafeInteger(c.uid) && c.uid >= 0 && (c.before === null || c.before === undefined || (Number.isSafeInteger(c.before) && c.before >= 0)))
      cmd = { do: "move", uid: c.uid, before: Number.isSafeInteger(c.before) ? c.before : null };
    else return;
    const now = Date.now();
    me.controls = (me.controls || []).filter((t) => now - t < 10_000);
    if (me.controls.length >= 20) return;
    me.controls.push(now);
    ws.serializeAttachment(me);
    const out = { t: "control", from: { id: me.id, name: me.name, avatar: me.avatar }, cmd };
    for (const p of this.people()) {
      if (p.me.host) send(p.ws, out);
    }
  }

  async chat(ws, me, message) {
    const text = cleanText(message.text, CHAT_LONGEST);
    if (!text) return;
    // Five lines in five seconds at most.
    const now = Date.now();
    me.chats = (me.chats || []).filter((t) => now - t < 5000);
    if (me.chats.length >= 5) {
      return send(ws, { t: "error", text: "Slow down a little" });
    }
    me.chats.push(now);
    ws.serializeAttachment(me);
    const line = { t: "chat", id: newId(), from: { id: me.id, name: me.name, avatar: me.avatar }, text, ts: now };
    const kept = (await this.ctx.storage.get("chat")) || [];
    kept.push(line);
    await this.ctx.storage.put("chat", kept.slice(-CHAT_KEPT));
    this.broadcast(line);
  }

  async kick(id) {
    for (const p of this.people()) {
      if (p.me.id === id && !p.me.host) {
        if (p.me.client) {
          const banned = (await this.ctx.storage.get("banned")) || [];
          banned.push(p.me.client);
          await this.ctx.storage.put("banned", banned.slice(-200));
        }
        this.refuse(p.ws, "kicked");
      }
    }
  }

  async end(reason) {
    for (const ws of this.ctx.getWebSockets()) {
      send(ws, { t: "closed", reason });
      try { ws.close(1000, reason); } catch {}
    }
    await this.ctx.storage.deleteAlarm();
    await this.ctx.storage.deleteAll();
  }

  async webSocketClose(ws) {
    await this.gone(ws);
  }

  async webSocketError(ws) {
    await this.gone(ws);
  }

  async gone(ws) {
    const me = ws.deserializeAttachment();
    if (!me || !me.hello) return;
    ws.serializeAttachment({ ...me, hello: false });
    this.broadcast({ t: "left", id: me.id }, ws);
    if (me.host) {
      const anotherHost = this.people().some((p) => p.me.host && p.ws !== ws);
      if (!anotherHost) {
        this.broadcast({ t: "host_away" }, ws);
        await this.ctx.storage.setAlarm(Date.now() + HOST_GRACE_MS);
      }
    }
  }

  async alarm() {
    if (!this.people().some((p) => p.me.host)) {
      await this.end("ended");
    }
  }

  /// Everyone said hello and still connected.
  people() {
    const out = [];
    for (const ws of this.ctx.getWebSockets()) {
      const me = ws.deserializeAttachment();
      if (me && me.hello && ws.readyState === 1) out.push({ ws, me });
    }
    return out;
  }

  broadcast(message, except) {
    const text = JSON.stringify(message);
    for (const p of this.people()) {
      if (p.ws !== except) {
        try { p.ws.send(text); } catch {}
      }
    }
  }

  refuse(ws, reason) {
    send(ws, { t: "closed", reason });
    const me = ws.deserializeAttachment();
    if (me && me.hello) {
      ws.serializeAttachment({ ...me, hello: false });
      this.broadcast({ t: "left", id: me.id }, ws);
    }
    try { ws.close(4000, reason); } catch {}
  }
}

/// One account's devices: each app signed in to the account keeps a socket
/// here while it is open (hibernating while quiet), says what it is and what
/// it plays, and passes commands to the others ("pause", "play this here").
/// What each plays is kept only while it is connected; when the last one
/// goes, nothing is left.
export class Devices extends DurableObject {
  async fetch(request) {
    if (this.ctx.getWebSockets().length >= MOST_DEVICES + 2) {
      return new Response("Full\n", { status: 503 });
    }
    const pair = new WebSocketPair();
    const [client, server] = Object.values(pair);
    this.ctx.acceptWebSocket(server);
    server.serializeAttachment({ hello: false, sent: [] });
    return new Response(null, { status: 101, webSocket: client });
  }

  async webSocketMessage(ws, data) {
    const me = ws.deserializeAttachment();
    if (typeof data !== "string" || data.length > 65_536) {
      return this.refuse(ws, "bad");
    }
    let message;
    try {
      message = JSON.parse(data);
    } catch {
      return this.refuse(ws, "bad");
    }
    // A few messages a second at most; more are dropped.
    const now = Date.now();
    me.sent = (me.sent || []).filter((t) => now - t < 5000);
    if (me.sent.length >= 40) {
      return;
    }
    me.sent.push(now);
    ws.serializeAttachment(me);

    if (!me.hello) {
      if (message.t !== "hello") {
        return this.refuse(ws, "bad");
      }
      return this.hello(ws, me, message);
    }
    switch (message.t) {
      case "ping":
        return send(ws, { t: "pong", c: Number(message.c) || 0, s: Date.now() });
      case "state":
        return this.state(me, message);
      case "control":
        return this.control(me, message);
    }
  }

  async hello(ws, me, message) {
    const id = typeof message.id === "string" && /^[A-Za-z0-9-]{8,64}$/.test(message.id) ? message.id : null;
    if (!id) {
      return this.refuse(ws, "bad");
    }
    // The same device again (a dropped connection not yet noticed): the
    // older one goes.
    for (const other of this.devices()) {
      if (other.me.id === id && other.ws !== ws) {
        other.ws.serializeAttachment({ ...other.me, hello: false });
        try { other.ws.close(4000, "replaced"); } catch {}
      }
    }
    if (this.devices().length >= MOST_DEVICES) {
      return this.refuse(ws, "full");
    }
    me.id = id;
    me.name = cleanText(message.name, 40) || "Device";
    me.kind = ["computer", "phone", "tablet"].includes(message.kind) ? message.kind : "computer";
    me.version = cleanVersion(message.version);
    me.hello = true;
    ws.serializeAttachment(me);
    await this.ctx.storage.delete("state:" + id);
    const others = this.devices().filter((d) => d.ws !== ws);
    const states = await this.ctx.storage.get(others.map((d) => "state:" + d.me.id));
    send(ws, {
      t: "welcome",
      you: id,
      devices: others.map((d) => deviceOf(d.me, states.get("state:" + d.me.id))),
    });
    this.broadcast({ t: "joined", device: deviceOf(me, null) }, ws);
  }

  /// What a device plays: kept, and passed to the others with the relay's
  /// clock, so they can tell where it is since.
  async state(me, message) {
    const track = message.track && typeof message.track === "object" && JSON.stringify(message.track).length <= STATE_LARGEST ? message.track : null;
    const state = {
      track,
      pos: Math.max(0, Number(message.pos) || 0),
      playing: !!message.playing,
      volume: Math.min(1, Math.max(0, Number(message.volume) || 0)),
      shuffle: !!message.shuffle,
      repeat: ["Off", "All", "One"].includes(message.repeat) ? message.repeat : "Off",
      s: Date.now(),
    };
    await this.ctx.storage.put("state:" + me.id, state);
    this.broadcast({ t: "state", id: me.id, state }, null, me.id);
  }

  /// A command for one device, from another.
  control(me, message) {
    if (!message.cmd || typeof message.cmd !== "object" || typeof message.to !== "string") {
      return;
    }
    const to = this.devices().find((d) => d.me.id === message.to);
    if (to) {
      send(to.ws, { t: "control", from: me.id, cmd: message.cmd });
    }
  }

  async webSocketClose(ws) {
    await this.gone(ws);
  }

  async webSocketError(ws) {
    await this.gone(ws);
  }

  async gone(ws) {
    const me = ws.deserializeAttachment();
    if (!me || !me.hello) return;
    ws.serializeAttachment({ ...me, hello: false });
    if (!this.devices().some((d) => d.me.id === me.id)) {
      await this.ctx.storage.delete("state:" + me.id);
      this.broadcast({ t: "left", id: me.id }, ws);
    }
    if (this.devices().length === 0) {
      await this.ctx.storage.deleteAll();
    }
  }

  /// Every device that said hello and is still connected.
  devices() {
    const out = [];
    for (const ws of this.ctx.getWebSockets()) {
      const me = ws.deserializeAttachment();
      if (me && me.hello && ws.readyState === 1) out.push({ ws, me });
    }
    return out;
  }

  broadcast(message, except, exceptId) {
    const text = JSON.stringify(message);
    for (const d of this.devices()) {
      if (d.ws !== except && (!exceptId || d.me.id !== exceptId)) {
        try { d.ws.send(text); } catch {}
      }
    }
  }

  refuse(ws, reason) {
    send(ws, { t: "closed", reason });
    try { ws.close(4000, reason); } catch {}
  }
}

function deviceOf(me, state) {
  return { id: me.id, name: me.name, kind: me.kind, version: me.version, state: state || null };
}

function send(ws, message) {
  try { ws.send(JSON.stringify(message)); } catch {}
}

function peerOf(me) {
  return { id: me.id, name: me.name, avatar: me.avatar, version: me.version, host: !!me.host, status: me.status || "joining" };
}

function newId() {
  const bytes = crypto.getRandomValues(new Uint8Array(9));
  return Array.from(bytes, (b) => b.toString(16).padStart(2, "0")).join("");
}

async function sha256(text) {
  const digest = await crypto.subtle.digest("SHA-256", new TextEncoder().encode(text));
  return Array.from(new Uint8Array(digest), (b) => b.toString(16).padStart(2, "0")).join("");
}

function cleanText(value, most) {
  if (typeof value !== "string") return "";
  // No control characters; at most `most` characters.
  return Array.from(value.replace(/[\u0000-\u001f\u007f]/g, " ").trim()).slice(0, most).join("");
}

/// Pictures from Discord's and YouTube's own servers only.
function cleanAvatar(value) {
  return typeof value === "string" &&
    value.length <= 400 &&
    /^https:\/\/(cdn\.discordapp\.com|yt3\.ggpht\.com|yt3\.googleusercontent\.com|lh3\.googleusercontent\.com)\/[A-Za-z0-9_./?=~%-]+$/.test(value)
    ? value
    : null;
}

function cleanVersion(value) {
  return typeof value === "string" && /^[0-9A-Za-z.+-]{1,16}$/.test(value) ? value : null;
}

function cleanStatus(value) {
  return ["joining", "loading", "synced", "behind", "paused", "unplayable"].includes(value) ? value : "joining";
}
