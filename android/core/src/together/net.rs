//! The WebSocket into a room, on the app's network runtime. It connects,
//! says hello, passes messages both ways, keeps the clock measured, and
//! connects again after a drop (a laptop waking, a network change) until
//! the room closes or the app lets it go.

use std::sync::Arc;
use std::sync::mpsc::Sender;
use std::time::Duration;

use futures_util::{SinkExt, StreamExt};
use tokio::sync::mpsc::{UnboundedReceiver, UnboundedSender, unbounded_channel};
use tokio_tungstenite::tungstenite::Message;

use super::protocol::{In, Out};

/// What the connection tells the app.
#[derive(Debug)]
pub enum Event {
    Connected,
    /// The connection dropped; it is trying again.
    Reconnecting,
    Message(In),
    /// Done for good: the room closed (its reason), or it could not be
    /// reached at all.
    Stopped(String),
}

/// The app's end of a connection. Dropping it closes the socket.
pub struct Link {
    tx: UnboundedSender<Out>,
}

impl Link {
    pub fn send(&self, message: Out) {
        let _ = self.tx.send(message);
    }
}

/// Connects to `url` (`wss://…/ws/<room>`), saying `hello` first each time.
pub fn connect(
    runtime: &tokio::runtime::Handle,
    url: String,
    hello: Out,
    events: Sender<Event>,
    wake: Arc<dyn Fn() + Send + Sync>,
) -> Link {
    let (tx, rx) = unbounded_channel();
    runtime.spawn(run(url, hello, rx, events, wake));
    Link { tx }
}

async fn run(url: String, hello: Out, mut rx: UnboundedReceiver<Out>, events: Sender<Event>, wake: Arc<dyn Fn() + Send + Sync>) {
    let emit = |event: Event| {
        let _ = events.send(event);
        wake();
    };
    let mut failures = 0u32;
    let mut ever_connected = false;
    loop {
        let attempt = tokio::time::timeout(Duration::from_secs(10), tokio_tungstenite::connect_async(url.as_str())).await;
        let mut socket = match attempt {
            Ok(Ok((socket, _))) => socket,
            Ok(Err(error)) => {
                log::info!("Listen together: cannot reach the relay: {error}");
                failures += 1;
                if !ever_connected && failures >= 3 {
                    return emit(Event::Stopped("unreachable".into()));
                }
                if wait_or_quit(&mut rx, backoff(failures)).await {
                    return;
                }
                continue;
            }
            Err(_) => {
                failures += 1;
                if !ever_connected && failures >= 3 {
                    return emit(Event::Stopped("unreachable".into()));
                }
                if wait_or_quit(&mut rx, backoff(failures)).await {
                    return;
                }
                continue;
            }
        };
        let text = serde_json::to_string(&hello).unwrap_or_default();
        if socket.send(Message::text(text)).await.is_err() {
            failures += 1;
            continue;
        }
        ever_connected = true;
        failures = 0;
        emit(Event::Connected);
        // Three pings at once for the clock, then one every 20 s; the
        // relay closes sockets that go quiet for long.
        for _ in 0..3 {
            let _ = socket.send(ping()).await;
        }
        let mut pings = tokio::time::interval_at(tokio::time::Instant::now() + Duration::from_secs(20), Duration::from_secs(20));
        let closed = loop {
            tokio::select! {
                incoming = socket.next() => match incoming {
                    Some(Ok(Message::Text(text))) => match serde_json::from_str::<In>(&text) {
                        Ok(In::Closed { reason }) => break Some(reason),
                        Ok(message) => emit(Event::Message(message)),
                        Err(error) => log::debug!("Listen together: a message not understood: {error}"),
                    },
                    Some(Ok(Message::Close(_))) | None | Some(Err(_)) => break None,
                    Some(Ok(_)) => {}
                },
                outgoing = rx.recv() => match outgoing {
                    Some(message) => {
                        let text = serde_json::to_string(&message).unwrap_or_default();
                        if socket.send(Message::text(text)).await.is_err() {
                            break None;
                        }
                    }
                    // The app let go: close and stop.
                    None => {
                        let _ = socket.close(None).await;
                        return;
                    }
                },
                _ = pings.tick() => {
                    if socket.send(ping()).await.is_err() {
                        break None;
                    }
                }
            }
        };
        if let Some(reason) = closed {
            let _ = socket.close(None).await;
            return emit(Event::Stopped(reason));
        }
        emit(Event::Reconnecting);
        failures += 1;
        if wait_or_quit(&mut rx, backoff(failures)).await {
            return;
        }
    }
}

fn ping() -> Message {
    Message::text(serde_json::to_string(&Out::Ping { c: now_ms() }).unwrap_or_default())
}

fn backoff(failures: u32) -> Duration {
    Duration::from_secs(match failures {
        0 | 1 => 1,
        2 => 2,
        3 => 5,
        _ => 10,
    })
}

/// Waits `delay`, dropping what the app sends meanwhile (it is sent again
/// once connected: the state every few seconds, and a chat line is better
/// lost than sent late). True when the app let go.
async fn wait_or_quit(rx: &mut UnboundedReceiver<Out>, delay: Duration) -> bool {
    let sleep = tokio::time::sleep(delay);
    tokio::pin!(sleep);
    loop {
        tokio::select! {
            _ = &mut sleep => return false,
            message = rx.recv() => if message.is_none() { return true },
        }
    }
}

pub fn now_ms() -> i64 {
    std::time::SystemTime::now()
        .duration_since(std::time::UNIX_EPOCH)
        .map_or(0, |d| d.as_millis() as i64)
}
