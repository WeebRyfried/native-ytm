//! Settings, in plain words: cards of switches and choices, with the
//! technical ones (yt-dlp, application ids, API keys, folders) kept under
//! Advanced.

use egui::{Align, Color32, CornerRadius, CursorIcon, Layout, Margin, Rect, Response, RichText, Sense, Stroke, Ui, Vec2, pos2, vec2};

use crate::app::App;
use crate::model::{Action, LibraryTab, Route};
use crate::settings::Settings;
use crate::theme::{self, Icon};
use crate::ui::widgets;

/// The room a row keeps on its right for its switch, slider or button.
const TOGGLE_W: f32 = 48.0;

pub fn show(app: &mut App, ui: &mut Ui) {
    ui.add_space(8.0);
    ui.label(RichText::new("Settings").font(theme::bold(30.0)));
    let mut draft = app.settings_draft.take().unwrap_or_else(|| app.settings.clone());
    // A column of readable width, however wide the window.
    let width = ui.available_width().min(860.0);
    ui.allocate_ui_with_layout(vec2(width, 0.0), Layout::top_down(Align::Min), |ui| {
        ui.set_width(width);
        account(app, ui, &mut draft);
        playback(ui, &mut draft);
        quality(app, ui, &mut draft);
        your_music(app, ui, &mut draft);
        storage(app, ui, &mut draft);
        connections(app, ui, &mut draft);
        appearance(app, ui, &mut draft);
        updates(app, ui, &mut draft);
        ytdlp(app, ui, &mut draft);
        keyboard(ui);
        advanced(app, ui, &mut draft);
        about(ui);
    });

    if draft != app.settings {
        app.actions.push(Action::ApplySettings(Box::new(draft)));
    } else {
        app.settings_draft = None;
    }
}

fn account(app: &mut App, ui: &mut Ui, draft: &mut Settings) {
    card(ui, "Account", |ui| {
        if app.signed_in {
            let name = app.account.as_ref().map_or("Your YouTube Music account".to_owned(), |a| match &a.handle {
                Some(handle) => format!("{} \u{00b7} {handle}", a.name),
                None => a.name.clone(),
            });
            let mut sign_out = false;
            row(ui, &name, "Signed in. Kept encrypted on this PC.", 120.0, |ui| {
                sign_out = widgets::pill(ui, Some(Icon::SignOut), "Sign out", false).clicked();
            });
            if sign_out {
                app.actions.push(Action::SignOut);
            }
        } else {
            let mut sign_in = false;
            row(ui, "Not signed in", "Sign in for your library, likes and Premium quality.", 110.0, |ui| {
                sign_in = widgets::pill(ui, Some(Icon::SignIn), "Sign in", true).clicked();
            });
            if sign_in {
                app.actions.push(Action::OpenSignIn);
            }
        }
        divider(ui);
        let mut auto = draft.browser_sign_in == Some(true);
        toggle_row(ui, "Sign in from your browser", "Whenever you're signed out, through yt-dlp.", &mut auto);
        if auto != (draft.browser_sign_in == Some(true)) {
            draft.browser_sign_in = Some(auto);
        }
        if auto {
            ui.horizontal_wrapped(|ui| {
                ui.spacing_mut().item_spacing = vec2(8.0, 8.0);
                if widgets::chip(ui, "Any browser", draft.sign_in_browser.is_empty()).clicked() {
                    draft.sign_in_browser.clear();
                }
                for id in crate::ytdlp::installed_browsers() {
                    if widgets::chip(ui, crate::ytdlp::browser_name(id), draft.sign_in_browser == id).clicked() {
                        draft.sign_in_browser = id.to_owned();
                    }
                }
            });
            ui.add_space(8.0);
            note(ui, Icon::Info, "Chrome and Edge lock their sign-in away from other apps; Firefox works.");
        }
    });
}

fn playback(ui: &mut Ui, draft: &mut Settings) {
    card(ui, "Playback", |ui| {
        toggle_row(ui, "Keep the music going", "Play similar songs when the queue ends.", &mut draft.autoplay);
        divider(ui);
        toggle_row(ui, "Even out loudness", "Keep every song at the same volume.", &mut draft.normalize);
        divider(ui);
        toggle_row(ui, "Pick up where you left off", "Reopen with the last queue.", &mut draft.restore_session);
        divider(ui);
        toggle_row(ui, "Gapless playback", "No silence between songs.", &mut draft.gapless);
        divider(ui);
        toggle_row(
            ui,
            "Smart crossfade",
            "Blend songs where they go quiet. Albums play as made.",
            &mut draft.crossfade,
        );
        if draft.crossfade {
            ui.horizontal(|ui| {
                ui.add_space(2.0);
                ui.label(RichText::new("Overlap at most").color(theme::text_dim()));
                ui.spacing_mut().slider_width = (ui.available_width() - 150.0).clamp(160.0, 420.0);
                ui.add(
                    egui::Slider::new(&mut draft.crossfade_secs, 1.0..=12.0)
                        .step_by(1.0)
                        .suffix(" s")
                        .fixed_decimals(0)
                        .trailing_fill(true),
                );
            });
            ui.add_space(14.0);
        }
    });
}

fn quality(app: &mut App, ui: &mut Ui, draft: &mut Settings) {
    let ytdlp = app.backend.ytdlp_found().is_some();
    let runtime = app.js_runtime_found();
    let playing = app.stream_quality().map(str::to_owned);
    card(ui, "Sound quality", |ui| {
        let detail = "256 kb/s with YouTube Music Premium, instead of about 130.";
        toggle_row(ui, "Premium quality", detail, &mut draft.premium_quality);
        if draft.premium_quality {
            let status = if !app.signed_in {
                Some("Sign in with a Premium account.".to_owned())
            } else if !ytdlp {
                Some("Needs yt-dlp: install it under yt-dlp, below.".to_owned())
            } else if !runtime {
                Some("yt-dlp needs Deno or Node.js: winget install OpenJS.NodeJS.LTS".to_owned())
            } else {
                None
            };
            if let Some(status) = status {
                note(ui, Icon::Info, &status);
            }
        }
        if let Some(quality) = playing {
            divider(ui);
            row(ui, "Playing now", "", 180.0, |ui| {
                ui.label(RichText::new(quality).font(theme::medium(13.5)).color(theme::text_dim()));
            });
        }
        divider(ui);
        toggle_row(
            ui,
            "Synced lyrics",
            "Word by word, from Better Lyrics' sources and LRCLIB.",
            &mut draft.synced_lyrics,
        );
        if draft.synced_lyrics {
            divider(ui);
            toggle_row(
                ui,
                "Translations",
                "Show what each line means under it.",
                &mut draft.lyric_translations,
            );
        }
        divider(ui);
        toggle_row(
            ui,
            "Readings over Japanese lyrics",
            "Romaji or furigana, in the full-window player.",
            &mut draft.lyric_readings,
        );
        if draft.lyric_readings {
            ui.horizontal(|ui| {
                ui.spacing_mut().item_spacing.x = 8.0;
                for (style, label) in [(crate::readings::Style::Romaji, "Romaji"), (crate::readings::Style::Kana, "Furigana")] {
                    if widgets::chip(ui, label, draft.reading_style == style).clicked() {
                        draft.reading_style = style;
                    }
                }
            });
            ui.add_space(16.0);
        }
        divider(ui);
        toggle_row(
            ui,
            "Match lyrics to Bluetooth delay",
            "Off for a song whose lyrics you moved by hand.",
            &mut draft.lyric_bluetooth,
        );
        // Windows does not say how late the headphones are.
        if draft.lyric_bluetooth && app.player.on_bluetooth() {
            ui.horizontal(|ui| {
                ui.label(RichText::new("Delay").color(theme::text_dim()));
                ui.spacing_mut().slider_width = (ui.available_width() - 150.0).clamp(160.0, 420.0);
                ui.add(
                    egui::Slider::new(&mut draft.bluetooth_delay, 0..=600)
                        .step_by(10.0)
                        .suffix(" ms")
                        .trailing_fill(true),
                );
            });
            ui.add_space(14.0);
        }
        divider(ui);
        toggle_row(ui, "Equalizer", "", &mut draft.eq);
        if draft.eq {
            equalizer(ui, draft);
        }
    });
}

