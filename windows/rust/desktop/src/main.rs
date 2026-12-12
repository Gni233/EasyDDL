#![cfg_attr(not(test), windows_subsystem = "windows")]

mod agenda;
mod application;
mod dialogs;
mod dock;
mod guide;
mod health;
mod intake;
mod preferences;
mod view;

fn main() {
    if let Err(message) = application::run() {
        if !cfg!(feature = "isolated-qa") {
            easyddl_frame::show_error(0, &message);
        }
        std::process::exit(1);
    }
}
