use super::field::Field;
use super::*;
use jni::objects::JFloatArray;
use std::collections::VecDeque;
const EDGE: usize = 14;
fn depth(i: usize) -> usize {
    let (x, y) = (i % SIZE, i / SIZE);
    x.min(y).min(SIZE - 1 - x).min(SIZE - 1 - y)
}

fn trim_edge(p: &[i32], s: usize) -> Option<(i32, i32)> {
    const LEN: usize = SIZE - 20;
    let row = |d| (10..SIZE - 10).map(move |i| p[side(s, d, i)]);
    let count = LEN as f32;
    let mut vals = [[0i32; LEN]; 3];
    for (idx, pixel) in row(0).enumerate() {
        let c = rgb(pixel);
        vals[0][idx] = c[0];
        vals[1][idx] = c[1];
        vals[2][idx] = c[2];
    }
    let median = std::array::from_fn(|k| {
        vals[k].sort_unstable();
        vals[k][LEN / 2]
    });
    let spread = |[r, g, b]: [i32; 3]| r.max(g).max(b) - r.min(g).min(b);
    if spread(median) > 18 {
        return None;
    }
    let color = pack(median);
    for d in 0..=10 {
        if row(d).filter(|&p| delta(color, p) <= 19).count() as f32 >= count * 0.86 {
            continue;
        }
        if d == 0 {
            return None;
        }
        let jump = if median.into_iter().max()? <= 12 {
            14
        } else {
            22
        };
        if (row(d + 1).filter(|&p| delta(color, p) > jump).count() as f32) < count * 0.72 {
            return None;
        }
        let mut bins = [0u16; 512];
        let mut neutral_count = 0usize;
        for v in row(d + 1) {
            let idx = (((v >> 15) & 0x1c0) | ((v >> 10) & 0x38) | ((v >> 5) & 0x07)) as usize;
            bins[idx] += 1;
            if spread(rgb(v)) <= 22 {
                neutral_count += 1;
            }
        }
        let varied = bins.iter().filter(|&&n| n >= 3).count() >= 5;
        let neutral = neutral_count as f32 >= count * 0.85;
        return (varied || neutral).then_some((color, d as i32));
    }
    None
}

bridge!(trim, |env, pixels: JIntArray| -> jintArray {
    let p = source(env, &pixels)?;
    let edges = [0, 1, 2, 3].map(|s| trim_edge(&p, s));
    let margins = [0usize, 1, 2, 3].map(|i| match (edges[i], edges[i ^ 1]) {
        (Some((a, d)), Some((b, _))) if delta(a, b) <= 18 => d,
        _ => 0,
    });
    output(env, &margins)
});

pub(super) struct Profile {
    pub ground: i32,
    pub weight: f32,
}
impl Profile {
    pub fn blend(&self, color: i32) -> i32 {
        let a = rgb(color);
        let b = rgb(self.ground);
        pack(std::array::from_fn(|i| {
            (a[i] as f32 + (b[i] - a[i]) as f32 * self.weight).round() as i32
        }))
    }
}

