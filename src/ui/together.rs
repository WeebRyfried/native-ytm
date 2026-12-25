//! The Together tab beside the queue and the lyrics: start or join a
//! session; in one, who is listening (with their app's version) and the
//! chat.

use egui::{Align, Align2, CornerRadius, Id, Key, Layout, Rect, RichText, ScrollArea, Sense, Stroke, Ui, vec2};

use crate::app::App;
use crate::model::Action;
use crate::theme::{self, Icon};
use crate::together::protocol::{self, Peer};
use crate::together::{Connection, Line};
use crate::ui::widgets;

pub fn show(app: &mut App, ui: &mut Ui) {
    if app.together.session.is_none() {
        lobby(app, ui);
    } else {
        session(app, ui);
    }
}

/// No session: start one, or join from a link.
fn lobby(app: &mut App, ui: &mut Ui) {
    ui.add_space(28.0);
    if app.relay().is_empty() {
        ui.vertical_centered(|ui| {
            ui.label(RichText::new("Unavailable in this build").color(theme::text_faint()).font(theme::regular(13.0)));
        });
        return;
    }
    // Who you'll be in the session: the picture (a click picks another)
    // and the name.
    let me = app.together_identity();
    let pictures = app.together_pictures();
    let mut name = app.together_name();
    ui.allocate_ui_with_layout(vec2(ui.available_width(), 40.0), Layout::left_to_right(Align::Center), |ui| {
        let (rect, response) = ui.allocate_exact_size(vec2(36.0, 36.0), Sense::click());
        avatar(app, ui, rect, &me.name, me.avatar.as_deref());
        if !pictures.is_empty() {
            let response = response.on_hover_cursor(egui::CursorIcon::PointingHand).on_hover_text("Change picture");
            if response.clicked() {
                // From the one showing (the chosen one may not be there).
                let chosen = app.settings.together_picture.as_str();
                let shown = if chosen == "none" || pictures.iter().any(|(s, _)| *s == chosen) { chosen } else { pictures[0].0 };
                let sources: Vec<&str> = pictures.iter().map(|(s, _)| *s).chain(["none"]).collect();
                let at = sources.iter().position(|s| *s == shown).unwrap_or(sources.len() - 1);
                app.actions.push(Action::TogetherPicture(sources[(at + 1) % sources.len()].to_owned()));
            }
        }
        ui.add_space(8.0);
        let edit = ui.add(
            egui::TextEdit::singleline(&mut name)
                .desired_width(ui.available_width())
                .margin(egui::Margin::symmetric(10, 8))
                .char_limit(32)
                .hint_text("Guest"),
        );
        if edit.changed() {
            app.together.name_draft = Some(name.clone());
        }
    });
    // At the bottom, from the top down: joining from Discord without
    // asking, the invite link, starting a session.
    let auto = app.settings.together_auto_join;
    ui.with_layout(Layout::bottom_up(Align::Center), |ui| {
        ui.add_space(4.0);
        if widgets::pill(ui, Some(Icon::Users), "Start a session", true).clicked() {
            app.actions.push(Action::TogetherStart);
        }
        ui.add_space(12.0);
        ui.allocate_ui_with_layout(vec2(ui.available_width(), 36.0), Layout::right_to_left(Align::Center), |ui| {
            let valid = protocol::room_from_link(&app.together.link_draft).is_some();
            let join = ui.add_enabled(valid, egui::Button::new("Join"));
            ui.add_space(4.0);
            let edit = ui.add(
                egui::TextEdit::singleline(&mut app.together.link_draft)
                    .desired_width(ui.available_width())
                    .margin(egui::Margin::symmetric(10, 8))
                    .hint_text("Invite link"),
            );
            let entered = edit.lost_focus() && ui.input(|i| i.key_pressed(Key::Enter));
            if valid && (entered || join.clicked()) {
                app.actions.push(Action::TogetherJoin(app.together.link_draft.clone()));
            }
        });
        ui.add_space(14.0);
        ui.allocate_ui_with_layout(vec2(ui.available_width(), 28.0), Layout::right_to_left(Align::Center), |ui| {
            let flip = super::settings::switch(ui, auto).clicked();
            let label = ui
                .with_layout(Layout::left_to_right(Align::Center), |ui| {
                    ui.add(egui::Label::new(RichText::new("Allow automatic join from Discord").color(theme::text()).font(theme::regular(13.5))).truncate().sense(Sense::click()))
                })
                .inner;
            if flip || label.clicked() {
                app.actions.push(Action::TogetherAutoJoin(!auto));
            }
        });
    });
}

