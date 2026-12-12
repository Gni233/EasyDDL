//! OCR only locates controls and previews. A preview by itself is never an
//! accepted message. Each candidate must match text copied from the client.
use chrono::{NaiveDate, NaiveDateTime};
use unicode_normalization::UnicodeNormalization;

use crate::{
    dates,
    protocol::utf16_len,
    screen::{Point, Rect},
};

#[derive(Debug, Clone)]
pub(crate) struct Line {
    pub text: String,
    pub compact: String,
    pub area: Rect,
}

impl Line {
    pub fn new(text: String, area: Rect) -> Self {
        let compact = text.split_whitespace().collect();
        Self {
            text,
            compact,
            area,
        }
    }
}

pub(super) struct Chat {
    pub title: String,
    pub position: Point,
    pub total: usize,
}

pub(super) struct Preview {
    pub when: NaiveDateTime,
    pub author: String,
    pub body: String,
    pub position: Option<Point>,
    pub author_position: Option<Point>,
}

impl Preview {
    pub fn locator(&self) -> (NaiveDateTime, String, String) {
        (
            self.when,
            self.author.clone(),
            self.body.split_whitespace().collect::<Vec<_>>().join(" "),
        )
    }
}

pub(super) fn dropdown_visible(lines: &[Line]) -> bool {
    lines
        .iter()
        .any(|line| pattern!(r"搜索网络结果|网络结|最近在搜|聊天记录").is_match(&line.compact))
}

fn result_count(line: &Line) -> Option<usize> {
    let parts =
        pattern!(r"(?:共|从)\s*([0-9]+).{0,7}聊\s*天\s*记(?:\s*录)?").captures(&line.compact)?;
    Some(parts[1].parse::<i32>().unwrap_or(0) as usize)
}

pub(super) fn history_link(lines: &[Line], bounds: Rect) -> Option<Point> {
    let header = lines.iter().find(|line| line.compact == "聊天记录")?;
    let limit = lines
        .iter()
        .find(|line| {
            line.area.top > header.area.top
                && matches!(
                    line.compact.as_str(),
                    "聊天文件" | "联系人" | "收藏" | "相关小程序" | "搜索网络结果"
                )
        })
        .map_or(bounds.bottom, |section| section.area.top);
    let mut items = lines
        .iter()
        .filter(|line| line.area.top > header.area.bottom && line.area.bottom < limit);
    let link = items
        .clone()
        .find(|line| line.compact.starts_with("查看全部"))
        .or_else(|| items.find(|line| result_count(line).is_some()))?;
    Some(link.area.center())
}

pub(super) fn column_split(lines: &[Line], bounds: Rect) -> i32 {
    let split = lines
        .iter()
        .find(|line| {
            let center = line.area.center();
            center.x > bounds.left + bounds.width() / 4
                && center.y < bounds.top + bounds.height() / 3
                && line.compact.contains("聊天记录")
                && line.compact.contains('条')
        })
        .map(|line| line.area.left - 10);
    split
        .filter(|x| {
            *x >= bounds.left + bounds.width() / 5 && *x <= bounds.left + bounds.width() / 2
        })
        .unwrap_or(bounds.left + bounds.width() / 3)
}

pub(super) fn catalog(lines: &[Line]) -> Vec<Chat> {
    let mut chats = Vec::new();
    // Negative monitor coordinates are valid on multi-monitor desktops.
    let mut previous = i32::MIN;
    for line in lines {
        let Some(total) = result_count(line) else {
            continue;
        };
        let title = lines.iter().find(|candidate| {
            candidate.area.top >= previous.max(line.area.top - 65)
                && candidate.area.top < line.area.top - 10
                && utf16_len(&candidate.compact) >= 2
        });
        if let Some(title) = title {
            let value = pattern!(r"\s*(?:星期[一二三四五六日天]|昨天|今天|\d{1,2}[:：]\d{2})\s*$")
                .replace(title.text.trim(), "");
            if utf16_len(&value) >= 2 {
                chats.push(Chat {
                    title: value.into_owned(),
                    position: title.area.center(),
                    total,
                });
            }
        }
        previous = line.area.bottom + 4;
    }
    chats
}