/// The equaliser's presets, then its ten bands, each a slider.
fn equalizer(ui: &mut Ui, draft: &mut Settings) {
    use crate::player::eq::{BANDS, PRESETS, RANGE};
    ui.horizontal_wrapped(|ui| {
        ui.spacing_mut().item_spacing = vec2(8.0, 8.0);
        for (name, gains) in PRESETS {
            if widgets::chip(ui, name, draft.eq_preset == name).clicked() {
                draft.eq_gains = gains;
                draft.eq_preset = name.to_owned();
            }
        }
        if draft.eq_preset == "Custom" {
            widgets::chip(ui, "Custom", true);
        }
    });
    ui.add_space(12.0);
    eq_curve(ui, &draft.eq_gains);
    ui.add_space(10.0);
    let mut changed = false;
    let column = ((ui.available_width() - 8.0) / BANDS.len() as f32).max(36.0);
    ui.horizontal(|ui| {
        ui.spacing_mut().item_spacing.x = 0.0;
        ui.spacing_mut().slider_width = 120.0;
        for (band, freq) in BANDS.iter().enumerate() {
            ui.allocate_ui_with_layout(vec2(column, 170.0), Layout::top_down(Align::Center), |ui| {
                let gain = &mut draft.eq_gains[band];
                // In a box its own width, so the column centres it.
                let thickness = ui.spacing().interact_size.y;
                let response = ui
                    .allocate_ui_with_layout(vec2(thickness, 124.0), Layout::top_down(Align::Center), |ui| {
                        ui.add(egui::Slider::new(&mut *gain, -RANGE..=RANGE).vertical().step_by(0.5).show_value(false))
                    })
                    .inner;
                if response.double_clicked() {
                    *gain = 0.0;
                    changed = true;
                }
                changed |= response.changed();
                let response = response.on_hover_text(format!("{:+.1} dB", *gain));
                let _ = response;
                let label = if *freq >= 1000.0 { format!("{}k", freq / 1000.0) } else { format!("{freq}") };
                ui.label(RichText::new(label).font(theme::regular(11.5)).color(theme::text_dim()));
            });
        }
    });
    if changed {
        draft.eq_preset = "Custom".into();
    }
    ui.add_space(10.0);
}

/// What the bands make of the sound, as a curve: the filters' combined
/// response from 20 Hz to 20 kHz (on a log scale, as heard), with 0 dB and
/// a mark at each band's centre.
fn eq_curve(ui: &mut Ui, gains: &[f32; 10]) {
    use crate::player::eq::{BANDS, RANGE, response_db};
    let width = ui.available_width();
    let (rect, _) = ui.allocate_exact_size(vec2(width, 120.0), Sense::hover());
    let painter = ui.painter_at(rect);
    painter.rect_filled(rect, CornerRadius::same(8), theme::surface());
    let inner = rect.shrink2(vec2(12.0, 10.0));
    let (lo, hi) = (20f32.ln(), 20_000f32.ln());
    // ±6 dB, or the whole ±12 once a band goes past 6: a gentle curve
    // still reads as one.
    let scale = if gains.iter().any(|g| g.abs() > RANGE / 2.0) { RANGE } else { RANGE / 2.0 };
    let x_of = |freq: f32| inner.left() + (freq.ln() - lo) / (hi - lo) * inner.width();
    let y_of = |db: f32| inner.center().y - (db / scale).clamp(-1.0, 1.0) * inner.height() / 2.0;
    // 0 dB, and halfway either way, faint.
    painter.hline(inner.x_range(), y_of(0.0), Stroke::new(1.0, theme::divider()));
    for db in [-scale / 2.0, scale / 2.0] {
        painter.hline(inner.x_range(), y_of(db), Stroke::new(1.0, theme::divider().gamma_multiply(0.45)));
    }
    let points: Vec<egui::Pos2> = (0..=160)
        .map(|i| {
            let freq = (lo + (hi - lo) * i as f32 / 160.0).exp();
            pos2(x_of(freq), y_of(response_db(gains, freq, 48_000)))
        })
        .collect();
    // The area between the curve and 0 dB, softly, then the curve.
    let zero = y_of(0.0);
    let fill = theme::accent().gamma_multiply(0.18);
    let mut mesh = egui::Mesh::default();
    for (i, p) in points.iter().enumerate() {
        mesh.colored_vertex(*p, fill);
        mesh.colored_vertex(pos2(p.x, zero), fill);
        if i > 0 {
            let k = (i as u32) * 2;
            mesh.add_triangle(k - 2, k - 1, k);
            mesh.add_triangle(k - 1, k + 1, k);
        }
    }
    painter.add(egui::Shape::mesh(mesh));
    painter.add(egui::Shape::line(points, Stroke::new(2.0, theme::accent())));
    for (band, freq) in BANDS.iter().enumerate() {
        let at = pos2(x_of(*freq), y_of(response_db(gains, *freq, 48_000)));
        let lifted = gains[band].abs() >= 0.05;
        painter.circle_filled(at, if lifted { 3.5 } else { 2.5 }, if lifted { theme::text() } else { theme::text_faint() });
    }
}