fn session(app: &mut App, ui: &mut Ui) {
    let relay = app.relay();
    let Some(session) = app.together.session.as_ref() else {
        return;
    };
    let hosting = session.hosting;
    let host = session.host_name();
    let connection = session.connection;
    let locked = session.locked;
    let perms = session.perms;
    let host_away = session.host_away;
    let you = session.you.clone();
    let mut peers = session.peers.clone();
    // The host first, then in the order they came.
    peers.sort_by_key(|p| !p.host);
    let most = session.most;
    let chat: Vec<Line> = session.chat.iter().cloned().collect();
    let local_song = !hosting
        && session
            .state
            .as_ref()
            .and_then(|s| s.track.as_ref())
            .is_some_and(|t| !protocol::valid_video_id(&t.video_id));
    let invite = app.together.invite_url(&relay);

    // The heading: whose session, and what can be done with it.
    // The buttons first, from the right; the title gets what's left, so
    // the row never asks the panel for more width than it has.
    let line = match connection {
        Connection::Connecting => "Connecting…".to_owned(),
        Connection::Reconnecting => "Reconnecting…".to_owned(),
        Connection::Connected if host_away => format!("{host} disconnected"),
        Connection::Connected => format!("{}/{most}", peers.len()),
    };
    let title = if hosting { "Your session".to_owned() } else { format!("Listening along with {host}") };
    ui.allocate_ui_with_layout(vec2(ui.available_width(), 40.0), Layout::right_to_left(Align::Center), |ui| {
        ui.spacing_mut().item_spacing.x = 4.0;
        {
            let leave = if hosting { "End" } else { "Leave" };
            if widgets::pill(ui, None, leave, false).clicked() {
                app.actions.push(Action::TogetherLeave);
            }
            if hosting {
                let r = widgets::icon_button(ui, Icon::Settings, 18.0, theme::text_dim(), "Permissions");
                permissions_popup(app, ui, &r, perms, locked);
            }
            if let Some(url) = &invite
                && widgets::icon_button(ui, Icon::Link, 18.0, theme::text_dim(), "Copy invite link").clicked()
            {
                app.actions.push(Action::CopyLink(url.clone()));
            }
        }
        ui.add_space(8.0);
        ui.with_layout(Layout::top_down(Align::Min), |ui| {
            ui.spacing_mut().item_spacing.y = 2.0;
            let width = ui.available_width().max(40.0);
            widgets::clipped_label(ui, &title, theme::semibold(15.0), theme::text(), width, Sense::hover());
            ui.label(RichText::new(line).color(theme::text_dim()).font(theme::regular(12.0)));
        });
    });
    if local_song {
        ui.add_space(6.0);
        ui.label(RichText::new("Local file, can't be shared").color(theme::text_faint()).font(theme::regular(12.0)));
    }
    ui.add_space(10.0);

    // Who is here.
    let people_height = (peers.len() as f32 * 36.0).min(36.0 * 4.5);
    ScrollArea::vertical()
        .id_salt("together-people")
        .max_height(people_height)
        .auto_shrink([false, true])
        .show(ui, |ui| {
            for peer in &peers {
                person(app, ui, peer, you.as_deref() == Some(peer.id.as_str()), hosting);
            }
        });
    ui.add_space(6.0);
    ui.painter().hline(ui.available_rect_before_wrap().x_range(), ui.cursor().top(), Stroke::new(1.0, theme::divider()));
    ui.add_space(6.0);

    // The chat, and the box to write in at the bottom.
    let box_height = 44.0;
    let chat_height = (ui.available_height() - box_height - 8.0).max(80.0);
    ScrollArea::vertical()
        .id_salt("together-chat")
        .max_height(chat_height)
        .auto_shrink([false, false])
        .stick_to_bottom(true)
        .show(ui, |ui| {
            for (i, line) in chat.iter().enumerate() {
                let under = i > 0 && line.follows(&chat[i - 1]);
                chat_line(app, ui, line, under, you.as_deref());
            }
        });
    ui.add_space(8.0);
    // The send button first, from the right; the box takes the rest.
    ui.allocate_ui_with_layout(vec2(ui.available_width(), 36.0), Layout::right_to_left(Align::Center), |ui| {
        let can_send = !app.together.draft.trim().is_empty() && connection == Connection::Connected;
        let send = widgets::icon_button(ui, Icon::Send, 18.0, if can_send { theme::text() } else { theme::text_faint() }, "Send");
        ui.add_space(4.0);
        let edit = ui.add(
            egui::TextEdit::singleline(&mut app.together.draft)
                .id(Id::new("together-draft"))
                .desired_width(ui.available_width())
                .margin(egui::Margin::symmetric(10, 8))
                .char_limit(500)
                .hint_text("Message"),
        );
        let entered = edit.lost_focus() && ui.input(|i| i.key_pressed(Key::Enter));
        if can_send && (entered || send.clicked()) {
            app.actions.push(Action::TogetherSend);
        }
        if entered {
            // Enter sends and keeps the box ready for the next line.
            edit.request_focus();
        }
    });
}

