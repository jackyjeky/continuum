use mdns_sd::{ServiceDaemon, ServiceInfo};
use tracing::{info, warn};

use crate::protocol::{PROTOCOL_VERSION, SERVICE_TYPE};
use crate::state::detect_lan_ips;

pub struct MdnsHandle {
    daemon: ServiceDaemon,
    fullname: String,
}

impl MdnsHandle {
    pub fn register(pc_id: &str, pc_name: &str, port: u16) -> Result<Self, String> {
        let daemon = ServiceDaemon::new().map_err(|e| format!("Failed to start mDNS daemon: {e}"))?;

        let safe_instance = pc_name
            .chars()
            .filter(|c| c.is_alphanumeric() || *c == '-' || *c == ' ' || *c == '_')
            .collect::<String>()
            .trim()
            .to_string();
        let instance_name = if safe_instance.is_empty() {
            format!("Continuum-{}", &pc_id[..pc_id.len().min(6)])
        } else {
            safe_instance.clone()
        };

        let host_label = safe_instance
            .to_ascii_lowercase()
            .chars()
            .map(|c| if c.is_ascii_alphanumeric() { c } else { '-' })
            .collect::<String>()
            .trim_matches('-')
            .to_string();
        let host_name = format!(
            "{}.local.",
            if host_label.is_empty() {
                "continuum-pc"
            } else {
                &host_label
            }
        );

        let ips = detect_lan_ips();
        let ip_str = ips.join(",");

        let ver_str = PROTOCOL_VERSION.to_string();
        let port_str = port.to_string();
        let properties = [
            ("ver", ver_str.as_str()),
            ("id", pc_id),
            ("name", pc_name),
            ("port", port_str.as_str()),
        ];

        let service_info = ServiceInfo::new(
            SERVICE_TYPE,
            &instance_name,
            &host_name,
            ip_str.as_str(),
            port,
            &properties[..],
        )
        .map_err(|e| format!("Failed to build mDNS ServiceInfo: {e}"))?
        .enable_addr_auto();

        let fullname = service_info.get_fullname().to_string();
        daemon
            .register(service_info)
            .map_err(|e| format!("Failed to register mDNS service: {e}"))?;

        info!(
            "mDNS advertising {} as '{}' on {} (port {})",
            SERVICE_TYPE, instance_name, ip_str, port
        );

        Ok(Self { daemon, fullname })
    }

    pub fn shutdown(self) {
        if let Err(e) = self.daemon.unregister(&self.fullname) {
            warn!("mDNS unregister warning: {e}");
        }
        let _ = self.daemon.shutdown();
    }
}
