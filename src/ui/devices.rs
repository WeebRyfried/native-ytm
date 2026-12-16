//! The account's devices, behind the player bar's Devices button: this one
//! and the others, with what each plays. Picking one connects the bar to it
//! (the music moving there if it plays here), as Spotify's does.

use egui::{Align, CornerRadius, CursorIcon, Layout, Rect, Sense, Ui, Vec2, pos2, vec2};

use crate::app::App;
use crate::devices::Kind;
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

/// This device, then the others with what each plays; a click moves the
/// music there.
pub fn menu(app: &mut App, ui: &mut Ui) {
    ui.set_min_width(280.0);
    ui.spacing_mut().item_spacing.y = 2.0;
    let elsewhere = app.remote().map(|d| d.id.clone());
    let here = app.devices.me.clone();
    let here_active = elsewhere.is_none();
    let sub = app.current().filter(|_| here_active).map(|t| format!("This device \u{b7} {}", t.title));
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
        let r = r.on_hover_text(if active { "Connected" } else { "Connect" });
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