pub(super) fn messages(lines: &[Line], panel: Rect, today: NaiveDate) -> Vec<Preview> {
    let mut dates = Vec::new();
    let mut previous = None;
    for line in lines {
        if line.area.right < panel.left + panel.width() * 3 / 4 || line.compact.contains("截止") {
            continue;
        }
        if previous.is_some_and(|top| line.area.top - top <= 14) {
            continue;
        }
        if let Some((when, start)) = dates::timestamp(&line.text, today) {
            dates.push((line, when, start));
            previous = Some(line.area.top);
        }
    }
    let mut result = vec![];
    let body_edge = panel.left + panel.width() * 2 / 3;
    for (i, &(line, when, start)) in dates.iter().enumerate() {
        let stop = dates
            .get(i + 1)
            .map_or(panel.bottom, |(next, _, _)| next.area.top - 7);
        let same_row = lines.iter().find(|other| {
            (other.area.top - line.area.top).abs() < 8 && other.area.right < body_edge
        });
        let author = same_row
            .map(|name| name.compact.clone())
            .unwrap_or_else(|| line.text[..start].split_whitespace().collect());
        let body_lines = lines.iter().filter(|other| {
            other.area.top > line.area.top + 8
                && other.area.top < stop
                && other.area.left < body_edge
        });
        let position = body_lines.clone().next().map(|body| body.area.center());
        let body = body_lines
            .map(|body| {
                pattern!(r"\s*定位到聊天位置\s*(?:预览)?\s*$")
                    .replace(&body.text, "")
                    .trim()
                    .to_owned()
            })
            .filter(|text| !text.is_empty())
            .collect::<Vec<_>>()
            .join("\n");
        result.push(Preview {
            when,
            author,
            body,
            position,
            author_position: same_row.map(|row| row.area.center()),
        });
    }
    result
}

pub(super) fn copy_target(lines: &[Line]) -> (Option<Point>, bool) {
    let mut matches = lines.iter().filter(|line| {
        line.compact == "复制"
            && lines.iter().any(|neighbor| {
                (neighbor.area.left - line.area.left).abs() < 34
                    && (neighbor.area.top - line.area.top).abs() < 125
                    && matches!(
                        neighbor.compact.as_str(),
                        "放大阅读" | "搜一搜" | "定位到聊天位置"
                    )
            })
    });
    let target = matches
        .next()
        .filter(|_| matches.next().is_none())
        .map(|line| line.area.center());
    let visible = lines.iter().any(|line| {
        matches!(
            line.compact.as_str(),
            "复制" | "定位到聊天位置" | "放大阅读"
        )
    });
    (target, visible)
}

fn words(text: &str) -> String {
    text.nfkc()
        .filter(|ch| ch.is_alphanumeric() && ch.len_utf16() == 1)
        .flat_map(char::to_lowercase)
        .collect()
}

fn same_visible_numbers(visible: &str, copied: &str) -> bool {
    let visible: String = visible.nfkc().collect();
    let copied: String = copied.nfkc().collect();
    let digits = pattern!(r"[0-9]+");
    let mut actual = digits.find_iter(&copied);
    digits
        .find_iter(&visible)
        .all(|expected| actual.any(|n| n.as_str() == expected.as_str()))
}

pub(super) fn matches_original(visible: &str, accessible: Option<&str>, copied: &str) -> bool {
    if copied.trim().is_empty() || utf16_len(copied) > 12_000 {
        return false;
    }
    let original = words(copied);
    if let Some(accessible) = accessible {
        let exposed = words(accessible);
        if exposed.chars().count() >= 4 {
            return original.contains(&exposed) && same_visible_numbers(accessible, copied);
        }
    }
    let preview = words(visible);
    let length = preview.chars().count();
    if length < 4 || !same_visible_numbers(visible, copied) {
        return false;
    }
    if original == preview {
        return true;
    }
    if length < 12 {
        return false;
    }
    if original.contains(&preview) {
        return true;
    }

    // Tolerate individual OCR mistakes only when ordered runs of four letters
    // cover at least half the preview within a small span of the real text.
    let preview: Vec<char> = preview.chars().take(240).collect();
    let original: Vec<char> = original.chars().collect();
    let mut start = None;
    let (mut next, mut end, mut letters) = (0, 0, 0);
    while next + 4 <= preview.len() {
        let needle = &preview[next..next + 4];
        if let Some(offset) = original[end..].windows(4).position(|run| run == needle) {
            start.get_or_insert(end + offset);
            end += offset + 4;
            next += 4;
            letters += 4;
        } else {
            next += 1;
        }
    }
    letters >= 8.max(preview.len() / 2)
        && start.is_some_and(|first| end - first <= preview.len() * 2 + 24)
}

