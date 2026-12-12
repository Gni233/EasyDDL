//! Windows.Media.Ocr on process-local, top-down BGRA pixels. There is no
//! image file, temporary PNG, network fallback or capture of other windows.
use std::time::{Duration, Instant};

use windows::{
    core::h,
    Globalization::Language,
    Graphics::Imaging::{BitmapAlphaMode, BitmapPixelFormat, SoftwareBitmap},
    Media::Ocr::OcrEngine,
    Storage::Streams::{DataWriter, IBuffer},
    Win32::Graphics::Gdi::*,
};

use super::desktop::Guard;
use crate::{
    protocol::{Scan, State},
    screen::{Desktop, Rect, Window},
    wechat::Line,
};

struct Surface {
    screen: HDC,
    memory: HDC,
    bitmap: HGDIOBJ,
    prior: HGDIOBJ,
}

impl Drop for Surface {
    fn drop(&mut self) {
        // SAFETY: Re-select the prior bitmap before freeing the DIB. Each
        // handle is set only after its corresponding acquisition succeeded.
        unsafe {
            if !self.prior.is_invalid() {
                let _ = SelectObject(self.memory, self.prior);
            }
            if !self.bitmap.is_invalid() {
                let _ = DeleteObject(self.bitmap);
            }
            if !self.memory.is_invalid() {
                let _ = DeleteDC(self.memory);
            }
            if !self.screen.is_invalid() {
                ReleaseDC(None, self.screen);
            }
        }
    }
}

fn dark(color: u32) -> bool {
    let (r, g, b) = (color & 255, (color >> 8) & 255, (color >> 16) & 255);
    // Same HSL lightness threshold as Color.GetBrightness() < 0.42.
    (r.min(g).min(b) + r.max(g).max(b)) * 100 < 42 * 510
}

fn dimensions(area: Rect, limit: u32) -> Option<(i32, i32)> {
    let width = i64::from(area.width());
    let height = i64::from(area.height());
    if width < 40 || height < 30 || limit == 0 {
        return None;
    }
    let longest = width.max(height);
    // Keep 2x text enlargement where possible and stay within the OS engine's
    // limits even on a 4K desktop. The 4096 cap also bounds transient memory.
    let target = (longest * 2).min(i64::from(limit.min(4096)));
    let scale = |side| ((side * target + longest / 2) / longest) as i32;
    let size = (scale(width), scale(height));
    (size.0 > 0 && size.1 > 0).then_some(size)
}

fn capture(area: Rect, width: i32, height: i32) -> Scan<IBuffer> {
    let info = BITMAPINFO {
        bmiHeader: BITMAPINFOHEADER {
            biSize: size_of::<BITMAPINFOHEADER>() as u32,
            biWidth: width,
            biHeight: -height,
            biPlanes: 1,
            biBitCount: 32,
            biCompression: BI_RGB.0,
            ..Default::default()
        },
        ..Default::default()
    };
    let mut pixels = std::ptr::null_mut();
    // SAFETY: dimensions() constrains each axis to 1..=4096; a 32-bit DIB
    // has no row padding. GdiFlush completes the blit before the memory is
    // read and DataWriter copies it before the surface is dropped.
    unsafe {
        let mut surface = Surface {
            screen: GetDC(None),
            memory: HDC::default(),
            bitmap: HGDIOBJ::default(),
            prior: HGDIOBJ::default(),
        };
        if surface.screen.is_invalid() {
            return Err(State::Error);
        }
        surface.memory = CreateCompatibleDC(Some(surface.screen));
        if surface.memory.is_invalid() {
            return Err(State::Error);
        }
        surface.bitmap = HGDIOBJ(
            CreateDIBSection(
                Some(surface.screen),
                &info,
                DIB_RGB_COLORS,
                &mut pixels,
                None,
                0,
            )
            .map_err(|_| State::Error)?
            .0,
        );
        if pixels.is_null() {
            return Err(State::Error);
        }
        surface.prior = SelectObject(surface.memory, surface.bitmap);
        if surface.prior.is_invalid() {
            return Err(State::Error);
        }
        let sample = GetPixel(
            surface.screen,
            area.left + area.width() * 7 / 8,
            area.top + area.height() / 3,
        );
        if sample.0 == CLR_INVALID {
            return Err(State::Interrupted);
        }
        let operation = if dark(sample.0) { NOTSRCCOPY } else { SRCCOPY };
        let _ = SetStretchBltMode(surface.memory, HALFTONE);
        let _ = SetBrushOrgEx(surface.memory, 0, 0, None);
        if !StretchBlt(
            surface.memory,
            0,
            0,
            width,
            height,
            Some(surface.screen),
            area.left,
            area.top,
            area.width(),
            area.height(),
            operation,
        )
        .as_bool()
            || !GdiFlush().as_bool()
        {
            return Err(State::Error);
        }
        let bytes =
            std::slice::from_raw_parts(pixels.cast::<u8>(), width as usize * height as usize * 4);
        let writer = DataWriter::new().map_err(|_| State::Error)?;
        writer.WriteBytes(bytes).map_err(|_| State::Error)?;
        writer.DetachBuffer().map_err(|_| State::Error)
    }
}

