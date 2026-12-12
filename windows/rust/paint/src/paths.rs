use super::*;

pub(super) type Paths = Cache<Shape, ID2D1PathGeometry>;

/// Coordinates are stored as their IEEE bits so a lookup compares actual geometry.
#[derive(Clone, PartialEq, Eq, Hash)]
pub(super) enum Shape {
    Lines {
        points: Box<[[u32; 2]]>,
        filled: bool,
    },
    Cubic([[u32; 2]; 4]),
    Arc([u32; 5]),
}

fn vertex([x, y]: [u32; 2]) -> Vector2 {
    point(f32::from_bits(x), f32::from_bits(y))
}
fn bits((x, y): (f32, f32)) -> [u32; 2] {
    [x.to_bits(), y.to_bits()]
}

impl Shape {
    fn filled(&self) -> bool {
        matches!(self, Self::Lines { filled: true, .. })
    }
    fn cost(&self) -> usize {
        match self {
            Self::Lines { points, .. } => points.len(),
            Self::Cubic(_) => 4,
            Self::Arc(_) => 3,
        }
    }

    fn create(&self, factory: &ID2D1Factory) -> WinResult<ID2D1PathGeometry> {
        unsafe {
            let geometry = factory.CreatePathGeometry()?;
            let sink = geometry.Open()?;
            match self {
                Self::Lines { points, filled } => {
                    sink.BeginFigure(
                        vertex(points[0]),
                        if *filled {
                            D2D1_FIGURE_BEGIN_FILLED
                        } else {
                            D2D1_FIGURE_BEGIN_HOLLOW
                        },
                    );
                    for &p in &points[1..] {
                        sink.AddLine(vertex(p));
                    }
                }
                Self::Cubic([p0, p1, p2, p3]) => {
                    sink.BeginFigure(vertex(*p0), D2D1_FIGURE_BEGIN_HOLLOW);
                    sink.AddBezier(&D2D1_BEZIER_SEGMENT {
                        point1: vertex(*p1),
                        point2: vertex(*p2),
                        point3: vertex(*p3),
                    });
                }
                Self::Arc(values) => {
                    let [x, y, r, start, sweep] = values.map(f32::from_bits);
                    let polar = |degrees: f32| {
                        let (sin, cos) = degrees.to_radians().sin_cos();
                        point(x + r * cos, y + r * sin)
                    };
                    sink.BeginFigure(polar(start), D2D1_FIGURE_BEGIN_HOLLOW);
                    sink.AddArc(&D2D1_ARC_SEGMENT {
                        point: polar(start + sweep),
                        size: D2D_SIZE_F {
                            width: r,
                            height: r,
                        },
                        rotationAngle: 0.,
                        sweepDirection: if sweep > 0. {
                            D2D1_SWEEP_DIRECTION_CLOCKWISE
                        } else {
                            D2D1_SWEEP_DIRECTION_COUNTER_CLOCKWISE
                        },
                        arcSize: if sweep.abs() > 180. {
                            D2D1_ARC_SIZE_LARGE
                        } else {
                            D2D1_ARC_SIZE_SMALL
                        },
                    });
                }
            }
            sink.EndFigure(if self.filled() {
                D2D1_FIGURE_END_CLOSED
            } else {
                D2D1_FIGURE_END_OPEN
            });
            sink.Close()?;
            Ok(geometry)
        }
    }
}

impl Canvas {
    /// An open polyline with rounded joins and ends.
    pub fn path(&self, points: &[(f32, f32)], color: u32, px: f32) {
        self.lines(points, color, px, false);
    }
    /// A closed, filled contour.
    pub fn polygon(&self, points: &[(f32, f32)], color: u32) {
        self.lines(points, color, 0., true);
    }
    fn lines(&self, points: &[(f32, f32)], color: u32, px: f32, filled: bool) {
        if !self.drawing
            || points.len() < (if filled { 3 } else { 2 })
            || !points.iter().all(|(x, y)| x.is_finite() && y.is_finite())
        {
            return;
        }
        self.shape(
            Shape::Lines {
                points: points.iter().copied().map(bits).collect(),
                filled,
            },
            color,
            px,
        );
    }
    /// Cubic Bézier, ordered start, first and second controls, end.
    pub fn bezier(&self, points: [(f32, f32); 4], color: u32, px: f32) {
        if points.iter().all(|(x, y)| x.is_finite() && y.is_finite()) {
            self.shape(Shape::Cubic(points.map(bits)), color, px);
        }
    }
    /// Degrees measured from the positive X axis. Positive sweeps run clockwise.
    pub fn arc(
        &self,
        x: f32,
        y: f32,
        radius: f32,
        start_deg: f32,
        sweep_deg: f32,
        color: u32,
        px: f32,
    ) {
        if ![x, y, radius, start_deg, sweep_deg]
            .iter()
            .all(|v| v.is_finite())
            || radius <= 0.0
            || sweep_deg == 0.0
        {
            return;
        }
        if sweep_deg.abs() >= 360.0 {
            return self.ring(x, y, radius, color, px);
        }
        self.shape(
            Shape::Arc([x, y, radius, start_deg.rem_euclid(360.0), sweep_deg].map(f32::to_bits)),
            color,
            px,
        );
    }
    fn shape(&self, shape: Shape, color: u32, px: f32) {
        let filled = shape.filled();
        if !self.drawing || (!filled && (!px.is_finite() || px <= 0.0)) {
            return;
        }
        let Some(brush) = self.brush(color, 1.0) else {
            return;
        };
        self.effects.record((10u8, &shape, color, px.to_bits()));
        let mut paths = self.paths.borrow_mut();
        let path = if let Some(path) = paths.get(&shape) {
            path
        } else {
            let Ok(path) = shape.create(&self.factory) else {
                return;
            };
            let cost = shape.cost();
            paths.insert(shape, path.clone(), cost);
            path
        };
        unsafe {
            if filled {
                self.rt.FillGeometry(&path, &brush, None)
            } else {
                self.rt.DrawGeometry(&path, &brush, px, &self.rounded)
            }
        }
    }
}
