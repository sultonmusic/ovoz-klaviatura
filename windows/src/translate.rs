//! Online translation (Google Translate web service).

pub fn translate(text: &str, from: &str, to: &str) -> Result<String, String> {
    let body = ureq::get("https://translate.googleapis.com/translate_a/single")
        .query("client", "gtx")
        .query("dt", "t")
        .query("sl", from)
        .query("tl", to)
        .query("q", text)
        .set("User-Agent", "Mozilla/5.0")
        .timeout(std::time::Duration::from_secs(12))
        .call()
        .map_err(|_| "tarjima qilinmadi (internetni tekshiring)".to_string())?
        .into_string()
        .map_err(|_| "tarjima qilinmadi".to_string())?;
    let v: serde_json::Value = serde_json::from_str(&body).map_err(|_| "tarjima qilinmadi".to_string())?;
    let mut out = String::new();
    if let Some(parts) = v.get(0).and_then(|p| p.as_array()) {
        for p in parts {
            if let Some(s) = p.get(0).and_then(|s| s.as_str()) {
                out.push_str(s);
            }
        }
    }
    let out = out.trim().to_string();
    if out.is_empty() {
        Err("tarjima qilinmadi".into())
    } else {
        Ok(out)
    }
}