/// The folders of the person's own music.
fn your_music(app: &mut App, ui: &mut Ui, draft: &mut Settings) {
    let songs = app.local.songs().len();
    let albums = app.local.albums();
    let scanning = app.local.scanning();
    let picking = app.picking_folder;
    card(ui, "Music on this PC", |ui| {
        let detail = if draft.local_folders.is_empty() {
            "Play your own MP3, FLAC, M4A, Ogg and WAV files. Add a folder, or drop one on the window.".to_owned()
        } else {
            match scanning {
                Some(seen) => format!("Looking through your folders\u{2026} {seen} files so far."),
                None => format!(
                    "{} in {}.",
                    widgets::songs(songs),
                    if albums == 1 { "1 album".to_owned() } else { format!("{albums} albums") }
                ),
            }
        };
        let (mut add, mut rescan) = (false, false);
        row(ui, "Your folders", &detail, 230.0, |ui| {
            add = widgets::pill(ui, Some(Icon::FolderPlus), if picking { "Choosing\u{2026}" } else { "Add a folder" }, draft.local_folders.is_empty()).clicked();
            if !draft.local_folders.is_empty() {
                rescan = widgets::icon_button(ui, Icon::Refresh, 18.0, theme::text_dim(), "Look through the folders again").clicked();
            }
        });
        if add {
            app.actions.push(Action::AddLocalFolder);
        }
        if rescan {
            app.actions.push(Action::RescanLocal);
        }
        let mut gone = None;
        for folder in &draft.local_folders {
            divider(ui);
            let (rect, response) = ui.allocate_exact_size(vec2(ui.available_width(), 46.0), Sense::hover());
            Icon::Folder
                .image(theme::text_dim(), 18.0)
                .paint_at(ui, Rect::from_center_size(pos2(rect.left() + 9.0, rect.center().y), Vec2::splat(18.0)));
            let text_w = rect.width() - 34.0 - 90.0;
            let mut label = ui.new_child(
                egui::UiBuilder::new()
                    .max_rect(Rect::from_min_max(pos2(rect.left() + 32.0, rect.top()), pos2(rect.left() + 32.0 + text_w, rect.bottom())))
                    .layout(Layout::left_to_right(Align::Center)),
            );
            widgets::clipped_label(&mut label, folder, theme::regular(14.0), theme::text(), text_w, Sense::hover());
            let mut buttons = ui.new_child(
                egui::UiBuilder::new()
                    .max_rect(Rect::from_min_max(pos2(rect.right() - 90.0, rect.top()), rect.max))
                    .layout(Layout::right_to_left(Align::Center)),
            );
            buttons.spacing_mut().item_spacing.x = 2.0;
            if widgets::icon_button(&mut buttons, Icon::Close, 16.0, theme::text_dim(), "Stop playing music from this folder").clicked() {
                gone = Some(folder.clone());
            }
            if widgets::icon_button(&mut buttons, Icon::External, 16.0, theme::text_dim(), "Open in Explorer").clicked() {
                crate::platform::open_folder(std::path::Path::new(folder));
            }
            let _ = response;
        }
        if let Some(folder) = gone {
            draft.local_folders.retain(|f| *f != folder);
        }
        if !draft.local_folders.is_empty() {
            ui.add_space(6.0);
        }
    });
}

/// Whether a newer version is out, and moving to it in one click.
fn updates(app: &mut App, ui: &mut Ui, draft: &mut Settings) {
    use crate::update::State;
    let state = app.updater.state();
    card(ui, "Updates", |ui| {
        let version = env!("CARGO_PKG_VERSION");
        let (title, detail) = match &state {
            State::Idle => (format!("Native YTM {version}"), "".to_owned()),
            State::Checking => (format!("Native YTM {version}"), "Checking\u{2026}".to_owned()),
            State::UpToDate => (format!("Native YTM {version}"), "Up to date.".to_owned()),
            State::Available(release) => (
                format!("Version {} is out", release.version),
                format!(
                    "{}{}The music carries on through the restart.",
                    release.summary,
                    if release.summary.is_empty() { "" } else { " " }
                ),
            ),
            State::Downloading(release, done) => (format!("Updating to {}", release.version), format!("Downloading\u{2026} {:.0}%", done * 100.0)),
            State::Ready(_) => ("Restarting\u{2026}".to_owned(), "The new version is starting.".to_owned()),
            State::Failed(error) => (format!("Native YTM {version}"), error.clone()),
        };
        let mut clicked = None;
        row(ui, &title, &detail, 250.0, |ui| match &state {
            State::Available(release) => {
                if widgets::pill(ui, Some(Icon::Update), "Update now", true).clicked() {
                    clicked = Some(Action::InstallUpdate);
                }
                if widgets::icon_button(ui, Icon::External, 16.0, theme::text_dim(), "What's new, on GitHub").clicked() {
                    clicked = Some(Action::OpenUrl(release.page.clone()));
                }
            }
            State::Checking | State::Downloading(..) | State::Ready(_) => widgets::spinner_of(ui, 18.0, theme::text_dim()),
            _ => {
                if widgets::pill(ui, Some(Icon::Refresh), "Check for updates", false).clicked() {
                    clicked = Some(Action::CheckForUpdates);
                }
                if widgets::icon_button(ui, Icon::Mix, 16.0, theme::text_dim(), "What's new in each version").clicked() {
                    clicked = Some(Action::ShowWhatsNew);
                }
            }
        });
        if let State::Downloading(_, done) = state {
            let (rect, _) = ui.allocate_exact_size(vec2(ui.available_width(), 4.0), Sense::hover());
            ui.painter().rect_filled(rect, CornerRadius::same(2), theme::surface_active());
            let filled = Rect::from_min_size(rect.min, vec2(rect.width() * done.clamp(0.0, 1.0), rect.height()));
            ui.painter().rect_filled(filled, CornerRadius::same(2), theme::accent());
            ui.add_space(14.0);
            theme::repaint_in(ui.ctx(), std::time::Duration::from_millis(120));
        }
        if let Some(action) = clicked {
            app.actions.push(action);
        }
        divider(ui);
        toggle_row(ui, "Check for updates automatically", "", &mut draft.check_updates);
        if draft.check_updates {
            divider(ui);
            toggle_row(ui, "Install updates automatically", "", &mut draft.auto_install);
        }
    });
}

/// yt-dlp: whether it is here and up to date, installed or updated in a
/// click.
fn ytdlp(app: &mut App, ui: &mut Ui, draft: &mut Settings) {
    use crate::app::Job;
    let found = app.backend.ytdlp_found();
    let job = app.tools.job;
    card(ui, "yt-dlp", |ui| {
        let newer = match (&app.tools.version, &app.tools.latest) {
            (Some(have), Some(latest)) if crate::ytdlp::newer(latest, have) => Some(latest.clone()),
            _ => None,
        };
        let detail = match (&found, job) {
            (None, Some(Job::Installing)) => "Installing\u{2026}".to_owned(),
            (None, _) => "Not installed. Needed for browser sign-in and Premium quality.".to_owned(),
            (Some(_), Some(Job::Checking)) => "Checking\u{2026}".to_owned(),
            (Some(_), Some(Job::Updating)) => "Updating\u{2026}".to_owned(),
            (Some(_), _) => match (&newer, &app.tools.said, &app.tools.version) {
                (Some(latest), _, _) => format!("Version {latest} is out."),
                (None, Some((said, _)), _) => said.clone(),
                (None, None, Some(version)) => format!("Version {version}."),
                (None, None, None) => "Installed.".to_owned(),
            },
        };
        let title = match &app.tools.version {
            Some(version) if found.is_some() => format!("yt-dlp {version}"),
            _ => "yt-dlp".to_owned(),
        };
        let mut clicked = None;
        row(ui, &title, &detail, 220.0, |ui| {
            if job.is_some() {
                widgets::spinner_of(ui, 18.0, theme::text_dim());
            } else if found.is_none() {
                if widgets::pill(ui, Some(Icon::Download), "Install", true).clicked() {
                    clicked = Some(Action::InstallYtDlp);
                }
            } else if newer.is_some() {
                if widgets::pill(ui, Some(Icon::Update), "Update", true).clicked() {
                    clicked = Some(Action::UpdateYtDlp);
                }
            } else if widgets::pill(ui, Some(Icon::Refresh), "Check for update", false).clicked() {
                clicked = Some(Action::CheckYtDlp);
            }
        });
        if let Some(action) = clicked {
            app.actions.push(action);
        }
        if let Some((said, true)) = &app.tools.said
            && found.is_none()
        {
            note(ui, Icon::Alert, said);
        }
        divider(ui);
        toggle_row(ui, "Update automatically", "Checked once a day.", &mut draft.ytdlp_auto_update);
        divider(ui);
        toggle_row(ui, "Use yt-dlp when a stream fails", "", &mut draft.use_ytdlp);
    });
    // Its version, the first time this is seen.
    if found.is_some() && app.tools.version.is_none() && job.is_none() && !ui.data(|d| d.get_temp::<bool>(egui::Id::new("ytdlp-asked")).unwrap_or(false)) {
        ui.data_mut(|d| d.insert_temp(egui::Id::new("ytdlp-asked"), true));
        app.actions.push(Action::CheckYtDlp);
    }
}

