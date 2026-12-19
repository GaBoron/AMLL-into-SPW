// SPDX-License-Identifier: GPL-3.0-only
// The hue-family selection is adapted from SPW Island. See THIRD_PARTY_NOTICES.md.
use super::lab::Lab;

#[derive(Clone, Copy, Default)]
struct Mean {
    count: f64,
    sum: Lab,
}
impl Mean {
    fn add(&mut self, lab: Lab, weight: f64) {
        self.count += weight;
        self.sum.0 += lab.0 * weight;
        self.sum.1 += lab.1 * weight;
        self.sum.2 += lab.2 * weight;
    }
    fn average(self) -> Lab {
        let c = self.count;
        let color = Lab(self.sum.0 / c, self.sum.1 / c, self.sum.2 / c);
        Lab::from(color.color(color.0, color.chroma()))
    }
}

pub fn accent(w: u32, h: u32, pixel: impl Fn(u32, u32) -> i32) -> [i32; 2] {
    let mut bins = [Mean::default(); 24];
    let (mut neutral, mut all) = (Mean::default(), Mean::default());
    let step = w.max(h).div_ceil(96).max(1) as usize;
    for y in (0..h).step_by(step) {
        for x in (0..w).step_by(step) {
            let p = pixel(x, y);
            if p >= 0 {
                continue;
            } // ARGB high bit is the alpha threshold.
            let lab = Lab::from(p);
            all.add(lab, 1.);
            if !(0.12..=0.95).contains(&lab.0) {
                continue;
            }
            neutral.add(lab, 1.);
            let chroma = lab.chroma();
            if chroma >= 0.035 {
                let hue = (lab.2.atan2(lab.1) / std::f64::consts::TAU + 1.).fract();
                bins[(hue * 24.).round() as usize % 24].add(lab, 0.5 + chroma.min(0.25) * 2.);
            }
        }
    }
    let mut dominant = Mean::default();
    for bin in bins {
        if bin.count > dominant.count {
            dominant = bin;
        }
    }
    let Some(mean) = [dominant, neutral, all].into_iter().find(|x| x.count > 0.) else {
        return [-1, -1];
    };
    let color = mean.average();
    let c = color.chroma();
    if c < 0.025 {
        return [-1, -1];
    }
    [
        color.color(0.88, c.min(0.12)),
        color.color(0.76, (c * 1.15).clamp(0.08, 0.24)),
    ]
}
