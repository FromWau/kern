use std::path::Path;
fn main() {
    for (b, c) in [("a", ""), ("a/", "b"), ("", "b"), ("/a", "/b"), ("C:\\", "y"), ("C:\\x", "\\y")] {
        println!("join {:?} + {:?} = {:?}", b, c, Path::new(b).join(c));
    }
}
