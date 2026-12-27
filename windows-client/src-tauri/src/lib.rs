pub mod clipboard;
pub mod commands;
pub mod ios_photos;
pub mod mdns;
pub mod protocol;
pub mod remote;
pub mod server;
pub mod state;
pub mod transfers;

use std::net::SocketAddr;
use std::sync::Arc;

use tauri::menu::{Menu, MenuItem};
use tauri::tray::{MouseButton, MouseButtonState, TrayIconBuilder, TrayIconEvent};
use tauri::{Manager, WindowEvent};
use tokio::sync::Mutex;
use tracing::{error, info, warn};

use crate::clipboard::spawn_clipboard_watcher;
use crate::mdns::MdnsHandle;
use crate::protocol::WsMessage;
use crate::remote::spawn_remote_worker;
use crate::server::build_router;
use crate::state::AppState;

pub fn run() {
    let _ = tracing_subscriber::fmt()
        .with_env_filter(
            tracing_subscriber::EnvFilter::try_from_default_env()
                .unwrap_or_else(|_| "continuum=info,tower_http=warn".into()),
        )
        .try_init();

    let data_dir = dirs::config_dir()
        .unwrap_or_else(std::env::temp_dir)
        .join("Continuum");
    let app_state = AppState::new(data_dir);

    let remote_tx = spawn_remote_worker();
    if let Ok(mut guard) = app_state.remote_tx.try_write() {
        *guard = Some(remote_tx);
    }

    let mdns_slot: Arc<Mutex<Option<MdnsHandle>>> = Arc::new(Mutex::new(None));
    let state_for_setup = app_state.clone();
    let mdns_for_setup = mdns_slot.clone();
    let state_for_close = app_state.clone();

    tauri::Builder::default()
        .plugin(tauri_plugin_opener::init())
        .plugin(tauri_plugin_dialog::init())
        .plugin(tauri_plugin_notification::init())
        .manage(app_state)
        .setup(move |app| {
            let handle = app.handle().clone();
            let s = state_for_setup.clone();
            let mdns_holder = mdns_for_setup.clone();

            // Store AppHandle for server event emissions and start LAN services
            tauri::async_runtime::spawn(async move {
                *s.app_handle.write().await = Some(handle);
                spawn_clipboard_watcher(s.clone());
                let reaper_state = s.clone();
                tokio::spawn(async move {
                    let mut ticker = tokio::time::interval(std::time::Duration::from_secs(10));
                    loop {
                        ticker.tick().await;
                        let _ = reaper_state
                            .reap_stale_transfers(
                                std::time::Duration::from_secs(45),
                                std::time::Duration::from_secs(90),
                            )
                            .await;
                    }
                });
                start_lan_services(s, mdns_holder).await;
            });

            // Build macOS-style System Tray menu
            let open_item = MenuItem::with_id(app, "open", "Open Continuum", true, None::<&str>)?;
            let clip_item = MenuItem::with_id(
                app,
                "push_clip",
                "Push Clipboard to Phone",
                true,
                None::<&str>,
            )?;
            let quit_item = MenuItem::with_id(app, "quit", "Quit Continuum", true, None::<&str>)?;
            let tray_menu = Menu::with_items(app, &[&open_item, &clip_item, &quit_item])?;

            let mut tray_builder = TrayIconBuilder::new()
                .menu(&tray_menu)
                .tooltip("Continuum — Phone Companion")
                .on_menu_event(|app, event| match event.id.as_ref() {
                    "open" => {
                        if let Some(win) = app.get_webview_window("main") {
                            let _ = win.show();
                            let _ = win.set_focus();
                        }
                    }
                    "push_clip" => {
                        let st = app.state::<AppState>().inner().clone();
                        tauri::async_runtime::spawn(async move {
                            let pc_name = st.settings.read().await.pc_name.clone();
                            if let Ok(Ok(payload)) = tokio::task::spawn_blocking(move || {
                                crate::clipboard::read_system_clipboard(&pc_name)
                            })
                            .await
                            {
                                let _ = st
                                    .send_ws(WsMessage::ClipboardSync {
                                        kind: payload.kind,
                                        text: payload.text,
                                        image_base64: payload.image_base64,
                                        mime_type: payload.mime_type,
                                        timestamp: crate::protocol::now_unix_ms(),
                                        source: st.settings.read().await.pc_name.clone(),
                                    })
                                    .await;
                            }
                        });
                    }
                    "quit" => {
                        app.exit(0);
                    }
                    _ => {}
                })
                .on_tray_icon_event(|tray, event| {
                    if let TrayIconEvent::Click {
                        button: MouseButton::Left,
                        button_state: MouseButtonState::Up,
                        ..
                    } = event
                    {
                        if let Some(win) = tray.app_handle().get_webview_window("main") {
                            let _ = win.show();
                            let _ = win.set_focus();
                        }
                    }
                });

            if let Some(icon) = app.default_window_icon() {
                tray_builder = tray_builder.icon(icon.clone());
            }
            let _ = tray_builder.build(app)?;

            Ok(())
        })
        .on_window_event(move |window, event| {
            if let WindowEvent::CloseRequested { api, .. } = event {
                let minimize = state_for_close
                    .settings
                    .try_read()
                    .map(|s| s.minimize_to_tray)
                    .unwrap_or(true);
                if minimize {
                    api.prevent_close();
                    let _ = window.hide();
                }
            }
        })
        .invoke_handler(tauri::generate_handler![
            commands::get_bootstrap_state,
            commands::refresh_pairing_code,
            commands::unpair_device,
            commands::update_settings,
            commands::pick_download_folder,
            commands::get_ios_albums,
            commands::get_ios_assets,
            commands::download_ios_asset,
            commands::download_ios_assets_batch,
            commands::offer_files_to_iphone,
            commands::pick_and_send_files,
            commands::pick_and_send_folder,
            commands::cancel_transfer,
            commands::reveal_in_folder,
            commands::push_clipboard_to_iphone,
            commands::pull_clipboard_from_iphone,
            commands::send_url_to_iphone,
            commands::get_remote_stats,
            commands::trigger_local_media_test,
            commands::get_chat_messages,
            commands::send_chat_message,
            commands::pick_chat_attachments,
            commands::clear_chat_history,
            commands::get_notifications,
            commands::reply_notification,
            commands::dismiss_notification,
            commands::request_notifications_sync,
            commands::get_sms_threads,
            commands::get_sms_messages,
            commands::request_sms_threads,
            commands::request_sms_messages,
            commands::send_sms,
            commands::get_mirror_state,
            commands::start_screen_mirror,
            commands::stop_screen_mirror,
            commands::send_mirror_touch,
            commands::send_mirror_key,
            commands::send_mirror_text,
        ])
        .run(tauri::generate_context!())
        .expect("error while running Continuum");
}

