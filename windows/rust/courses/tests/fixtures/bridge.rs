//! Offline pipe peer compiled by the course-client unit test.
//! Reads only the synthetic profile's script and never opens a browser.
use std::{
    env, fs,
    io::{self, BufRead, Write},
    path::Path,
};

fn main() {
    let argv: Vec<_> = env::args().skip(1).collect();
    let mode = &argv[0];
    let profile = match mode.as_str() {
        "chaoxing" | "course-media" => &argv[2],
        "assignment" | "assignment-inline" | "assignment-content" => &argv[1],
        _ => panic!("unexpected command"),
    };
    let profile = Path::new(profile);
    assert_eq!(profile.file_name().unwrap(), "chaoxing-webview");
    let root = profile.parent().unwrap();
    let source = fs::read_to_string(root.join("script.txt")).unwrap();
    fs::write(root.join("args.txt"), argv.join("\n")).unwrap();
    let mut replies = io::stdin().lock().lines();
    for line in source.lines() {
        if let Some(output) = line.strip_prefix('>') {
            println!("{output}");
            io::stdout().flush().unwrap();
        } else if let Some(expected) = line.strip_prefix('<') {
            let command = replies.next().expect("missing acknowledgement").unwrap();
            assert_eq!(command, expected);
        } else if let Some(file) = line.strip_prefix('+') {
            assert!(root.join(file).is_file());
        } else if let Some(file) = line.strip_prefix('-') {
            assert!(!root.join(file).exists());
        } else if let Some(value) = line.strip_prefix('=') {
            assert_eq!(mode,"course-media");
            assert!(env::var("EASYDDL_MEDIA_PARENT_PID").unwrap().parse::<u32>().unwrap()>0);
            let path=Path::new(&argv[4]);
            assert!(!path.exists());
            fs::write(path,value).unwrap();
            fs::write(path.with_extension("crdownload"),"partial").unwrap();
        } else if line=="race" {
            fs::write(root.join("save.pdf"),"unrelated").unwrap();
        } else if line=="eof" {
            assert!(replies.next().is_none());
        } else if line=="fail" {
            std::process::exit(3);
        } else {
            panic!("unexpected directive");
        }
    }
    fs::write(root.join("done"),"ok").unwrap();
}
