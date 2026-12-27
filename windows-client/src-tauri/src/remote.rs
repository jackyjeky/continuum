use enigo::{Axis, Button, Coordinate, Direction, Enigo, Key, Keyboard, Mouse, Settings};
use tokio::sync::mpsc;
use tracing::{debug, info, warn};

use crate::state::RemoteInputCommand;

pub fn spawn_remote_worker() -> mpsc::UnboundedSender<RemoteInputCommand> {
    let (tx, mut rx) = mpsc::unbounded_channel::<RemoteInputCommand>();
    std::thread::Builder::new()
        .name("continuum-remote-input".to_string())
        .spawn(move || {
            // Initialize lazily so headless environments (CI / tests) never fail on startup.
            let mut enigo_opt: Option<Enigo> = None;

            while let Some(cmd) = rx.blocking_recv() {
                match cmd {
                    RemoteInputCommand::Power { command } => {
                        execute_power_command(&command);
                    }
                    other => {
                        if enigo_opt.is_none() {
                            match Enigo::new(&Settings::default()) {
                                Ok(instance) => enigo_opt = Some(instance),
                                Err(err) => {
                                    warn!("Failed to initialize Enigo input controller: {err}");
                                    continue;
                                }
                            }
                        }
                        if let Some(enigo) = enigo_opt.as_mut() {
                            execute_input_command(enigo, other);
                        }
                    }
                }
            }
        })
        .expect("spawn remote input worker");
    tx
}

fn execute_input_command(enigo: &mut Enigo, cmd: RemoteInputCommand) {
    match cmd {
        RemoteInputCommand::MouseMove {
            dx,
            dy,
            sensitivity,
        } => {
            let scaled_x = (dx * sensitivity).round() as i32;
            let scaled_y = (dy * sensitivity).round() as i32;
            if scaled_x != 0 || scaled_y != 0 {
                let _ = enigo.move_mouse(scaled_x, scaled_y, Coordinate::Rel);
            }
        }
        RemoteInputCommand::MouseClick { button, action } => {
            let btn = match button.as_str() {
                "right" => Button::Right,
                "middle" => Button::Middle,
                _ => Button::Left,
            };
            match action.as_str() {
                "doubleClick" => {
                    let _ = enigo.button(btn, Direction::Click);
                    let _ = enigo.button(btn, Direction::Click);
                }
                "press" => {
                    let _ = enigo.button(btn, Direction::Press);
                }
                "release" => {
                    let _ = enigo.button(btn, Direction::Release);
                }
                _ => {
                    let _ = enigo.button(btn, Direction::Click);
                }
            }
        }
        RemoteInputCommand::Scroll { dx, dy, natural } => {
            let sign = if natural { -1.0 } else { 1.0 };
            let sy = (dy * sign / 10.0).round() as i32;
            let sx = (dx * sign / 10.0).round() as i32;
            if sy != 0 {
                let _ = enigo.scroll(sy, Axis::Vertical);
            }
            if sx != 0 {
                let _ = enigo.scroll(sx, Axis::Horizontal);
            }
        }
        RemoteInputCommand::Key {
            key,
            modifiers,
            action,
        } => {
            let Some(primary) = map_key_name(&key) else {
                debug!("Unknown remote key ignored: {key}");
                return;
            };
            let mod_keys: Vec<Key> = modifiers
                .iter()
                .filter_map(|m| map_modifier(m))
                .collect();

            match action.as_str() {
                "press" => {
                    for mk in &mod_keys {
                        let _ = enigo.key(*mk, Direction::Press);
                    }
                    let _ = enigo.key(primary, Direction::Press);
                }
                "release" => {
                    let _ = enigo.key(primary, Direction::Release);
                    for mk in mod_keys.iter().rev() {
                        let _ = enigo.key(*mk, Direction::Release);
                    }
                }
                _ => {
                    for mk in &mod_keys {
                        let _ = enigo.key(*mk, Direction::Press);
                    }
                    let _ = enigo.key(primary, Direction::Click);
                    for mk in mod_keys.iter().rev() {
                        let _ = enigo.key(*mk, Direction::Release);
                    }
                }
            }
        }
        RemoteInputCommand::Text { text } => {
            if !text.is_empty() {
                let _ = enigo.text(&text);
            }
        }
        RemoteInputCommand::Media { command } => {
            let key = match command.as_str() {
                "playPause" => Some(Key::MediaPlayPause),
                "next" => Some(Key::MediaNextTrack),
                "previous" => Some(Key::MediaPrevTrack),
                "volumeUp" => Some(Key::VolumeUp),
                "volumeDown" => Some(Key::VolumeDown),
                "mute" => Some(Key::VolumeMute),
                _ => None,
            };
            if let Some(k) = key {
                let _ = enigo.key(k, Direction::Click);
            } else {
                debug!("Unknown media command ignored: {command}");
            }
        }
        RemoteInputCommand::Power { .. } => {}
    }
}

