use super::{artwork_uri, fetch, MAX_RESPONSE};
use std::{
    io::{BufRead, BufReader, Write},
    net::TcpListener,
    thread,
    time::{Duration, Instant},
};

#[test]
fn accepts_only_http_without_credentials() {
    for bad in [
        "file:///album.jpg",
        "http:///album",
        "ftp://music/album",
        "https://user:pass@music/",
    ] {
        assert!(artwork_uri(bad).is_none(), "{bad}");
    }
    assert!(artwork_uri("https://music.example/art.jpg?q=abc").is_some());
}

fn serve(status: &str, headers: &str, body: Vec<u8>) -> Option<Vec<u8>> {
    let server = TcpListener::bind("127.0.0.1:0").unwrap();
    let url = format!("http://{}/cover", server.local_addr().unwrap());
    let head = format!("HTTP/1.1 {status}\r\nConnection: close\r\n{headers}\r\n");
    server.set_nonblocking(true).unwrap();
    let worker = thread::spawn(move || fetch(&url));
    let deadline = Instant::now() + Duration::from_secs(6);
    let (mut client, _) = loop {
        match server.accept() {
            Ok(pair) => break pair,
            Err(e) if e.kind() == std::io::ErrorKind::WouldBlock => {
                assert!(
                    !worker.is_finished() && Instant::now() < deadline,
                    "request never arrived"
                );
                thread::sleep(Duration::from_millis(1));
            }
            Err(e) => panic!("{e}"),
        }
    };
    client.set_nonblocking(false).unwrap();
    client
        .set_read_timeout(Some(Duration::from_secs(3)))
        .unwrap();
    client
        .set_write_timeout(Some(Duration::from_secs(3)))
        .unwrap();
    let mut request = String::new();
    BufReader::new(&client).read_line(&mut request).unwrap();
    assert!(request.starts_with("GET /cover "));
    client.write_all(head.as_bytes()).unwrap();
    let _ = client.write_all(&body);
    drop(client);
    let result = worker.join().unwrap();
    assert_eq!(
        server.accept().unwrap_err().kind(),
        std::io::ErrorKind::WouldBlock,
        "unexpected redirect or retry"
    );
    result
}

#[test]
fn enforces_status_and_both_payload_limits() {
    assert_eq!(
        serve("200 OK", "Content-Length: 3\r\n", b"png".to_vec()),
        Some(b"png".to_vec())
    );
    assert!(serve("302 Found", "Location: /other\r\n", vec![]).is_none());
    assert!(serve("404 Not Found", "", vec![1]).is_none());
    assert!(serve("200 OK", "Content-Length: 8000001\r\n", vec![]).is_none());
    assert!(serve("200 OK", "", vec![0; MAX_RESPONSE as usize + 1]).is_none());
}
