//! Logical sizes, display data and available actions for the native controls.

use easyddl_course_links::{assignment_address, assignment_key};
use easyddl_domain::Item;
use easyddl_mediabridge::Thumbnail;
use easyddl_work::{attachments, media, WorkBrief};
use std::{path::Path, sync::Arc};

pub const SUBMIT_PROMPT: &str = "确认提交这份作业？\n提交结果以课程平台的回执为准。";
pub const LEAVE_PROMPT: &str = "作答还没有在课程平台暂存或提交。\n回到这项作业后，可以继续编辑。";
pub const EXIT_PROMPT: &str = "课程平台尚未确认暂存或提交。\n已保存在本机的草稿下次仍可编辑。";
pub const ANSWER_HINT: &str = "输入答案或拖入附件";

#[derive(Clone, Default)]
pub struct View {
    pub id: i64,
    pub title: String,
    pub overview: String,
    pub prompts: String,
    pub files: Vec<Attachment>,
    pub images: Vec<Image>,
    pub missing_content: bool,
    pub needs_content: bool,
    pub embedded: bool,
    /// Nonempty for a read-only assignment whose official page can be opened.
    pub open_label: String,
    pub editor: Option<Editor>,
    pub archive: Option<Archive>,
    pub inline_title: Option<String>,
    pub is_preview: bool,
}

#[derive(Clone, Default)]
pub struct Editor {
    pub text: String,
    pub files: Vec<LocalFile>,
    /// Disabled during recovery or while a stored draft cannot be safely read.
    pub loading: bool,
    pub error: String,
    /// Remains true after a local backup. Only platform confirmation retires it.
    pub dirty: bool,
    pub revision: u64,
}

#[derive(Clone, PartialEq, Eq)]
pub struct LocalFile {
    pub name: String,
    pub path: String,
    pub available: bool,
}

impl LocalFile {
    pub(super) fn from_path(path: String) -> Result<Self, String> {
        let p = Path::new(&path);
        let name = p
            .file_name()
            .and_then(|v| v.to_str())
            .filter(|name| p.is_absolute() && !name.contains(':') && !path.contains('\0'))
            .ok_or("草稿附件引用无效。")?;
        let available = p.is_file();
        Ok(Self {
            name: name.into(),
            path,
            available,
        })
    }

    pub fn label(&self) -> String {
        if self.available {
            self.name.clone()
        } else {
            format!("{} · 原文件不可用", self.name)
        }
    }
}

#[derive(Clone, Default)]
pub struct Archive {
    pub expanded: bool,
    pub loading: bool,
    pub message: String,
    pub answers: Vec<ArchivedAnswer>,
}

#[derive(Clone)]
pub struct ArchivedAnswer {
    pub heading: String,
    pub text: String,
    pub files: Vec<LocalFile>,
}

#[derive(Clone)]
pub struct Attachment {
    pub name: String,
    pub metadata: String,
    pub suggested_name: String,
    pub previewable: bool,
    pub downloadable: bool,
    pub downloading: bool,
    pub(super) preview_url: String,
    pub(super) download_url: String,
    pub(super) via_preview: bool,
}

#[derive(Clone)]
pub struct Image {
    pub caption: String,
    pub state: ImageState,
    pub(super) href: String,
}

#[derive(Clone)]
pub enum ImageState {
    Loading,
    Ready(Arc<Thumbnail>),
    /// Still display the full-size preview action.
    Unavailable,
}

impl Image {
    pub fn label(&self) -> &str {
        if self.caption.trim().is_empty() {
            "作业图片"
        } else {
            &self.caption
        }
    }
}

pub(super) fn key_for(item: &Item) -> Option<String> {
    if item.kind != "HOMEWORK" || item.sample || easyddl_dates::source_closed(item) {
        return None;
    }
    assignment_address(&item.link)?;
    assignment_key(&item.link)
}