fn map_modifier(name: &str) -> Option<Key> {
    match name.to_ascii_lowercase().as_str() {
        "ctrl" | "control" => Some(Key::Control),
        "shift" => Some(Key::Shift),
        "alt" | "option" => Some(Key::Alt),
        "meta" | "win" | "windows" | "super" | "cmd" | "command" => Some(Key::Meta),
        _ => None,
    }
}

fn map_key_name(name: &str) -> Option<Key> {
    match name.to_ascii_lowercase().as_str() {
        "return" | "enter" => Some(Key::Return),
        "backspace" => Some(Key::Backspace),
        "delete" | "del" => Some(Key::Delete),
        "tab" => Some(Key::Tab),
        "escape" | "esc" => Some(Key::Escape),
        "space" | " " => Some(Key::Space),
        "up" | "arrowup" => Some(Key::UpArrow),
        "down" | "arrowdown" => Some(Key::DownArrow),
        "left" | "arrowleft" => Some(Key::LeftArrow),
        "right" | "arrowright" => Some(Key::RightArrow),
        "home" => Some(Key::Home),
        "end" => Some(Key::End),
        "pageup" => Some(Key::PageUp),
        "pagedown" => Some(Key::PageDown),
        "capslock" => Some(Key::CapsLock),
        "win" | "windows" | "meta" | "super" => Some(Key::Meta),
        "f1" => Some(Key::F1),
        "f2" => Some(Key::F2),
        "f3" => Some(Key::F3),
        "f4" => Some(Key::F4),
        "f5" => Some(Key::F5),
        "f6" => Some(Key::F6),
        "f7" => Some(Key::F7),
        "f8" => Some(Key::F8),
        "f9" => Some(Key::F9),
        "f10" => Some(Key::F10),
        "f11" => Some(Key::F11),
        "f12" => Some(Key::F12),
        other => {
            let mut chars = other.chars();
            let first = chars.next()?;
            if chars.next().is_none() {
                // Preserve original casing for single character
                name.chars().next().map(Key::Unicode)
            } else {
                let _ = first;
                None
            }
        }
    }
}

pub fn execute_power_command(command: &str) {
    match command {
        "lock" => {
            info!("Executing remote power command: lock");
            #[cfg(target_os = "windows")]
            {
                let _ = std::process::Command::new("rundll32.exe")
                    .args(["user32.dll,LockWorkStation"])
                    .spawn();
            }
            #[cfg(not(target_os = "windows"))]
            {
                info!("Remote 'lock' is a no-op on non-Windows hosts.");
            }
        }
        "sleep" => {
            info!("Executing remote power command: sleep");
            #[cfg(target_os = "windows")]
            {
                let _ = std::process::Command::new("rundll32.exe")
                    .args(["powrprof.dll,SetSuspendState", "0,1,0"])
                    .spawn();
            }
            #[cfg(not(target_os = "windows"))]
            {
                info!("Remote 'sleep' is a no-op on non-Windows hosts.");
            }
        }
        other => {
            warn!("Ignored unsupported power command: {other}");
        }
    }
}
