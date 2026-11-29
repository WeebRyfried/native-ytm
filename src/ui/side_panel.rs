//! The right panel: what plays next, the lyrics, or Listen together.

use egui::{Align, CornerRadius, CursorIcon, Layout, Rect, RichText, Sense, Stroke, Ui, vec2};

use crate::app::App;
use crate::model::{Action, SideTab};
use crate::theme::{self, Icon};
use crate::ui::widgets::{self, RowPlace};

pub fn show(app: &mut App, ui: &mut Ui) {
    let (picked, closed) = widgets::tab_header(ui, app.side_tab, true, app.together.session.is_some());
    if let Some(tab) = picked {
        app.actions.push(Action::ShowSidePanel(tab));
    }
    if closed {
        app.actions.push(Action::ToggleSidePanel);
    }
    ui.add_space(10.0);
    match app.side_tab {
        SideTab::UpNext => queue(app, ui),
        SideTab::Lyrics => crate::ui::lyrics::show(app, ui, false),
        SideTab::Together => crate::ui::together::show(app, ui),
    }
}

/// What plays next, which a drag reorders. The full view shows it too.
pub fn queue(app: &mut App, ui: &mut Ui) {
    if app.together.listening() {
        return shared_queue(app, ui);
    }
    if app.queue.entries.is_empty() {
        ui.add_space(40.0);
        ui.vertical_centered(|ui| {
            ui.label(RichText::new("Nothing in the queue").color(theme::text_dim()));
            ui.label(RichText::new("Play something and it shows up here.").color(theme::text_faint()).font(theme::regular(13.0)));
        });
        return;
    }
    ui.horizontal(|ui| {
        ui.vertical(|ui| {
            ui.label(RichText::new("Playing from").color(theme::text_dim()).font(theme::regular(12.0)));
            let title = app.queue.source.title.clone().unwrap_or_else(|| "Your queue".into());
            widgets::clipped_label(ui, &title, theme::semibold(15.0), theme::text(), ui.available_width() - 60.0, Sense::hover());
        });
        ui.with_layout(Layout::right_to_left(Align::Center), |ui| {
            if widgets::icon_button(ui, Icon::ClearQueue, 18.0, theme::text_dim(), "Clear what comes next").clicked() {
                app.actions.push(Action::ClearQueue);
            }
        });
    });
    ui.add_space(8.0);
    let current_index = app.queue.current;
    let entries: Vec<_> = app.queue.entries.clone();
    let scroll_to_current = ui.ctx().data_mut(|d| {
        let id = egui::Id::new("queue-scrolled-to");
        let last = d.get_temp::<u64>(id);
        let now = app.queue.current().map_or(0, |e| e.uid);
        d.insert_temp(id, now);
        last != Some(now)
    });
    let drag_from = app.drag_from;
    let mut drop_at: Option<usize> = None;
    let mut started_drag: Option<usize> = None;
    let added_by = app.added_by.clone();
    let mut cx = app.cx();
    egui::ScrollArea::vertical()
        .id_salt("queue")
        .auto_shrink([false, false])
        .show(ui, |ui| {
            ui.spacing_mut().item_spacing.y = 0.0;
            for (index, entry) in entries.iter().enumerate() {
                let top = ui.cursor().top();
                let clip = ui.clip_rect();
                let visible = top < clip.bottom() + 120.0 && top + 52.0 > clip.top() - 120.0;
                if !visible && !(scroll_to_current && current_index == Some(index)) {
                    ui.allocate_space(vec2(ui.available_width(), 52.0));
                    continue;
                }
                let by = added_by.get(&entry.uid).cloned();
                let row = widgets::track_row_by(ui, &mut cx, &entry.track, None, RowPlace::Queue(entry.uid), false, by.as_deref());
                let response = row.response;
                if current_index == Some(index) && scroll_to_current {
                    response.scroll_to_me(Some(Align::Center));
                }
                if row.play || response.clicked() {
                    cx.push(Action::PlayQueueEntry(entry.uid));
                }
                // Reordering: drag a row onto another.
                if response.drag_started() {
                    started_drag = Some(index);
                }
                if drag_from.is_some()
                    && let Some(pointer) = ui.ctx().pointer_interact_pos()
                    && response.rect.contains(pointer)
                {
                    let y = if pointer.y < response.rect.center().y { response.rect.top() } else { response.rect.bottom() };
                    ui.painter().hline(response.rect.x_range(), y, Stroke::new(2.0, theme::accent()));
                    drop_at = Some(if pointer.y < response.rect.center().y { index } else { index + 1 });
                }
                if current_index.is_some_and(|c| index == c) {
                    let bar = Rect::from_min_size(response.rect.left_top(), vec2(3.0, response.rect.height()));
                    ui.painter().rect_filled(bar, CornerRadius::same(1), theme::accent());
                }
            }
        });
    if let Some(index) = started_drag {
        app.drag_from = Some(index);
    }
    if let Some(from) = app.drag_from {
        ui.ctx().set_cursor_icon(CursorIcon::Grabbing);
        if ui.input(|i| i.pointer.any_released()) {
            app.drag_from = None;
            if let Some(to) = drop_at {
                let to = if to > from { to - 1 } else { to };
                if to != from {
                    app.actions.push(Action::MoveInQueue(from, to));
                }
            }
        }
    }
}

