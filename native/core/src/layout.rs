//! Line breaking costs are independent of shaping. The host sends the measured
//! advances, final UTF-16 units and ICU boundary flags in one batch.
use crate::{guard, Result};
use jni::{
    objects::{JDoubleArray, JIntArray, JObject},
    sys::jintArray,
    JNIEnv,
};

fn breaks(widths: &[f64], flags: &[i32], width: f64) -> Result<Vec<i32>> {
    let n = widths.len();
    if flags.len() != n {
        return Err("invalid line layout".into());
    }
    let mut prefix = Vec::with_capacity(n + 1);
    prefix.push(0.);
    for (i, &w) in widths.iter().enumerate() {
        if !w.is_finite() || w < 0. {
            return Err("invalid text advance".into());
        }
        prefix.push(prefix[i] + w);
    }
    if width <= 0. || prefix[n] <= width {
        return Ok(vec![]);
    }
    let mut costs = vec![f64::INFINITY; n + 1];
    let mut next = vec![n; n + 1];
    costs[n] = 0.;
    let p_punct = -(width * 0.6).powi(2);
    let p_space = -(width * 0.4).powi(2);
    let p_cjk = (width * 0.15).powi(2);
    let p_other = (width * 0.5).powi(2);
    let mut penalties = Vec::with_capacity(n + 1);
    penalties.push(0.);
    for j in 1..=n {
        if j == n {
            penalties.push(0.);
            continue;
        }
        let flag = flags[j - 1];
        let mark = char::from_u32((flag & 0xffff) as u32);
        let penalty = if mark.is_some_and(is_punctuation) {
            p_punct
        } else if flag & 0x10000 != 0 {
            p_space
        } else if flag & 0x20000 != 0 {
            p_cjk
        } else {
            p_other
        };
        penalties.push(penalty);
    }
    for i in (0..n).rev() {
        let base = prefix[i];
        let mut best_cost = f64::INFINITY;
        let mut best_j = n;
        for j in i + 1..=n {
            let used = prefix[j] - base;
            if used > width && j > i + 1 {
                break;
            }
            let diff = width - used;
            let cost = diff * diff * if used > width { 1000. } else { 1. }
                + penalties[j]
                + costs[j];
            if cost < best_cost {
                best_cost = cost;
                best_j = j;
            }
        }
        costs[i] = best_cost;
        next[i] = best_j;
    }
    let mut result = vec![];
    let mut cursor = next[0];
    while cursor < n {
        result.push(cursor as i32);
        cursor = next[cursor];
    }
    Ok(result)
}

#[inline]
fn is_punctuation(c: char) -> bool {
    matches!(
        c,
        ',' | '.'
            | ';'
            | ':'
            | '!'
            | '?'
            | '，'
            | '。'
            | '；'
            | '：'
            | '！'
            | '？'
            | '、'
            | '）'
            | '】'
            | '》'
            | '」'
            | '』'
            | '’'
            | '”'
            | ')'
            | '['
            | ']'
            | '}'
            | '>'
            | '~'
            | '…'
    )
}

#[no_mangle]
pub extern "system" fn Java_io_github_gaboron_amllspw_ui_BalancedLineBreaks_solve(
    mut env: JNIEnv,
    _: JObject,
    advances: JDoubleArray,
    markers: JIntArray,
    width: f64,
) -> jintArray {
    guard(&mut env, |env| {
        let n = env.get_array_length(&advances)? as usize;
        let mut widths = vec![0.; n];
        let mut flags = vec![0; n];
        env.get_double_array_region(&advances, 0, &mut widths)?;
        env.get_int_array_region(&markers, 0, &mut flags)?;
        let data = breaks(&widths, &flags, width)?;
        let output = env.new_int_array(data.len().try_into()?)?;
        env.set_int_array_region(&output, 0, &data)?;
        Ok(output.into_raw())
    })
}
