#![feature(normalize_lexically, path_trailing_sep)]
// Reference outputs for kern:path, per flavour: built for x86_64-unknown-linux-gnu (POSIX) and
// x86_64-pc-windows-gnu run under Wine (Windows; path parsing makes no OS call).
// Regenerate: `rustc +nightly ext.rs && ./ext > ext-linux.out`; for ext-windows.out add
// `--target x86_64-pc-windows-gnu` and run `wine ext.exe`.
use std::path::{Path, PathBuf};

fn q(s: &str) {
    let p = Path::new(s);
    println!("q {:?} name={:?} parent={:?} stem={:?} ext={:?} abs={} root={} trail={} comps={:?} ancestors={:?} norm={:?}",
        s, p.file_name(), p.parent(), p.file_stem(), p.extension(), p.is_absolute(), p.has_root(),
        p.has_trailing_sep(), p.components().collect::<Vec<_>>(), p.ancestors().collect::<Vec<_>>(),
        p.normalize_lexically().ok());
}

fn main() {
    let unix = ["", ".", "..", "/", "a/", "a//b", "a/./b", "a/../b", "/..", "a", "/a/b/", "//", "///a", "a/b//",
        "./a", "a/.", "a/b/..", "/../a", "foo.", ".bashrc", "a.tar.gz", "a/b/.", "a.b/c", "...", "a/.d",
        "a/../..", "a/b/../c", "./a/b", "C:", "C:\\", "C:a", "\\a", "a\\b", "C:/x", "//server/share/x"];
    let win = ["\\\\server\\share\\x", "\\\\?\\C:\\x", "\\\\?\\UNC\\server\\share\\x", "\\\\?\\C:/x", "C:\\x\\",
        "\\\\server\\share", "\\\\server\\share\\", "C:\\..", "C:x\\y", "\\\\.\\COM3", "c:\\x", "C:\\a.tar.gz",
        "C:..", "\\\\?\\C:\\x\\..", "\\\\?\\pictures\\a", "\\\\.\\COM3\\x", "\\\\server", "C:\\x\\..\\..", "\\..\\a", "a/b", "C:\\x\\y", "C:\\x\\\\y", "c:\\X", "a\\b\\", "/c:/x"];
    for s in unix.iter().chain(win.iter()) { q(s); }

    let pairs = [("a/b", "a//b"), ("a/b", "a/b/"), ("a/b", "a/./b"), ("a/b", "./a/b"), ("a/b/.", "a/b"), ("A", "a"),
        ("a/b/..", "a"), ("//a", "/a"), ("a/b", "a\\b"), ("C:\\x", "c:\\x"), ("C:\\x", "C:/x"), ("C:\\x", "c:/x"),
        ("\\\\?\\C:\\x", "C:\\x"), ("a/b", "a.b"), ("/a", "a"), ("a", "b"), ("a", "a/b"), ("./a", "a"), ("../a", "a"),
        ("C:\\x", "\\x"), ("C:\\x", "D:\\x"), ("\\\\?\\c:\\x", "\\\\?\\C:\\x")];
    for (x, y) in pairs {
        println!("eq {:?} {:?} = {} cmp={:?}", x, y, Path::new(x) == Path::new(y), Path::new(x).cmp(Path::new(y)));
    }

    let prefixes = [("/a/b/c", "/a"), ("/ab", "/a"), ("a/b", "a/./"), ("/a/../b", "/a"), ("a", "/a"), ("/a", "a"),
        ("/a/b", "/a/b"), ("a/b/c", "a/b/"), ("a/b", ""), ("", ""), ("./a/b", "a"), ("a/b", "."),
        ("C:\\x\\y", "c:\\x"), ("C:\\x\\y", "C:"), ("C:\\x\\y", "C:\\"), ("\\\\?\\C:\\x\\y", "C:\\x"), ("C:x", "C:")];
    for (p, b) in prefixes {
        println!("strip {:?} - {:?} = {:?} starts={}", p, b, Path::new(p).strip_prefix(b).ok(), Path::new(p).starts_with(b));
    }
    let suffixes = [("/a/b/c", "b/c"), ("/a/b/c", "/a/b/c"), ("/a/bc", "c"), ("a/b", "/a/b"), ("a/b/", "b"), ("a/b", ""),
        ("C:\\x\\y", "x/y"), ("C:\\x\\y", "c:\\x\\y")];
    for (p, c) in suffixes {
        println!("ends {:?} with {:?} = {}", p, c, Path::new(p).ends_with(c));
    }

    let joins = [("/a", "/b"), ("a", "/b"), ("a/", "b"), ("", "b"), ("a", ""), ("a", ".."), ("/", "b"), ("a/b", "./c"),
        ("a", "b/"), ("", ""), ("a//", "b"), ("a\\", "b"),
        ("C:\\x", "D:\\y"), ("C:\\x", "\\y"), ("C:\\x", "D:y"), ("C:\\x", "y"), ("C:", "y"), ("C:\\", "y"),
        ("\\\\?\\C:\\x", "a/b"), ("\\\\server\\share", "x"), ("C:", "\\y"), ("C:x", "D:\\y"), ("C:x", "C:y"),
        ("\\x", "C:y"), ("\\\\?\\C:\\x", ".."), ("\\\\?\\C:\\x", "."), ("\\\\.\\COM3", "x")];
    for (b, c) in joins {
        println!("join {:?} + {:?} = {:?}", b, c, Path::new(b).join(c));
    }

    let names = [("a/b", "c"), ("a/b/", "c"), ("/", "c"), ("", "c"), ("a/..", "c"), ("a/.", "c"), ("a", "c"),
        ("C:\\x", "y"), ("C:", "y"), ("a/b", "")];
    for (p, n) in names {
        println!("with_name {:?} {:?} = {:?}", p, n, Path::new(p).with_file_name(n));
    }
    let exts = [("a/b.txt", "md"), ("a/b.txt", ""), ("a/b", "md"), (".bashrc", "x"), ("foo.", "x"), ("a/b.tar.gz", "zip"),
        ("/", "x"), ("a/b/", "x"), ("", "x"), ("a/..", "x"), ("a/b", ""), ("a.b/c", "x")];
    for (p, e) in exts {
        println!("with_ext {:?} {:?} = {:?}", p, e, Path::new(p).with_extension(e));
    }

    let mut pb = PathBuf::from("a/b");
    pb.push("/c");
    println!("push abs = {:?}", pb);
    enc();
}

