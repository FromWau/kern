use std::path::{Path, PathBuf};
fn main() {
    let inputs = ["", ".", "..", "/", "a/", "a//b", "a/./b", "a/../b", "/..", "a", "/a/b/", "//", "///a", "a/b//", "./a", "a/.",
        "C:", "C:\\", "C:a", "\\a", "a\\b", "C:/x", "//server/share/x"];
    println!("| input | display | file_name | parent | is_absolute | has_root | components |");
    for s in inputs {
        let p = Path::new(s);
        println!("| {:?} | {:?} | {:?} | {:?} | {} | {} | {:?} |", s, p.display().to_string(), p.file_name(), p.parent(), p.is_absolute(), p.has_root(), p.components().collect::<Vec<_>>());
    }
    for (x, y) in [("a/b", "a//b"), ("a/b", "a/b/"), ("a/b", "a/./b"), ("a/b", "./a/b"), ("a/b/.", "a/b"), ("A", "a")] {
        println!("eq {:?} {:?} = {}", x, y, Path::new(x) == Path::new(y));
    }
    for (b, c) in [("/a", "/b"), ("a", "/b"), ("a/", "b"), ("", "b"), ("a", ""), ("a", ".."), ("/", "b")] {
        println!("join {:?} + {:?} = {:?}", b, c, Path::new(b).join(c));
    }
    let mut pb = PathBuf::from("a/b"); pb.push("/c"); println!("push abs: {:?}", pb);
    println!("ends_with sep kept: {:?}", PathBuf::from("a/").as_os_str());
    use std::os::unix::ffi::OsStrExt;
    let raw = std::ffi::OsStr::from_bytes(b"caf\xe9");
    println!("non-utf8 to_str={:?} lossy={:?}", Path::new(raw).to_str(), Path::new(raw).to_string_lossy());
}
