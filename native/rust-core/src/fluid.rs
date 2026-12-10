pub const SIZE: usize = 48;
const N: usize = SIZE * SIZE;
const SETTLE: f32 = 2.45;

struct Field {
    x: Vec<f32>,
    y: Vec<f32>,
    wake: Vec<f32>,
}
impl Field {
    fn new() -> Self {
        Self {
            x: vec![0.0; N],
            y: vec![0.0; N],
            wake: vec![0.0; N],
        }
    }
    fn clear(&mut self) {
        self.x.fill(0.0);
        self.y.fill(0.0);
        self.wake.fill(0.0);
    }
}
// Upper bounds are exclusive, just like the host's IntRect.
#[derive(Clone, Copy)]
struct Area {
    l: usize,
    t: usize,
    r: usize,
    b: usize,
}
const EMPTY: Area = Area {
    l: 0,
    t: 0,
    r: 0,
    b: 0,
};

pub struct Fluid {
    field: Field,
    staging: Field,
    pressure: Vec<f32>,
    div: Vec<f32>,
    pending: Vec<[f32; 4]>,
    area: Area,
    elapsed: f32,
    idle: f32,
    pub pixels: Vec<u8>,
    pub bounds: [f32; 4],
    pub revision: i64,
    pub visible: bool,
}
impl Fluid {
    pub fn new() -> Self {
        Self {
            field: Field::new(),
            staging: Field::new(),
            pressure: vec![0.0; N],
            div: vec![0.0; N],
            pending: Vec::with_capacity(12),
            area: EMPTY,
            elapsed: 0.0,
            idle: 0.0,
            pixels: [128, 128, 0, 255].repeat(N),
            bounds: [0.0; 4],
            revision: 0,
            visible: false,
        }
    }
    pub fn pending(&self) -> bool {
        !self.pending.is_empty()
    }
    fn clear(&mut self) {
        self.field.clear();
        self.staging.clear();
        self.visible = false;
        self.area = EMPTY;
    }
    pub fn advance(&mut self, seconds: f32, input: Vec<[f32; 4]>) {
        for row in input {
            if self.pending.len() == 12 {
                self.pending[11][2..].copy_from_slice(&row[2..]);
            } else {
                self.pending.push(row);
            }
        }
        if self.pending.is_empty() && !self.visible {
            return;
        }
        self.idle = if self.pending.is_empty() {
            self.idle + seconds
        } else {
            0.0
        };
        if self.idle >= SETTLE {
            self.clear();
            self.elapsed = 0.0;
            return;
        }
        self.elapsed += seconds;
        if self.elapsed < 1.0 / 90.0 {
            return;
        }
        let step = self.elapsed.min(0.04);
        self.elapsed = 0.0;
        let area = self.region();
        self.advect(step, area);
        for i in 0..self.pending.len() {
            self.inject(self.pending[i]);
        }
        self.pending.clear();
        self.project(area);
        self.diffuse(step, area);
        self.publish(area);
    }
    fn region(&self) -> Area {
        let n = SIZE as i32;
        let (mut l, mut t, mut r, mut b) = if self.visible {
            (
                self.area.l as i32,
                self.area.t as i32,
                self.area.r as i32,
                self.area.b as i32,
            )
        } else {
            (n, n, 0, 0)
        };
        let ix = |v: f32| ((v + 0.5) * SIZE as f32) as i32;
        for &[ax, ay, bx, by] in &self.pending {
            let (ax, ay, bx, by) = (ix(ax), ix(ay), ix(bx), ix(by));
            l = l.min(ax).min(bx);
            r = r.max(ax + 1).max(bx + 1);
            t = t.min(ay).min(by);
            b = b.max(ay + 1).max(by + 1);
        }
        let clip = |v: i32| v.clamp(1, n - 1) as usize;
        Area {
            l: clip(l - 5),
            t: clip(t - 5),
            r: clip(r + 5),
            b: clip(b + 5),
        }
    }
    fn inject(&mut self, [a, b, c, d]: [f32; 4]) {
        let n = SIZE as f32;
        let (sx, sy) = ((a + 0.5) * n - 0.5, (b + 0.5) * n - 0.5);
        let (dx, dy) = ((c - a) * n, (d - b) * n);
        let dist = (dx * dx + dy * dy).sqrt();
        let stamps = ((dist / 1.25).ceil() as i32).clamp(1, 24);
        let steps = stamps as f32;
        let (kick_x, kick_y) = (
            (dx * 17.0 / steps).clamp(-24.0, 24.0),
            (dy * 17.0 / steps).clamp(-24.0, 24.0),
        );
        let wake = (dist * 0.19 / steps).min(0.29);
        let radius = 3.1;
        for i in 0..stamps {
            let t = (i as f32 + 0.5) / steps;
            let (x, y) = (sx + dx * t, sy + dy * t);
            for yy in
                ((y - radius) as i32).max(1)..=((y + radius).ceil() as i32).min(SIZE as i32 - 2)
            {
                for xx in
                    ((x - radius) as i32).max(1)..=((x + radius).ceil() as i32).min(SIZE as i32 - 2)
                {
                    let (rx, ry) = ((xx as f32 - x) / radius, (yy as f32 - y) / radius);
                    let falloff = 1.0 - rx * rx - ry * ry;
                    if falloff <= 0.0 {
                        continue;
                    }
                    let w = falloff * falloff;
                    let at = yy as usize * SIZE + xx as usize;
                    self.field.x[at] = (self.field.x[at] + kick_x * w).clamp(-45.0, 45.0);
                    self.field.y[at] = (self.field.y[at] + kick_y * w).clamp(-45.0, 45.0);
                    self.field.wake[at] += (1.0 - self.field.wake[at]) * wake * w;
                }
            }
        }
    }
    fn advect(&mut self, dt: f32, a: Area) {
        let (v, d) = ((-dt / 0.64).exp(), (-dt / 0.80).exp());
        let (src, dst) = (&self.field, &mut self.staging);
        dst.clear();
        for yy in a.t..a.b {
            for xx in a.l..a.r {
                let at = yy * SIZE + xx;
                let sx = (xx as f32 - src.x[at] * dt).clamp(0.5, SIZE as f32 - 1.5);
                let sy = (yy as f32 - src.y[at] * dt).clamp(0.5, SIZE as f32 - 1.5);
                let ix = sx as usize;
                let iy = sy as usize;
                let base = iy * SIZE + ix;
                let (x, y) = (sx - ix as f32, sy - iy as f32);
                let sample = |z: &[f32]| {
                    let up = z[base] + (z[base + 1] - z[base]) * x;
                    let dn = z[base + SIZE] + (z[base + SIZE + 1] - z[base + SIZE]) * x;
                    up + (dn - up) * y
                };
                dst.x[at] = sample(&src.x) * v;
                dst.y[at] = sample(&src.y) * v;
                dst.wake[at] = sample(&src.wake) * d;
            }
        }
        std::mem::swap(&mut self.field, &mut self.staging);
    }
    fn project(&mut self, a: Area) {
        let (x, y) = (&mut self.field.x, &mut self.field.y);
        for yy in a.t..a.b {
            for xx in a.l..a.r {
                let i = yy * SIZE + xx;
                self.div[i] = 0.5 * (x[i + 1] - x[i - 1] + y[i + SIZE] - y[i - SIZE]);
            }
        }
        let p = &mut self.pressure;
        p.fill(0.0);
        for _ in 0..5 {
            for yy in a.t..a.b {
                for xx in a.l..a.r {
                    let i = yy * SIZE + xx;
                    let value =
                        0.25 * (p[i - 1] + p[i + 1] + p[i - SIZE] + p[i + SIZE] - self.div[i]);
                    p[i] += 1.45 * (value - p[i]);
                }
            }
        }
        for yy in a.t..a.b {
            for xx in a.l..a.r {
                let i = yy * SIZE + xx;
                x[i] -= 0.5 * (p[i + 1] - p[i - 1]);
                y[i] -= 0.5 * (p[i + SIZE] - p[i - SIZE]);
            }
        }
    }
    fn diffuse(&mut self, dt: f32, a: Area) {
        let (s, t) = (&mut self.field.wake, &mut self.staging.wake);
        t.fill(0.0);
        let d = (dt * 9.0).min(0.24);
        for yy in a.t..a.b {
            for xx in a.l..a.r {
                let i = yy * SIZE + xx;
                t[i] =
                    s[i] * (1.0 - 4.0 * d) + (s[i - 1] + s[i + 1] + s[i - SIZE] + s[i + SIZE]) * d;
            }
        }
        std::mem::swap(s, t);
    }
    fn publish(&mut self, a: Area) {
        let remaining = ((SETTLE - self.idle) / 0.8).clamp(0.0, 1.0);
        let fade = remaining * remaining * (3.0 - 2.0 * remaining);
        let (mut minx, mut miny, mut maxx, mut maxy) = (SIZE, SIZE, None, 0);
        let l = if self.visible {
            a.l.min(self.area.l)
        } else {
            a.l
        };
        let t = if self.visible {
            a.t.min(self.area.t)
        } else {
            a.t
        };
        let r = if self.visible {
            a.r.max(self.area.r)
        } else {
            a.r
        };
        let b = if self.visible {
            a.b.max(self.area.b)
        } else {
            a.b
        };
        for y in t - 1..=b {
            for x in l - 1..=r {
                let i = y * SIZE + x;
                let c = self.field.wake[i];
                let (ox, oy) = if c > 0.0 && x > 0 && x + 1 < SIZE && y > 0 && y + 1 < SIZE {
                    (
                        (self.field.wake[i - 1] - self.field.wake[i + 1]) * 27.0,
                        (self.field.wake[i - SIZE] - self.field.wake[i + SIZE]) * 27.0,
                    )
                } else {
                    (0.0, 0.0)
                };
                let (dx, dy, w) = (
                    (self.field.x[i] + ox) * fade,
                    (self.field.y[i] + oy) * fade,
                    c * fade,
                );
                if dx.abs() > 0.30 || dy.abs() > 0.30 || w > 0.004 {
                    minx = minx.min(x);
                    miny = miny.min(y);
                    maxx = Some(maxx.map_or(x, |old: usize| old.max(x)));
                    maxy = maxy.max(y);
                }
                let pack = |v: f32| (128 + ((v * 2.5) as i32).clamp(-126, 126)) as u8;
                self.pixels[i * 4..i * 4 + 4].copy_from_slice(&[
                    pack(dx),
                    pack(dy),
                    (w * 255.0) as u8,
                    255,
                ]);
            }
        }
        let Some(maxx) = maxx else {
            self.clear();
            return;
        };
        self.bounds = [
            minx as f32 - 1.0,
            miny as f32 - 1.0,
            maxx as f32 + 2.0,
            maxy as f32 + 2.0,
        ]
        .map(|v| v / SIZE as f32 - 0.5);
        self.area = Area {
            l: minx.max(1),
            t: miny.max(1),
            r: (maxx + 1).min(SIZE - 1),
            b: (maxy + 1).min(SIZE - 1),
        };
        self.visible = true;
        self.revision += 1;
    }
}
#[cfg(test)]
mod tests {
    use super::*;
    #[test]
    fn wakes_diffuse_and_settle() {
        let mut f = Fluid::new();
        f.advance(1.0 / 60.0, vec![[-0.15, 0.0, 0.15, 0.0]]);
        assert!(f.visible && f.revision == 1);
        let snapshot = f.pixels.clone();
        f.advance(1.0 / 60.0, vec![]);
        assert_ne!(f.pixels, snapshot);
        for _ in 0..160 {
            f.advance(1.0 / 60.0, vec![]);
        }
        assert!(!f.visible);
    }
    #[test]
    fn extreme_mouse_positions_do_not_panic() {
        let mut f = Fluid::new();
        f.advance(0.02, vec![[7.0, -8.0, 8.0, -7.0]]);
    }
}
