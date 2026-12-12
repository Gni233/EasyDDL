//! Vector glyphs in a 24-unit grid. No icon font or bitmap fallback.
use super::{rect, Canvas, Rect};
use std::f32::consts::PI;
#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub enum Icon {
    Agenda,
    Import,
    Sources,
    Settings,
    Search,
    CheckAll,
    Close,
    Plus,
    ArrowRight,
    ArrowLeft,
    Chevron,
    Down,
    Ellipsis,
    Check,
    Open,
    Download,
    Paperclip,
    Send,
    Copy,
    Alert,
    Trash,
    File,
    Folder,
    Edit,
    Bell,
    Time,
    Card,
    Maximize,
    Spark,
    Filter,
    Info,
    Cloud,
    Book,
    Chat,
    Pen,
    Rotate,
    Eye,
    Stop,
    Collapse,
    Expand,
    Chart,
    Link,
    Laptop,
    Moon,
    Sun,
    Calendar,
    Help,
}
impl Icon {
    pub fn draw(self, c: &Canvas, b: Rect, color: u32) {
        let k = (b.w.min(b.h) / 24.).max(0.01);
        let x = |dx: f32| b.cx() + (dx - 12.) * k;
        let y = |dy: f32| b.cy() + (dy - 12.) * k;
        let w = (1.85 * k).max(1.18);
        let path = |points: &[(f32, f32)]| {
            for p in points.windows(2) {
                c.line(x(p[0].0), y(p[0].1), x(p[1].0), y(p[1].1), color, w);
            }
        };
        let dot = |dx: f32, dy: f32, r: f32| c.dot(x(dx), y(dy), k * r, color);
        let ring = |dx: f32, dy: f32, r: f32| c.ring(x(dx), y(dy), k * r, color, w);
        let outline = |dx: f32, dy: f32, width: f32, height: f32, rad: f32| {
            c.stroke(
                rect(
                    x(dx) - w * 0.5,
                    y(dy) - w * 0.5,
                    width * k + w,
                    height * k + w,
                ),
                rad * k + w * 0.5,
                color,
                w,
            );
        };
        let arc = |cx: f32, cy: f32, r: f32, start: f32, end: f32| {
            let steps = (((end - start).abs() / 13.).ceil() as usize).max(1);
            let mut prev = None;
            for i in 0..=steps {
                let a = (start + (end - start) * i as f32 / steps as f32).to_radians();
                let here = (cx + r * a.cos(), cy + r * a.sin());
                if let Some(prev) = prev {
                    path(&[prev, here])
                }
                prev = Some(here);
            }
        };
        let sparkle = |cx: f32, cy: f32, s: f32| {
            let p = |dx: f32, dy: f32| (cx + s * dx, cy + s * dy);
            path(&[
                p(0., -1.),
                p(0.30, -0.30),
                p(1., 0.),
                p(0.30, 0.30),
                p(0., 1.),
                p(-0.30, 0.30),
                p(-1., 0.),
                p(-0.30, -0.30),
                p(0., -1.),
            ]);
        };
        match self {
            Self::Agenda => {
                outline(4.5, 2.5, 15., 19., 2.75);
                path(&[(8.5, 8.), (15.5, 8.)]);
                path(&[(8.5, 12.), (15.5, 12.)]);
                path(&[(8.5, 16.), (12.5, 16.)]);
            }
            Self::Import | Self::Spark => {
                sparkle(10., 10., 8.2);
                path(&[(19., 14.5), (19., 21.5)]);
                path(&[(15.5, 18.), (22.5, 18.)]);
            }
            Self::Sources => {
                ring(12., 5., 2.5);
                ring(5., 18.5, 2.7);
                ring(19., 18.5, 2.7);
                path(&[(12., 7.5), (12., 11.25)]);
                path(&[
                    (5., 15.75),
                    (5., 12.8),
                    (5.5, 11.7),
                    (6.5, 11.25),
                    (17.5, 11.25),
                    (18.5, 11.7),
                    (19., 12.8),
                    (19., 15.75),
                ]);
            }
            Self::Settings => {
                ring(12., 12., 3.3);
                let mut pts = Vec::new();
                for i in 0..8 {
                    let a = i as f32 * PI / 4.;
                    for (delta, r) in [
                        (-0.33, 8.1),
                        (-0.22, 8.25),
                        (-0.135, 10.),
                        (0.135, 10.),
                        (0.22, 8.25),
                        (0.33, 8.1),
                    ] {
                        pts.push((12. + (a + delta).cos() * r, 12. + (a + delta).sin() * r));
                    }
                }
                pts.push(pts[0]);
                path(&pts);
            }
            Self::Search => {
                ring(10.2, 10.2, 6.9);
                path(&[(15.2, 15.2), (21., 21.)]);
            }
            Self::CheckAll | Self::Rotate => {
                arc(12., 12., 8.5, 48., 332.);
                path(&[(14.5, 8.), (20., 8.), (20., 2.5)]);
            }
            Self::Close => {
                path(&[(6., 6.), (18., 18.)]);
                path(&[(18., 6.), (6., 18.)]);
            }
            Self::Plus => {
                path(&[(5., 12.), (19., 12.)]);
                path(&[(12., 5.), (12., 19.)]);
            }
            Self::ArrowRight => {
                path(&[(4., 12.), (20., 12.)]);
                path(&[(13.5, 5.5), (20., 12.), (13.5, 18.5)]);
            }
            Self::ArrowLeft => {
                path(&[(20., 12.), (4., 12.)]);
                path(&[(10.5, 5.5), (4., 12.), (10.5, 18.5)]);
            }
            Self::Chevron => path(&[(9., 6.), (15., 12.), (9., 18.)]),
            Self::Down => path(&[(6., 9.), (12., 15.), (18., 9.)]),
            Self::Ellipsis => {
                for dx in [5.5, 12., 18.5] {
                    dot(dx, 12., 1.45)
                }
            }
            Self::Check => path(&[(4., 12.), (9.5, 17.), (20., 6.)]),
            Self::Open => {
                path(&[(9., 5.), (4., 5.), (4., 20.), (19., 20.), (19., 15.)]);
                path(&[(11., 13.), (20., 4.)]);
                path(&[(13., 4.), (20., 4.), (20., 11.)]);
            }
            Self::Download => {
                path(&[(12., 3.), (12., 16.)]);
                path(&[(6.5, 10.5), (12., 16.), (17.5, 10.5)]);
                path(&[(4., 17.), (4., 20.5), (20., 20.5), (20., 17.)]);
            }
            Self::Paperclip => {
                path(&[(20.5, 11.), (11.5, 20.)]);
                arc(7.7, 16.2, 5.37, 45., 225.);
                path(&[(3.9, 12.4), (13.1, 3.2)]);
                arc(15.75, 5.85, 3.75, 225., 405.);
                path(&[(18.4, 8.5), (9.4, 17.5)]);
                arc(8.12, 16.22, 1.81, 45., 225.);
                path(&[(6.84, 14.94), (15.6, 6.18)]);
            }
            Self::Send => {
                path(&[(12., 20.), (12., 4.)]);
                path(&[(5., 11.), (12., 4.), (19., 11.)]);
            }
            Self::Copy => {
                outline(8., 8., 12.5, 13., 2.5);
                path(&[
                    (4., 15.),
                    (3., 14.),
                    (3., 5.),
                    (5., 3.),
                    (14., 3.),
                    (15., 4.),
                ]);
            }
            Self::Alert => {
                ring(12., 12., 9.);
                path(&[(12., 7.), (12., 12.7)]);
                dot(12., 16.5, 1.);
            }
            Self::Trash => {
                path(&[(3., 6.), (21., 6.)]);
                path(&[(6., 6.), (7., 21.), (17., 21.), (18., 6.)]);
                path(&[(9., 5.), (9., 3.), (15., 3.), (15., 5.)]);
                path(&[(10., 10.), (10., 17.)]);
                path(&[(14., 10.), (14., 17.)]);
            }
            Self::File => {
                path(&[
                    (5., 3.),
                    (14., 3.),
                    (19., 8.),
                    (19., 21.),
                    (5., 21.),
                    (5., 3.),
                ]);
                path(&[(14., 3.), (14., 8.), (19., 8.)]);
                path(&[(8.5, 12.), (15.5, 12.)]);
                path(&[(8.5, 16.), (13., 16.)]);
            }
            Self::Folder => path(&[
                (2., 5.),
                (9., 5.),
                (11., 7.),
                (22., 7.),
                (22., 19.),
                (2., 19.),
                (2., 5.),
            ]),
            Self::Edit | Self::Pen => {
                path(&[
                    (4., 20.),
                    (5., 15.),
                    (17., 3.),
                    (21., 7.),
                    (9., 19.),
                    (4., 20.),
                ]);
                path(&[(14., 6.), (18., 10.)]);
            }
            Self::Bell => {
                path(&[
                    (5., 10.),
                    (5., 13.),
                    (3., 17.),
                    (21., 17.),
                    (19., 13.),
                    (19., 10.),
                ]);
                arc(12., 10., 7., 180., 360.);
                arc(12., 18., 3., 35., 145.);
            }
            Self::Time => {
                ring(12., 12., 9.25);
                path(&[(12., 6.75), (12., 12.), (15., 14.)]);
            }
            Self::Card => {
                outline(2., 4., 20., 16., 3.);
                path(&[(3., 9.), (21., 9.)]);
                path(&[(9., 9.), (9., 19.)]);
            }
            Self::Maximize | Self::Expand | Self::Collapse => {
                let d = if self == Self::Collapse { 1.0 } else { -1. };
                for (x, y) in [(1., 1.), (-1., 1.), (1., -1.), (-1., -1.)] {
                    let a = if d < 0. { 9. } else { 4. };
                    path(&[
                        (12. + x * (a + 5. * d), 12. + y * a),
                        (12. + x * a, 12. + y * a),
                        (12. + x * a, 12. + y * (a + 5. * d)),
                    ]);
                }
            }
            Self::Filter => {
                path(&[(3., 6.), (21., 6.)]);
                path(&[(6., 12.), (18., 12.)]);
                path(&[(10., 18.), (14., 18.)]);
            }
            Self::Info => {
                ring(12., 12., 9.);
                dot(12., 7.75, 1.1);
                path(&[(12., 11.), (12., 16.)]);
            }
            Self::Cloud => {
                arc(8.5, 11., 6., 182., 337.);
                arc(16.5, 13.5, 5.5, -110., 90.);
                path(&[(16.5, 19.), (6., 19.)]);
                arc(6., 14.5, 4.5, 90., 247.);
            }
            Self::Book => {
                path(&[
                    (12., 6.),
                    (9., 4.),
                    (3., 4.),
                    (3., 19.),
                    (9., 19.),
                    (12., 21.),
                    (15., 19.),
                    (21., 19.),
                    (21., 4.),
                    (15., 4.),
                    (12., 6.),
                    (12., 21.),
                ]);
            }
            Self::Chat => {
                path(&[
                    (3., 5.),
                    (21., 5.),
                    (21., 18.),
                    (10., 18.),
                    (5., 21.),
                    (5., 18.),
                    (3., 18.),
                    (3., 5.),
                ]);
                for x in [8., 12., 16.] {
                    dot(x, 11.5, 0.95);
                }
            }
            Self::Chart => {
                for (x, y) in [(4., 15.), (9., 9.), (14., 13.), (19., 5.)] {
                    path(&[(x, y), (x, 20.)]);
                }
            }
            Self::Link => {
                arc(8., 16., 4.7, 45., 225.);
                arc(16., 8., 4.7, 225., 405.);
                path(&[(4.68, 12.68), (7., 10.36)]);
                path(&[(11.32, 19.32), (14., 16.64)]);
                path(&[(12.68, 4.68), (10., 7.36)]);
                path(&[(19.32, 11.32), (17., 13.64)]);
                path(&[(9., 15.), (15., 9.)]);
            }
            Self::Eye => {
                ring(12., 12., 3.);
                path(&[
                    (2., 12.),
                    (7., 6.),
                    (12., 5.),
                    (17., 6.),
                    (22., 12.),
                    (17., 18.),
                    (12., 19.),
                    (7., 18.),
                    (2., 12.),
                ]);
            }
            Self::Stop => outline(5., 5., 14., 14., 3.),
            Self::Laptop => {
                outline(4., 4., 16., 12., 2.);
                path(&[(2., 19.), (22., 19.)]);
            }
            Self::Moon => {
                arc(12., 12., 9., 25., 245.);
                arc(17., 7., 9.55, 194., 76.);
            }
            Self::Sun => {
                ring(12., 12., 4.5);
                for i in 0..8 {
                    let (s, t) = (i as f32 * PI / 4.).sin_cos();
                    path(&[
                        (12. + 7.75 * t, 12. + 7.75 * s),
                        (12. + 10. * t, 12. + 10. * s),
                    ]);
                }
            }
            Self::Calendar => {
                outline(3., 5., 18., 16., 2.5);
                path(&[(3., 10.), (21., 10.)]);
                for x in [8., 16.] {
                    path(&[(x, 3.), (x, 7.)]);
                }
            }
            Self::Help => {
                ring(12., 12., 9.5);
                arc(12., 9., 2.8, 200., 435.);
                path(&[(12.75, 11.7), (12., 13.)]);
                dot(12., 16.5, 1.05);
            }
        }
    }
}