impl View {
    pub(super) fn for_item(item: &Item, embedded: bool) -> Self {
        let mut view = Self {
            id: item.id,
            title: item.title.clone(),
            embedded,
            missing_content: embedded,
            needs_content: embedded,
            ..Default::default()
        };
        if embedded && item.closed() {
            view.open_label = if item.submitted {
                "查看提交详情"
            } else {
                "作业详情与提交"
            }
            .into();
        }
        let Some(work) = item.work.as_ref().filter(|_| item.kind == "HOMEWORK") else {
            return view;
        };
        (view.overview, view.prompts) = WorkBrief::from(work).sections(&item.title);
        let (files, images) = attachments::read_all(&work.attachments);
        view.files = files
            .into_iter()
            .map(|row| Attachment::new(&item.link, row, embedded))
            .collect();
        view.images = images
            .into_iter()
            .map(|image| Image {
                caption: image.caption,
                state: if embedded {
                    ImageState::Loading
                } else {
                    ImageState::Unavailable
                },
                href: if embedded { image.href } else { String::new() },
            })
            .collect();
        view.missing_content = embedded
            && view.prompts.is_empty()
            && view.overview.is_empty()
            && view.images.is_empty();
        view.needs_content =
            view.missing_content || embedded && !attachments::scanned(&work.attachments);
        view
    }
}

impl Attachment {
    fn new(reference: &str, file: attachments::File, enabled: bool) -> Self {
        let embedded = if enabled {
            media::preview(reference, &file)
        } else {
            String::new()
        };
        let preview_url = if !enabled || !media::previewable(&file) {
            String::new()
        } else if file.embed_id.is_empty() {
            file.href.clone()
        } else {
            embedded.clone()
        };
        let via_preview = file.href.is_empty();
        let download_url = if !enabled {
            String::new()
        } else if via_preview {
            embedded
        } else {
            file.href.clone()
        };
        Self {
            metadata: file.metadata(),
            suggested_name: media::filename(&file.name),
            name: file.name,
            previewable: !preview_url.is_empty(),
            downloadable: !download_url.is_empty(),
            downloading: false,
            preview_url,
            download_url,
            via_preview,
        }
    }
}

#[derive(Clone, Copy, Default, Debug, PartialEq, Eq)]
pub struct Rect {
    pub x: i32,
    pub y: i32,
    pub width: i32,
    pub height: i32,
}

#[derive(Clone, Copy, Default, Debug, PartialEq, Eq)]
pub struct Layout {
    pub reading: Rect,
    pub answer: Option<Rect>,
}

/// Coordinates are in logical pixels. Only the reading pane scrolls as a
/// whole. Pin the answer controls and scroll its text and files independently.
pub fn layout(width: i32, height: i32, editing: bool) -> Layout {
    let (width, height) = (width.max(0), height.max(0));
    let whole = Rect {
        width,
        height,
        ..Default::default()
    };
    if !editing {
        return Layout {
            reading: whole,
            answer: None,
        };
    }
    const GAP: i32 = 8;
    if width >= 268 + 240 + GAP {
        let answer = (f64::from(width) * 0.38).round() as i32;
        let answer = answer.clamp(240, 390.min(width - 268 - GAP));
        Layout {
            reading: Rect {
                width: width - answer - GAP,
                ..whole
            },
            answer: Some(Rect {
                x: width - answer,
                width: answer,
                ..whole
            }),
        }
    } else {
        let answer = 176.min(height - 82.min(height / 3));
        Layout {
            reading: Rect {
                height: (height - answer - GAP).max(0),
                ..whole
            },
            answer: Some(Rect {
                y: height - answer,
                height: answer,
                ..whole
            }),
        }
    }
}

/// Preserve aspect ratio, cap the height at 510, and never enlarge an image.
pub fn fit_image(width: u32, height: u32, offered: u32) -> (u32, u32) {
    if width == 0 || height == 0 {
        return (0, 0);
    }
    let offered = if offered == 0 { 420 } else { offered };
    let scale = 1.0_f64
        .min(offered as f64 / width as f64)
        .min(510.0 / height as f64);
    (
        ((width as f64 * scale).round() as u32).max(1),
        ((height as f64 * scale).round() as u32).max(1),
    )
}