/// A row in the list: picture, name, the app's version, how they're
/// keeping up; for the host, a way to remove them.
fn person(app: &mut App, ui: &mut Ui, peer: &Peer, is_you: bool, hosting: bool) {
    let (rect, response) = ui.allocate_exact_size(vec2(ui.available_width(), 36.0), Sense::hover());
    if response.hovered() {
        ui.painter().rect_filled(rect, CornerRadius::same(6), theme::surface_hover());
    }
    let pic = Rect::from_center_size(egui::pos2(rect.left() + 18.0, rect.center().y), vec2(26.0, 26.0));
    avatar(app, ui, pic, &peer.name, peer.avatar.as_deref());
    let mut x = pic.right() + 10.0;
    let name = if is_you { format!("{} (you)", peer.name) } else { peer.name.clone() };
    let name_rect = ui.painter().text(egui::pos2(x, rect.center().y), Align2::LEFT_CENTER, &name, theme::semibold(13.5), theme::text());
    x = name_rect.right() + 8.0;
    if let Some(version) = &peer.version {
        let v = ui.painter().text(egui::pos2(x, rect.center().y), Align2::LEFT_CENTER, format!("v{version}"), theme::regular(11.5), theme::text_faint());
        x = v.right() + 8.0;
    }
    let _ = x;
    // The right end: the host's mark, or how this listener is doing.
    let right = rect.right() - 8.0;
    let kick_room = if hosting && !peer.host { 26.0 } else { 0.0 };
    let label = if peer.host { "Host" } else { peer.status.label() };
    ui.painter().text(egui::pos2(right - kick_room, rect.center().y), Align2::RIGHT_CENTER, label, theme::regular(11.5), theme::text_faint());
    if kick_room > 0.0 && response.hovered() {
        let kick = Rect::from_center_size(egui::pos2(right - 10.0, rect.center().y), vec2(22.0, 22.0));
        let mut child = ui.new_child(egui::UiBuilder::new().max_rect(kick));
        if widgets::icon_button(&mut child, Icon::Close, 14.0, theme::text_dim(), &format!("Remove {}", peer.name)).clicked() {
            app.actions.push(Action::TogetherKick(peer.id.clone()));
        }
    }
}


/// `under`: it goes under the name of the message above.
fn chat_line(app: &mut App, ui: &mut Ui, line: &Line, under: bool, you: Option<&str>) {
    let Some((id, name, avatar_url)) = &line.from else {
        // A note: someone came or went.
        ui.add_space(2.0);
        ui.vertical_centered(|ui| {
            ui.label(RichText::new(&line.text).color(theme::text_faint()).font(theme::regular(12.0)));
        });
        ui.add_space(2.0);
        return;
    };
    if !under {
        ui.add_space(4.0);
    }
    ui.horizontal_top(|ui| {
        let (pic, _) = ui.allocate_exact_size(vec2(24.0, if under { 0.0 } else { 24.0 }), Sense::hover());
        if !under {
            avatar(app, ui, pic, name, avatar_url.as_deref());
        }
        ui.add_space(6.0);
        ui.vertical(|ui| {
            if !under {
                ui.horizontal(|ui| {
                    ui.spacing_mut().item_spacing.x = 6.0;
                    let who = if you == Some(id.as_str()) { "You" } else { name.as_str() };
                    ui.label(RichText::new(who).font(theme::semibold(13.0)).color(theme::text()));
                    ui.label(RichText::new(clock(line.ts)).font(theme::regular(11.0)).color(theme::text_faint()));
                });
            }
            ui.add(egui::Label::new(RichText::new(&line.text).font(theme::regular(13.5)).color(theme::text_dim())).wrap().selectable(true));
        });
    });
}

/// A person's picture in a circle: theirs from Discord, or their initial.
fn avatar(app: &mut App, ui: &Ui, rect: Rect, name: &str, url: Option<&str>) {
    if let Some(url) = protocol::safe_avatar(url) {
        widgets::paint_art(ui, &mut app.images, Some(url), rect, rect.width() / 2.0, true);
        return;
    }
    let hue = name.bytes().fold(0u32, |h, b| h.wrapping_mul(31).wrapping_add(u32::from(b))) % 360;
    let color = egui::ecolor::Hsva::new(hue as f32 / 360.0, 0.45, 0.55, 1.0);
    ui.painter().circle_filled(rect.center(), rect.width() / 2.0, egui::Color32::from(color));
    let initial = name.chars().next().map_or_else(|| "?".to_owned(), |c| c.to_uppercase().collect());
    ui.painter().text(rect.center(), Align2::CENTER_CENTER, initial, theme::semibold(rect.width() * 0.5), egui::Color32::WHITE);
}

