//! The account's other devices: the list behind the player bar's Devices
//! button, and the strip above the bar while another device plays.

use egui::{Align, CornerRadius, CursorIcon, Layout, Rect, Sense, Stroke, Ui, Vec2, pos2, vec2};

use crate::app::App;
use crate::devices::{Cmd, Kind};
use crate::model::Action;
use crate::theme::{self, Icon};
use crate::ui::widgets;

pub const STRIP_HEIGHT: f32 = 48.0;

pub fn icon(kind: Kind) -> Icon {
    match kind {
        Kind::Computer => Icon::Computer,
        Kind::Phone => Icon::Phone,
        Kind::Tablet => Icon::Tablet,
    }
}

/// Whether the strip shows: another device plays, or the music went there.
pub fn strip_shown(app: &App) -> bool {
    app.device_shown().is_some_and(|d| d.state.as_ref().is_some_and(|s| s.track.is_some()))
}

/// This device, then the others with what each plays; a click moves the
/// music there.
pub fn menu(app: &mut App, ui: &mut Ui) {
    ui.set_min_width(280.0);
    ui.spacing_mut().item_spacing.y = 2.0;
    let elsewhere = app.device_shown().map(|d| d.id.clone());
    let here = app.devices.me.clone();
    let here_active = elsewhere.is_none() && app.current().is_some();
    let sub = app.current().filter(|_| here_active).map(|t| format!("{} \u{b7} {}", t.title, t.artist_line()));
    if row(ui, icon(here.kind), &here.name, sub.as_deref().unwrap_or("This device"), here_active).clicked() {
        app.actions.push(Action::PlayOn(here.id.clone()));
        ui.close();
    }
    for device in app.devices.list.clone() {
        let state = device.state.as_ref();
        let sub = state
            .and_then(|s| s.track.as_ref().map(|t| (s.playing, t)))
            .map(|(playing, t)| format!("{}{} \u{b7} {}", if playing { "" } else { "Paused: " }, t.title, t.artist_line()));
        let active = elsewhere.as_deref() == Some(device.id.as_str());
        let r = row(ui, icon(device.kind), &device.name, sub.as_deref().unwrap_or(""), active);
        let r = r.on_hover_text(if active { "Playing here" } else { "Play here instead" });
        if r.clicked() {
            app.actions.push(Action::PlayOn(device.id.clone()));
            ui.close();
        }
    }
}

/// A device in the list: its icon, its name, and what it plays; the one
/// playing in the accent.
fn row(ui: &mut Ui, icon: Icon, name: &str, sub: &str, active: bool) -> egui::Response {
    let width = ui.available_width().max(280.0);
    let (rect, response) = ui.allocate_exact_size(vec2(width, 48.0), Sense::click());
    let response = response.on_hover_cursor(CursorIcon::PointingHand);
    if response.hovered() {
        ui.painter().rect_filled(rect, CornerRadius::same(6), theme::surface_hover());
    }
    let tint = if active { theme::accent_text() } else { theme::text() };
    icon.image(tint, 22.0).paint_at(ui, Rect::from_center_size(pos2(rect.left() + 22.0, rect.center().y), Vec2::splat(22.0)));
    let text = Rect::from_min_max(pos2(rect.left() + 44.0, rect.top() + 6.0), pos2(rect.right() - 8.0, rect.bottom() - 6.0));
    let mut child = ui.new_child(egui::UiBuilder::new().max_rect(text).layout(Layout::top_down(Align::Min)));
    child.spacing_mut().item_spacing.y = 1.0;
    widgets::clipped_label(&mut child, name, theme::medium(14.0), tint, text.width(), Sense::hover());
    if !sub.is_empty() {
        widgets::clipped_label(&mut child, sub, theme::regular(12.0), theme::text_dim(), text.width(), Sense::hover());
    }
    response
}

/// What another device plays, and its controls: the song, "Playing on …",
/// previous, play or pause, next, and the music back here.
pub fn strip(app: &mut App, ui: &mut Ui) {
    let Some(device) = app.device_shown().cloned() else {
        return;
    };
    let Some((state, track)) = device.state.clone().and_then(|s| s.track.clone().map(|t| (s, t))) else {
        return;
    };
    let rect = ui.max_rect();
    // Where it is in the song, along the top.
    let duration = track.duration.map_or(0.0, f64::from);
    if duration > 0.0 {
        let part = (app.devices.position(&device) / duration).clamp(0.0, 1.0) as f32;
        let y = rect.top() + 1.0;
        ui.painter().line_segment([pos2(rect.left(), y), pos2(rect.right(), y)], Stroke::new(2.0, theme::text_faint().gamma_multiply(0.4)));
        ui.painter().line_segment([pos2(rect.left(), y), pos2(rect.left() + rect.width() * part, y)], Stroke::new(2.0, theme::accent()));
    }
    let inner = Rect::from_min_max(rect.min + vec2(16.0, 2.0), rect.max - vec2(16.0, 0.0));
    let mut ui = ui.new_child(egui::UiBuilder::new().max_rect(inner).layout(Layout::left_to_right(Align::Center)));
    ui.spacing_mut().item_spacing.x = 10.0;
    let controls_w = 3.0 * 40.0 + 110.0;
    let (art, _) = ui.allocate_exact_size(Vec2::splat(32.0), Sense::hover());
    widgets::paint_art(&ui, &mut app.images, track.thumbnail.as_deref(), art, 4.0, false);
    let text_w = (inner.width() - 32.0 - 10.0 - controls_w - 16.0).max(80.0);
    ui.allocate_ui_with_layout(vec2(text_w, 40.0), Layout::top_down(Align::Min), |ui| {
        ui.spacing_mut().item_spacing.y = 1.0;
        ui.set_width(text_w);
        let title = format!("{} \u{b7} {}", track.title, track.artist_line());
        widgets::clipped_label(ui, &title, theme::medium(13.5), theme::text(), text_w, Sense::hover());
        ui.horizontal(|ui| {
            ui.spacing_mut().item_spacing.x = 6.0;
            let (spot, _) = ui.allocate_exact_size(Vec2::splat(14.0), Sense::hover());
            icon(device.kind).image(theme::accent_text(), 14.0).paint_at(ui, spot);
            widgets::clipped_label(ui, &format!("Playing on {}", device.name), theme::regular(12.0), theme::accent_text(), text_w - 20.0, Sense::hover());
        });
    });
    ui.with_layout(Layout::right_to_left(Align::Center), |ui| {
        ui.spacing_mut().item_spacing.x = 4.0;
        let id = device.id.clone();
        if widgets::pill(ui, Some(icon(app.devices.me.kind)), "Play here", false).clicked() {
            app.actions.push(Action::PlayOn(app.devices.me.id.clone()));
        }
        ui.add_space(8.0);
        if widgets::icon_button(ui, Icon::Next, 18.0, theme::text(), "Next").clicked() {
            app.actions.push(Action::DeviceControl(id.clone(), Cmd::Next));
        }
        let (toggle, tip) = if state.playing { (Icon::Pause, "Pause") } else { (Icon::Play, "Play") };
        if widgets::icon_button(ui, toggle, 20.0, theme::text(), tip).clicked() {
            app.actions.push(Action::DeviceControl(id.clone(), Cmd::Toggle));
        }
        if widgets::icon_button(ui, Icon::Previous, 18.0, theme::text(), "Previous").clicked() {
            app.actions.push(Action::DeviceControl(id, Cmd::Previous));
        }
    });
}
