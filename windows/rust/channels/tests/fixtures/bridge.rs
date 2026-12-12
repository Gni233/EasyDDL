//! Offline test double, compiled only into a private test directory.
//! Never enumerates applications, opens clients or accesses OS notifications.
use std::{
    env, fs,
    io::{Read, Write},
    process::ExitCode,
    time::Duration,
};

fn main() -> ExitCode {
    let mut args = env::args().skip(1);
    let Some(command) = args.next() else {
        return ExitCode::from(2);
    };
    if !matches!(
        command.as_str(),
        "watch"
            | "notification-snapshot"
            | "notification-app-snapshot"
            | "wechat-history"
            | "qq-history"
            | "chat-open"
    ) {
        return ExitCode::from(2);
    }
    let exe = env::current_exe().unwrap();
    let dir = exe.parent().unwrap();
    let file = |ext: &str| dir.join(format!("{command}.{ext}"));
    let mut input = Vec::new();
    std::io::stdin().read_to_end(&mut input).unwrap();
    fs::write(file("input"), input).unwrap();
    fs::write(file("args"), args.collect::<Vec<_>>().join("\n")).unwrap();
    let delay = fs::read_to_string(file("delay"))
        .ok()
        .and_then(|v| v.trim().parse::<u64>().ok());
    let code = fs::read_to_string(file("exit"))
        .ok()
        .and_then(|v| v.trim().parse::<u8>().ok());
    if let Some(delay) = delay {
        std::thread::sleep(Duration::from_millis(delay.min(30_000)));
    }
    if let Ok(output) = fs::read(file("out")) {
        let mut stdout = std::io::stdout().lock();
        let _ = stdout.write_all(&output);
        let _ = stdout.flush();
    }
    if command == "watch" && code.is_none() {
        std::thread::sleep(Duration::from_secs(30));
    }
    ExitCode::from(code.unwrap_or(0))
}