fn storage(app: &mut App, ui: &mut Ui, draft: &mut Settings) {
    let usage = app.audio_cache.usage();
    let sizes = app.storage();
    card(ui, "Downloads and storage", |ui| {
        storage_bar(ui, sizes);
        divider(ui);
        let detail = if usage.saved == 0 {
            "None yet. Download from any song, album or playlist menu.".to_owned()
        } else {
            format!("{}, {}. Play offline.", widgets::songs(usage.saved), megabytes(usage.saved_bytes))
        };
        let mut open = false;
        row(ui, "Downloaded songs", &detail, 120.0, |ui| {
            open = widgets::pill(ui, Some(Icon::CircleCheck), "Open", false).clicked();
        });
        if open {
            app.actions.push(Action::Navigate(Route::Library(LibraryTab::Cached)));
        }
        divider(ui);
        let detail = format!(
            "Kept so they start at once and play offline. Now {}, {}.",
            widgets::songs(usage.kept),
            megabytes(usage.kept_bytes)
        );
        let mut clear = false;
        row(ui, "Recently played songs", &detail, 120.0, |ui| {
            clear = widgets::pill(ui, Some(Icon::Trash), "Clear", false).clicked();
        });
        if clear {
            app.actions.push(Action::ClearSongCache);
        }
        ui.horizontal(|ui| {
            ui.add_space(2.0);
            ui.label(RichText::new("Keep up to").color(theme::text_dim()));
            ui.spacing_mut().slider_width = (ui.available_width() - 150.0).clamp(160.0, 420.0);
            ui.add(egui::Slider::new(&mut draft.cached_songs, 0..=1000).step_by(10.0).suffix(" songs").trailing_fill(true));
        });
        ui.add_space(8.0);
        divider(ui);
        let measured = |bytes: fn(&crate::app::Storage) -> u64| sizes.as_ref().map_or_else(|| "measuring\u{2026}".to_owned(), |s| megabytes(bytes(s)));
        let mut clear = false;
        row(ui, "Artwork", &format!("{}.", measured(|s| s.artwork)), 120.0, |ui| {
            clear = widgets::pill(ui, Some(Icon::Trash), "Clear", false).clicked();
        });
        if clear {
            app.actions.push(Action::ClearImageCache);
        }
        divider(ui);
        let mut clear = false;
        row(ui, "Lyrics", &format!("{}.", measured(|s| s.lyrics)), 120.0, |ui| {
            clear = widgets::pill(ui, Some(Icon::Trash), "Clear", false).clicked();
        });
        if clear {
            app.actions.push(Action::ClearLyricsCache);
        }
    });
}

/// The widths of a bar's segments for their shares of `total`: each at
/// least `least`, the larger ones narrowed in proportion to make room.
fn segment_widths(shares: &[f32], total: f32, least: f32) -> Vec<f32> {
    let least = least.min(total / shares.len().max(1) as f32);
    let mut small = vec![false; shares.len()];
    // Raising one to the least can push another under it: settle.
    loop {
        let fixed = small.iter().filter(|s| **s).count() as f32 * least;
        let rest: f32 = shares.iter().zip(&small).filter(|(_, s)| !**s).map(|(v, _)| v).sum::<f32>().max(f32::EPSILON);
        let room = (total - fixed).max(0.0);
        let mut changed = false;
        for (i, share) in shares.iter().enumerate() {
            if !small[i] && share / rest * room < least {
                small[i] = true;
                changed = true;
            }
        }
        if !changed {
            return shares.iter().zip(&small).map(|(v, s)| if *s { least } else { v / rest * room }).collect();
        }
    }
}