/// "14:05", in this PC's time.
fn clock(ts: i64) -> String {
    let offset = crate::platform::utc_offset_minutes();
    let minutes = (ts / 60_000 + i64::from(offset)).rem_euclid(24 * 60);
    format!("{:02}:{:02}", minutes / 60, minutes % 60)
}

/// "Join session?", for an invite opened from a link.
pub fn invite_dialog(app: &mut App, ctx: &egui::Context) {
    if app.together.invite.is_none() {
        return;
    }
    let mut answer = None;
    let in_one = app.together.session.is_some();
    let response = egui::Modal::new(Id::new("together-invite"))
        .frame(
            egui::Frame::new()
                .fill(theme::popup())
                .corner_radius(CornerRadius::same(12))
                .inner_margin(egui::Margin::same(24))
                .stroke(Stroke::new(1.0, theme::divider())),
        )
        .backdrop_color(theme::SCRIM)
        .show(ctx, |ui: &mut Ui| {
            ui.set_width(320.0);
            ui.label(RichText::new(if in_one { "Switch sessions?" } else { "Join session?" }).font(theme::bold(20.0)));
            ui.add_space(18.0);
            ui.with_layout(Layout::right_to_left(Align::Center), |ui| {
                ui.spacing_mut().item_spacing.x = 10.0;
                if widgets::pill(ui, Some(Icon::Users), "Join", true).clicked() {
                    answer = Some(true);
                }
                if widgets::pill(ui, None, "Cancel", false).clicked() {
                    answer = Some(false);
                }
            });
        });
    if response.should_close() && answer.is_none() {
        answer = Some(false);
    }
    if let Some(yes) = answer {
        app.actions.push(Action::TogetherAnswerInvite(yes));
    }
}

/// The permissions popup under the settings icon. Its open state is kept
/// here, changed once a frame: egui's own toggle ran again in the frame's
/// second pass (a popup's first frame sizes itself) and closed it at once.
/// A click outside it, or Escape, closes it.
fn permissions_popup(app: &mut App, ui: &mut Ui, anchor: &egui::Response, perms: protocol::Perms, locked: bool) {
    let id = anchor.id.with("permissions-open");
    let frame = ui.ctx().cumulative_frame_nr();
    let (mut open, toggled_at) = ui.ctx().data(|d| d.get_temp::<(bool, u64)>(id)).unwrap_or((false, u64::MAX));
    let mut at = toggled_at;
    if anchor.clicked() && toggled_at != frame {
        open = !open;
        at = frame;
    }
    if open {
        let shown = egui::Popup::from_response(anchor)
            .open(true)
            .close_behavior(egui::PopupCloseBehavior::IgnoreClicks)
            .show(|ui| permissions(app, ui, perms, locked));
        let outside = ui.input(|i| i.pointer.any_click())
            && !anchor.clicked()
            && shown.as_ref().is_some_and(|s| !s.response.contains_pointer());
        if (outside || ui.input(|i| i.key_pressed(Key::Escape))) && toggled_at != frame {
            open = false;
            at = frame;
        }
    }
    ui.ctx().data_mut(|d| d.insert_temp(id, (open, at)));
}

/// The host's permissions popup: what listeners may do, all of it at once,
/// and whether new people may join.
fn permissions(app: &mut App, ui: &mut Ui, perms: protocol::Perms, locked: bool) {
    ui.set_width(270.0);
    ui.add_space(4.0);
    let mut p = perms;
    let mut changed = false;
    if switch_row(ui, "Add songs", p.add) {
        p.add = !p.add;
        changed = true;
    }
    if switch_row(ui, "Play, pause, skip and seek", p.playback) {
        p.playback = !p.playback;
        changed = true;
    }
    if switch_row(ui, "Play and remove queued songs", p.queue) {
        p.queue = !p.queue;
        changed = true;
    }
    ui.separator();
    if switch_row(ui, "Full control", p.full()) {
        let on = !p.full();
        p = protocol::Perms { add: on, playback: on, queue: on };
        changed = true;
    }
    ui.separator();
    if switch_row(ui, "Let new people join", !locked) {
        app.actions.push(Action::TogetherLock(!locked));
    }
    if changed {
        app.actions.push(Action::TogetherPerms(p));
    }
}

/// A label and a switch across the row; true when either was clicked.
fn switch_row(ui: &mut Ui, label: &str, on: bool) -> bool {
    ui.allocate_ui_with_layout(vec2(ui.available_width(), 30.0), Layout::right_to_left(Align::Center), |ui| {
        let flip = super::settings::switch(ui, on).clicked();
        let text = ui
            .with_layout(Layout::left_to_right(Align::Center), |ui| {
                ui.add(egui::Label::new(RichText::new(label).color(theme::text()).font(theme::regular(13.5))).truncate().sense(Sense::click()))
            })
            .inner;
        flip || text.clicked()
    })
    .inner
}
