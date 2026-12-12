//! Offline release gate. This executable stays in Cargo's target directory.
use std::{env, path::PathBuf, process::ExitCode};

fn main() -> ExitCode {
    let mut args = env::args_os().skip(1);
    let Some(path) = args.next().map(PathBuf::from) else {
        return ExitCode::FAILURE;
    };
    if args.next().is_none()
        && path.is_absolute()
        && easyddl_updates::verify_staged_signature(&path)
    {
        ExitCode::SUCCESS
    } else {
        ExitCode::FAILURE
    }
}
