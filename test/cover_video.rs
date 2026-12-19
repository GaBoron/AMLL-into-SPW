use super::frame;
use std::io::Cursor;

#[test]
fn reads_exactly_one_bounded_frame() {
    let header = b"P7\nWIDTH 1\nHEIGHT 1\nDEPTH 4\nMAXVAL 255\nTUPLTYPE RGB_ALPHA\nENDHDR\n";
    let mut bytes = Vec::new();
    for pixel in [[255, 0, 0, 255], [0, 0, 255, 255]] {
        bytes.extend_from_slice(header);
        bytes.extend(pixel);
    }
    let mut input = Cursor::new(bytes);
    let red = frame(&mut input, true).unwrap().unwrap();
    let blue = frame(&mut input, false).unwrap().unwrap();
    assert_eq!(&red.info[..2], &[1, 1]);
    assert_eq!(red.rgba, &[255, 0, 0, 255]);
    assert_eq!(blue.rgba, &[0, 0, 255, 255]);
    assert!(frame(&mut input, false).unwrap().is_none());
    assert!(frame(&mut Cursor::new(header), false).is_err());
    let bad = String::from_utf8_lossy(header).replace("WIDTH 1", "WIDTH 999999");
    assert!(frame(&mut Cursor::new(bad), false).is_err());
}
