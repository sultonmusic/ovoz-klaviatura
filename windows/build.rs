fn main() {
    if std::env::var("CARGO_CFG_TARGET_OS").as_deref() == Ok("windows") {
        let mut res = winresource::WindowsResource::new();
        res.set_icon_with_id("icon.ico", "1");
        res.set("FileDescription", "Ovoz Klaviatura");
        res.set("ProductName", "Ovoz Klaviatura");
        res.compile().expect("resources");
    }
}
