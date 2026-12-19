use crate::handles::Store;
use jni::objects::JLongArray;
use std::collections::HashMap;

struct Group {
    id: i64,
    start: i64,
    end: i64,
    indices: Vec<usize>,
}
struct Timeline {
    groups: Vec<Group>,
    lines: Vec<(i64, i64, bool)>,
    original: bool,
}

impl Timeline {
    fn new(lines: &[i64], original: bool) -> Self {
        let mut lookup = HashMap::new();
        let mut result = Self {
            groups: Vec::new(),
            lines: Vec::new(),
            original,
        };
        for (i, row) in lines.as_chunks::<4>().0.iter().enumerate() {
            let (id, start, end) = (row[0], row[1], row[2]);
            let index = *lookup.entry(id).or_insert_with(|| {
                result.groups.push(Group {
                    id,
                    start,
                    end,
                    indices: vec![],
                });
                result.groups.len() - 1
            });
            let group = &mut result.groups[index];
            group.start = group.start.min(start);
            group.end = group.end.max(end);
            group.indices.push(i);
            result.lines.push((start, end, row[3] != 0));
        }
        result.groups.sort_by_key(|g| g.start);
        result
    }
    fn layout(&self) -> Vec<i64> {
        let mut data = vec![self.groups.len() as i64];
        for group in &self.groups {
            data.extend([group.id, group.start, group.end, group.indices.len() as i64]);
            data.extend(group.indices.iter().map(|&i| i as i64));
        }
        data
    }

    // The result remains valid until the next authored line boundary.
    fn frame(&self, now: i64) -> Vec<i64> {
        let mut from = i64::MIN;
        let mut until = i64::MAX;
        let mut out = vec![0; 7];
        let mut active = vec![false; self.lines.len()];
        for (i, &(start, end, _)) in self.lines.iter().enumerate() {
            for bound in [start, end] {
                if bound <= now {
                    from = from.max(bound)
                } else {
                    until = until.min(bound)
                }
            }
            if start <= now && now < end {
                active[i] = true;
                out.push(i as i64);
            }
        }
        let count = out.len() - 7;
        let next = self.groups.partition_point(|g| g.start <= now);
        let past = next.saturating_sub(1);
        let previous_end = self.groups[..next].iter().map(|g| g.end).max().unwrap_or(0);
        let interlude = self
            .groups
            .get(next)
            .filter(|g| count == 0 && g.start.saturating_sub(previous_end) >= 7000);
        let focus = if self.original {
            // Original mode holds overlapping voices from the last onset through short gaps.
            let start = self.groups[..next]
                .iter()
                .rev()
                .find(|g| g.end > g.start)
                .map(|g| g.start);
            let mut focus = None;
            if let Some(start) = start {
                for (idx, g) in self.groups[..next].iter().enumerate() {
                    if g.end > start {
                        focus.get_or_insert(idx);
                        if count > 0 || (interlude.is_none() && next < self.groups.len()) {
                            out.push(idx as i64);
                        }
                    }
                }
            }
            focus.unwrap_or(0)
        } else {
            self.groups
                .iter()
                .position(|g| g.indices.iter().any(|&i| active[i] && !self.lines[i].2))
                .unwrap_or(if interlude.is_some() { next } else { past })
        };
        out[..7].copy_from_slice(&[
            from,
            until,
            focus as i64,
            previous_end,
            interlude.map_or(0, |g| g.start),
            interlude.map_or(-1, |_| next as i64),
            count as i64,
        ]);
        out
    }
}
static TIMELINES: Store<Timeline> = Store::new();
bridge!(timeline, |env,
                   rows: JLongArray,
                   original: u8,
                   layout: JLongArray|
 -> i64 {
    let mut data = vec![0; env.get_array_length(&rows)? as usize];
    env.get_long_array_region(&rows, 0, &mut data)?;
    let timeline = Timeline::new(&data, original != 0);
    env.set_long_array_region(&layout, 0, &timeline.layout())?;
    TIMELINES.insert(timeline)
});
bridge!(dropTimeline, |_env, id: i64| -> () { TIMELINES.remove(id) });
bridge!(frame, |env, id: i64, now: i64, out: JLongArray| -> i32 {
    let data = TIMELINES.with(id, |timeline| Ok(timeline.frame(now)))?;
    env.set_long_array_region(&out, 0, &data)?;
    Ok(data.len() as i32)
});
bridge!(pick, |_env,
               paired: u8,
               a: i64,
               start: i64,
               end: i64|
 -> u8 {
    Ok((paired == 0 && start >= a && end > a) as u8)
});
bridge!(loopTarget, |_env,
                     a: i64,
                     b: i64,
                     offset: i64,
                     duration: i64,
                     position: i64,
                     playing: i32,
                     requested: i64,
                     generation: i64|
 -> i64 {
    let start = a.saturating_add(offset).max(0);
    let end = b
        .saturating_add(offset)
        .min(if duration > 0 { duration } else { i64::MAX });
    Ok(
        if playing == 1 && generation != requested && start < end && position >= end {
            start
        } else {
            -1
        },
    )
});
