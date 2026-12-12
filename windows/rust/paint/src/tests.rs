use super::*;
use windows::{
    core::w,
    Win32::{Graphics::Gdi::*, UI::WindowsAndMessaging::*},
};

/// Owns only a never-shown test window. No desktop content enters these fixtures.
struct Window(HWND);
impl Window {
    fn new(w: i32, h: i32) -> Self {
        let hwnd = unsafe {
            CreateWindowExW(
                WS_EX_TOOLWINDOW | WS_EX_NOACTIVATE,
                w!("STATIC"),
                w!("EasyDDL paint fixture"),
                WS_POPUP,
                0,
                0,
                w,
                h,
                None,
                None,
                None,
                None,
            )
        }
        .expect("hidden test client");
        Self(hwnd)
    }
    fn canvas(&self, software: bool) -> Canvas {
        let kind = if software {
            D2D1_RENDER_TARGET_TYPE_SOFTWARE
        } else {
            D2D1_RENDER_TARGET_TYPE_HARDWARE
        };
        Canvas::open(self.0 .0 as isize, 1.0, kind).expect("create window target")
    }
}
impl Drop for Window {
    fn drop(&mut self) {
        unsafe {
            let _ = DestroyWindow(self.0);
        }
    }
}

struct Dib {
    dc: HDC,
    bmp: HBITMAP,
    previous: HGDIOBJ,
    bytes: *mut std::ffi::c_void,
    width: u32,
    height: u32,
}
impl Dib {
    fn new(width: u32, height: u32) -> Self {
        unsafe {
            let dc = CreateCompatibleDC(None);
            assert!(!dc.is_invalid());
            let mut bytes = std::ptr::null_mut();
            let info = BITMAPINFO {
                bmiHeader: BITMAPINFOHEADER {
                    biSize: std::mem::size_of::<BITMAPINFOHEADER>() as u32,
                    biWidth: width as i32,
                    biHeight: -(height as i32),
                    biPlanes: 1,
                    biBitCount: 32,
                    biCompression: BI_RGB.0,
                    ..Default::default()
                },
                ..Default::default()
            };
            let bmp = CreateDIBSection(Some(dc), &info, DIB_RGB_COLORS, &mut bytes, None, 0)
                .expect("BGRA DIB");
            let previous = SelectObject(dc, bmp.into());
            assert!(!previous.is_invalid());
            Self {
                dc,
                bmp,
                previous,
                bytes,
                width,
                height,
            }
        }
    }
    fn canvas(&self, scale: f32) -> Canvas {
        Canvas::from_dc(self.dc.0 as isize, self.width, self.height, scale)
            .expect("create DIB target")
    }
    fn read(&self) -> Vec<u8> {
        unsafe {
            assert!(GdiFlush().as_bool());
            std::slice::from_raw_parts(
                self.bytes.cast::<u8>(),
                self.width as usize * self.height as usize * 4,
            )
            .to_vec()
        }
    }
}
impl Drop for Dib {
    fn drop(&mut self) {
        unsafe {
            let _ = SelectObject(self.dc, self.previous);
            let _ = DeleteObject(self.bmp.into());
            let _ = DeleteDC(self.dc);
        }
    }
}
fn pixel(bytes: &[u8], width: usize, x: usize, y: usize) -> [u8; 4] {
    let start = (y * width + x) * 4;
    bytes[start..start + 4].try_into().unwrap()
}

#[test]
fn layered_dib_uses_premultiplied_alpha() {
    let dib = Dib::new(180, 96);
    assert!(Canvas::from_dc(dib.dc.0 as isize, 181, 96, 1.5).is_err());
    let mut canvas = dib.canvas(1.5);
    canvas.begin_transparent();
    canvas.fade(Rect::new(5.0, 5.0, 24.0, 24.0), 8.0, 0xff1020, 0.5);
    canvas.text(
        Rect::new(40.0, 5.0, 75.0, 22.0),
        "作业 😀",
        14.0,
        400,
        0xffffff,
        Align::Left,
    );
    let (_, _, captured) = canvas.snapshot().unwrap();
    canvas.end().unwrap();
    let data = dib.read();
    assert!(captured == data);
    assert_eq!(pixel(&data, 180, 0, 0), [0, 0, 0, 0]);
    assert_eq!(pixel(&data, 180, 25, 25), [16, 8, 128, 128]);
    assert_eq!(pixel(&data, 180, 44, 25), [0, 0, 0, 0]);
    assert!(data
        .as_chunks::<4>()
        .0
        .iter()
        .enumerate()
        .any(|(i, p)| i % 180 > 60 && p[3] > 128));
    assert!(data
        .as_chunks::<4>()
        .0
        .iter()
        .all(|p| p[..3].iter().all(|&c| c <= p[3])));
}

