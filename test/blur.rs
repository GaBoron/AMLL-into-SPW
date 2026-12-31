use super::{downsample, Kernel};

#[test]
fn partial_footprints_include_transparent_padding() {
    // Signed JNI bytes represent unsigned alpha. The last row and column
    // are both partial at either scale.
    let input = [-1, 1, 2, 3, 4, 0, 0, 0, 0, 0, 8, 0, 0, 0, -128];
    let mut small = [1.; 6];
    downsample::<2>(&input, &mut small, 5);
    assert_eq!(small, [64., 1.25, 1., 2., 0., 32.]);
    let mut tiny = [1.; 2];
    downsample::<4>(&input, &mut tiny, 5);
    assert_eq!(tiny, [269. / 16., 132. / 16.]);
}

#[test]
fn vertical_filter_matches_individually_filtered_columns() {
    let mut scratch = Vec::new();
    for (w, h) in [(17, 31), (1, 8), (5, 1), (3, 2)] {
        let input: Vec<_> = (0..w * h).map(|i| ((i * 73) % 256) as f32).collect();
        let mut output = vec![0.; w * h];
        scratch.resize(w * 2, 1.);
        for sigma in [0.5, 2.75, 6.75, 32.] {
            let kernel = Kernel::new(sigma, 1);
            kernel.vertical(&input, &mut output, w, &mut scratch);
            for x in 0..w {
                let column: Vec<_> = input.chunks_exact(w).map(|row| row[x]).collect();
                let mut expected = vec![0.; h];
                kernel.horizontal(&column, &mut expected, h);
                for y in 0..h {
                    assert_eq!(output[y * w + x], expected[y]);
                }
            }
        }
    }
}