/// What the app keeps on this PC, as one bar of a colour per kind, with a
/// key beneath: pointing at either picks out that kind.
fn storage_bar(ui: &mut Ui, sizes: Option<crate::app::Storage>) {
    let id = egui::Id::new("storage-bar");
    ui.add_space(18.0);
    let Some(sizes) = sizes else {
        ui.label(RichText::new("Measuring\u{2026}").color(theme::text_dim()));
        ui.add_space(18.0);
        return;
    };
    let parts = [
        ("Downloads", sizes.downloads, theme::accent()),
        ("Recently played", sizes.recent, Color32::from_rgb(0xff, 0x9f, 0x0a)),
        ("Artwork", sizes.artwork, Color32::from_rgb(0x0a, 0x84, 0xff)),
        ("Music on this PC", sizes.local, Color32::from_rgb(0x30, 0xd1, 0x58)),
        ("Lyrics", sizes.lyrics, Color32::from_rgb(0xbf, 0x5a, 0xf2)),
        ("Other", sizes.other, Color32::from_gray(0x8e)),
    ];
    let total: u64 = parts.iter().map(|p| p.1).sum();

    ui.horizontal(|ui| {
        ui.spacing_mut().item_spacing.x = 8.0;
        ui.label(RichText::new(megabytes(total)).font(theme::bold(22.0)));
        let whose = if sizes.music > 0 { "used by Native YTM and your music" } else { "used by Native YTM" };
        ui.label(RichText::new(whose).color(theme::text_dim()));
        if let Some(free) = sizes.free {
            ui.with_layout(Layout::right_to_left(Align::Center), |ui| {
                ui.label(RichText::new(format!("{} free on this drive", megabytes(free))).color(theme::text_dim()).font(theme::regular(13.0)));
            });
        }
    });
    ui.add_space(10.0);

    // The kind pointed at, last frame, in the bar or its key.
    let picked: Option<usize> = ui.data(|d| d.get_temp(id));
    let mut pointed = None;
    let (rect, response) = ui.allocate_exact_size(vec2(ui.available_width(), 14.0), Sense::hover());
    let painter = ui.painter();
    painter.rect_filled(rect, CornerRadius::same(7), theme::surface_active());
    let shown: Vec<usize> = (0..parts.len()).filter(|i| parts[*i].1 > 0).collect();
    // Each grows into its share; however small, wide enough to be seen
    // and pointed at, the rest giving way.
    let shares: Vec<f32> = shown
        .iter()
        .map(|&i| ui.ctx().animate_value_with_time(id.with(i), parts[i].1 as f32 / total.max(1) as f32, 0.45))
        .collect();
    let widths = segment_widths(&shares, rect.width(), 12.0);
    let mut x = rect.left();
    for (n, (&i, width)) in shown.iter().zip(widths).enumerate() {
        let (_, _, color) = parts[i];
        let width = width.min(rect.right() - x);
        let segment = Rect::from_min_max(pos2(x, rect.top()), pos2(x + width, rect.bottom()));
        let first = n == 0;
        let last = n + 1 == shown.len();
        let radius = CornerRadius {
            nw: if first { 7 } else { 0 },
            sw: if first { 7 } else { 0 },
            ne: if last { 7 } else { 0 },
            se: if last { 7 } else { 0 },
        };
        let color = match picked {
            Some(p) if p != i => color.gamma_multiply(0.35),
            _ => color,
        };
        // A hairline of the card between kinds.
        let inner = if last { segment } else { segment.with_max_x(segment.right() - 2.0) };
        painter.rect_filled(inner, radius, color);
        if response.hover_pos().is_some_and(|p| segment.x_range().contains(p.x)) {
            pointed = Some(i);
        }
        x += width;
    }
    if let Some(i) = pointed {
        let (name, bytes, _) = parts[i];
        let percent = bytes as f64 / total.max(1) as f64 * 100.0;
        response.on_hover_text(format!("{name}: {} ({percent:.0}%)", megabytes(bytes)));
    }
    ui.add_space(12.0);

    // The key: a dot of each colour, the kind, its size.
    ui.horizontal_wrapped(|ui| {
        ui.spacing_mut().item_spacing = vec2(18.0, 8.0);
        for &i in &shown {
            let (name, bytes, color) = parts[i];
            let name_g = ui.painter().layout_no_wrap(name.to_owned(), theme::medium(13.0), theme::text());
            let size_g = ui.painter().layout_no_wrap(megabytes(bytes), theme::regular(13.0), theme::text_dim());
            let width = 14.0 + name_g.size().x + 6.0 + size_g.size().x;
            let (rect, response) = ui.allocate_exact_size(vec2(width, 20.0), Sense::hover());
            if response.hovered() {
                pointed = Some(i);
            }
            let faded = matches!(picked, Some(p) if p != i);
            let alpha = if faded { 0.45 } else { 1.0 };
            let y = rect.center().y;
            ui.painter().circle_filled(pos2(rect.left() + 4.5, y), 4.5, color.gamma_multiply(alpha));
            let name_w = name_g.size().x;
            ui.painter().galley(pos2(rect.left() + 14.0, y - name_g.size().y / 2.0), name_g, theme::text().gamma_multiply(alpha));
            ui.painter().galley(pos2(rect.left() + 20.0 + name_w, y - size_g.size().y / 2.0), size_g, theme::text_dim().gamma_multiply(alpha));
        }
    });
    ui.data_mut(|d| match pointed {
        Some(i) => {
            d.insert_temp(id, i);
        }
        None => d.remove::<usize>(id),
    });
    ui.add_space(18.0);
}

fn connections(app: &mut App, ui: &mut Ui, draft: &mut Settings) {
    use crate::lastfm::Status;
    card(ui, "Sharing", |ui| {
        toggle_row(
            ui,
            "Show it on Discord",
            "Show what you're listening to in your Discord status.",
            &mut draft.discord,
        );
        if draft.discord {
            divider(ui);
            toggle_row(
                ui,
                "Listen along button on Discord",
                "",
                &mut draft.together_discord,
            );
        }
        if app.signed_in {
            divider(ui);
            toggle_row(ui, "Add songs to your YouTube history", "Songs you play shape your recommendations.", &mut draft.history);
            divider(ui);
            toggle_row(ui, "Control your other devices", "See and control Native YTM on your other devices signed in to this account, and let them control this one.", &mut draft.devices);
        }
        divider(ui);
        match app.lastfm.status() {
            Status::Connected => {
                let user = app.lastfm.stored.user.clone().unwrap_or_else(|| "your account".into());
                let mut disconnect = false;
                let waiting = app.lastfm.waiting();
                let detail = if waiting > 0 {
                    format!("Connected as {user}. {waiting} plays wait to be sent.")
                } else {
                    format!("Connected as {user}.")
                };
                row(ui, "Last.fm", &detail, 130.0, |ui| {
                    disconnect = widgets::pill(ui, Some(Icon::SignOut), "Disconnect", false).clicked();
                });
                if disconnect {
                    app.actions.push(Action::LastFmDisconnect);
                }
                divider(ui);
                toggle_row(ui, "Scrobble", "Send songs to Last.fm once half played.", &mut draft.scrobble);
            }
            Status::Authorising => {
                row(ui, "Last.fm", "Allow access in your browser\u{2026}", 40.0, |ui| {
                    widgets::spinner_of(ui, 18.0, theme::text_dim());
                });
            }
            Status::Disconnected => {
                let mut connect = false;
                let ready = !app.lastfm_form.0.trim().is_empty() && !app.lastfm_form.1.trim().is_empty();
                row(ui, "Last.fm", "Scrobble and see play counts. Needs a free Last.fm API key (Advanced).", 120.0, |ui| {
                    connect = widgets::pill(ui, None, "Connect", ready).clicked();
                });
                if connect {
                    if ready {
                        app.actions.push(Action::LastFmConnect);
                    } else {
                        ui.data_mut(|d| d.insert_temp(egui::Id::new("settings-advanced"), true));
                        app.toast("Enter the Last.fm API key and shared secret under Advanced first", crate::model::ToastKind::Info);
                    }
                }
            }
        }
    });
}