fn window_frame(software: bool) {
    let win = Window::new(160, 100);
    let mut c = win.canvas(software);
    c.begin(0x336699);
    c.fill(Rect::new(5.0, 5.0, 70.0, 40.0), 4.0, 0x102040);
    c.text(
        Rect::new(2.0, 60.0, 155.0, 30.0),
        "本周任务 🍎",
        16.0,
        500,
        0xffffff,
        Align::Center,
    );
    let (w, h, pixels) = c.snapshot().expect("capture active own surface");
    c.end().expect("present");
    assert_eq!((w, h), (160, 100));
    assert_eq!(pixel(&pixels, 160, 0, 0), [0x99, 0x66, 0x33, 255]);
    assert_eq!(pixel(&pixels, 160, 10, 10), [0x40, 0x20, 0x10, 255]);
    assert!(pixels
        .as_chunks::<4>()
        .0
        .iter()
        .skip(160 * 60)
        .any(|p| p[2] > 220));
}
#[test]
fn window_snapshot() {
    window_frame(false)
}
#[test]
fn software_snapshot() {
    window_frame(true)
}

fn verify_backdrop(software: bool, scale: f32) {
    let w = (320.0 * scale) as u32;
    let h = (200.0 * scale) as u32;
    let win = Window::new(w as i32, h as i32);
    let mut c = win.canvas(software);
    c.resize(w, h, scale).unwrap();
    let b = Rect::new(0., 0., 320., 200.);
    let hole = Rect::new(130., 50., 60., 100.);
    let capture = |c: &mut Canvas, color: u32, radius: f32| {
        c.begin(0xffffff);
        for x in [36., 156., 276.] {
            c.fill(Rect::new(x, 0., 8., 200.), 0., color);
        }
        c.spotlight_target(b, hole, radius, false, 1.);
        let (_, _, bytes) = c.snapshot().unwrap();
        c.end().unwrap();
        bytes
    };
    let sample = |data: &[u8], x: f32, y: f32| {
        pixel(data, w as usize, (x * scale) as usize, (y * scale) as usize)
    };
    let first = capture(&mut c, 0, 500.);
    let second = capture(&mut c, 0, 450.);
    let changed = capture(&mut c, 0xff0000, 500.);
    assert_eq!(sample(&first, 160., 100.), [0, 0, 0, 255]);
    assert_eq!(sample(&first, 168., 100.), [255; 4]);
    for (x, y) in [(40., 100.), (160., 32.), (280., 100.), (160., 170.)] {
        let p = sample(&first, x, y);
        assert!(p[0] > 30 && p[0] < 210, "{x} {y} {p:?}");
        assert_eq!(p, sample(&second, x, y));
        assert_eq!(sample(&changed, x, y)[2], 255);
    }
    assert!(sample(&first, 48., 100.)[0] < 250);
    assert_eq!(sample(&first, 90., 90.), [255; 4]);
}
#[test]
fn blur_uses_only_the_current_client_and_preserves_the_active_region() {
    verify_backdrop(false, 1.);
}
#[test]
fn software_blur_obeys_physical_scaling() {
    verify_backdrop(true, 1.5);
}

