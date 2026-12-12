#![cfg_attr(not(test), windows_subsystem = "windows")]
//! Each external integration runs only on demand, in its own process. Stdin
//! carries private input. Never echo it, or any command arguments, on failure.
use sha2::{Digest, Sha256};
use std::{
    io::{self, Write},
    path::Path,
    process::ExitCode,
};

fn matching_scripts(dir: &Path) -> bool {
    let sums = include_str!(concat!(env!("OUT_DIR"), "/scripts.sha256"));
    sums.lines().all(|line| {
        let Some((expected, name)) = line.split_once("  ") else {
            return false;
        };
        let Ok(file) = std::fs::File::open(dir.join(name)) else {
            return false;
        };
        let mut hasher = Sha256::new();
        io::copy(&mut io::Read::take(file, 2 * 1024 * 1024), &mut hasher).is_ok()
            && format!("{:x}", hasher.finalize()) == expected
    }) && sums.lines().count() == 5
}

fn dispatch(args: &[String]) -> i32 {
    if matches!(
        args.first().map(String::as_str),
        Some(
            "chaoxing" | "assignment" | "assignment-content" | "assignment-inline" | "course-media"
        )
    ) && !std::env::current_exe()
        .ok()
        .as_deref()
        .and_then(Path::parent)
        .is_some_and(matching_scripts)
    {
        error(args);
        return 1;
    }
    easyddl_osbridge::run(args)
        .or_else(|| easyddl_browser::run(args))
        .or_else(|| easyddl_coursebridge::run(args))
        .or_else(|| easyddl_editorbridge::run(args))
        .or_else(|| easyddl_mediabridge::run(args))
        .or_else(|| easyddl_chatbridge::run(args))
        .unwrap_or(2)
}

fn error(args: &[String]) {
    let message = match args.first().map(String::as_str) {
        Some("chaoxing") => "CHAO_ERROR",
        Some("assignment" | "assignment-inline") => "WORK_ERROR",
        Some("wechat-history") => "WECHAT_STATE\tERROR",
        Some("qq-history") => "QQ_STATE\tERROR",
        Some("watch" | "notification-snapshot" | "notification-app-snapshot") => {
            "STATE\tERROR\tBRIDGE"
        }
        _ => return,
    };
    let _ = writeln!(io::stdout().lock(), "{message}");
}

fn main() -> ExitCode {
    std::panic::set_hook(Box::new(|_| {}));
    let Ok(args) = std::env::args_os()
        .skip(1)
        .map(|s| s.into_string())
        .collect::<Result<Vec<_>, _>>()
    else {
        return ExitCode::from(2);
    };
    let code = std::panic::catch_unwind(|| dispatch(&args)).unwrap_or_else(|_| {
        error(&args);
        1
    });
    let _ = io::stdout().flush();
    ExitCode::from(u8::try_from(code).unwrap_or(1))
}

#[cfg(test)]
mod tests {
    use super::*;
    #[test]
    fn embedded_assets_match_the_release_sources() {
        assert!(matching_scripts(
            Path::new(env!("CARGO_MANIFEST_DIR"))
                .join("../../../core/src/main/assets")
                .as_path()
        ));
        assert!(!matching_scripts(Path::new(env!("CARGO_MANIFEST_DIR"))));
    }
    #[test]
    fn unknown_command_never_opens_a_window() {
        assert_eq!(dispatch(&["not-a-command".to_owned()]), 2);
    }
}
