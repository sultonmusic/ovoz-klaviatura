//! The languages, the same as on the phone keyboard.

pub struct Lang {
    pub id: &'static str,
    pub label: &'static str,
    pub pack: &'static str,
    pub code: &'static str,
}

pub const LANGS: &[Lang] = &[
    Lang { id: "UZ_LATN", label: "O‘zbekcha", pack: "uz.tzf", code: "uz-Latn" },
    Lang { id: "UZ_CYRL", label: "Ўзбекча", pack: "uz.tzf", code: "uz-Cyrl" },
    Lang { id: "TG", label: "Тоҷикӣ", pack: "tg.tzf", code: "tg" },
    Lang { id: "RU", label: "Русский", pack: "en-ru-uk.tzf", code: "ru" },
    Lang { id: "EN", label: "English", pack: "en-ru-uk.tzf", code: "en" },
];

/// Translation targets: code, short label. "" = off.
pub const TARGETS: &[(&str, &str)] = &[("", "Yo‘q"), ("en", "EN"), ("ru", "RU"), ("uz", "UZ"), ("tg", "TJ")];

pub fn index_of(id: &str) -> usize {
    LANGS.iter().position(|l| l.id == id).unwrap_or(0)
}

pub fn base_code(l: &Lang) -> &'static str {
    &l.code[..2]
}

pub fn target_label(code: &str) -> &'static str {
    TARGETS.iter().find(|t| t.0 == code).map(|t| t.1).unwrap_or("Yo‘q")
}
