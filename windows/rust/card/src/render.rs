//! The layered HWND keeps the last frame. Release the DIB, Direct2D target and
//! font layouts after presenting so idle cards hold no app-side pixel buffers.
use crate::{
    placement::Point,
    view::{
        Action, Hit, Interaction, Layout, Theme, View, EMPTY, HEADER, MAIN_LINE, OPEN, ROW,
        SECOND_LINE, TITLE, time_note,
    },
};
use easyddl_appearance::{blend, metrics::*};
use easyddl_paint::{Align, Canvas, Rect};
use std::{
    mem::size_of,
    ptr::{null, null_mut},
};
use windows_sys::Win32::{
    Foundation::{HWND, POINT, SIZE},
    Graphics::Gdi::*,
    UI::WindowsAndMessaging::{UpdateLayeredWindow, ULW_ALPHA},
};

#[cfg(test)]
thread_local! {
    pub(crate) static RENDERS: std::cell::Cell<usize> = const {std::cell::Cell::new(0)};
}

pub(crate) struct Frame {
    dc: HDC,
    bitmap: HBITMAP,
    previous: HGDIOBJ,
    size: SIZE,
    #[cfg(test)]
    pixels: *const u32,
}

impl Drop for Frame {
    fn drop(&mut self) {
        // The Direct2D target is scoped to render(), before this cleanup.
        unsafe {
            SelectObject(self.dc, self.previous);
            DeleteObject(self.bitmap);
            DeleteDC(self.dc);
        }
    }
}

impl Frame {
    fn new(layout: Layout) -> Result<Self, String> {
        let size = SIZE {
            cx: layout.width(),
            cy: layout.height(),
        };
        let info = BITMAPINFO {
            bmiHeader: BITMAPINFOHEADER {
                biSize: size_of::<BITMAPINFOHEADER>() as u32,
                biWidth: size.cx,
                biHeight: -size.cy,
                biPlanes: 1,
                biBitCount: 32,
                biCompression: BI_RGB,
                ..Default::default()
            },
            ..Default::default()
        };
        unsafe {
            let dc = CreateCompatibleDC(null_mut());
            if dc.is_null() {
                return Err("无法准备桌面卡片画布".into());
            }
            let mut bits = null_mut();
            let bitmap = CreateDIBSection(dc, &info, DIB_RGB_COLORS, &mut bits, null_mut(), 0);
            if !bitmap.is_null() && !bits.is_null() {
                let previous = SelectObject(dc, bitmap);
                if !previous.is_null() && previous as isize != -1 {
                    return Ok(Self {
                        dc,
                        bitmap,
                        previous,
                        size,
                        #[cfg(test)]
                        pixels: bits.cast(),
                    });
                }
            }
            if !bitmap.is_null() {
                DeleteObject(bitmap);
            }
            DeleteDC(dc);
            Err("无法准备桌面卡片位图".into())
        }
    }

    pub fn render(
        view: &View,
        layout: Layout,
        interaction: Interaction,
        contrast: bool,
    ) -> Result<Self, String> {
        #[cfg(test)]
        RENDERS.set(RENDERS.get() + 1);
        let frame = Self::new(layout)?;
        let mut canvas = Canvas::from_dc(
            frame.dc as isize,
            frame.size.cx as u32,
            frame.size.cy as u32,
            layout.scale.factor(),
        )?;
        canvas.begin_transparent();
        draw(&canvas, view, layout, interaction, contrast);
        canvas.end()?;
        Ok(frame)
    }

    pub fn present(&self, hwnd: HWND, point: Option<Point>) -> Result<(), String> {
        let destination = point.map(|p| POINT { x: p.x, y: p.y });
        let blend = BLENDFUNCTION {
            BlendOp: AC_SRC_OVER as u8,
            BlendFlags: 0,
            SourceConstantAlpha: 255,
            AlphaFormat: AC_SRC_ALPHA as u8,
        };
        let ok = unsafe {
            UpdateLayeredWindow(
                hwnd,
                null_mut(),
                destination.as_ref().map_or(null(), std::ptr::from_ref),
                &self.size,
                self.dc,
                &POINT::default(),
                0,
                &blend,
                ULW_ALPHA,
            )
        };
        if ok == 0 {
            Err("无法显示桌面卡片".into())
        } else {
            Ok(())
        }
    }

    #[cfg(test)]
    pub fn print_fixture(hwnd: HWND, layout: Layout) -> Self {
        use windows_sys::Win32::{
            Storage::Xps::PrintWindow, UI::WindowsAndMessaging::PW_RENDERFULLCONTENT,
        };
        let result = Self::new(layout).unwrap();
        assert_ne!(
            unsafe { PrintWindow(hwnd, result.dc, PW_RENDERFULLCONTENT) },
            0
        );
        result
    }

    #[cfg(test)]
    pub fn pixels(&self) -> &[u32] {
        // The top-down BGRA DIB has no inter-row padding at 32 bits per pixel.
        unsafe {
            assert_ne!(GdiFlush(), 0);
            std::slice::from_raw_parts(self.pixels, (self.size.cx * self.size.cy) as usize)
        }
    }
}

fn system_contrast(theme: Theme) -> Theme {
    let rgb = |index| unsafe { GetSysColor(index) }.swap_bytes() >> 8;
    let ink = rgb(COLOR_WINDOWTEXT);
    Theme {
        surface: rgb(COLOR_WINDOW),
        edge: ink,
        ink,
        muted: ink,
        urgent: ink,
        ..theme
    }
}

