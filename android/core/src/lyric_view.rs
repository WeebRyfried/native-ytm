//! A song's lyrics made ready to draw, as the desktop app's lyrics view
//! makes them: breaks put in where it is quiet a while, when each line is
//! over and how long it takes to dim, each line's translation (its own,
//! another source's, or by machine), who sings it, and the readings over
//! Japanese words. Characters are counted as Java counts them (UTF-16).

use std::collections::BTreeMap;

use serde::Serialize;

use crate::api::model::{LyricLine, Lyrics, Voice, Word};
use crate::readings::{self, Dictionary, Style};

const BREAK_AFTER: f64 = 6.0;
const LIGHT: f32 = 0.35;
const FADE_WORDS: f64 = 1.25;
const FADE_MIN: f32 = 0.2;
const FADE_MAX: f32 = 1.0;

/// A word's times and the characters it covers in its line's text.
type Span = (f64, f64, usize, usize);

#[derive(Serialize, Debug, PartialEq)]
pub struct Ruby {
    start: usize,
    end: usize,
    text: String,
}

#[derive(Serialize)]
pub struct Line {
    /// Seconds into the song, and when it is over (the last never is).
    time: f64,
    over: Option<f64>,
    /// How long it takes to dim once over.
    fade: f32,
    /// Empty (and no backing) for a break, shown as three dots.
    text: String,
    words: Vec<Span>,
    backing: String,
    backing_words: Vec<Span>,
    /// When the backing vocals begin and end, and how they dim.
    backing_time: f64,
    backing_over: Option<f64>,
    backing_fade: f32,
    translation: Option<String>,
    voice: Voice,
    readings: Vec<Ruby>,
}

#[derive(Serialize)]
pub struct Choice {
    provider: String,
    timing: &'static str,
    choice: String,
    chosen: bool,
}

#[derive(Serialize)]
pub struct View {
    lines: Vec<Line>,
    /// For lyrics without times: each line, with its readings.
    plain: Vec<(String, Vec<Ruby>)>,
    footer: Option<String>,
    sources: Vec<Choice>,
    /// Lines to send for a translation.
    #[serde(skip)]
    pub untranslated: Vec<String>,
}

fn overs(lines: &[LyricLine]) -> Vec<f64> {
    (0..lines.len())
        .map(|i| match lines.get(i + 1) {
            Some(next) => lines[i].end.map_or(next.time, |end| end.max(next.time)),
            None => f64::INFINITY,
        })
        .collect()
}

fn fade_out(words: &[Word], span: Option<(f64, f64, &str)>) -> f32 {
    let (sum, count) = words
        .iter()
        .filter(|w| w.end > w.start && !w.text.trim().is_empty())
        .fold((0.0, 0usize), |(sum, count), w| (sum + (w.end - w.start), count + 1));
    let pace = if count == 0 {
        let Some((start, end, text)) = span.filter(|(start, end, _)| end > start) else {
            return LIGHT;
        };
        let spaced = text.split_whitespace().count();
        let units = if spaced <= 1 { text.chars().filter(|c| !c.is_whitespace()).count() } else { spaced };
        if units == 0 {
            return LIGHT;
        }
        (end - start) / units as f64
    } else {
        sum / count as f64
    };
    ((pace * FADE_WORDS) as f32).clamp(FADE_MIN, FADE_MAX)
}

/// The words' times and the characters each covers in their text; none
/// when they do not make up the text. A word timed as taking no time lasts
/// until the next starts, the last until `until`, its line's end.
fn spans(words: &[Word], text: &str, until: Option<f64>) -> Vec<Span> {
    let mut out = Vec::with_capacity(words.len());
    let mut at = 0;
    let mut joined = String::with_capacity(text.len());
    for (i, word) in words.iter().enumerate() {
        let units = word.text.encode_utf16().count();
        let mut end = word.end;
        if end <= word.start + 0.01 {
            let next = words.get(i + 1).map(|n| n.start).or(until);
            if let Some(next) = next.filter(|&n| n > word.start) {
                end = next;
            }
        }
        out.push((word.start, end, at, at + units));
        at += units;
        joined.push_str(&word.text);
    }
    if joined.trim_end() == text.trim_end() { out } else { Vec::new() }
}