fn appearance(app: &mut App, ui: &mut Ui, draft: &mut Settings) {
    card(ui, "Theme", |ui| {
        ui.add_space(18.0);
        themes(ui, draft);
        ui.add_space(14.0);
        if draft.theme == crate::theme::Theme::Artwork {
            note(ui, Icon::Info, "Follows the colours of the song playing.");
        } else {
            ui.add_space(4.0);
        }
    });
    card(ui, "Visualiser", |ui| {
        toggle_row(ui, "Visualiser", "Above the player bar.", &mut draft.visualiser);
        divider(ui);
        row(ui, "Style", "", 330.0, |ui| {
            ui.spacing_mut().item_spacing.x = 8.0;
            for mode in crate::visualiser::Mode::ALL.iter().rev() {
                if widgets::chip(ui, mode.name(), draft.visualiser && draft.visualiser_mode == *mode).clicked() {
                    draft.visualiser_mode = *mode;
                    draft.visualiser = true;
                }
            }
        });
        divider(ui);
        let detail = match draft.visualiser_focus {
            crate::visualiser::Focus::All => "The whole mix.",
            crate::visualiser::Focus::Drums => "The beat.",
            crate::visualiser::Focus::Vocals => "The voice.",
        };
        row(ui, "Reacts to", detail, 300.0, |ui| {
            ui.spacing_mut().item_spacing.x = 8.0;
            for focus in crate::visualiser::Focus::ALL.iter().rev() {
                if widgets::chip(ui, focus.name(), draft.visualiser_focus == *focus).clicked() {
                    draft.visualiser_focus = *focus;
                    draft.visualiser = true;
                }
            }
        });
    });
    card(ui, "Window", |ui| {
        toggle_row(
            ui,
            "Titles in Latin letters",
            "\u{201c}Tsubasa\u{201d} rather than \u{201c}ツバサ - Tsubasa\u{201d}.",
            &mut draft.romanized_titles,
        );
        divider(ui);
        toggle_row(ui, "Keep playing when closed", "Closing the window keeps the music on, in the tray.", &mut draft.close_to_tray);
        divider(ui);
        toggle_row(
            ui,
            "Show song changes",
            "An island at the top of the screen when the song changes, unless this window is in front.",
            &mut draft.song_note,
        );
        divider(ui);
        let mut autostart = app.autostart;
        toggle_row(
            ui,
            "Start with Windows",
            "Opens in the tray when you sign in to Windows.",
            &mut autostart,
        );
        if autostart != app.autostart {
            app.actions.push(Action::SetAutostart(autostart));
        }
        divider(ui);
        row(ui, "Interface size", "", 230.0, |ui| {
            ui.spacing_mut().slider_width = 150.0;
            ui.add(
                egui::Slider::new(&mut draft.zoom, 0.8..=1.6)
                    .step_by(0.05)
                    .trailing_fill(true)
                    .custom_formatter(|v, _| format!("{:.0}%", v * 100.0)),
            );
        });
        divider(ui);
        // How the interface sizes on a large screen: in proportion to the
        // window (0.5.2 on), or the size alone, as before.
        row(ui, "Interface scaling", "", 260.0, |ui| {
            ui.spacing_mut().item_spacing.x = 8.0;
            for (label, on) in [("Classic", false), ("With the window", true)] {
                if widgets::chip(ui, label, draft.scale_with_window == on).clicked() {
                    draft.scale_with_window = on;
                }
            }
        });
        divider(ui);
        row(ui, "Language", "Such as en, de, ja.", 120.0, |ui| {
            ui.add(egui::TextEdit::singleline(&mut draft.language).desired_width(90.0).hint_text("en"));
        });
        divider(ui);
        row(ui, "Region", "Such as US or MY. Empty: automatic.", 120.0, |ui| {
            ui.add(egui::TextEdit::singleline(&mut draft.region).desired_width(90.0).hint_text("auto"));
        });
    });
}

/// The four looks side by side, each a little picture of the app in its
/// colours: the sidebar, a card, the player bar with its seek line.
fn themes(ui: &mut Ui, draft: &mut Settings) {
    const GAP: f32 = 14.0;
    let count = crate::theme::Theme::ALL.len() as f32;
    let tile_w = ((ui.available_width() - GAP * (count - 1.0)) / count).max(96.0);
    let preview_h = (tile_w * 0.6).round();
    ui.horizontal(|ui| {
        ui.spacing_mut().item_spacing.x = GAP;
        for theme in crate::theme::Theme::ALL {
            let (rect, response) = ui.allocate_exact_size(vec2(tile_w, preview_h + 34.0), Sense::click());
            let response = response.on_hover_cursor(CursorIcon::PointingHand);
            if response.clicked() {
                draft.theme = theme;
            }
            let picked = draft.theme == theme;
            // The Artwork look not yet on: shown in an artwork's violet.
            let p = if theme == crate::theme::Theme::Artwork && crate::theme::current() != theme {
                crate::theme::artwork_palette(Color32::from_rgb(0x8f, 0x6b, 0xff))
            } else {
                theme.palette()
            };
            let preview = Rect::from_min_size(rect.min, vec2(tile_w, preview_h));
            let painter = ui.painter();
            let round = CornerRadius::same(10);
            painter.rect_filled(preview, round, p.bg);
            // Inside, clipped to the rounded picture.
            let inner = painter.with_clip_rect(preview.shrink(1.0));
            let sidebar = Rect::from_min_max(preview.min, pos2(preview.left() + tile_w * 0.24, preview.bottom()));
            inner.rect_filled(sidebar, CornerRadius { nw: 10, sw: 10, ne: 0, se: 0 }, p.sidebar);
            for (k, w) in [0.6f32, 0.45, 0.5].into_iter().enumerate() {
                let y = preview.top() + 12.0 + k as f32 * 9.0;
                let line = Rect::from_min_size(pos2(sidebar.left() + 8.0, y), vec2((sidebar.width() - 16.0) * w / 0.6, 4.0));
                inner.rect_filled(line, CornerRadius::same(2), if k == 0 { p.text_dim } else { p.text_faint });
            }
            let player_h = (preview_h * 0.24).max(16.0);
            let player = Rect::from_min_max(pos2(preview.left(), preview.bottom() - player_h), preview.max);
            let body = Rect::from_min_max(pos2(sidebar.right() + 10.0, preview.top() + 10.0), pos2(preview.right() - 10.0, player.top() - 8.0));
            let card = Rect::from_min_size(body.min, vec2(body.width() * 0.46, body.height()));
            inner.rect_filled(card, CornerRadius::same(5), p.surface);
            // A cover in the theme's colours, the accent into its glow.
            let cover = Rect::from_min_max(pos2(card.right() + 8.0, card.top()), body.max);
            let mid = Color32::from_rgb(
                ((u16::from(p.accent.r()) + u16::from(p.glow.r())) / 2) as u8,
                ((u16::from(p.accent.g()) + u16::from(p.glow.g())) / 2) as u8,
                ((u16::from(p.accent.b()) + u16::from(p.glow.b())) / 2) as u8,
            );
            let mut art = egui::Mesh::default();
            art.colored_vertex(cover.left_top(), p.accent);
            art.colored_vertex(cover.right_top(), mid);
            art.colored_vertex(cover.right_bottom(), p.glow);
            art.colored_vertex(cover.left_bottom(), mid);
            art.add_triangle(0, 1, 2);
            art.add_triangle(0, 2, 3);
            inner.with_clip_rect(cover).add(egui::Shape::mesh(art));
            inner.rect_filled(Rect::from_min_size(pos2(card.left() + 7.0, card.bottom() - 13.0), vec2(card.width() * 0.6, 4.0)), CornerRadius::same(2), p.text);
            inner.rect_filled(player, CornerRadius { nw: 0, ne: 0, sw: 10, se: 10 }, p.player);
            // The seek line, the accent turning into its glow.
            let line = Rect::from_min_size(player.min, vec2(player.width() * 0.62, 2.0));
            let mut mesh = egui::Mesh::default();
            mesh.colored_vertex(line.left_top(), p.accent);
            mesh.colored_vertex(line.right_top(), p.glow);
            mesh.colored_vertex(line.right_bottom(), p.glow);
            mesh.colored_vertex(line.left_bottom(), p.accent);
            mesh.add_triangle(0, 1, 2);
            mesh.add_triangle(0, 2, 3);
            inner.add(egui::Shape::mesh(mesh));
            let dot = pos2(player.left() + 14.0, player.center().y + 1.0);
            inner.circle_filled(dot, (player_h * 0.22).max(3.0), p.text);
            inner.rect_filled(Rect::from_min_size(pos2(dot.x + 12.0, dot.y - 2.0), vec2(player.width() * 0.3, 4.0)), CornerRadius::same(2), p.text_dim);
            // Picked: a ring in its accent; pointed at: a faint one.
            if picked {
                painter.rect_stroke(preview.expand(3.0), CornerRadius::same(13), Stroke::new(2.0, p.accent), egui::StrokeKind::Inside);
            } else if response.hovered() {
                painter.rect_stroke(preview.expand(3.0), CornerRadius::same(13), Stroke::new(1.0, Color32::from_white_alpha(50)), egui::StrokeKind::Inside);
            }
            if response.hovered() {
                widgets::glow_in(ui, preview, 10.0, 1.0, p.glow);
            }
            let name_color = if picked { theme::text() } else { theme::text_dim() };
            let galley = painter.layout_no_wrap(theme.name().to_owned(), theme::medium(14.0), name_color);
            let name_w = galley.size().x + if picked { 22.0 } else { 0.0 };
            let x = rect.center().x - name_w / 2.0;
            let y = preview.bottom() + 10.0;
            if picked {
                Icon::CircleCheck.image(p.accent, 16.0).paint_at(ui, Rect::from_min_size(pos2(x, y + 1.0), Vec2::splat(16.0)));
            }
            painter.galley(pos2(x + if picked { 22.0 } else { 0.0 }, y), galley, name_color);
        }
    });
}

