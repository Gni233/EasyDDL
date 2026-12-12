//! EasyDDL's Windows chat history bridge.

macro_rules! pattern {
    ($literal:literal) => {{
        static RE: std::sync::LazyLock<regex::Regex> =
            std::sync::LazyLock::new(|| regex::Regex::new($literal).expect("constant regex"));
        &*RE
    }};
}

mod cancel;
mod dates;
#[cfg(test)]
mod fixtures;
mod native;
mod protocol;
mod qq;
mod scope;
mod screen;
mod wechat;

pub use cancel::cancel_scan;

use protocol::{Client, Command, State, Wire};

fn terminal(client: Client, state: State) -> i32 {
    let mut output = std::io::stdout().lock();
    let _ = Wire::new(client, &mut output).state(state);
    i32::from(state == State::Error)
}

/// Dispatch the original Windows bridge command line, with the command in
/// args[0]. Unknown commands belong to other bridge modules and return None.
/// Run history requests as child processes with UTF-8 stdout redirected to
/// the intake worker. Only chat-open may launch an installed messaging app.
pub fn run(args: &[String]) -> Option<i32> {
    let command = Command::parse(args)?;
    let history = match &command {
        Command::Invalid => return Some(2),
        Command::Malformed(client) => return Some(terminal(*client, State::Error)),
        Command::History(job) => Some(job.client),
        Command::Open(_) => None,
    };
    // The caller may already have an STA or MTA. A fresh thread keeps the
    // shell's STA and the automation/OCR MTA independent of the host UI.
    let worker = std::thread::Builder::new()
        .name("EasyDDL chat bridge".into())
        .spawn(move || match command {
            Command::Open(client) => native::open(client),
            Command::History(job) => {
                let mut output = std::io::stdout().lock();
                let mut wire = Wire::new(job.client, &mut output);
                match native::history(&job, &mut wire).and_then(|summary| wire.finish(summary)) {
                    Ok(()) => 0,
                    Err(state) => {
                        let _ = wire.state(state);
                        i32::from(state == State::Error)
                    }
                }
            }
            Command::Invalid | Command::Malformed(_) => 2,
        });
    Some(
        worker
            .ok()
            .and_then(|child| child.join().ok())
            .unwrap_or_else(|| history.map_or(1, |client| terminal(client, State::Error))),
    )
}