fn rubies(dictionary: Option<(&Dictionary, Style)>, text: &str) -> Vec<Ruby> {
    let Some((dictionary, style)) = dictionary else {
        return Vec::new();
    };
    let units: Vec<usize> = std::iter::once(0)
        .chain(text.chars().scan(0, |at, c| {
            *at += c.len_utf16();
            Some(*at)
        }))
        .collect();
    let at = |i: usize| units[i.min(units.len() - 1)];
    readings::readings(dictionary, text, style)
        .into_iter()
        .map(|r| Ruby { start: at(r.start), end: at(r.end), text: r.text })
        .collect()
}

/// A break at a quiet start, and in a long silence between lines that say
/// when they end.
fn with_breaks(lyrics: &Lyrics) -> Vec<LyricLine> {
    let mut lines: Vec<LyricLine> = Vec::with_capacity(lyrics.lines.len() + 4);
    if lyrics.lines.first().is_some_and(|l| l.time > 3.0) {
        lines.push(LyricLine::default());
    }
    for (i, line) in lyrics.lines.iter().enumerate() {
        lines.push(line.clone());
        if let (Some(end), Some(next)) = (line.end, lyrics.lines.get(i + 1))
            && next.time - end > BREAK_AFTER
            && !line.text.is_empty()
        {
            lines.push(LyricLine { time: end, ..LyricLine::default() });
        }
    }
    lines
}

enum Said<'a> {
    Own,
    Borrowed(&'a str),
    Machine,
}

fn translation_of<'a>(line: &LyricLine, others: &[(f64, &str, &'a str)], machine: &BTreeMap<String, String>) -> Option<(String, Said<'a>)> {
    if let Some(own) = line.translation.as_ref().filter(|t| !t.is_empty()) {
        return Some((own.clone(), Said::Own));
    }
    let near = others
        .iter()
        .filter(|(time, ..)| (time - line.time).abs() <= 1.0)
        .min_by(|a, b| (a.0 - line.time).abs().total_cmp(&(b.0 - line.time).abs()));
    if let Some((_, said, source)) = near {
        return Some(((*said).to_owned(), Said::Borrowed(source)));
    }
    machine.get(line.text.trim()).filter(|t| !t.is_empty()).map(|t| (t.clone(), Said::Machine))
}

/// More than one singer named, so each is set apart.
fn duet(lines: &[LyricLine]) -> bool {
    let mut voices = lines.iter().filter(|l| !l.text.trim().is_empty() || !l.backing.is_empty()).map(LyricLine::singer);
    voices.next().is_some_and(|first| voices.any(|v| v != first))
}

