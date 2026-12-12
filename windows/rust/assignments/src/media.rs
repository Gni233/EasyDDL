//! Keep WebView2 transfers and WIC decoding off the UI thread. At most three
//! images run concurrently and only images of the visible item are queued.

use crate::{
    view::{ImageState, View},
    Notice,
};
use easyddl_courses::media;
use easyddl_mediabridge::{decode_image, Thumbnail};
use std::{
    collections::{HashMap, HashSet, VecDeque},
    fs,
    io::ErrorKind,
    path::{Path, PathBuf},
    sync::{
        mpsc::{self, Receiver, Sender},
        Arc,
    },
    thread,
};

#[cfg(test)]
mod tests;

const MAX_IMAGES: usize = 3;
const CACHE_SIZE: usize = 12;
const DOWNLOAD_ERROR: &str = "附件下载失败，可以重试。";

enum Completed {
    Image(String, Option<Arc<Thumbnail>>),
    Download(String, bool),
}

type ReadImage = fn(&Path, &str) -> Result<Thumbnail, String>;
type Download = fn(&Path, &str, bool, &Path) -> Result<(), String>;

pub(super) struct Media {
    root: PathBuf,
    cache: VecDeque<(String, Arc<Thumbnail>)>,
    loading: HashSet<String>,
    downloads: HashMap<String, PathBuf>,
    tx: Sender<Completed>,
    rx: Receiver<Completed>,
    read_image: ReadImage,
    download: Download,
}

impl Media {
    pub fn new(root: &Path) -> Self {
        let (tx, rx) = mpsc::channel();
        Self {
            root: root.into(),
            cache: VecDeque::new(),
            loading: HashSet::new(),
            downloads: HashMap::new(),
            tx,
            rx,
            read_image: |root, href| decode_image(&media::image(root, href)?),
            download: media::download,
        }
    }

    pub fn downloading(&self) -> bool {
        !self.downloads.is_empty()
    }

    fn cached(&mut self, href: &str) -> Option<Arc<Thumbnail>> {
        let i = self.cache.iter().position(|(key, _)| key == href)?;
        let (key, value) = self.cache.remove(i)?;
        self.cache.push_back((key, value.clone()));
        Some(value)
    }

    pub fn bind(&mut self, view: &mut View, old: &View) {
        self.update_files(view);
        for image in &mut view.images {
            if image.href.is_empty() {
                continue;
            }
            if let Some(cached) = self.cached(&image.href) {
                image.state = ImageState::Ready(cached);
            } else if old.id == view.id {
                if let Some(previous) = old.images.iter().find(|old| old.href == image.href) {
                    image.state = previous.state.clone();
                }
            }
        }
    }

    fn update_files(&self, view: &mut View) {
        for file in &mut view.files {
            file.downloading = self.downloads.contains_key(&file.download_url);
        }
    }

    pub fn download(
        &mut self,
        view: &mut View,
        index: usize,
        destination: &Path,
    ) -> Result<String, String> {
        let file = view
            .files
            .get(index)
            .filter(|row| row.downloadable)
            .ok_or("附件暂时无法下载。")?;
        if file.downloading || self.downloads.contains_key(&file.download_url) {
            return Err("正在下载这份附件。".into());
        }
        if !destination.is_absolute()
            || destination
                .file_name()
                .is_none_or(|n| n.to_string_lossy().contains(':'))
            || destination.parent().is_none_or(|p| !p.is_dir())
            || !matches!(fs::symlink_metadata(destination), Err(error) if error.kind() == ErrorKind::NotFound)
            || self.downloads.values().any(|other| other == destination)
        {
            return Err("已有同名文件或无法保存，请选择其他文件名。".into());
        }

        let source = file.download_url.clone();
        let via_preview = file.via_preview;
        let name = file.name.clone();
        let target = destination.to_path_buf();
        let root = self.root.clone();
        let send = self.tx.clone();
        let download = self.download;
        thread::Builder::new()
            .name("easyddl-attachment".into())
            .spawn(move || {
                let saved = download(&root, &source, via_preview, &target).is_ok();
                let _ = send.send(Completed::Download(source, saved));
            })
            .map_err(|_| DOWNLOAD_ERROR)?;
        self.downloads
            .insert(file.download_url.clone(), destination.into());
        self.update_files(view);
        Ok(format!("正在下载 {name}"))
    }

    fn queue_images(&mut self, view: &mut View, notices: &mut Vec<Notice>) {
        for image in &mut view.images {
            if self.loading.len() >= MAX_IMAGES {
                break;
            }
            if !matches!(image.state, ImageState::Loading)
                || image.href.is_empty()
                || !self.loading.insert(image.href.clone())
            {
                continue;
            }
            let href = image.href.clone();
            let root = self.root.clone();
            let send = self.tx.clone();
            let read_image = self.read_image;
            let job = thread::Builder::new()
                .name("easyddl-course-image".into())
                .spawn(move || {
                    let image = read_image(&root, &href).ok().map(Arc::new);
                    let _ = send.send(Completed::Image(href, image));
                });
            if job.is_err() {
                self.loading.remove(&image.href);
                image.state = ImageState::Unavailable;
                notices.push(Notice::Changed);
            }
        }
    }

    pub fn poll(&mut self, view: &mut View, visible: bool, notices: &mut Vec<Notice>) {
        while let Ok(result) = self.rx.try_recv() {
            match result {
                Completed::Image(href, result) => {
                    self.loading.remove(&href);
                    if let Some(image) = &result {
                        self.cache.push_back((href.clone(), image.clone()));
                        if self.cache.len() > CACHE_SIZE {
                            self.cache.pop_front();
                        }
                    }
                    if let Some(row) = view.images.iter_mut().find(|row| row.href == href) {
                        row.state = result
                            .map(ImageState::Ready)
                            .unwrap_or(ImageState::Unavailable);
                        notices.push(Notice::Changed);
                    }
                }
                Completed::Download(source, complete) => {
                    let Some(path) = self.downloads.remove(&source) else {
                        continue;
                    };
                    self.update_files(view);
                    let status = if complete {
                        let name = path.file_name().unwrap_or_default().to_string_lossy();
                        format!("已下载 {name}")
                    } else {
                        DOWNLOAD_ERROR.into()
                    };
                    notices.push(Notice::Changed);
                    notices.push(Notice::Status(status));
                }
            }
        }
        if visible && view.inline_title.is_none() {
            self.queue_images(view, notices);
        }
    }
}