#[test]
fn byte_and_utf16_positions_round_down_safely() {
    let s = "甲😀e\u{301}\r\n👩🏽‍💻完";
    for (start, ch) in s.char_indices() {
        let offset = s[..start].encode_utf16().count() as u32;
        for byte in start..start + ch.len_utf8() {
            assert_eq!(byte_to_utf16(s, byte), offset);
        }
        for unit in offset..offset + ch.len_utf16() as u32 {
            assert_eq!(utf16_to_byte(s, unit), start);
        }
    }
    assert_eq!(utf16_to_byte(s, u32::MAX), s.len());
    assert_eq!(
        byte_to_utf16(s, usize::MAX),
        s.encode_utf16().count() as u32
    );
    assert_eq!(utf16_to_byte("", 42), 0);
}

#[test]
fn directwrite_selection_obeys_emoji_newlines_alignment_and_clipping() {
    let dib = Dib::new(480, 480);
    let c = dib.canvas(1.5);
    let b = Rect::new(10., 6., 230., 280.);
    let s = "甲😀b乙\r\n三次测验";
    let size = 18.;
    let leading = 26.;
    let weight = 400;
    let metrics = c.wrapped(s, b.w, size, weight, leading);
    assert_eq!(metrics.h, leading * 2.);
    let longest = c
        .measure("三次测验", size, weight)
        .max(c.measure("甲😀b乙", size, weight));
    assert!(
        (metrics.w - longest).abs() < 0.1,
        "{metrics:?} longest={longest}"
    );
    assert_eq!(
        c.wrapped("中文\n\n", b.w, size, weight, leading).h,
        3. * leading
    );
    assert!(
        c.wrapped("国科大在线作业", size * 3. + 0.1, size, weight, leading)
            .h
            >= 3. * leading
    );
    assert!(c.measure("作业  ", size, weight) > c.measure("作业", size, weight));
    assert_eq!(
        c.measure("作业\r\n甲", size, weight),
        c.measure("作业 甲", size, weight)
    );
    for align in [Align::Left, Align::Center, Align::Right] {
        let caret = |offset| c.caret(b, s, size, weight, leading, align, offset);
        let hit = |x, y| c.hit_test(b, s, size, weight, leading, align, x, y);
        for offset in [0, 3, 7, 8, 13, s.len()] {
            let pos = caret(offset);
            assert!(pos.valid(), "caret at {offset} {pos:?}");
            assert_eq!(hit(pos.x + 0.15, pos.cy()), offset, "{align:?} {pos:?}");
        }
        assert_eq!(caret(4), caret(3));
        let emoji = c.selection(b, s, size, weight, leading, align, 3..7);
        assert_eq!(emoji.len(), 1);
        assert!((emoji[0].x - caret(3).x).abs() < 1.);
        assert!((emoji[0].right() - caret(7).x).abs() < 1.);
        assert_eq!(hit(emoji[0].x + 1., emoji[0].cy()), 3);
        assert_eq!(hit(emoji[0].right() - 1., emoji[0].cy()), 7);
        assert!((caret(13).y - caret(0).y - leading).abs() < 1.);
        let all = c.selection(b, s, size, weight, leading, align, 0..s.len());
        assert!(all.len() >= 2);
        assert!(all.iter().all(|r| r.y >= b.y && r.bottom() <= b.bottom()));
    }
    let multi = "甲\n".repeat(16);
    let clipped = c.selection(
        b,
        &multi,
        size,
        weight,
        leading,
        Align::Left,
        0..multi.len(),
    );
    assert!(clipped.len() >= 10);
    assert!(clipped.iter().all(|r| r.bottom() <= b.bottom()));
    assert!(c
        .selection(b, s, size, weight, leading, Align::Right, 3..3)
        .is_empty());
    let line = Rect::new(20., 10., 240., 48.);
    let center = c.caret(line, "ABC", size, weight, 0., Align::Center, 0);
    assert!((center.cy() - line.cy()).abs() < 1.);
    assert!((center.x - (line.cx() - c.measure("ABC", size, weight) * 0.5)).abs() < 1.);
}

