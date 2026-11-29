// A host and two listeners against a relay (`npx wrangler dev` by default,
// or RELAY=https://…): hello, state, status, chat, lock, kick, end.
// Run with `npm test` while `npm run dev` is up.

const RELAY = (process.env.RELAY || "http://127.0.0.1:8787").replace(/\/$/, "");
const WS = RELAY.replace(/^http/, "ws");
const room = "Smoke" + Math.random().toString(36).slice(2, 14).replace(/[^a-z0-9]/gi, "x").padEnd(12, "x");
let failed = 0;

function check(what, ok) {
  console.log(`${ok ? "ok  " : "FAIL"} ${what}`);
  if (!ok) failed++;
}

function client(name, hello) {
  const ws = new WebSocket(`${WS}/ws/${room}`);
  const inbox = [];
  const waiters = [];
  ws.addEventListener("message", (e) => {
    const m = JSON.parse(e.data);
    inbox.push(m);
    for (const w of [...waiters]) if (w.match(m)) { waiters.splice(waiters.indexOf(w), 1); w.resolve(m); }
  });
  const open = new Promise((r) => ws.addEventListener("open", r));
  return {
    ws,
    inbox,
    async hello() {
      await open;
      ws.send(JSON.stringify({ t: "hello", name, version: "0.5.0", client: name + "-client", ...hello }));
    },
    send(m) { ws.send(JSON.stringify(m)); },
    next(t, pred = () => true, ms = 3000) {
      const found = inbox.find((m) => m.t === t && pred(m));
      if (found) { inbox.splice(inbox.indexOf(found), 1); return Promise.resolve(found); }
      return new Promise((resolve, reject) => {
        const w = { match: (m) => m.t === t && pred(m), resolve: (m) => { inbox.splice(inbox.indexOf(m), 1); resolve(m); } };
        waiters.push(w);
        setTimeout(() => reject(new Error(`${name}: no ${t} in ${ms} ms`)), ms);
      });
    },
  };
}

try {
  const page = await fetch(`${RELAY}/j/${room}`);
  check("the join page opens the app", (await page.text()).includes(`native-ytm://join/${room}`));
  check("a bad room is refused", (await fetch(`${RELAY}/j/bad`)).status === 404);

  const early = client("Early", {});
  await early.hello();
  check("joining before the host: no session", (await early.next("closed")).reason === "no_session");

  const host = client("Host", { host_key: "k".repeat(32) });
  await host.hello();
  const welcome = await host.next("welcome");
  check("the host is welcomed as host", welcome.peers.length === 1 && welcome.peers[0].host && welcome.peers[0].version === "0.5.0");

  host.send({ t: "state", track: { video_id: "dQw4w9WgXcQ", title: "Song" }, pos: 12.5, playing: true });
  await new Promise((r) => setTimeout(r, 200));

  const alex = client("Alex", { avatar: "https://cdn.discordapp.com/embed/avatars/1.png" });
  await alex.hello();
  const aw = await alex.next("welcome");
  check("a listener gets what plays", aw.state && aw.state.track.video_id === "dQw4w9WgXcQ" && aw.state.playing && aw.state.at > 0);
  check("and sees the host", aw.peers.some((p) => p.host && p.name === "Host"));
  const joined = await host.next("joined");
  check("the host hears Alex join, with picture and version", joined.peer.name === "Alex" && joined.peer.avatar && joined.peer.version === "0.5.0");

  const bad = client("Bad", { avatar: "https://evil.example/pic.png", name: "x".repeat(100) });
  await bad.hello();
  const bw = await bad.next("welcome");
  const me = bw.peers.find((p) => p.id === bw.you);
  check("pictures from elsewhere are dropped, names cut short", me.avatar === null && me.name.length === 32);

  alex.send({ t: "ping", c: 1 });
  check("ping is answered with the relay's clock", (await alex.next("pong")).s > 0);

  alex.send({ t: "status", status: "synced" });
  check("the host sees Alex in sync", (await host.next("peer", (m) => m.peer.name === "Alex")).peer.status === "synced");

  alex.send({ t: "state", track: { video_id: "AAAAAAAAAAA" }, pos: 0, playing: false });
  host.send({ t: "state", track: { video_id: "BBBBBBBBBBB" }, pos: 1, playing: false });
  const s = await alex.next("state");
  check("only the host's state goes out", s.track.video_id === "BBBBBBBBBBB");

  alex.send({ t: "chat", text: "hi\u0007 there" });
  const line = await host.next("chat");
  check("chat goes round, cleaned", line.text === "hi  there" && line.from.name === "Alex");

  host.send({ t: "lock", on: true });
  await alex.next("locked");
  const late = client("Late", {});
  await late.hello();
  check("a locked room turns people away", (await late.next("closed")).reason === "locked");
  host.send({ t: "lock", on: false });
  await alex.next("locked");

  host.send({ t: "kick", id: bw.you });
  check("a kick closes the connection", (await bad.next("closed")).reason === "kicked");
  const again = client("Bad", {});
  await again.hello();
  check("and keeps them out", (await again.next("closed")).reason === "kicked");

  const latecomer = client("Sam", {});
  await latecomer.hello();
  const lw = await latecomer.next("welcome");
  check("a latecomer gets the chat so far", lw.chat.some((c) => c.text === "hi  there"));

  const thief = client("Thief", { host_key: "z".repeat(32) });
  await thief.hello();
  check("another host key is refused", (await thief.next("closed")).reason === "taken");

  host.ws.close();
  check("listeners hear the host drop", !!(await alex.next("host_away")));
  const back = client("Host", { host_key: "k".repeat(32) });
  await back.hello();
  await back.next("welcome");
  check("and come back", !!(await alex.next("host_back")));

  back.send({ t: "end" });
  check("ending closes the room for listeners", (await alex.next("closed")).reason === "ended");
  const after = client("After", {});
  await after.hello();
  check("and it is gone", (await after.next("closed")).reason === "no_session");
} catch (error) {
  console.log("FAIL", error.message);
  failed++;
}
console.log(failed ? `${failed} failed` : "all passed");
process.exit(failed ? 1 : 0);
