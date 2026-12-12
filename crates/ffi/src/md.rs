//! Markdown to a flat list of blocks that Compose draws natively (no WebView, no HTML).

use pulldown_cmark::{CodeBlockKind, Event, Options, Parser, Tag, TagEnd};

#[derive(uniffi::Record, Clone, Debug, PartialEq, Default)]
pub struct Span {
    pub text: String,
    pub bold: bool,
    pub italic: bool,
    pub code: bool,
    pub strike: bool,
    pub link: Option<String>,
}

#[derive(uniffi::Enum, Debug, PartialEq)]
pub enum MdBlock {
    Heading { level: u8, spans: Vec<Span> },
    Paragraph { spans: Vec<Span>, quote: bool },
    /// `number` for ordered lists; `checked` for task items, whose `[ ]` sits at UTF-16 offset `marker_at`.
    Item { spans: Vec<Span>, depth: u32, number: Option<u64>, checked: Option<bool>, marker_at: Option<u32> },
    Code { lang: String, text: String },
    /// Rows of cells of spans; the first row is the header.
    Table { rows: Vec<Vec<Vec<Span>>> },
    Rule,
}

struct Item {
    depth: u32,
    number: Option<u64>,
    checked: Option<bool>,
    marker_at: Option<u32>,
}

pub fn parse(src: &str) -> Vec<MdBlock> {
    let opts = Options::ENABLE_TABLES | Options::ENABLE_TASKLISTS | Options::ENABLE_STRIKETHROUGH;
    let mut out = Vec::new();
    let mut spans: Vec<Span> = Vec::new();
    let mut style = Span::default();
    let (mut lists, mut quote, mut item) = (Vec::<Option<u64>>::new(), 0u32, None::<Item>);
    let mut code: Option<(String, String)> = None;
    let mut table: Option<Vec<Vec<Vec<Span>>>> = None;

    let flush = |spans: &mut Vec<Span>, item: &mut Option<Item>, quote: u32, out: &mut Vec<MdBlock>| {
        if let Some(i) = item.take() {
            out.push(MdBlock::Item { spans: std::mem::take(spans), depth: i.depth, number: i.number, checked: i.checked, marker_at: i.marker_at });
        } else if !spans.is_empty() {
            out.push(MdBlock::Paragraph { spans: std::mem::take(spans), quote: quote > 0 });
        }
    };

    for (ev, range) in Parser::new_ext(src, opts).into_offset_iter() {
        match ev {
            Event::Start(Tag::CodeBlock(kind)) => {
                let lang = match kind {
                    CodeBlockKind::Fenced(info) => info.split_whitespace().next().unwrap_or("").to_string(),
                    CodeBlockKind::Indented => String::new(),
                };
                code = Some((lang, String::new()));
            }
            Event::End(TagEnd::CodeBlock) => {
                if let Some((lang, mut text)) = code.take() {
                    if text.ends_with('\n') {
                        text.pop();
                    }
                    out.push(MdBlock::Code { lang, text });
                }
            }
            Event::Text(t) if code.is_some() => code.as_mut().unwrap().1.push_str(&t),
            Event::Start(Tag::Heading { .. }) | Event::Start(Tag::Paragraph) | Event::Start(Tag::TableCell) => {}
            Event::End(TagEnd::Heading(level)) => out.push(MdBlock::Heading { level: level as u8, spans: std::mem::take(&mut spans) }),
            Event::End(TagEnd::Paragraph) => flush(&mut spans, &mut item, quote, &mut out),
            Event::Start(Tag::BlockQuote(_)) => quote += 1,
            Event::End(TagEnd::BlockQuote(_)) => quote = quote.saturating_sub(1),
            Event::Start(Tag::List(start)) => {
                flush(&mut spans, &mut item, quote, &mut out);
                lists.push(start);
            }
            Event::End(TagEnd::List(_)) => {
                lists.pop();
            }
            Event::Start(Tag::Item) => {
                flush(&mut spans, &mut item, quote, &mut out);
                let number = lists.last_mut().and_then(|n| n.as_mut()).map(|n| {
                    *n += 1;
                    *n - 1
                });
                item = Some(Item { depth: lists.len().saturating_sub(1) as u32, number, checked: None, marker_at: None });
            }
            Event::End(TagEnd::Item) => flush(&mut spans, &mut item, quote, &mut out),
            Event::TaskListMarker(done) => {
                if let Some(i) = item.as_mut() {
                    i.checked = Some(done);
                    i.marker_at = Some(src[..range.start].encode_utf16().count() as u32);
                }
            }
            Event::Start(Tag::Table(_)) => table = Some(Vec::new()),
            Event::End(TagEnd::Table) => out.push(MdBlock::Table { rows: table.take().unwrap_or_default() }),
            Event::Start(Tag::TableHead) | Event::Start(Tag::TableRow) => table.get_or_insert_with(Vec::new).push(Vec::new()),
            Event::End(TagEnd::TableCell) => {
                if let Some(row) = table.as_mut().and_then(|t| t.last_mut()) {
                    row.push(std::mem::take(&mut spans));
                }
            }
            Event::Rule => out.push(MdBlock::Rule),
            Event::Start(Tag::Emphasis) => style.italic = true,
            Event::End(TagEnd::Emphasis) => style.italic = false,
            Event::Start(Tag::Strong) => style.bold = true,
            Event::End(TagEnd::Strong) => style.bold = false,
            Event::Start(Tag::Strikethrough) => style.strike = true,
            Event::End(TagEnd::Strikethrough) => style.strike = false,
            Event::Start(Tag::Link { dest_url, .. }) => style.link = Some(dest_url.to_string()),
            Event::End(TagEnd::Link) => style.link = None,
            Event::Code(t) => spans.push(Span { text: t.to_string(), code: true, ..style.clone() }),
            Event::Text(t) | Event::Html(t) | Event::InlineHtml(t) => spans.push(Span { text: t.to_string(), ..style.clone() }),
            // A note keeps its lines as typed, unlike web Markdown.
            Event::SoftBreak | Event::HardBreak => spans.push(Span { text: "\n".into(), ..style.clone() }),
            _ => {}
        }
    }
    flush(&mut spans, &mut item, quote, &mut out);
    out
}

