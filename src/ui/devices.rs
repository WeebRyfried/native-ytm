//! The account's devices, behind the player bar's Devices button: this one
//! and the others, with what each plays. Picking one connects the bar to
//! it, to show and control what plays there; picking this one brings it
//! back. Each device plays on meanwhile: music moves only with "Move here".

use egui::{Align, CornerRadius, CursorIcon, Layout, Rect, Sense, Ui, Vec2, pos2, vec2};

use crate::app::App;
use crate::devices::{Device, Kind};
use crate::model::Action;
use crate::theme::{self, Icon};
use crate::ui::widgets;

pub fn icon(kind: Kind) -> Icon {
    match kind {
        Kind::Computer => Icon::Computer,
        Kind::Phone => Icon::Phone,
        Kind::Tablet => Icon::Tablet,
    }
}

/// What a device plays, in a line: "Paused: Song · Artist".
fn playing_line(device: &Device) -> String {
    device
        .state
        .as_ref()
        .and_then(|s| s.track.as_ref().map(|t| (s.playing, t)))
        .map(|(playing, t)| format!("{}{} \u{b7} {}", if playing { "" } else { "Paused: " }, t.title, t.artist_line()))
        .unwrap_or_default()
}

/// This device, then the others with what each plays: a click connects
/// the bar to one, or with this one, brings the bar back; "Move here"
/// moves the bar's music to it.
pub fn menu(app: &mut App, ui: &mut Ui) {
    ui.spacing_mut().item_spacing.y = 2.0;
    let connected = app.remote().cloned();
    let live = app.remote_live();
    let here = app.devices.me.clone();
    // What could move: the bar's song (one on this PC stays here).
    let music = app.bar_track().cloned();
    let movable = |to_here: bool| music.as_ref().is_some_and(|t| to_here || !t.is_local());
    let song = music.as_ref().map_or("", |t| t.title.as_str());

    let line = match app.current() {
        Some(t) if app.playing() => format!("This device \u{b7} {}", t.title),
        Some(t) => format!("This device \u{b7} Paused: {}", t.title),
        None => "This device".to_owned(),
    };
    let mut rows = vec![Row {
        id: None,
        icon: icon(here.kind),
        name: here.name.clone(),
        sub: line,
        active: connected.is_none(),
        move_tip: (connected.is_some() && movable(true) && live).then(|| format!("Move {song} here")),
    }];
    // The one connected to, while it is away a moment, stays listed.
    let mut others = app.devices.list.clone();
    if let Some(device) = connected.as_ref().filter(|d| !others.iter().any(|o| o.id == d.id)) {
        others.insert(0, device.clone());
    }
    for device in others {
        let active = connected.as_ref().is_some_and(|c| c.id == device.id);
        let away = app.devices.get(&device.id).is_none() || !app.devices.online;
        rows.push(Row {
            sub: if away { "Reconnecting\u{2026}".to_owned() } else { playing_line(&device) },
            move_tip: (!active && !away && movable(false)).then(|| format!("Move {song} to {}", device.name)),
            icon: icon(device.kind),
            name: device.name,
            id: Some(device.id),
            active,
        });
    }
    // As wide as the longest line needs, within reason.
    let chip_w = chip_size(ui).x + 10.0;
    let width = rows
        .iter()
        .map(|r| {
            let painter = ui.painter();
            let name = painter.layout_no_wrap(r.name.clone(), theme::medium(14.0), theme::text()).size().x;
            let sub = painter.layout_no_wrap(r.sub.clone(), theme::regular(12.0), theme::text()).size().x;
            44.0 + name.max(sub) + if r.move_tip.is_some() { chip_w } else { 0.0 } + 12.0
        })
        .fold(0.0f32, f32::max)
        .clamp(MENU_MIN, MENU_MAX);
    ui.set_width(width);
    for r in rows {
        match row(ui, width, &r) {
            Picked::Row => {
                app.actions.push(match r.id {
                    Some(id) => Action::Connect(id),
                    None => Action::Disconnect,
                });
                ui.close();
            }
            Picked::Move => {
                app.actions.push(Action::MoveTo(r.id.unwrap_or_else(|| here.id.clone())));
                ui.close();
            }
            Picked::None => {}
        }
    }
}

