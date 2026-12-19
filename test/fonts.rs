use super::*;

fn put16(data: &mut [u8], at: usize, value: u16) {
    data[at..at + 2].copy_from_slice(&value.to_be_bytes());
}

fn put32(data: &mut [u8], at: usize, value: u32) {
    data[at..at + 4].copy_from_slice(&value.to_be_bytes());
}

/// Two faces share a file but their table offsets are relative to the collection.
fn collection() -> Vec<u8> {
    let mut data = vec![0; 240];
    data[..4].copy_from_slice(b"ttcf");
    put32(&mut data, 8, 2);
    for (index, weight) in [500, 700].into_iter().enumerate() {
        let start = 20 + 28 * index;
        put32(&mut data, 12 + 4 * index, start as u32);
        data[start..start + 4].copy_from_slice(b"OTTO");
        put16(&mut data, start + 4, 1);
        data[start + 12..start + 16].copy_from_slice(b"OS/2");
        let table = 76 + index * 64;
        put32(&mut data, start + 20, table as u32);
        put32(&mut data, start + 24, 64);
        put16(&mut data, table + 4, weight);
        if index == 0 {
            put16(&mut data, table + 62, 1);
        }
    }
    data
}

#[test]
fn collection_prefers_nearest_weight_then_upright() {
    let list = faces(&collection()).unwrap();
    assert_eq!(select(&list, 450).unwrap(), [0, 500, 1, 0]);
    assert_eq!(select(&list, 600).unwrap(), [1, 700, 0, 0]);
}

#[test]
fn variable_axis_is_bounded_by_fixed_point_limits() {
    let mut table = vec![0; 36];
    put16(&mut table, 0, 1);
    put16(&mut table, 4, 16);
    put16(&mut table, 8, 1);
    put16(&mut table, 10, 20);
    table[16..20].copy_from_slice(b"wght");
    put32(&mut table, 20, 250 << 16);
    put32(&mut table, 28, 850 << 16);
    let face = Face {
        weight: 400,
        italic: false,
        axis: weight_axis(&table).unwrap(),
    };
    assert_eq!(select(&[face], 200).unwrap(), [0, 250, 0, 1]);
    assert_eq!(select(&[face], 650).unwrap(), [0, 650, 0, 1]);
    assert_eq!(select(&[face], 900).unwrap(), [0, 850, 0, 1]);
    put32(&mut table, 20, 950 << 16);
    assert!(weight_axis(&table).is_err());
    assert!(weight_axis(&table[..32]).is_err());
}

#[test]
fn rejects_bad_offsets_counts_and_incomplete_tables() {
    let mut data = collection();
    for length in 0..204 {
        assert!(faces(&data[..length]).is_err());
    }
    put32(&mut data, 8, 129);
    assert!(faces(&data).is_err());
    put32(&mut data, 8, 2);
    put32(&mut data, 40, u32::MAX);
    assert!(faces(&data).is_err());
}