/// Listening along: the host's Up Next, as the host shares it. Songs can be
/// added (their menus send them to the host) but not moved or removed.
fn shared_queue(app: &mut App, ui: &mut Ui) {
    let items = app.together.session.as_ref().map(|s| s.queue.clone()).unwrap_or_default();
    let host = app.together.session.as_ref().map(|s| s.host_name()).unwrap_or_default();
    // Allowed, the rows act on the host's queue: a click plays one, the
    // menu takes one out.
    let may = app.together.session.as_ref().is_some_and(|s| s.perms.queue);
    ui.label(RichText::new(format!("{host}'s queue")).font(theme::semibold(15.0)).color(theme::text()));
    ui.add_space(8.0);
    // Allowed, a drag reorders the host's queue, as it does one's own.
    let drag_id = egui::Id::new("shared-queue-drag");
    let dragging: Option<usize> = ui.data(|d| d.get_temp(drag_id));
    let mut started: Option<usize> = None;
    let mut drop_at: Option<usize> = None;
    let mut cx = app.cx();
    egui::ScrollArea::vertical()
        .id_salt("shared-queue")
        .auto_shrink([false, false])
        .show(ui, |ui| {
            ui.spacing_mut().item_spacing.y = 0.0;
            for (index, item) in items.iter().enumerate() {
                let place = if may && item.uid != 0 { RowPlace::Queue(item.uid) } else { RowPlace::List };
                let row = widgets::track_row_by(ui, &mut cx, &item.track, None, place, false, item.added_by.as_deref());
                let response = &row.response;
                if may && item.uid != 0 && !item.current && (row.play || response.clicked()) {
                    cx.push(Action::PlayQueueEntry(item.uid));
                }
                if may && item.uid != 0 && !item.current && response.drag_started() {
                    started = Some(index);
                }
                if dragging.is_some()
                    && let Some(pointer) = ui.ctx().pointer_interact_pos()
                    && response.rect.contains(pointer)
                {
                    let above = pointer.y < response.rect.center().y;
                    let y = if above { response.rect.top() } else { response.rect.bottom() };
                    ui.painter().hline(response.rect.x_range(), y, Stroke::new(2.0, theme::accent()));
                    drop_at = Some(if above { index } else { index + 1 });
                }
                if item.current {
                    let rect = response.rect;
                    let bar = Rect::from_min_size(rect.left_top(), vec2(3.0, rect.height()));
                    ui.painter().rect_filled(bar, CornerRadius::same(1), theme::accent());
                }
            }
        });
    if let Some(index) = started {
        ui.data_mut(|d| d.insert_temp(drag_id, index));
    }
    if let Some(from) = dragging {
        ui.ctx().set_cursor_icon(CursorIcon::Grabbing);
        if ui.input(|i| i.pointer.any_released()) {
            ui.data_mut(|d| d.remove::<usize>(drag_id));
            // Not onto itself, nor above the song playing.
            if let Some(to) = drop_at
                && to != from
                && to != from + 1
                && !items.get(to).is_some_and(|i| i.current)
                && let Some(item) = items.get(from)
            {
                app.actions.push(Action::TogetherMove(item.uid, items.get(to).map(|i| i.uid)));
            }
        }
    }
}