/// How wide the list gets: a long song's name is cut short past the most.
const MENU_MIN: f32 = 260.0;
const MENU_MAX: f32 = 380.0;

/// A device in the list. `id`: none for this device.
struct Row {
    id: Option<String>,
    icon: Icon,
    name: String,
    sub: String,
    active: bool,
    /// With a "Move here" button, what it moves.
    move_tip: Option<String>,
}

enum Picked {
    None,
    Row,
    Move,
}

fn chip_size(ui: &Ui) -> Vec2 {
    ui.painter().layout_no_wrap("Move here".to_owned(), theme::medium(12.0), theme::text()).size() + vec2(20.0, 10.0)
}

/// A device in the list: its icon, its name, and what it plays; the one the
/// bar shows in the accent. With `move_tip`, a "Move here" button at the
/// end, the tip saying what moves.
fn row(ui: &mut Ui, width: f32, r: &Row) -> Picked {
    let (rect, response) = ui.allocate_exact_size(vec2(width, 48.0), Sense::click());
    // The button, over the row: added after it, it takes its own clicks.
    let chip = r.move_tip.as_ref().map(|tip| {
        let galley = ui.painter().layout_no_wrap("Move here".to_owned(), theme::medium(12.0), theme::text());
        let size = chip_size(ui);
        let at = Rect::from_min_size(pos2(rect.right() - 8.0 - size.x, rect.center().y - size.y / 2.0), size);
        let hit = ui.interact(at, ui.id().with(("move", &r.name)), Sense::click()).on_hover_cursor(CursorIcon::PointingHand).on_hover_text(tip);
        (at, galley, hit)
    });
    let chip_hovered = chip.as_ref().is_some_and(|(_, _, hit)| hit.hovered());
    let response = response.on_hover_cursor(CursorIcon::PointingHand);
    if response.hovered() || chip_hovered {
        ui.painter().rect_filled(rect, CornerRadius::same(6), theme::surface_hover());
    }
    let tint = if r.active { theme::accent_text() } else { theme::text() };
    r.icon.image(tint, 22.0).paint_at(ui, Rect::from_center_size(pos2(rect.left() + 22.0, rect.center().y), Vec2::splat(22.0)));
    let right = chip.as_ref().map_or(rect.right() - 8.0, |(at, _, _)| at.left() - 10.0);
    let text = Rect::from_min_max(pos2(rect.left() + 44.0, rect.top() + 6.0), pos2(right, rect.bottom() - 6.0));
    let mut child = ui.new_child(egui::UiBuilder::new().max_rect(text).layout(Layout::top_down(Align::Min)));
    child.spacing_mut().item_spacing.y = 1.0;
    widgets::clipped_label(&mut child, &r.name, theme::medium(14.0), tint, text.width(), Sense::hover());
    if !r.sub.is_empty() {
        widgets::clipped_label(&mut child, &r.sub, theme::regular(12.0), theme::text_dim(), text.width(), Sense::hover());
    }
    if let Some((at, galley, hit)) = chip {
        let fill = if hit.hovered() { theme::text().gamma_multiply(0.22) } else { theme::text().gamma_multiply(0.12) };
        ui.painter().rect_filled(at, CornerRadius::same(255), fill);
        ui.painter().galley(at.center() - galley.size() / 2.0, galley, theme::text());
        if hit.clicked() {
            return Picked::Move;
        }
    }
    if response.clicked() {
        return Picked::Row;
    }
    Picked::None
}

/// A small rounded button with words: "Move here", "Connect".
pub fn chip(ui: &mut Ui, text: &str, tip: &str) -> egui::Response {
    let galley = ui.painter().layout_no_wrap(text.to_owned(), theme::medium(12.0), theme::text());
    let (rect, response) = ui.allocate_exact_size(galley.size() + vec2(20.0, 10.0), Sense::click());
    let response = response.on_hover_cursor(CursorIcon::PointingHand).on_hover_text(tip);
    let fill = if response.hovered() { theme::text().gamma_multiply(0.22) } else { theme::text().gamma_multiply(0.12) };
    ui.painter().rect_filled(rect, CornerRadius::same(255), fill);
    ui.painter().galley(rect.center() - galley.size() / 2.0, galley, theme::text());
    response
}