#[test]
fn rect_geometry_is_half_open_and_adjacent_edges_snap_together() {
    let left = Rect::new(0., 0., 33.25, 20.);
    let right = Rect::new(left.right(), 0., 54., 20.);
    assert!(left.contains(0., 0.));
    assert!(!left.contains(33.25, 4.));
    assert!(right.contains(33.25, 4.));
    assert!(!left.contains(0., 20.));
    assert_eq!(left.intersect(right).w, 0.);
    assert_eq!(left.intersect(right).h, 0.);
    assert_eq!(left.inset(20., 11.).w, 0.);
    assert_eq!(left.shift(3., -2.).cy(), 8.);
    assert_eq!(left.inset(-3., -2.).cx(), left.cx());
    for scale in [1., 1.25, 1.5, 1.75, 2., 3.] {
        assert!((left.snapped(scale).right() - right.snapped(scale).x).abs() < 0.001);
        assert!((left.snapped(scale).right() * scale).fract().abs() < 0.001);
    }
}

#[test]
fn cache_refresh_evicts_the_least_recent_entry_within_both_limits() {
    let mut cache = Cache::new(3, 8);
    cache.insert(1, 11, 3);
    cache.insert(2, 22, 3);
    cache.insert(3, 33, 2);
    assert_eq!(cache.get(&1), Some(11));
    cache.insert(4, 44, 2);
    assert_eq!(cache.get(&2), None);
    cache.insert(4, 45, 1);
    assert_eq!(cache.get(&1), Some(11));
    cache.insert(5, 55, 1);
    assert_eq!(cache.get(&3), None);
    cache.insert(6, 66, 8);
    assert_eq!(cache.get(&1), None);
    assert_eq!(cache.get(&4), None);
    assert_eq!(cache.get(&5), None);
    assert_eq!(cache.get(&6), Some(66));
    cache.insert(7, 77, 9);
    assert_eq!(cache.get(&7), None);
    assert_eq!(cache.get(&6), Some(66));
}

#[test]
fn nested_clips_alpha_gradient_and_stroke_remain_inside_their_edges() {
    let dib = Dib::new(160, 90);
    let mut c = dib.canvas(1.);
    c.begin(0xffffff);
    c.line(0., 0., 0., 88., 0, 1.);
    c.stroke(Rect::new(5., 6., 32., 20.), 0., 0x003366, 1.);
    c.clip(Rect::new(40., 5., 40., 40.));
    c.clip(Rect::new(60., 15., 70., 40.));
    c.fill(Rect::new(0., 0., 160., 90.), 0., 0xff0000);
    c.unclip();
    c.fade(Rect::new(0., 0., 160., 90.), 0., 0, 0.5);
    c.unclip();
    c.unclip();
    c.gradient(Rect::new(90., 5., 40., 40.), 0, 0., 1., false);
    c.gradient(Rect::new(90., 47., 40., 40.), 0, 0., 1., true);
    c.end().unwrap();
    let bytes = dib.read();
    let p = |x, y| pixel(&bytes, 160, x, y);
    assert_eq!(p(0, 60), [0, 0, 0, 255]);
    assert_eq!(p(1, 60), [255; 4]);
    assert_eq!(p(4, 16), [255; 4]);
    assert_eq!(p(5, 16), [102, 51, 0, 255]);
    assert_eq!(p(6, 16), [255; 4]);
    assert_eq!(p(36, 16), [102, 51, 0, 255]);
    assert_eq!(p(37, 16), [255; 4]);
    assert_eq!(p(59, 20), [127, 127, 127, 255]);
    assert_eq!(p(60, 20), [0, 0, 127, 255]);
    assert_eq!(p(80, 20), [255; 4]);
    assert!(p(91, 20)[0] > 220 && p(128, 20)[0] < 25);
    assert!(p(108, 48)[0] > 220 && p(108, 85)[0] < 25);
    assert_eq!(p(92, 70), p(122, 70));
}

