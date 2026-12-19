use mecab_rs::{bundled, Dictionary, NodeKind, Tagger};
use std::sync::LazyLock;

// Reuse the read-only mapped dictionary; each parser owns its lattice.
static DICTIONARY: LazyLock<Option<Dictionary>> = LazyLock::new(|| bundled::IPADIC.open().ok());

pub fn tokenize(input: &str) -> Vec<(String, String, bool)> {
    let Some(dictionary) = DICTIONARY.as_ref() else {
        return vec![];
    };
    let mut tagger = Tagger::new(dictionary);
    let Ok(nodes) = tagger.parse(input) else {
        return vec![];
    };
    nodes
        .into_iter()
        .filter(|node| !matches!(node.kind(), NodeKind::Bos | NodeKind::Eos))
        .map(|node| {
            let feature = node.feature().to_string();
            let mut features = feature.split(',');
            let particle = features.next() == Some("助詞");
            let reading = features.nth(6).filter(|s| *s != "*").unwrap_or_default();
            (node.surface().to_owned(), reading.to_owned(), particle)
        })
        .collect()
}
