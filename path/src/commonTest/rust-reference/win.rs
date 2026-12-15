use std::path::Path;
fn main() {
    let inputs = ["", ".", "..", "/", "a/", "a//b", "/..", "//", "///a", "C:", "C:\\", "C:a", "\\a", "\\\\server\\share\\x", "\\\\?\\C:\\x",
        "a/b", "a\\b", "C:/x", "//server/share/x", "\\\\?\\UNC\\server\\share\\x", "\\\\?\\C:/x", "C:\\x\\", "\\\\server\\share", "\\\\server\\share\\", "C:\\..", "C:x\\y", "\\\\.\\COM3"];
    println!("| input | file_name | parent | is_absolute | has_root | components |");
    for s in inputs {
        let p = Path::new(s);
        println!("| {:?} | {:?} | {:?} | {} | {} | {:?} |", s, p.file_name(), p.parent(), p.is_absolute(), p.has_root(), p.components().collect::<Vec<_>>());
    }
    for (x, y) in [("a/b", "a//b"), ("a/b", "a\\b"), ("C:\\x", "c:\\x"), ("C:\\x", "C:/x"), ("A", "a"), ("\\\\?\\C:\\x", "C:\\x")] {
        println!("eq {:?} {:?} = {}", x, y, Path::new(x) == Path::new(y));
    }
    for (b, c) in [("C:\\x", "D:\\y"), ("C:\\x", "\\y"), ("C:\\x", "D:y"), ("C:\\x", "y"), ("C:", "y"), ("a", "/b"), ("/", "b"), ("\\\\?\\C:\\x", "a/b")] {
        println!("join {:?} + {:?} = {:?}", b, c, Path::new(b).join(c));
    }
}