/// `chosen`: the source chosen for the song; `style`: the readings wanted;
/// `ready` runs once the dictionary for them is loaded, when it was not.
pub fn view(lyrics: &Lyrics, chosen: Option<&str>, translations: bool, style: Option<Style>, ready: impl FnOnce() + Send + 'static) -> View {
    let all: Vec<&Lyrics> = std::iter::once(lyrics).chain(lyrics.others.iter()).collect();
    let chosen = chosen.and_then(|c| all.iter().position(|l| l.choice() == c)).unwrap_or(0);
    let shown = all[chosen];
    let lines = with_breaks(shown);
    let texts: Vec<&str> = if lines.is_empty() { shown.text.lines().collect() } else { lines.iter().map(|l| l.text.as_str()).collect() };
    let dictionary = style
        .filter(|_| readings::is_japanese(&texts))
        .and_then(|style| readings::dictionary(ready).map(|d| (d, style)));
    let plain = if lines.is_empty() { texts.iter().map(|t| ((*t).to_owned(), rubies(dictionary, t))).collect() } else { Vec::new() };

    let machine = &lyrics.translated;
    let others: Vec<(f64, &str, &str)> = if translations {
        all.iter()
            .filter(|l| !std::ptr::eq(**l, shown))
            .flat_map(|l| {
                let source = l.provider.as_deref().unwrap_or("another source");
                l.lines.iter().filter_map(move |line| line.translation.as_deref().filter(|t| !t.is_empty()).map(|t| (line.time, t, source)))
            })
            .collect()
    } else {
        Vec::new()
    };
    let apart = duet(&lines);
    let over = overs(&lines);
    let mut untranslated = Vec::new();
    let mut borrowed: Vec<&str> = Vec::new();
    let mut by_machine = false;
    let finite = |t: f64| t.is_finite().then_some(t);
    let out = lines
        .iter()
        .zip(&over)
        .map(|(line, &over)| {
            let said = if translations { translation_of(line, &others, &machine.lines) } else { None };
            if translations && said.is_none() && !line.text.trim().is_empty() && !machine.lines.contains_key(line.text.trim()) {
                untranslated.push(line.text.trim().to_owned());
            }
            let translation = said.map(|(text, from)| {
                match from {
                    Said::Own => {}
                    Said::Borrowed(source) => {
                        if !borrowed.contains(&source) {
                            borrowed.push(source);
                        }
                    }
                    Said::Machine => by_machine = true,
                }
                text
            });
            let backing: String = line.backing.iter().map(|w| w.text.as_str()).collect();
            let backing_time = line.backing.first().map_or(line.time, |w| w.start);
            let backing_end = line.backing.iter().map(|w| w.end).fold(f64::NEG_INFINITY, f64::max);
            Line {
                time: line.time,
                over: finite(over),
                fade: fade_out(&line.words, Some((line.time, line.end.unwrap_or(line.time), &line.text))),
                words: spans(&line.words, &line.text, line.end),
                backing_words: spans(&line.backing, &backing, line.end),
                backing_time,
                // Lit for as long as they are sung.
                backing_over: if line.backing.is_empty() { None } else { finite(backing_end.max(backing_time)) },
                backing_fade: fade_out(&line.backing, None),
                backing,
                translation,
                voice: if apart { line.singer() } else { Voice::First },
                readings: rubies(dictionary, &line.text),
                text: line.text.clone(),
            }
        })
        .collect();
    untranslated.sort();
    untranslated.dedup();
    if machine.from.as_deref() == Some(crate::api::translate::INTO) || !crate::api::translate::worth_asking(&untranslated) {
        untranslated.clear();
    }
    let mut footer: Vec<String> = shown.source.iter().filter(|s| !s.is_empty()).cloned().collect();
    if !shown.songwriters.is_empty() {
        footer.push(format!("Written by {}", shown.songwriters.join(", ")));
    }
    if !borrowed.is_empty() {
        footer.push(format!("Translations from {}", borrowed.join(", ")));
    }
    if by_machine {
        footer.push("Translations from Unison, Better Lyrics' community (made by machine)".to_owned());
    }
    View {
        lines: out,
        plain,
        footer: (!footer.is_empty()).then(|| footer.join("\n")),
        sources: all
            .iter()
            .enumerate()
            .map(|(i, l)| Choice {
                provider: l.provider.clone().unwrap_or_else(|| "Lyrics".into()),
                timing: l.timing(),
                choice: l.choice(),
                chosen: i == chosen,
            })
            .collect(),
        untranslated,
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    fn word(start: f64, end: f64, text: &str) -> Word {
        Word { start, end, text: text.into() }
    }

    #[test]
    fn spans_count_as_java_does() {
        let words = [word(1.0, 1.0, "\u{1F600} "), word(2.0, 3.0, "hey")];
        // Two units for the emoji and one for the space; timed as taking no
        // time, it lasts until the next.
        assert_eq!(spans(&words, "\u{1F600} hey", None), vec![(1.0, 2.0, 0, 3), (2.0, 3.0, 3, 6)]);
        assert!(spans(&words, "something else", None).is_empty());
    }

    #[test]
    fn a_long_silence_is_a_break() {
        let line = |time: f64, end: f64| LyricLine { time, end: Some(end), text: "la".into(), ..LyricLine::default() };
        let lyrics = Lyrics { lines: vec![line(5.0, 6.0), line(20.0, 21.0)], ..Lyrics::default() };
        let view = view(&lyrics, None, false, None, || {});
        let shape: Vec<bool> = view.lines.iter().map(|l| l.text.is_empty()).collect();
        // The quiet start, the first line, the silence, the second.
        assert_eq!(shape, [true, false, true, false]);
        assert_eq!(view.lines[2].time, 6.0);
        assert_eq!(view.lines[3].over, None);
    }
}
