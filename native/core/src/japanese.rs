use mecab_rs::{bundled, Dictionary, NodeKind, Tagger};
use std::cell::RefCell;
use std::sync::LazyLock;

// Reuse the read-only mapped dictionary and a per-thread lattice/feature scratch buffer.
static DICTIONARY: LazyLock<Option<Dictionary>> = LazyLock::new(|| bundled::IPADIC.open().ok());

thread_local! {
    static PARSER: RefCell<Option<(Tagger<&'static Dictionary>, String)>> = const { RefCell::new(None) };
}

pub fn tokenize(input: &str) -> Vec<(String, String, bool)> {
    let Some(dictionary) = DICTIONARY.as_ref() else {
        return vec![];
    };
    PARSER.with(|cell| {
        let mut slot = cell.borrow_mut();
        let (tagger, feature_buf) =
            slot.get_or_insert_with(|| (Tagger::new(dictionary), String::with_capacity(128)));
        let Ok(nodes) = tagger.parse(input) else {
            return vec![];
        };
        let mut out = Vec::with_capacity(nodes.len());
        for node in nodes {
            if matches!(node.kind(), NodeKind::Bos | NodeKind::Eos) {
                continue;
            }
            feature_buf.clear();
            node.feature().write_to(feature_buf);
            let mut features = feature_buf.split(',');
            let particle = features.next() == Some("助詞");
            let reading = features.nth(6).filter(|s| *s != "*").unwrap_or_default();
            out.push((node.surface().to_owned(), reading.to_owned(), particle));
        }
        out
    })
}