pub(super) fn group_announcement(text: &str) -> bool {
    pattern!(r"^(?:微信)?群公告\s*(?:[:：]|[\r\n])\s*\S").is_match(text.trim_start())
}

#[cfg(test)]
mod tests {
    use super::*;

    fn line(text: &str, left: i32, top: i32) -> Line {
        Line::new(text.to_owned(), Rect::new(left, top, left + 100, top + 16))
    }

    #[test]
    fn copies_require_matching_original_and_all_visible_numbers_in_order() {
        assert!(matches_original("交实验报告", None, "交实验报告！"));
        assert!(!matches_original("实验报告", None, "今晚交实验报告"));
        assert!(matches_original(
            "错误",
            Some("交实验报告"),
            "今晚交实验报告"
        ));
        assert!(!matches_original(
            "今晚交实验报告",
            Some("不同的正文"),
            "今晚交实验报告"
        ));
        assert!(matches_original(
            "请大家务必按时提及实验报告并填写学号",
            None,
            "请大家务必按时提交实验报告并填写学号。"
        ));
        assert!(!matches_original(
            "12月20日前交第3次实验报告",
            None,
            "12月21日前交第3次实验报告"
        ));
        assert!(!same_visible_numbers("12月18日第2次", "第2次12月18日"));
        assert!(same_visible_numbers("１２月１８日", "2026年12月18日"));
        assert!(!same_visible_numbers("12", "112"));
        assert!(!matches_original("作业", None, "作业"));
        assert!(!matches_original(
            "通知交作业",
            None,
            &"通知交作业".repeat(3000)
        ));
        assert!(group_announcement(" \n微信群公告：明天交作业"));
        assert!(group_announcement("群公告\n明天交作业"));
        assert!(!group_announcement("请查看群公告：明天交作业"));
        assert!(!group_announcement("群公告：   "));
    }

    #[test]
    fn anchors_history_controls_and_unique_copy_label() {
        let bounds = Rect::new(0, 0, 900, 600);
        let links = [
            line("聊天记录", 20, 12),
            line("共8条聊天记录", 20, 60),
            line("查看全部", 20, 100),
            line("联系人", 20, 160),
            line("查看全部", 20, 220),
        ];
        assert!(dropdown_visible(&links));
        assert_eq!(history_link(&links, bounds), Some(links[2].area.center()));
        assert_eq!(history_link(&links[3..], bounds), None);
        assert_eq!(column_split(&[line("共8条聊天记录", 270, 40)], bounds), 260);
        assert_eq!(column_split(&[], bounds), 300);
        let menu = [
            line("复制", 10, 10),
            line("搜一搜", 14, 35),
            line("复制", 10, 60),
        ];
        assert_eq!(copy_target(&menu[..1]), (None, true));
        assert_eq!(copy_target(&menu[..2]), (Some(menu[0].area.center()), true));
        assert_eq!(copy_target(&menu), (None, true));
    }

    #[test]
    fn catalog_on_negative_monitor_and_message_offsets() {
        let chats = catalog(&[
            line("测试课程 10:18", -850, -290),
            line("共 3 条聊天记录", -850, -260),
        ]);
        assert_eq!(chats.len(), 1);
        assert_eq!(chats[0].title, "测试课程");
        assert_eq!(chats[0].total, 3);
        let records = [
            line("助 教", 80, 30),
            line("昨天 10:18", 690, 30),
            line("实验报告", 80, 55),
            line("请按时上传 定位到聊天位置预览", 80, 75),
            line("截止 23:59", 690, 76),
            line("老师 今天", 690, 110),
        ];
        let messages = messages(
            &records,
            Rect::new(30, 10, 800, 320),
            dates::iso("2026-02-01").unwrap(),
        );
        assert_eq!(messages.len(), 2);
        assert_eq!(messages[0].author, "助教");
        assert_eq!(messages[0].body, "实验报告\n请按时上传");
        assert_eq!(dates::wire_time(messages[0].when), "2026-01-31T10:18");
        assert_eq!(messages[1].author, "老师");
        assert!(messages[1].position.is_none());
    }
}