fn profile(p: &[i32]) -> [i32; 4] {
    let mut bins = [0; 4096];
    let mut border = Vec::new();
    let (mut texture, mut contrast) = (0, 0);
    for y in (2..SIZE - 2).step_by(3) {
        for x in (2..SIZE - 2).step_by(3) {
            let i = y * SIZE + x;
            if depth(i) > 16 {
                continue;
            }
            let c = p[i];
            bins[((c >> 12) & 0xf00 | (c >> 8) & 0xf0 | (c >> 4) & 15) as usize] += 1;
            border.push(c);
            if (7..=62).contains(&delta(c, p[i + 1])) && (7..=62).contains(&delta(c, p[i + SIZE])) {
                texture += 1;
            }
            let dx = delta(
                p[y * SIZE + x.saturating_sub(5)],
                p[y * SIZE + (x + 5).min(SIZE - 1)],
            );
            let dy = delta(
                p[y.saturating_sub(5) * SIZE + x],
                p[(y + 5).min(SIZE - 1) * SIZE + x],
            );
            contrast += dx.min(dy).min(80);
        }
    }
    let bin = (0..4096).rev().max_by_key(|&i| bins[i]).unwrap() as i32;
    let target = ((bin & 0xf00) << 12) | ((bin & 0xf0) << 8) | ((bin & 15) << 4) | 0x080808;
    let n = border.len() as f32;
    let colors: Vec<_> = border
        .into_iter()
        .filter(|&p| delta(p, target) <= 19)
        .map(rgb)
        .collect();
    let c = std::array::from_fn(|k| colors.iter().map(|a| a[k]).sum::<i32>() / colors.len() as i32);
    let coverage = colors.len() as f32 / n;
    let uniform = if c.iter().all(|&x| x >= 215) || c.iter().all(|&x| x <= 30) {
        ramp(0.48, 0.68, coverage)
    } else {
        ramp(0.56, 0.78, coverage)
    };
    [
        pack(c),
        uniform.to_bits() as i32,
        (0.12 + 0.92 * ramp(0.26, 0.57, texture as f32 / n)).to_bits() as i32,
        ramp(5., 20., contrast as f32 / n).to_bits() as i32,
    ]
}

bridge!(profileData, |env, pixels: JIntArray| -> jintArray {
    output(env, &profile(&source(env, &pixels)?))
});

/// Follow low-energy seams through a nine-pixel trimap. A change of lane is
/// penalized, so isolated high-contrast marks cannot fracture the boundary.
fn seam(p: &[i32], field: &Field, profile: &Profile, s: usize) -> [f32; SIZE] {
    let energy = |a: i32, b: i32| {
        let [r, g, b1] = rgb(a);
        let [x, y, z] = rgb(b);
        ((r - x).abs() + 2 * (g - y).abs() + (b1 - z).abs()) / 4
    };
    let mut choices = [[0usize; 9]; SIZE];
    let mut costs = [0f32; 9];
    for (along, row) in choices.iter_mut().enumerate() {
        costs = std::array::from_fn(|track| {
            let i = side(s, track + 2, along);
            let (x, y) = (i % SIZE, i / SIZE);
            let matte = profile.blend(field.color((x + SIZE) as i32, (y + SIZE) as i32));
            let dx = energy(
                p[y * SIZE + x.saturating_sub(1)],
                p[y * SIZE + (x + 1).min(SIZE - 1)],
            );
            let dy = energy(
                p[y.saturating_sub(1) * SIZE + x],
                p[(y + 1).min(SIZE - 1) * SIZE + x],
            );
            let mut best = costs[track];
            row[track] = track;
            for (i, previous) in costs
                .iter()
                .enumerate()
                .take(track + 2)
                .skip(track.saturating_sub(1))
            {
                let cost = *previous + 13. * track.abs_diff(i) as f32;
                if cost < best {
                    best = cost;
                    row[track] = i;
                }
            }
            best + (energy(p[i], matte) as f32 * 0.52 + dx.max(dy) as f32 * 0.36)
                + 3. * track as f32
        });
    }
    let mut track = (0..9)
        .min_by(|&a, &b| costs[a].total_cmp(&costs[b]))
        .unwrap();
    let mut path = [0; SIZE];
    for i in (0..SIZE).rev() {
        path[i] = track + 2;
        track = choices[i][track];
    }
    std::array::from_fn(|i| {
        (0..7)
            .map(|j| path[(i + j).saturating_sub(3).min(SIZE - 1)])
            .sum::<usize>() as f32
            / 7.
    })
}