#[cfg(test)]
mod tests {
    use super::*;

    fn text(spans: &[Span]) -> String {
        spans.iter().map(|s| s.text.as_str()).collect()
    }

    #[test]
    fn blocks() {
        let src = "# Title\n\nSome **bold** and `code`.\n\n- [ ] todo\n- [x] done\n  1. nested\n\n```rust\nfn main() {}\n```\n\n| a | b |\n|---|---|\n| 1 | 2 |\n\n> quoted\n\n---\n";
        let b = parse(src);
        assert!(matches!(&b[0], MdBlock::Heading { level: 1, spans } if text(spans) == "Title"));
        assert!(matches!(&b[1], MdBlock::Paragraph { spans, quote: false } if spans[1].bold && spans[3].code));
        let MdBlock::Item { checked: Some(false), marker_at: Some(at), depth: 0, .. } = &b[2] else { panic!("{:?}", b[2]) };
        assert_eq!(&src[*at as usize..*at as usize + 3], "[ ]");
        assert!(matches!(&b[3], MdBlock::Item { checked: Some(true), spans, .. } if text(spans) == "done"));
        assert!(matches!(&b[4], MdBlock::Item { number: Some(1), depth: 1, .. }));
        assert_eq!(b[5], MdBlock::Code { lang: "rust".into(), text: "fn main() {}".into() });
        let MdBlock::Table { rows } = &b[6] else { panic!() };
        assert_eq!((rows.len(), text(&rows[1][1])), (2, "2".into()));
        assert!(matches!(&b[7], MdBlock::Paragraph { quote: true, .. }));
        assert_eq!(b[8], MdBlock::Rule);
    }

    #[test]
    fn keeps_line_breaks() {
        let MdBlock::Paragraph { spans, .. } = &parse("mail : a\npass : b")[0] else { panic!() };
        assert_eq!(text(spans), "mail : a\npass : b");
    }

    #[test]
    fn task_offset_counts_utf16() {
        let src = "ไทย 😀\n\n- [ ] x";
        let MdBlock::Item { marker_at: Some(at), .. } = &parse(src)[1] else { panic!() };
        let u: Vec<u16> = src.encode_utf16().collect();
        assert_eq!(String::from_utf16(&u[*at as usize..*at as usize + 3]).unwrap(), "[ ]");
    }
}