async fn start_lan_services(state: AppState, mdns_holder: Arc<Mutex<Option<MdnsHandle>>>) {
    let desired_port = state.settings.read().await.port;
    let bind_addr = SocketAddr::from(([0, 0, 0, 0], desired_port));

    let listener = match tokio::net::TcpListener::bind(bind_addr).await {
        Ok(l) => l,
        Err(e) => {
            warn!("Port {desired_port} unavailable ({e}), falling back to ephemeral port");
            match tokio::net::TcpListener::bind(SocketAddr::from(([0, 0, 0, 0], 0))).await {
                Ok(l) => l,
                Err(err) => {
                    error!("Fatal: could not bind LAN server socket: {err}");
                    return;
                }
            }
        }
    };

    let bound_port = listener.local_addr().map(|a| a.port()).unwrap_or(desired_port);
    *state.server_port.write().await = bound_port;
    info!("Continuum LAN server listening on 0.0.0.0:{bound_port}");

    let pc_name = state.settings.read().await.pc_name.clone();
    match MdnsHandle::register(&state.pc_id, &pc_name, bound_port) {
        Ok(handle) => {
            *state.mdns_active.write().await = true;
            *mdns_holder.lock().await = Some(handle);
        }
        Err(e) => {
            warn!("mDNS advertising disabled ({e}); manual IP/QR pairing remains available.");
            *state.mdns_active.write().await = false;
        }
    }

    let router = build_router(state.clone());
    if let Err(e) = axum::serve(
        listener,
        router.into_make_service_with_connect_info::<SocketAddr>(),
    )
    .await
    {
        error!("Axum server terminated with error: {e}");
    }
}