fn feather(p: &[i32], field: &Field, profile: &Profile) -> Vec<i32> {
    let seams = [0, 1, 2, 3].map(|s| seam(p, field, profile, s));
    (0..p.len())
        .map(|i| {
            let (x, y) = (i % SIZE, i / SIZE);
            let opacity = [(x, y), (SIZE - 1 - x, y), (y, x), (SIZE - 1 - y, x)]
                .iter()
                .enumerate()
                .map(|(s, &(across, along))| ramp(-1., 4., across as f32 - seams[s][along]))
                .product::<f32>();
            pack([(255. * opacity).round() as i32; 3])
        })
        .collect()
}

fn neighbors(i: usize) -> impl Iterator<Item = usize> {
    [
        (!i.is_multiple_of(SIZE), i.wrapping_sub(1)),
        (i % SIZE < SIZE - 1, i + 1),
        (i >= SIZE, i.wrapping_sub(SIZE)),
        (i < SIZE * (SIZE - 1), i + SIZE),
    ]
    .into_iter()
    .filter_map(|(ok, j)| ok.then_some(j))
}
fn grow(
    p: &[i32],
    band: &[usize],
    seed: impl Fn(usize) -> bool,
    eligible: impl Fn(usize) -> bool,
) -> Vec<u8> {
    let mut mask = vec![0; p.len()];
    let mut queue = VecDeque::new();
    for &i in band {
        if seed(i) {
            mask[i] = 1;
            queue.push_back(i);
        }
    }
    while let Some(i) = queue.pop_front() {
        for j in neighbors(i) {
            if mask[j] == 0 && eligible(j) && delta(p[i], p[j]) <= 24 {
                queue.push_back(j);
                mask[j] = 1;
            }
        }
    }
    mask
}
fn build_boundary_grid(p: &[i32], bg: &[u8], fg: &[u8]) -> Vec<i32> {
    let mut grid = vec![0i32; p.len()];
    for a in 0..p.len() {
        let ba = bg[a];
        let fa = fg[a];
        if ba == 0 && fa == 0 {
            continue;
        }
        let mut best = 0;
        for b in neighbors(a) {
            if ba * fg[b] + fa * bg[b] > 0 {
                best = best.max(delta(p[a], p[b]));
            }
        }
        grid[a] = best;
    }
    grid
}

fn support_from_grid(bg: &[u8], edge_grid: &[i32], i: usize) -> f32 {
    let (x, y) = (i % SIZE, i / SIZE);
    let (mut hits, mut count, mut boundary) = (0, 0, 0);
    for r in (y.saturating_sub(7)..=(y + 7).min(SIZE - 1)).step_by(2) {
        let row = r * SIZE;
        for c in (x.saturating_sub(7)..=(x + 7).min(SIZE - 1)).step_by(2) {
            let a = row + c;
            hits += bg[a] as usize;
            count += 1;
            let edge = edge_grid[a];
            if edge > boundary {
                boundary = edge;
            }
        }
    }
    ramp(0.12, 0.48, hits as f32 / count as f32) * ramp(30., 58., boundary as f32)
}

fn build_material_grid(p: &[i32], bg: &[u8]) -> Vec<i32> {
    let mut grid = vec![-1i32; p.len()];
    for y in 0..SIZE - 1 {
        let row = y * SIZE;
        for x in 0..SIZE - 1 {
            let a = row + x;
            if bg[a] * bg[a + 1] * bg[a + SIZE] != 0 {
                grid[a] = delta(p[a], p[a + 1]).min(delta(p[a], p[a + SIZE]));
            }
        }
    }
    grid
}

fn material_from_grid(mat_grid: &[i32], i: usize) -> i32 {
    let (x, y) = (i % SIZE, i / SIZE);
    let (mut sum, mut count) = (0, 0);
    for r in y.saturating_sub(3)..=(y + 3).min(SIZE - 2) {
        let row = r * SIZE;
        for c in x.saturating_sub(3)..=(x + 3).min(SIZE - 2) {
            let v = mat_grid[row + c];
            if v >= 0 {
                sum += v;
                count += 1;
            }
        }
    }
    if count < 6 {
        255
    } else {
        (255. * ramp(1.5, 9., sum as f32 / count as f32)).round() as i32
    }
}

