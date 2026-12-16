// Three devices of one account against a relay (`npx wrangler dev` by
// default, or RELAY=https://…): who is there, what each plays, commands
// from one to another, a device coming back, and leaving.
// Run with `npm test` while `npm run dev` is up.

const RELAY = (process.env.RELAY || "http://127.0.0.1:8787").replace(/\/$/, "");
const WS = RELAY.replace(/^http/, "ws");
const account = Array.from(crypto.getRandomValues(new Uint8Array(32)), (b) => b.toString(16).padStart(2, "0")).join("");
let failed = 0;

function check(what, ok) {
  console.log(`${ok ? "ok  " : "FAIL"} ${what}`);
  if (!ok) failed++;
}

function device(id, name, kind, at = account) {
  const ws = new WebSocket(`${WS}/d/${at}`);
  const inbox = [];
  const waiters = [];
  ws.addEventListener("message", (e) => {
    const m = JSON.parse(e.data);
    inbox.push(m);
    for (const w of [...waiters]) if (w.match(m)) { waiters.splice(waiters.indexOf(w), 1); w.resolve(m); }
  });
  const open = new Promise((r) => ws.addEventListener("open", r));
  const shut = new Promise((r) => ws.addEventListener("close", (e) => r(e.reason)));
  return {
    ws,
    shut,
    async hello() {
      await open;
      ws.send(JSON.stringify({ t: "hello", id, name, kind, version: "0.5.6" }));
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
  const pc = device("pc-0000000001", "DESKTOP-TEST", "computer");
  await pc.hello();
  const first = await pc.next("welcome");
  check("the first device finds none other", first.devices.length === 0 && first.you === "pc-0000000001");

  pc.send({ t: "state", track: { video_id: "dQw4w9WgXcQ", title: "Never Gonna Give You Up" }, pos: 12.5, playing: true, volume: 0.8 });

  const tab = device("tab-000000001", "Galaxy Tab S7+", "tablet");
  await tab.hello();
  const second = await tab.next("welcome");
  const seen = second.devices.find((d) => d.id === "pc-0000000001");
  check("the next finds it by name", seen?.name === "DESKTOP-TEST" && seen.kind === "computer");
  check("with what it plays, and when", seen?.state?.track?.video_id === "dQw4w9WgXcQ" && seen.state.playing && seen.state.pos === 12.5 && seen.state.s > 0);
  check("the first hears it join", (await pc.next("joined")).device.name === "Galaxy Tab S7+");

  pc.send({ t: "state", track: { video_id: "dQw4w9WgXcQ" }, pos: 20, playing: false, volume: 0.8, shuffle: true, repeat: "One" });
  const paused = await tab.next("state");
  check("a change reaches the others", paused.id === "pc-0000000001" && !paused.state.playing && paused.state.pos === 20);
  check("with its shuffle and repeat", paused.state.shuffle === true && paused.state.repeat === "One");

  tab.send({ t: "control", to: "pc-0000000001", cmd: { do: "toggle" } });
  const command = await pc.next("control");
  check("a command reaches the one it is for", command.from === "tab-000000001" && command.cmd.do === "toggle");

  const phone = device("phone-0000001", "Pixel 9", "phone");
  await phone.hello();
  await phone.next("welcome");
  await pc.next("joined");
  await tab.next("joined");
  tab.send({ t: "control", to: "phone-0000001", cmd: { do: "next" } });
  await phone.next("control");
  let leaked = false;
  try { await pc.next("control", () => true, 500); leaked = true; } catch {}
  check("and no other", !leaked);

  const again = device("tab-000000001", "Galaxy Tab S7+", "tablet");
  await again.hello();
  await again.next("welcome");
  const why = await Promise.race([tab.shut, new Promise((r) => setTimeout(() => r("still open"), 3000))]);
  check("the same device again replaces its old connection", why === "replaced");
  let left = false;
  try { await pc.next("left", (m) => m.id === "tab-000000001", 500); left = true; } catch {}
  check("without seeming to leave", !left);

  const other = device("pc-0000000009", "SOMEONE-ELSE", "computer", "f".repeat(64));
  await other.hello();
  check("another account's devices are apart", (await other.next("welcome")).devices.length === 0);

  phone.ws.close();
  check("the others hear a device leave", (await pc.next("left")).id === "phone-0000001");

  const bad = device("x", "Bad", "computer");
  await bad.hello();
  check("a device without a proper id is refused", (await bad.next("closed")).reason === "bad");
} catch (error) {
  console.log("FAIL", error.message);
  failed++;
}
console.log(failed ? `${failed} failed` : "all passed");
process.exit(failed ? 1 : 0);