#[test]
fn native_paths_arcs_and_cubic_segments_are_painted_and_cached() {
    let dib = Dib::new(260, 100);
    let mut c = dib.canvas(1.);
    let mut previous = Vec::new();
    for _ in 0..2 {
        c.begin(0xffffff);
        c.polygon(&[(10., 20.), (45., 20.), (30., 55.)], 0xff5500);
        c.path(&[(60., 48.), (78., 60.), (99., 20.)], 0x0033ff, 4.);
        c.bezier(
            [(110., 50.), (120., 10.), (140., 90.), (150., 50.)],
            0x00aa00,
            4.,
        );
        c.arc(190., 50., 18., 0., 90., 0, 4.);
        c.arc(230., 50., 18., 0., -90., 0, 4.);
        c.path(&[], 0, 1.);
        c.polygon(&[(0., 0.), (3., 3.)], 0);
        c.end().unwrap();
        let bytes = dib.read();
        let p = |x, y| pixel(&bytes, 260, x, y);
        assert_eq!(p(30, 31), [0, 85, 255, 255]);
        assert_eq!(p(78, 60), [255, 51, 0, 255]);
        assert_eq!(p(130, 50), [0, 170, 0, 255]);
        assert_eq!(p(202, 62), [0, 0, 0, 255]);
        assert_eq!(p(202, 37), [255; 4]);
        assert_eq!(p(242, 37), [0, 0, 0, 255]);
        assert_eq!(p(242, 62), [255; 4]);
        if !previous.is_empty() {
            assert_eq!(bytes, previous);
        }
        previous = bytes;
    }
}

#[test]
fn soft_shadow_is_symmetric_on_both_axes_without_stretch_seams() {
    let win = Window::new(520, 340);
    let mut c = win.canvas(false);
    c.resize(520, 340, 2.).unwrap();
    c.begin(0xffffff);
    c.shadow(Rect::new(30., 24., 200., 110.), 12., 14., 5., 0.18);
    let (_, _, data) = c.snapshot().unwrap();
    c.end().unwrap();
    let p = |x, y| pixel(&data, 520, x, y)[0];
    assert!(p(200, 26) > p(200, 48));
    assert!(p(200, 48) > p(200, 58));
    assert!(p(200, 58) > p(200, 80));
    assert!(p(200, 80) > 205 && p(200, 80) < 217);
    for x in 115..405 {
        assert!(p(x, 51).abs_diff(p(200, 51)) <= 1);
        assert!(p(x, 51).abs_diff(p(x, 284)) <= 2);
    }
    for y in 110..225 {
        assert!(p(53, y).abs_diff(p(466, y)) <= 2);
    }
}

#[test]
fn image_stride_immutability_and_premultiplication_are_respected() {
    let dib = Dib::new(120, 50);
    let mut c = dib.canvas(1.);
    let image = [0, 0, 128, 128];
    c.begin(0xffffff);
    c.image(1, Rect::new(0., 0., 30., 40.), 1, 1, &image);
    c.image(1, Rect::new(30., 0., 30., 40.), 1, 1, &[255, 0, 0, 255]);
    c.image(2, Rect::new(60., 0., 30., 40.), 1, 1, &[255, 0, 0, 255]);
    c.image(3, Rect::new(90., 0., 30., 40.), 1, 2, &image);
    c.image(4, Rect::new(90., 0., 30., 40.), u32::MAX, u32::MAX, &image);
    c.end().unwrap();
    let bytes = dib.read();
    let p = |x| pixel(&bytes, 120, x, 20);
    assert_eq!(p(15), [127, 127, 255, 255]);
    assert_eq!(p(45), p(15));
    assert_eq!(p(75), [255, 0, 0, 255]);
    assert_eq!(p(105), [255; 4]);
}

#[test]
fn balanced_frames_and_dpi_changes_do_not_inherit_stale_clips_or_pixels() {
    assert!(Canvas::new(0, 1.).is_err());
    assert!(Canvas::from_dc(0, 0, 0, 1.).is_err());
    let window = Window::new(180, 96);
    let mut c = window.canvas(true);
    assert!(c.end().is_err());
    assert!(c.snapshot().is_err());
    let advance = c.measure("继续", 14., 400);
    c.begin(0);
    c.clip(Rect::new(0., 0., 5., 8.));
    c.fill(Rect::new(0., 0., 80., 80.), 0., 0xffffff);
    assert!(c.resize(100, 80, 1.5).is_err());
    c.end().unwrap();
    for (w, h, scale) in [(180, 96, 1.5), (240, 144, 2.), (200, 120, 1.25)] {
        c.resize(w, h, scale).unwrap();
        assert_eq!(c.measure("继续", 14., 400), advance);
        c.begin(0xffffff);
        c.clip(Rect::default());
        c.begin(0x123456);
        c.fill(Rect::new(10., 10., 50., 40.), 0., 0xffffff);
        let (cw, ch, data) = c.snapshot().unwrap();
        c.end().unwrap();
        assert_eq!((cw, ch), (w, h));
        assert_eq!(
            pixel(&data, w as usize, (10. * scale).round() as usize - 1, 35),
            [0x56, 0x34, 0x12, 255]
        );
        assert_eq!(
            pixel(&data, w as usize, (10. * scale).round() as usize, 35),
            [255; 4]
        );
    }
}