fn keyboard(ui: &mut Ui) {
    let open = expander(ui, "settings-keys", "Keyboard shortcuts");
    if !open {
        return;
    }
    card_body(ui, |ui| {
        for (i, (keys, what)) in [
            ("Space", "Play or pause"),
            ("Ctrl + Right / Left", "Next / previous song"),
            ("Shift + Right / Left", "Forward / back 10 seconds"),
            ("Ctrl + Up / Down", "Volume"),
            ("M", "Mute"),
            ("F, Esc", "Open, close the full-window player"),
            ("F11", "Full screen"),
            ("Q", "Show the queue"),
            ("L", "Like the song"),
            ("Ctrl + F or /", "Search"),
            ("Alt + Left / Right", "Back / forward"),
        ]
        .into_iter()
        .enumerate()
        {
            if i > 0 {
                ui.add_space(2.0);
            }
            ui.horizontal(|ui| {
                ui.add_sized([190.0, 24.0], egui::Label::new(RichText::new(keys).font(theme::medium(13.5))));
                ui.label(RichText::new(what).color(theme::text_dim()));
            });
        }
        ui.add_space(6.0);
    });
}

fn advanced(app: &mut App, ui: &mut Ui, draft: &mut Settings) {
    let open = expander(ui, "settings-advanced", "Advanced");
    if !open {
        return;
    }
    let found = app.backend.ytdlp_found();
    card_body(ui, |ui| {
        row(ui, "yt-dlp's location", &match &found {
            Some(path) => path.display().to_string(),
            None => "Not found.".to_owned(),
        }, 260.0, |ui| {
            ui.add(egui::TextEdit::singleline(&mut draft.ytdlp_path).desired_width(240.0).hint_text("found on PATH"));
        });
        divider(ui);
        row(ui, "Discord application", "Its name shows in your status.", 260.0, |ui| {
            ui.add(egui::TextEdit::singleline(&mut draft.discord_client_id).desired_width(240.0).hint_text("YouTube Music"));
        });
        divider(ui);
        row(ui, "Listen together server", "", 260.0, |ui| {
            let hint = if crate::together::DEFAULT_RELAY.is_empty() { "https://…" } else { "the app's own" };
            ui.add(egui::TextEdit::singleline(&mut draft.together_relay).desired_width(240.0).hint_text(hint));
        });
        if app.lastfm.status() == crate::lastfm::Status::Disconnected {
            divider(ui);
            let mut create = false;
            row(ui, "Last.fm API account", "Create one (any name), paste its key and secret, then Connect under Sharing.", 130.0, |ui| {
                create = widgets::pill(ui, Some(Icon::External), "Create one", false).clicked();
            });
            if create {
                app.actions.push(Action::OpenUrl("https://www.last.fm/api/account/create".into()));
            }
            let (key, secret) = &mut app.lastfm_form;
            ui.horizontal(|ui| {
                ui.add_sized([110.0, 24.0], egui::Label::new(RichText::new("API key").color(theme::text_dim())));
                ui.add(egui::TextEdit::singleline(key).desired_width(320.0));
            });
            ui.horizontal(|ui| {
                ui.add_sized([110.0, 24.0], egui::Label::new(RichText::new("Shared secret").color(theme::text_dim())));
                ui.add(egui::TextEdit::singleline(secret).desired_width(320.0).password(true));
            });
            ui.add_space(10.0);
        }
        divider(ui);
        let mut open_folder = false;
        row(ui, "Where things are kept", &format!("Settings in {}; songs and artwork in {}.", app.paths.config.display(), app.paths.cache.display()), 130.0, |ui| {
            open_folder = widgets::pill(ui, None, "Open folder", false).clicked();
        });
        if open_folder {
            crate::platform::open_folder(&app.paths.config);
        }
        divider(ui);
        row(ui, "Connection", if app.online() { "Online" } else { "Offline: downloads still play" }, 40.0, |_| {});
    });
}

fn about(ui: &mut Ui) {
    ui.add_space(28.0);
    ui.vertical_centered(|ui| {
        ui.label(RichText::new(format!("Native YTM {}", env!("CARGO_PKG_VERSION"))).font(theme::medium(13.5)).color(theme::text_dim()));
        ui.label(
            RichText::new("Not affiliated with Google or YouTube.")
                .font(theme::regular(12.5))
                .color(theme::text_faint()),
        );
    });
}

// ---- Pieces -----------------------------------------------------------------

/// A titled card of rows.
fn card(ui: &mut Ui, title: &str, add: impl FnOnce(&mut Ui)) {
    ui.add_space(26.0);
    ui.label(RichText::new(title).font(theme::semibold(15.0)).color(theme::text_dim()));
    ui.add_space(8.0);
    card_body(ui, add);
}