pub(super) struct Engine {
    engine: OcrEngine,
    limit: u32,
}

impl Engine {
    pub fn new() -> Scan<Self> {
        let language =
            Language::CreateLanguage(h!("zh-Hans-CN")).map_err(|_| State::OcrUnavailable)?;
        let engine =
            OcrEngine::TryCreateFromLanguage(&language).map_err(|_| State::OcrUnavailable)?;
        let limit = OcrEngine::MaxImageDimension().map_err(|_| State::OcrUnavailable)?;
        Ok(Self { engine, limit })
    }

    pub fn read(&self, guard: &Guard, window: Window, area: Rect) -> Scan<Vec<Line>> {
        let Some((width, height)) = dimensions(area, self.limit) else {
            return Ok(vec![]);
        };
        guard.check_capture(window, area)?;
        let buffer = capture(area, width, height)?;
        guard.check_capture(window, area)?;
        let lines = self.recognize(buffer, area, width, height, || {
            guard.delay(25)?;
            guard.check(window)
        })?;
        guard.check(window)?;
        Ok(lines)
    }

    fn recognize(
        &self,
        buffer: IBuffer,
        area: Rect,
        width: i32,
        height: i32,
        wait: impl Fn() -> Scan,
    ) -> Scan<Vec<Line>> {
        let image = SoftwareBitmap::CreateCopyWithAlphaFromBuffer(
            &buffer,
            BitmapPixelFormat::Bgra8,
            width,
            height,
            BitmapAlphaMode::Ignore,
        )
        .map_err(|_| State::Error)?;
        drop(buffer);
        let operation = self
            .engine
            .RecognizeAsync(&image)
            .map_err(|_| State::Error)?;
        let started = Instant::now();
        const ASYNC_STARTED: i32 = 0;
        while operation.Status().map_err(|_| State::Error)?.0 == ASYNC_STARTED {
            if started.elapsed() >= Duration::from_secs(12) || wait().is_err() {
                let _ = operation.Cancel();
                return Err(State::Interrupted);
            }
        }
        let recognized = operation.GetResults().map_err(|_| State::Error)?;
        let _ = image.Close();
        let mut lines = Vec::new();
        let physical_x = |x: f32| area.left + (x * area.width() as f32 / width as f32) as i32;
        let physical_y = |y: f32| area.top + (y * area.height() as f32 / height as f32) as i32;
        for line in recognized.Lines().map_err(|_| State::Error)? {
            let mut rect = Rect::new(area.right, area.bottom, area.left, area.top);
            for word in line.Words().map_err(|_| State::Error)? {
                let r = word.BoundingRect().map_err(|_| State::Error)?;
                rect.left = rect.left.min(physical_x(r.X));
                rect.top = rect.top.min(physical_y(r.Y));
                rect.right = rect.right.max(physical_x(r.X + r.Width));
                rect.bottom = rect.bottom.max(physical_y(r.Y + r.Height));
            }
            rect = rect.intersect(area);
            if !rect.empty() {
                let text = line.Text().map_err(|_| State::Error)?.to_string_lossy();
                lines.push(Line::new(text, rect));
            }
        }
        lines.sort_by_key(|line| (line.area.top, line.area.left));
        Ok(lines)
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn contrast_and_resolution_are_bounded() {
        assert!(dark(0x202020));
        assert!(dark(0x6b6b6b));
        assert!(!dark(0x6c6c6c));
        assert!(!dark(0xffffff));
        assert_eq!(
            dimensions(Rect::new(0, 0, 500, 300), 4096),
            Some((1000, 600))
        );
        assert_eq!(
            dimensions(Rect::new(0, 0, 3840, 2160), 4096),
            Some((4096, 2304))
        );
        assert_eq!(
            dimensions(Rect::new(0, 0, 7680, 4320), 2048),
            Some((2048, 1152))
        );
        assert_eq!(dimensions(Rect::new(0, 0, 30, 40), 4096), None);
    }

    #[test]
    fn winrt_accepts_an_in_memory_bitmap_without_a_desktop_capture() {
        let _runtime = super::super::Runtime::enter(false).unwrap();
        let engine = match Engine::new() {
            Ok(engine) => engine,
            Err(State::OcrUnavailable) => {
                eprintln!("Chinese OCR is unavailable. The missing-component path was exercised.");
                return;
            }
            Err(other) => panic!("unexpected engine state {other:?}"),
        };
        // All pixels are generated here. The operating system receives only
        // a white raster, with no user data, clipboard access or screen DC.
        let pixels = vec![255u8; 360 * 160 * 4];
        let writer = DataWriter::new().unwrap();
        writer.WriteBytes(&pixels).unwrap();
        let buffer = writer.DetachBuffer().unwrap();
        let lines = engine
            .recognize(buffer, Rect::new(-180, 0, 0, 80), 360, 160, || {
                std::thread::sleep(Duration::from_millis(10));
                Ok(())
            })
            .unwrap();
        assert!(lines.is_empty());
    }

    #[test]
    fn winrt_maps_synthetic_text_back_to_physical_coordinates() {
        use windows::{core::w, Win32::Foundation::COLORREF};
        let _runtime = super::super::Runtime::enter(false).unwrap();
        let Ok(engine) = Engine::new() else {
            return;
        };
        let info = BITMAPINFO {
            bmiHeader: BITMAPINFOHEADER {
                biSize: size_of::<BITMAPINFOHEADER>() as u32,
                biWidth: 600,
                biHeight: -160,
                biPlanes: 1,
                biBitCount: 32,
                biCompression: BI_RGB.0,
                ..Default::default()
            },
            ..Default::default()
        };
        // SAFETY: This DC is memory-only. No HWND, screen DC or screen
        // transfer is involved. Only our own synthetic digits are painted.
        let buffer = unsafe {
            let mut surface = Surface {
                screen: HDC::default(),
                memory: CreateCompatibleDC(None),
                bitmap: HGDIOBJ::default(),
                prior: HGDIOBJ::default(),
            };
            assert!(!surface.memory.is_invalid());
            let mut bits = std::ptr::null_mut();
            surface.bitmap = HGDIOBJ(
                CreateDIBSection(
                    Some(surface.memory),
                    &info,
                    DIB_RGB_COLORS,
                    &mut bits,
                    None,
                    0,
                )
                .unwrap()
                .0,
            );
            assert!(!bits.is_null());
            surface.prior = SelectObject(surface.memory, surface.bitmap);
            assert!(!surface.prior.is_invalid());
            std::ptr::write_bytes(bits.cast::<u8>(), 255, 600 * 160 * 4);
            let font = CreateFontW(
                -62,
                0,
                0,
                0,
                FW_NORMAL.0 as i32,
                0,
                0,
                0,
                DEFAULT_CHARSET,
                OUT_DEFAULT_PRECIS,
                CLIP_DEFAULT_PRECIS,
                ANTIALIASED_QUALITY,
                0,
                w!("Segoe UI"),
            );
            assert!(!font.is_invalid());
            let previous = SelectObject(surface.memory, HGDIOBJ(font.0));
            let _ = SetTextColor(surface.memory, COLORREF(0));
            let _ = SetBkColor(surface.memory, COLORREF(0xffffff));
            let text = "123456".encode_utf16().collect::<Vec<_>>();
            let painted = TextOutW(surface.memory, 95, 40, &text).as_bool() && GdiFlush().as_bool();
            let _ = SelectObject(surface.memory, previous);
            let _ = DeleteObject(HGDIOBJ(font.0));
            assert!(painted);
            let writer = DataWriter::new().unwrap();
            writer
                .WriteBytes(std::slice::from_raw_parts(bits.cast::<u8>(), 600 * 160 * 4))
                .unwrap();
            writer.DetachBuffer().unwrap()
        };
        let physical = Rect::new(-420, 230, -120, 310);
        let lines = engine
            .recognize(buffer, physical, 600, 160, || {
                std::thread::sleep(Duration::from_millis(10));
                Ok(())
            })
            .unwrap();
        let line = lines
            .iter()
            .find(|line| line.compact.contains("123456"))
            .expect("synthetic digits");
        assert!(physical.contains(line.area.center()));
        assert!((-380..-355).contains(&line.area.left));
        assert!((245..275).contains(&line.area.top));
    }
}