fn refine(p: &[i32], field: &Field, profile: &Profile, prior: &[i32]) -> Vec<i32> {
    let band: Vec<_> = (0..p.len()).filter(|&i| depth(i) <= EDGE).collect();
    let mut residual = vec![0; p.len()];
    for &i in &band {
        let base = field.color((i % SIZE + SIZE) as i32, (i / SIZE + SIZE) as i32);
        residual[i] = delta(p[i], profile.blend(base));
    }
    let bg = grow(
        p,
        &band,
        |i| depth(i) <= 1 && residual[i] <= 21,
        |i| depth(i) < EDGE && residual[i] <= 28,
    );
    let fg = grow(
        p,
        &band,
        |i| depth(i) >= EDGE - 1 && residual[i] >= 31,
        |i| (1..=EDGE).contains(&depth(i)) && residual[i] >= 25,
    );
    let edge_grid = if profile.weight < 1. {
        Some(build_boundary_grid(p, &bg, &fg))
    } else {
        None
    };
    let mut target: Vec<_> = prior.iter().map(|v| (v & 255) as f32 / 255.).collect();
    let mut strength = vec![0.; p.len()];
    let mut links = Vec::with_capacity(band.len());
    for &i in &band {
        let d = depth(i) as f32;
        if d == 0. || d >= EDGE as f32 {
            continue;
        }
        let s = if let Some(grid) = &edge_grid {
            profile.weight.max(support_from_grid(&bg, grid, i))
        } else {
            1.
        };
        strength[i] = 0.27 + 0.73 * s;
        let limit = ramp(0., 5.4 - 2.6 * s, d);
        let keep = match (bg[i], fg[i]) {
            (1, 0) => {
                target[i] = target[i].min(ramp(4., 13., d));
                2.6
            }
            (0, 1) => {
                target[i] += (limit - target[i]).max(0.) * (0.24 + 0.76 * s);
                3.4
            }
            _ => 0.8,
        };
        let taps = [i - 1, i + 1, i - SIZE, i + SIZE].map(|j| {
            let diff = delta(p[i], p[j]) as f32;
            (j, 1. / (1. + diff * diff / 144.))
        });
        links.push((i, keep, limit, taps));
    }
    let mut alpha = target.clone();
    let mut pending = alpha.clone();
    for _ in 0..6 {
        for &(i, keep, limit, taps) in &links {
            let (mut sum, mut weight) = (target[i] * keep, keep);
            for (j, w) in taps {
                sum += alpha[j] * w;
                weight += w;
            }
            pending[i] = (sum / weight).min(limit);
        }
        std::mem::swap(&mut alpha, &mut pending);
    }
    let mat_grid = build_material_grid(p, &bg);
    let mut mask = Vec::with_capacity(p.len() * 2);
    mask.resize(p.len(), pack([255, 255, 0]));
    for &i in &band {
        let feather = (prior[i] & 255) as f32 / 255.;
        let range = 0.52 * feather * (1. - feather);
        let correction = ((alpha[i] - feather) * strength[i]).clamp(-range, range);
        mask[i] = pack([
            ((feather + correction) * 255.).round() as i32,
            material_from_grid(&mat_grid, i),
            0,
        ]);
    }
    mask.extend(bg.into_iter().map(i32::from));
    mask
}

bridge!(matte, |env,
                pixels: JIntArray,
                data: JFloatArray,
                ground: i32,
                weight: f32,
                refined: u8|
 -> jintArray {
    let p = source(env, &pixels)?;
    let field = Field::read(env, &data)?;
    let profile = Profile { ground, weight };
    let prior = feather(&p, &field, &profile);
    if refined != 0 {
        output(env, &refine(&p, &field, &profile, &prior))
    } else {
        output(env, &prior)
    }
});