#[test]
fn opening_veil_matches_the_paper_and_dimmed_perimeter_in_both_themes() {
    let win = Window::new(760, 360);
    let mut c = win.canvas(false);
    let b = Rect::new(0., 0., 760., 360.);
    for (dark, paper, center, edge) in
        [(false, 0xf7f7f7, 247u8, 138u8), (true, 0x111111, 17u8, 6u8)]
    {
        c.begin(paper);
        c.fill(
            Rect::new(350., 140., 60., 80.),
            0.,
            if dark { 0xffffff } else { 0 },
        );
        c.spotlight(b, b.cx(), b.cy(), 300., dark, 1.);
        let (_, _, data) = c.snapshot().unwrap();
        c.end().unwrap();
        let intensity = |x| pixel(&data, 760, x, 180)[0];
        assert!(intensity(380).abs_diff(center) <= 1);
        assert!(intensity(20).abs_diff(edge) <= 2);
        assert!(intensity(170) > intensity(20) && intensity(170) < intensity(380));
        for x in [20, 100, 150, 200, 300] {
            assert!(intensity(x).abs_diff(intensity(759 - x)) <= 1);
        }
    }
}

#[test]
fn transparent_dib_retains_fine_grayscale_antialiasing_at_high_dpi() {
    let dib = Dib::new(480, 180);
    let mut c = dib.canvas(2.);
    c.begin_transparent();
    c.text(
        Rect::new(9., 8., 210., 40.),
        "最近 DDL 2026",
        16.,
        700,
        0xffffff,
        Align::Left,
    );
    c.end().unwrap();
    let data = dib.read();
    let mut levels = [false; 256];
    for pixel in data.as_chunks::<4>().0 {
        assert!(pixel[0] == pixel[1] && pixel[1] == pixel[2]);
        levels[pixel[3] as usize] = true;
    }
    assert!(levels.into_iter().filter(|p| *p).count() > 24);
}

#[test]
fn cached_color_runs_track_scale_color_and_composite_without_a_background_box() {
    let win = Window::new(320, 96);
    let mut c = win.canvas(true);
    for scale in [1., 1.5] {
        let w = (320. * scale) as u32;
        c.resize(w, (96. * scale) as u32, scale).unwrap();
        for color in [0xff0000, 0x00ff00, 0xff0000] {
            c.begin(0x102030);
            c.text(
                Rect::new(6., 8., 220., 52.),
                "ABCDE 最近作业 📅",
                19.,
                700,
                color,
                Align::Left,
            );
            let (_, _, bytes) = c.snapshot().unwrap();
            c.end().unwrap();
            assert_eq!(
                pixel(
                    &bytes,
                    w as usize,
                    (219. * scale) as usize,
                    (11. * scale) as usize
                ),
                [0x30, 0x20, 0x10, 255]
            );
            let pixels = bytes.as_chunks::<4>().0;
            let body = pixels
                .iter()
                .enumerate()
                .filter(|(i, _)| i % (w as usize) < (65. * scale) as usize);
            let mut maximum = [0u8; 3];
            for (_, p) in body {
                for i in 0..3 {
                    maximum[i] = maximum[i].max(p[i]);
                }
            }
            if color == 0xff0000 {
                assert!(maximum[2] > 220 && maximum[1] < 100)
            } else {
                assert!(maximum[1] > 220 && maximum[2] < 100)
            }
        }
    }
}

