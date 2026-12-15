use std::path::Path;
fn main() {
    println!("strip /a - '' = {:?}", Path::new("/a").strip_prefix(""));
    println!("strip a/ - a = {:?}", Path::new("a/").strip_prefix("a"));
    println!("join a + '' then name: {:?}", Path::new("a").join("").file_name());
    println!("with_name a/b x/y = {:?}", Path::new("a/b").with_file_name("x/y"));
    println!("with_name a/b /etc = {:?}", Path::new("a/b").with_file_name("/etc"));
}
