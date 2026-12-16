# Listen together relay

The small server behind Listen together: a Cloudflare Worker with one
Durable Object per session ("room"). The host's app tells it what plays; it
stamps that with its own clock and passes it, with the chat, to everyone in
the room. No audio goes through it: each listener's app plays the song from
YouTube itself. It also serves the page Discord's "Listen along" button
opens, which hands the room to the app (`native-ytm://join/<room>`).

Free on Cloudflare's Workers plan: sockets hibernate between messages, so a
quiet room costs nothing, and if the daily free limits were ever reached the
relay would stop until the next day rather than bill anything.

## Your devices

The same Worker also lets the app's copies on one person's devices find each
other (`/d/<account>`, a Durable Object per account): each copy signed in to
the same YouTube Music account connects while it is open, says its name (the
PC's, or the phone's) and what it plays, and passes commands to the others
(play, pause, skip, or "play it here"). `<account>` is a SHA-256 the apps
make of the account's handle, so the relay never learns whose account it is.

## Deploying (once)

Needs Node.js and a free Cloudflare account.

```
cd relay
npm install
npx wrangler login
npx wrangler deploy
```

`deploy` prints the address, `https://native-ytm-relay.<your-subdomain>.workers.dev`.
Put it in `DEFAULT_RELAY` in `src/together/mod.rs` and build the app. Run
`npx wrangler deploy` again only when this folder changes.

## Trying it locally

```
npm run dev          # the relay on http://127.0.0.1:8787, no account needed
npm test             # a scripted host and listeners against it
```

Then two copies of the app against it, each with a test profile of its own:

```
$env:NATIVE_YTM_RELAY = "http://127.0.0.1:8787"
$env:NATIVE_YTM_PROFILE = "$env:TEMP\ytm-a"; $env:NATIVE_YTM_ROUTE = "play:dQw4w9WgXcQ|host|together"
..\target\release\native-ytm.exe
```

The host's log (`<profile>\cache\logs\native-ytm.log`) names the room; start
the second with `NATIVE_YTM_PROFILE` set to another folder and
`NATIVE_YTM_ROUTE = "join:<room>|together"`.

## What it keeps

For your devices: per device, only while it is connected, its name, kind,
app version and what it last said it plays; when the last one goes, nothing
is left.

For Listen together:

Per room, only while it is open: the host key's SHA-256, the last thing
played and the host's queue, what listeners may do, the last 50 chat lines,
whether it is locked, and the install ids of
people the host removed. All of it is deleted when the host ends the session,
or a minute after the host's connection drops for good. Names are cut to 32
characters, chat to 500, and pictures are kept only when they are from
Discord's or YouTube's own servers.
