use super::{
    beats::{Cursor, Grid},
    pcm::{Command, Gain, Output, Transport},
    spectrum::Target,
    volume::{random_percent, Session},
};

#[test]
fn smoothing_preserves_isolated_peaks_and_gradual_motion() {
    let mut target = Target::default();
    assert_eq!(target.accept(0.8), 0.);
    assert_eq!(target.accept(0.), 0.8);
    assert_eq!(target.accept(0.), 0.);
    for _ in 0..3 {
        target.accept(0.4);
    }
    for i in 0..40 {
        let level = target.accept(0.4 + if i % 2 == 0 { 0.01 } else { -0.01 });
        if i >= 3 {
            assert!((level - 0.4).abs() < 0.0001);
        }
    }
    for i in 0..=120 {
        let input = 0.4 + i as f32 * 0.001;
        let level = target.accept(input);
        if i > 3 {
            assert!((level - (input - 0.001)).abs() < 0.00001);
        }
    }
    target = Target::default();
    assert_eq!(target.accept(0.), 0.);
}

#[test]
fn level_changes_keep_twenty_points_of_separation() {
    assert!((0..=100).contains(&random_percent(None)));
    for previous in 0..=100 {
        for _ in 0..100 {
            let next = random_percent(Some(previous));
            assert!((0..=100).contains(&next) && (next - previous).abs() >= 20);
        }
    }
}

#[test]
fn absolute_beat_grid_does_not_drift() {
    let exact = Grid {
        period: 60000. / 137.,
        first: 207.5,
        estimated: false,
    };
    let mut last = -1;
    for index in 0..10000 {
        last = exact.frame_at_or_after(last + 1, 44100);
        assert_eq!(
            last,
            ((exact.first + f64::from(index) * exact.period) * 44100. / 1000.).round() as i64
        );
    }
}

#[test]
fn recalibration_skips_duplicates_and_resets_on_seek() {
    let mut cursor = Cursor::default();
    let delayed = Grid {
        period: 500.,
        first: 1637.,
        estimated: false,
    };
    assert!(cursor.due(None, 0, 1000));
    assert!(!cursor.due(None, 499, 1000));
    assert!(cursor.due(None, 500, 1000));
    assert!(!cursor.due(Some(delayed), 600, 1000));
    assert!(cursor.due(Some(delayed), 1137, 1000));
    assert!(cursor.due(Some(delayed), 1637, 1000));
    let adjusted = Grid {
        first: 1641.,
        ..delayed
    };
    assert!(!cursor.due(Some(adjusted), 1638, 1000));
    assert!(!cursor.due(Some(adjusted), 1641, 1000));
    assert!(cursor.due(Some(adjusted), 2141, 1000));
    cursor = Cursor::default();
    assert!(cursor.due(Some(delayed), 7120, 1000));
    assert!(!cursor.due(Some(delayed), 7137, 1000));
    assert!(cursor.due(Some(delayed), 7637, 1000));
    cursor = Cursor::default();
    assert!(cursor.due(Some(delayed), 7150, 1000));
    assert!(cursor.due(Some(delayed), 7637, 1000));
    cursor = Cursor::default();
    let estimate = Grid {
        period: 400.,
        first: 8060.,
        estimated: true,
    };
    assert!(cursor.due(None, 5000, 1000));
    assert!(!cursor.due(Some(estimate), 5100, 1000));
    assert!(cursor.due(Some(estimate), 5260, 1000));
    assert!(cursor.due(Some(estimate), 5660, 1000));
}

#[test]
fn stereo_ramps_follow_the_sample_clock_across_packets() {
    for rate in [44100, 48000, 96000, 192000] {
        let mut steps = [0., 1., 0.25].into_iter();
        let mut gain = Gain::new(rate as i64, 2);
        let grid = Grid {
            period: 60000. / 127.,
            first: 7300.,
            estimated: false,
        };
        gain.reset(7100, true);
        let up = rate / 5;
        let down = up + (rate as f64 * grid.period / 1000.).round() as usize;
        let ramp = rate / 2000;
        let input = [0.8, -0.8].repeat(down + 2 * ramp);
        let mut pcm = vec![0i8; input.len() * 2];
        for (packet, encoded) in input.chunks(317 * 2).zip(pcm.chunks_mut(317 * 4)) {
            gain.render(packet, encoded, Some(grid), || Ok(steps.next().unwrap()))
                .unwrap();
        }
        let sample = |i: usize| {
            let bytes = [pcm[2 * i] as u8, pcm[2 * i + 1] as u8];
            i16::from_le_bytes(bytes) as f32 / 32767.
        };
        assert_eq!(sample(2 * (up - 1)), 0.);
        assert!((0.0..=0.05).contains(&sample(2 * up)));
        assert!((sample(2 * (up + ramp - 1)) - 0.8).abs() < 0.001);
        assert!((sample(2 * (down - 1)) - 0.8).abs() < 0.001);
        assert!((sample(2 * (down + ramp)) - 0.2).abs() < 0.001);
        for i in (0..input.len()).step_by(2) {
            assert!((sample(i) + sample(i + 1)).abs() < 0.0001);
        }
    }
}

#[test]
fn stable_pcm_gain_preserves_rounding_at_sample_boundary() {
    let mut gain = Gain::new(48000, 1);
    let input = [f32::from_bits(0x3f002b00); 26];
    let mut pcm = [0i8; 52];
    gain.render(&input, &mut pcm, None, || Ok(0.1))
        .unwrap();

    // The last ramp frame and the next two steady frames use the same gain.
    for frame in 23..26 {
        let sample = i16::from_le_bytes([pcm[2 * frame] as u8, pcm[2 * frame + 1] as u8]);
        assert_eq!(sample, 1641);
    }
}

#[test]
fn seek_rejects_stale_decoder_reads_and_restarts_scan() {
    let mut session = Session::default();
    let before = Transport {
        playing: true,
        position: 1040,
        generation: 0,
        stored: 0.4,
    };
    assert!(session.tick(before, false, |_| Ok(75)).unwrap());
    assert_eq!(session.route(), [0.75, 0.75]);
    session.output = Some(Output::new(48000, 2).unwrap());
    let plan = session.poll(before, 0, true, 1).unwrap();
    assert!(matches!(plan.command, Command::Seek(1040)));
    session.output.as_mut().unwrap().input = vec![0.5; 16];
    let after = Transport {
        position: 7400,
        generation: 1,
        ..before
    };
    assert!(session
        .render(after, 2, |_| panic!("obsolete step"))
        .unwrap()
        .is_none());
    assert!(session.tick(after, true, |_| Ok(30)).unwrap());
    assert_eq!(session.route(), [0.3, 0.3]);
    let plan = session.poll(after, 0, true, 3).unwrap();
    assert!(matches!(plan.command, Command::Seek(7400)));
    assert!(session
        .render(after, 4, |_| panic!("double step"))
        .unwrap()
        .is_some());
    assert_eq!(session.route(), [0., 0.3]);
    session.detach(0.4, true);
    assert_eq!(session.route(), [0.4, -1.]);
}

#[test]
fn rejects_incomplete_blocks_and_stalled_devices() {
    assert!(Output::new(44100, 8).is_err());
    let mut output = Output::new(44100, 2).unwrap();
    let clock = Transport {
        playing: true,
        position: 100,
        generation: 0,
        stored: 0.4,
    };
    output.poll(clock, 0, false, 0).unwrap();
    output.input = vec![0.5; 3];
    assert!(output.render(clock, None, 1, || Ok(0.75)).is_err());
    assert!(output.poll(clock, 0, false, 500_000_000).is_err());
}