fn draw(canvas: &Canvas, view: &View, layout: Layout, state: Interaction, contrast: bool) {
    let t = if contrast {
        system_contrast(view.theme)
    } else {
        view.theme
    };
    let scale = layout.scale.factor();
    let bounds = Rect::new(
        0.,
        0.,
        layout.width() as f32 / scale,
        layout.height() as f32 / scale,
    );
    let corner = t.radius(CARD_RADIUS as f32);
    // Filling the silhouette once avoids accumulating alpha at its outer edge.
    // Snap the thickness once. Rounding the left and right coordinates
    // independently would make the edge uneven at e.g. 150% scaling.
    let border = scale.round().max(1.) / scale;
    canvas.fill(bounds, corner, t.edge);
    canvas.fill(
        bounds.inset(border, border),
        (corner - border).max(0.),
        t.surface,
    );

    let inset = 19.;
    let lead = t.size(ITEM_TITLE_SIZE as f32);
    let weight = ITEM_TITLE_WEIGHT as u16;
    let small = t.size(SUPPORTING_TEXT_SIZE as f32);
    let body = t.size(BODY_TEXT_SIZE as f32);
    let title_width = canvas.measure(TITLE, lead, weight).ceil();
    canvas.text(
        Rect::new(inset, 7., title_width + 2., 31.),
        TITLE,
        lead,
        weight,
        t.ink,
        Align::Left,
    );
    if !view.countdown.is_empty() && !view.rows.is_empty() {
        let x = inset + title_width + 9.;
        canvas.text(
            Rect::new(x, 8., 272. - x, 30.),
            &view.countdown,
            small,
            400,
            t.muted,
            Align::Left,
        );
    }

    let feedback = |action, rect| {
        if state.hover == Hit::Action(action) {
            let pressed = state.pressed == Some(action);
            let mix = if pressed {
                0.105
            } else if matches!(action, Action::Summary(_)) {
                0.035
            } else {
                0.065
            };
            canvas.fill(rect, t.radius(7.), blend(t.surface, t.ink, mix));
        }
        if state.focused == Some(action) {
            canvas.stroke(rect, t.radius(7.), t.muted, 1.25);
        }
    };

    if state.hover != Hit::Outside || state.focused == Some(Action::Close) {
        feedback(Action::Close, Rect::new(277., 10., 25., 25.));
        let color = if state.hover == Hit::Action(Action::Close) {
            t.ink
        } else {
            t.muted
        };
        canvas.line(285.5, 18.5, 293.5, 26.5, color, 1.3);
        canvas.line(285.5, 26.5, 293.5, 18.5, color, 1.3);
    }

    if view.rows.is_empty() {
        canvas.text(
            Rect::new(inset, 37., 276., 29.),
            EMPTY,
            body,
            400,
            t.muted,
            Align::Left,
        );
        feedback(Action::Open, Rect::new(12., 66., 290., 31.));
        canvas.text(
            Rect::new(12., 66., 290., 31.),
            OPEN,
            small,
            500,
            t.ink,
            Align::Center,
        );
        return;
    }
    let divider = if contrast {
        t.ink
    } else {
        blend(t.surface, t.edge, 0.5)
    };
    for (i, row) in view.rows.iter().take(layout.count).enumerate() {
        let top = (HEADER + ROW * i as i32) as f32;
        if i > 0 {
            canvas.line(inset, top - 1., bounds.w - inset, top - 1., divider, 0.8);
        }
        feedback(Action::Summary(i), Rect::new(11., top + 1., 258., ROW as f32 - 3.));
        feedback(Action::Submission(i), Rect::new(274., top + 2., 30., ROW as f32 - 5.));
        let time_weight = if contrast && row.urgent { 700 } else { 400 };
        let width = (canvas
            .measure(&row.deadline_label, small, time_weight)
            .ceil()
            + 1.)
            .min(139.);
        let note = time_note(row);
        let width = if !note.is_empty() {
            width.max((canvas.measure(note, small, 400).ceil() + 1.).min(139.))
        } else {
            width
        };
        let time_left = 268. - width;
        let (size, weight) = if i == 0 { (lead, weight) } else { (body, 400) };
        let second = !row.course.is_empty() || !note.is_empty();
        let first_h = if second { MAIN_LINE } else { ROW as f32 - 2. };
        let title_width = time_left - inset - 7.;
        canvas.text(
            Rect::new(inset, top, title_width, first_h),
            &row.title,
            size,
            weight,
            t.ink,
            Align::Left,
        );
        canvas.text(
            Rect::new(time_left, top, width, first_h),
            &row.deadline_label,
            small,
            time_weight,
            if row.urgent { t.urgent } else { t.muted },
            Align::Right,
        );
        if !row.course.is_empty() {
            canvas.text(
                Rect::new(inset, top + MAIN_LINE, title_width, SECOND_LINE),
                &row.course,
                small,
                400,
                t.muted,
                Align::Left,
            );
        }
        if !note.is_empty() {
            canvas.text(
                Rect::new(time_left, top + MAIN_LINE, width, SECOND_LINE),
                note,
                small,
                400,
                t.muted,
                Align::Right,
            );
        }
        let y = top + (ROW as f32 - 2.) * 0.5;
        let color = if state.hover == Hit::Action(Action::Submission(i)) {
            t.ink
        } else {
            t.muted
        };
        canvas.line(288., y - 3., 291., y, color, 1.25);
        canvas.line(291., y, 288., y + 3., color, 1.25);
    }
}