#[cfg(unix)]
fn enc() {
    use std::ffi::OsStr;
    use std::os::unix::ffi::OsStrExt;
    for b in [&b"caf\xe9"[..], &b"x\xed\xa0\x80y"[..], &b"\xf0\x9f\x98\x80"[..], &b"a\xc3"[..], &b"\xe2\x82"[..]] {
        let o = OsStr::from_bytes(b);
        println!("enc {:x?} to_str={:?} lossy={:?} debug={:?}", b, o.to_str(), o.to_string_lossy(), Path::new(o));
    }
    println!("enc debug /tmp/caf\\xE9.txt = {:?}", Path::new(OsStr::from_bytes(b"/tmp/caf\xe9.txt")));
}

#[cfg(windows)]
fn enc() {
    use std::ffi::OsString;
    use std::os::windows::ffi::{OsStrExt, OsStringExt};
    for w in [&[0x78u16, 0xD800, 0x79][..], &[0xDC00][..], &[0xD83D, 0xDE00][..], &[0xD800, 0xDC00][..], &[0xDBFF, 0xD800][..]] {
        let o = OsString::from_wide(w);
        println!("enc {:x?} bytes={:x?} to_str={:?} lossy={:?} debug={:?} back={:x?}", w, o.as_encoded_bytes(), o.to_str(),
            o.to_string_lossy(), Path::new(&o), o.encode_wide().collect::<Vec<_>>());
    }
    // Two surrogate halves pushed one after the other.
    let mut j = OsString::from_wide(&[0xD83D]);
    j.push(OsString::from_wide(&[0xDE00]));
    println!("enc push halves bytes={:x?} to_str={:?}", j.as_encoded_bytes(), j.to_str());
}