fn card_body(ui: &mut Ui, add: impl FnOnce(&mut Ui)) {
    egui::Frame::new()
        .fill(theme::surface())
        .corner_radius(CornerRadius::same(12))
        .inner_margin(Margin::symmetric(20, 4))
        .show(ui, |ui| {
            ui.set_width(ui.available_width());
            ui.spacing_mut().item_spacing.y = 0.0;
            // Fields and slider rails in the card's own colour would vanish:
            // darker fields, lighter rails.
            let visuals = ui.visuals_mut();
            visuals.extreme_bg_color = theme::bg();
            for state in [&mut visuals.widgets.inactive, &mut visuals.widgets.hovered, &mut visuals.widgets.active] {
                state.bg_fill = theme::surface_active();
            }
            visuals.widgets.inactive.weak_bg_fill = theme::surface_active();
            add(ui);
        });
}

/// A heading that opens and closes what follows, remembered.
fn expander(ui: &mut Ui, id: &str, title: &str) -> bool {
    let id = egui::Id::new(id);
    let mut open = ui.data(|d| d.get_temp::<bool>(id)).unwrap_or(false);
    ui.add_space(26.0);
    let (rect, response) = ui.allocate_exact_size(vec2(ui.available_width(), 24.0), Sense::click());
    let response = response.on_hover_cursor(CursorIcon::PointingHand);
    if response.clicked() {
        open = !open;
        ui.data_mut(|d| d.insert_temp(id, open));
    }
    let color = if response.hovered() { theme::text() } else { theme::text_dim() };
    let galley = ui.painter().layout_no_wrap(title.to_owned(), theme::semibold(15.0), color);
    let y = rect.center().y - galley.size().y / 2.0;
    let text_w = galley.size().x;
    ui.painter().galley(pos2(rect.left(), y), galley, color);
    let icon = if open { Icon::ChevronUp } else { Icon::ChevronDown };
    icon.image(color, 16.0)
        .paint_at(ui, Rect::from_center_size(pos2(rect.left() + text_w + 14.0, rect.center().y), Vec2::splat(16.0)));
    if open {
        ui.add_space(8.0);
    }
    open
}

/// One setting: its name and a line on what it does on the left, its
/// control on the right, in `control_w`.
fn row(ui: &mut Ui, title: &str, detail: &str, control_w: f32, control: impl FnOnce(&mut Ui)) -> Response {
    let width = ui.available_width();
    let text_w = (width - control_w - 24.0).max(160.0);
    let title_g = ui.painter().layout(title.to_owned(), theme::medium(14.5), theme::text(), text_w);
    let detail_g = (!detail.is_empty()).then(|| ui.painter().layout(detail.to_owned(), theme::regular(12.5), theme::text_dim(), text_w));
    let text_h = title_g.size().y + detail_g.as_ref().map_or(0.0, |g| 3.0 + g.size().y);
    let height = text_h.max(28.0) + 28.0;
    let (rect, response) = ui.allocate_exact_size(vec2(width, height), Sense::click());
    let mut y = rect.center().y - text_h / 2.0;
    let title_h = title_g.size().y;
    ui.painter().galley(pos2(rect.left(), y), title_g, theme::text());
    y += title_h + 3.0;
    if let Some(detail) = detail_g {
        ui.painter().galley(pos2(rect.left(), y), detail, theme::text_dim());
    }
    let control_rect = Rect::from_min_max(pos2(rect.right() - control_w, rect.top()), rect.max);
    let mut child = ui.new_child(egui::UiBuilder::new().max_rect(control_rect).layout(Layout::right_to_left(Align::Center)));
    control(&mut child);
    response
}

/// A setting that is on or off; the whole row flips it.
fn toggle_row(ui: &mut Ui, title: &str, detail: &str, on: &mut bool) {
    let mut flipped = false;
    let response = row(ui, title, detail, TOGGLE_W, |ui| {
        flipped = switch(ui, *on).clicked();
    });
    if flipped || response.clicked() {
        *on = !*on;
    }
    if response.hovered() {
        ui.ctx().set_cursor_icon(CursorIcon::PointingHand);
    }
}

/// A switch, sliding and colouring as it turns on.
pub(super) fn switch(ui: &mut Ui, on: bool) -> Response {
    let (rect, response) = ui.allocate_exact_size(vec2(40.0, 22.0), Sense::click());
    let response = response.on_hover_cursor(CursorIcon::PointingHand);
    let t = ui.ctx().animate_bool_with_time(response.id, on, 0.14);
    let off = theme::surface_active();
    let mix = |a: u8, b: u8| (f32::from(a) + (f32::from(b) - f32::from(a)) * t).round() as u8;
    let fill = Color32::from_rgb(mix(off.r(), theme::accent().r()), mix(off.g(), theme::accent().g()), mix(off.b(), theme::accent().b()));
    ui.painter().rect_filled(rect, CornerRadius::same(11), fill);
    if response.hovered() {
        ui.painter().rect_stroke(rect, CornerRadius::same(11), Stroke::new(1.0, Color32::from_white_alpha(40)), egui::StrokeKind::Outside);
    }
    let x = rect.left() + 11.0 + (rect.width() - 22.0) * t;
    ui.painter().circle_filled(pos2(x, rect.center().y), 8.0, Color32::WHITE);
    response
}

/// A line under a setting: what it needs, or what it is doing.
fn note(ui: &mut Ui, icon: Icon, text: &str) {
    ui.horizontal(|ui| {
        ui.spacing_mut().item_spacing.x = 8.0;
        let (rect, _) = ui.allocate_exact_size(Vec2::splat(16.0), Sense::hover());
        icon.image(theme::accent_text(), 15.0).paint_at(ui, rect);
        ui.label(RichText::new(text).font(theme::regular(12.5)).color(theme::text_dim()));
    });
    ui.add_space(14.0);
}

fn divider(ui: &mut Ui) {
    let rect = ui.max_rect();
    let y = ui.cursor().top();
    ui.painter().hline(rect.x_range(), y, Stroke::new(1.0, theme::divider()));
}

fn megabytes(bytes: u64) -> String {
    let mb = bytes as f64 / 1_048_576.0;
    if mb >= 1024.0 {
        format!("{:.1} GB", mb / 1024.0)
    } else if mb >= 1.0 || bytes == 0 {
        format!("{mb:.0} MB")
    } else if bytes as f64 / 1024.0 >= 999.5 {
        "1 MB".to_owned()
    } else {
        format!("{:.0} KB", (bytes as f64 / 1024.0).max(1.0))
    }
}

#[cfg(test)]
mod tests {
    use super::segment_widths;

    #[test]
    fn small_segments_stay_visible() {
        // Lyrics at a ten-thousandth of the bar still get the least width,
        // and the whole stays the bar's width.
        let widths = segment_widths(&[0.9, 0.0999, 0.0001], 1000.0, 12.0);
        assert_eq!(widths[2], 12.0);
        assert!((widths.iter().sum::<f32>() - 1000.0).abs() < 0.01);
        assert!(widths[0] > widths[1] && widths[1] > 12.0);
        // Two small ones, one pushed under the least by the other's room.
        let widths = segment_widths(&[0.98, 0.012, 0.008], 300.0, 12.0);
        assert_eq!((widths[1], widths[2]), (12.0, 12.0));
        assert!((widths[0] - 276.0).abs() < 0.01);
    }
}