#[test]
fn styled_markdown_links_and_code_share_the_same_measured_and_drawn_layout() {
    let dib = Dib::new(420, 240);
    let mut c = dib.canvas(1.5);
    let b = Rect::new(8., 8., 260., 130.);
    let s = "教程 👩🏽‍💻 课程链接\nfn abc(x:i32) -> i32\n失效项";
    let start = s.find("课程").unwrap();
    let end = start + "课程链接".len();
    let code = s.find("fn").unwrap();
    let last = s.find("失效").unwrap();
    let spans = [
        Span {
            start,
            end,
            weight: 700,
            underline: true,
            color: 0xff0000,
            ..Span::default()
        },
        Span {
            start: code,
            end: last - 1,
            mono: true,
            color: 0x00a000,
            ..Span::default()
        },
        Span {
            start: last,
            end: s.len(),
            italic: true,
            strike: true,
            color: 0x0000ff,
            ..Span::default()
        },
        Span {
            start: s.len(),
            end: usize::MAX,
            color: 0x123456,
            ..Span::default()
        },
        Span {
            start: 15,
            end: 0,
            color: 0x123456,
            ..Span::default()
        },
    ];
    let measure = |c: &Canvas| c.rich_wrapped(s, &spans, b.w, 16., 400, 26., Align::Left);
    let link = |c: &Canvas| c.rich_range(b, s, &spans, 16., 400, 26., Align::Left, start, end);
    let measured = measure(&c);
    assert_eq!(measured.h, 78.);
    let rects = link(&c);
    assert_eq!(rects.len(), 1);
    let rect = rects[0];
    assert!((rect.w - c.measure("课程链接", 16., 700)).abs() < 0.1);
    let hit = |x| c.rich_hit_test(b, s, &spans, 16., 400, 26., Align::Left, x, rect.cy());
    assert_eq!(hit(rect.x + 1.), start);
    assert_eq!(hit(rect.right() - 1.), end);
    let caret = c.rich_caret(b, s, &spans, 16., 400, 26., Align::Left, start);
    assert!((caret.x - rect.x).abs() < 1.);
    for _ in 0..2 {
        c.begin(0xffffff);
        c.rich_paragraph(b, s, &spans, 16., 400, 26., 0x242424, Align::Left);
        c.end().unwrap();
        assert_eq!(measured, measure(&c));
        assert_eq!(rects, link(&c));
        let data = dib.read();
        let count = |area: Rect, channel: usize| {
            let mut pixels = 0;
            for y in (area.y * 1.5) as usize..(area.bottom() * 1.5) as usize {
                for x in (area.x * 1.5) as usize..(area.right() * 1.5) as usize {
                    let p = pixel(&data, 420, x, y);
                    if p[channel] > p[(channel + 1) % 3].saturating_add(70) {
                        pixels += 1
                    }
                }
            }
            pixels
        };
        assert!(count(rect, 2) > 30, "link color");
        assert!(count(Rect::new(8., 34., 230., 26.), 1) > 30, "code color");
        assert!(count(Rect::new(8., 60., 70., 26.), 0) > 30, "strike color");
    }
}

#[test]
fn styled_measurement_reacts_to_monospace_and_wraps_long_tokens() {
    let dib = Dib::new(500, 220);
    let c = dib.canvas(1.);
    let mono = [Span {
        start: 0,
        end: usize::MAX,
        mono: true,
        ..Span::default()
    }];
    let measure =
        |s: &str, spans: &[Span]| c.rich_wrapped(s, spans, 400., 16., 400, 24., Align::Left).w;
    assert!((measure("iiiiii", &mono) - measure("WWWWWW", &mono)).abs() < 0.1);
    assert!(measure("iiiiii", &[]) < measure("iiiiii", &mono));
    let url = "https://example.invalid/aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa";
    let result = c.rich_wrapped(url, &mono, 72., 16., 400, 24., Align::Left);
    assert!(result.h >= 5. * 24. && result.w <= 72.1, "{result:?}");
    let b = Rect::new(2., 3., 72., result.h);
    let ranges = c.rich_range(b, url, &mono, 16., 400, 24., Align::Left, 0, url.len());
    assert!(ranges.len() >= 5);
    assert!(ranges.iter().all(|r| r.x >= b.x && r.right() <= b.right()));
}
