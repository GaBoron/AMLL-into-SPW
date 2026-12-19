use super::{attr, text, Element, Metadata};
use std::collections::{HashMap, HashSet};

pub(super) fn metadata(root: Element<'_>) -> Vec<Metadata> {
    let mut result: Vec<Metadata> = vec![];
    let mut seen = HashSet::new();
    let mut slots = HashMap::new();
    let mut add = |key: String, s: &str| {
        let s = s.trim();
        if key.trim().is_empty() || s.is_empty() || !seen.insert((key.clone(), s.to_owned())) {
            return;
        }
        let slot = *slots.entry(key.clone()).or_insert_with(|| {
            result.push(Metadata {
                key,
                values: vec![],
            });
            result.len() - 1
        });
        result[slot].values.push(s.to_owned())
    };
    add("language".into(), attr(root, "lang"));
    for n in root
        .children()
        .filter(|x| x.tag_name().name() == "head")
        .flat_map(|x| x.children())
        .filter(|x| x.tag_name().name() == "metadata")
        .flat_map(|x| x.descendants())
        .filter(roxmltree::Node::is_element)
    {
        if n.ancestors().any(|x| {
            matches!(
                x.tag_name().name(),
                "translations" | "transliterations" | "translation" | "transliteration"
            )
        }) {
            continue;
        }
        let name = n.tag_name().name();
        if name == "meta" && n.has_attribute("key") {
            add(
                attr(n, "key").into(),
                n.attribute("value").unwrap_or(&text(n)),
            );
        } else if name == "name" && n.parent().is_some_and(|p| p.tag_name().name() == "agent") {
            let id = attr(n.parent().unwrap(), "id");
            add(
                if id.is_empty() {
                    "agent".into()
                } else {
                    format!("agent:{id}")
                },
                &text(n),
            );
        } else if !n.children().any(|a| a.is_element()) && !matches!(name, "metadata" | "agent") {
            let value = text(n);
            let key = match n.tag_name().namespace() {
                Some(ns) if ns != "http://www.w3.org/ns/ttml#metadata" => n
                    .lookup_prefix(ns)
                    .map_or_else(|| name.into(), |prefix| format!("{prefix}:{name}")),
                _ => name.into(),
            };
            add(
                key,
                if value.trim().is_empty() {
                    attr(n, "value")
                } else {
                    &value
                },
            );
        }
    }
    result
}
