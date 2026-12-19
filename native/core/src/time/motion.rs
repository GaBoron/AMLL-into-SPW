//! AMLL spring and brightness curves, evaluated using the elapsed media frame.
use jni::objects::JFloatArray;

pub(super) fn curve([ax, ay, bx, by]: [f32; 4], x: f32) -> f32 {
    let x = x.clamp(0., 1.);
    if x == 0. || x == 1. {
        return x;
    }
    let axis = |t: f32, a: f32, b: f32| {
        let r = 1. - t;
        3. * r * r * t * a + 3. * r * t * t * b + t * t * t
    };
    let (mut low, mut high) = (0., 1.);
    for _ in 0..15 {
        let t = (low + high) * 0.5;
        if axis(t, ax, bx) < x {
            low = t
        } else {
            high = t
        }
    }
    axis((low + high) * 0.5, ay, by)
}
bridge!(bezier, |_env,
                 ax: f32,
                 ay: f32,
                 bx: f32,
                 by: f32,
                 x: f32|
 -> f32 { Ok(curve([ax, ay, bx, by], x)) });

#[derive(Clone, Copy)]
struct Spring {
    x: f32,
    v: f32,
    stiffness: f64,
    damping: f64,
}
impl Spring {
    fn advance(&mut self, target: f32, seconds: f32) {
        if seconds <= 0. || (self.x == target && self.v == 0.) {
            return;
        }
        let t = seconds as f64;
        let x = (self.x - target) as f64;
        let v = self.v as f64;
        let k = self.stiffness;
        let decay = self.damping * 0.5;
        let w2 = k - decay * decay;
        let (position, velocity) = if w2.abs() < k * 1e-6 {
            let envelope = (-decay * t).exp();
            let slope = v + decay * x;
            (
                envelope * (x + slope * t),
                envelope * (v - decay * slope * t),
            )
        } else if w2 > 0. {
            let w = w2.sqrt();
            let envelope = (-decay * t).exp();
            let (sin, cos) = (w * t).sin_cos();
            (
                envelope * (x * cos + (v + decay * x) * (sin / w)),
                envelope * (v * cos - (decay * v + k * x) * (sin / w)),
            )
        } else {
            let fast = -decay - (-w2).sqrt();
            let slow = k / fast;
            let a = (v - fast * x) / (slow - fast);
            let m = a * (slow * t).exp();
            let n = (x - a) * (fast * t).exp();
            (m + n, slow * m + fast * n)
        };
        self.x = (target as f64 + position) as f32;
        self.v = velocity as f32;
    }
    fn pack(self) -> i64 {
        ((self.x.to_bits() as i64) << 32) | self.v.to_bits() as i64
    }
}

bridge!(spring, |_env,
                 op: i32,
                 x: f32,
                 v: f32,
                 k: f32,
                 d: f32,
                 target: f32,
                 dt: f32,
                 prior: f32,
                 delay: f32|
 -> i64 {
    let mut s = Spring {
        x,
        v,
        stiffness: k.into(),
        damping: d.into(),
    };
    let step = dt.clamp(0., 0.064);
    match op {
        0 => s.advance(target, step),
        1 => {
            let dt = dt.max(0.);
            let delay = delay.clamp(0., dt);
            s.advance(prior, delay);
            s.advance(target, dt - delay);
        }
        2 if step > 0. => {
            if (target - x) * v < 0. {
                s.v = 0.;
            }
            s.advance(target, step);
            if (target - x) * (target - s.x) <= 0. {
                s.x = target;
                s.v = 0.;
            }
        }
        3 if step > 0. => {
            let response = delay.max(0.001);
            s.x += (target - x) * -(-step / response).exp_m1();
            s.v = (target - s.x) / response;
        }
        _ => (),
    }
    Ok(s.pack())
});

bridge!(envelope, |env,
                   state: JFloatArray,
                   active: u8,
                   dt: f32,
                   snap: u8|
 -> () {
    let mut data = [0.; 11];
    env.get_float_array_region(&state, 0, &mut data)?;
    let next = active as f32;
    if snap != 0 {
        data[..4].copy_from_slice(&[next, next, next, 0.]);
    } else {
        if next != data[1] {
            data[2] = data[0];
            data[1] = next;
            data[3] = 0.;
        }
        data[3] += dt.max(0.);
        let t = (data[3] / data[if active != 0 { 4 } else { 5 }]).clamp(0., 1.);
        let p = if data[6] == 0. {
            t
        } else {
            curve(data[7..].try_into()?, t)
        };
        data[0] = data[2] + (next - data[2]) * p;
    }
    env.set_float_array_region(&state, 0, &data[..4])?;
    Ok(())
});
