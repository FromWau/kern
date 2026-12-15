#![feature(normalize_lexically)]
use std::path::Path;
fn main() { for s in ["a/b/../c", "a/./b/", "../a", "a/../..", "/..", "/a/../..", "./a", ""] { println!("{:10?} -> {:?}", s, Path::new(s).normalize_lexically()); } }
