//! Pure path-mapping logic (no syscalls) so it can be unit-tested on the host.
//!
//! Model: every guest app gets its own private data dir and its own "virtual sdcard".
//! How much of the *real* shared storage it can see is controlled by [`SharedMode`].

#[derive(Clone, Copy, PartialEq, Eq, Debug)]
pub enum SharedMode {
    /// Guest only sees its virtual sdcard. Real storage is invisible.
    Isolated = 0,
    /// Guest sees real media folders (DCIM, Download, ...) plus any allow-listed paths;
    /// everything else it creates on /sdcard lands in the virtual sdcard.
    Hybrid = 1,
    /// /sdcard is the real one. Only the guest's own private dirs are virtualised.
    Passthrough = 2,
}

impl SharedMode {
    pub fn from_i32(v: i32) -> Self {
        match v {
            0 => SharedMode::Isolated,
            2 => SharedMode::Passthrough,
            _ => SharedMode::Hybrid,
        }
    }
}

#[derive(Clone, Debug)]
pub struct Config {
    pub guest_pkg: String,
    pub host_pkg: String,
    pub user: u32,
    /// Absolute dir that owns everything of this guest: `<root>/data`, `<root>/sdcard`, ...
    pub virtual_root: String,
    pub mode: SharedMode,
    /// NekoCore-wide shared storage root (one "phone" storage for every guest). Empty = per-app `<root>/sdcard`.
    pub shared_sdcard: String,
}

pub struct PathMapper {
    cfg: Config,
    /// Paths relative to the shared root (e.g. "WhatsApp/Media") that always hit real storage.
    passthrough: Vec<String>,
    /// Explicit absolute redirects, checked first (longest prefix wins).
    redirects: Vec<(String, String)>,
}

const HYBRID_REAL_DIRS: &[&str] = &[
    "DCIM", "Download", "Pictures", "Movies", "Music", "Documents", "Podcasts", "Ringtones",
    "Alarms", "Notifications", "Audiobooks", "Recordings",
];

pub fn normalize(p: &str) -> Option<String> {
    if !p.starts_with('/') {
        return None;
    }
    let mut out: Vec<&str> = Vec::new();
    for seg in p.split('/') {
        match seg {
            "" | "." => {}
            ".." => {
                out.pop();
            }
            s => out.push(s),
        }
    }
    Some(format!("/{}", out.join("/")))
}

fn strip_prefix_dir<'a>(path: &'a str, prefix: &str) -> Option<&'a str> {
    let rest = path.strip_prefix(prefix)?;
    if rest.is_empty() || rest.starts_with('/') {
        Some(rest)
    } else {
        None
    }
}

impl PathMapper {
    pub fn new(cfg: Config) -> Self {
        PathMapper { cfg, passthrough: Vec::new(), redirects: Vec::new() }
    }

    pub fn add_passthrough(&mut self, rel: &str) {
        let rel = rel.trim_matches('/').to_string();
        if !rel.is_empty() && !self.passthrough.contains(&rel) {
            self.passthrough.push(rel);
        }
    }

    pub fn add_redirect(&mut self, from: &str, to: &str) {
        if let Some(f) = normalize(from) {
            self.redirects.push((f, to.trim_end_matches('/').to_string()));
            self.redirects.sort_by(|a, b| b.0.len().cmp(&a.0.len()));
        }
    }

    fn shared_roots(&self) -> Vec<String> {
        let u = self.cfg.user;
        vec![
            format!("/storage/emulated/{u}"),
            "/storage/emulated/legacy".into(),
            "/storage/self/primary".into(),
            "/sdcard".into(),
            "/mnt/sdcard".into(),
            format!("/mnt/user/{u}/primary"),
            format!("/data/media/{u}"),
            format!("/mnt/runtime/default/emulated/{u}"),
            format!("/mnt/runtime/read/emulated/{u}"),
            format!("/mnt/runtime/write/emulated/{u}"),
        ]
    }

    /// Returns the path the call should be redirected to, or `None` to leave it alone.
    pub fn map(&self, raw: &str) -> Option<String> {
        let path = normalize(raw)?;
        let vr = &self.cfg.virtual_root;
        let pkg = &self.cfg.guest_pkg;
        let u = self.cfg.user;

        for (from, to) in &self.redirects {
            if let Some(rest) = strip_prefix_dir(&path, from) {
                return Some(format!("{to}{rest}"));
            }
        }

        // Already inside NekoCore's shared storage (a guest handed back a path it was given): leave it alone,
        // otherwise Android/data of the host would be mistaken for an app-specific dir and mapped again.
        if !self.cfg.shared_sdcard.is_empty() && strip_prefix_dir(&path, &self.cfg.shared_sdcard).is_some() {
            return None;
        }

        // Paths inside a guest's own virtual root (its data may live under Android/data when the user
        // chose "visible data") are already final.
        if strip_prefix_dir(&path, vr).is_some() {
            return None;
        }

        // 1. Private app data (internal storage).
        for p in [format!("/data/data/{pkg}"), format!("/data/user/{u}/{pkg}")] {
            if let Some(rest) = strip_prefix_dir(&path, &p) {
                return Some(format!("{vr}/data{rest}"));
            }
        }
        if let Some(rest) = strip_prefix_dir(&path, &format!("/data/user_de/{u}/{pkg}")) {
            return Some(format!("{vr}/data_de{rest}"));
        }

        // 2. Shared storage.
        for root in self.shared_roots() {
            if let Some(rel) = strip_prefix_dir(&path, &root) {
                return self.map_shared(rel);
            }
        }
        None
    }

    /// `rel` is "" or starts with '/'.
    fn map_shared(&self, rel: &str) -> Option<String> {
        let vr = &self.cfg.virtual_root;
        let own = || Some(format!("{vr}/sdcard{rel}"));
        let shared = &self.cfg.shared_sdcard;
        let virt = || if shared.is_empty() { own() } else { Some(format!("{shared}{rel}")) };
        let trimmed = rel.trim_start_matches('/');
        let first = trimmed.split('/').next().unwrap_or("");

        // App-specific dirs (Android/data|obb|media) are always virtual: guest must never
        // see or touch the real ones, whatever the mode.
        if first == "Android" {
            let kind = trimmed.split('/').nth(1).unwrap_or("");
            if matches!(kind, "data" | "obb" | "media") {
                return own();
            }
            return match self.cfg.mode {
                SharedMode::Passthrough => None,
                _ => own(),
            };
        }

        // Explicit allow-list wins over mode (except Isolated, which is a hard wall).
        if self.cfg.mode != SharedMode::Isolated {
            for allow in &self.passthrough {
                if trimmed == allow || trimmed.starts_with(&format!("{allow}/")) {
                    return None;
                }
            }
        }

        match self.cfg.mode {
            SharedMode::Isolated => virt(),
            SharedMode::Passthrough => None,
            SharedMode::Hybrid => {
                if trimmed.is_empty() || HYBRID_REAL_DIRS.contains(&first) {
                    None
                } else {
                    virt()
                }
            }
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    fn mapper(mode: SharedMode) -> PathMapper {
        PathMapper::new(Config {
            guest_pkg: "com.game".into(),
            host_pkg: "nafa.nekolabs.nekocore".into(),
            user: 0,
            virtual_root: "/v/0/com.game".into(),
            mode,
            shared_sdcard: String::new(),
        })
    }

    fn shared_mapper(mode: SharedMode) -> PathMapper {
        PathMapper::new(Config {
            guest_pkg: "com.game".into(),
            host_pkg: "nafa.nekolabs.nekocore".into(),
            user: 0,
            virtual_root: "/v/0/com.game".into(),
            mode,
            shared_sdcard: "/nb/storage/emulated/0".into(),
        })
    }

    #[test]
    fn shared_nekocore_storage_is_common_to_all_guests() {
        let m = shared_mapper(SharedMode::Isolated);
        // file manager root and normal folders -> the one NekoCore storage
        assert_eq!(m.map("/storage/emulated/0").unwrap(), "/nb/storage/emulated/0");
        assert_eq!(m.map("/sdcard/DCIM/a.jpg").unwrap(), "/nb/storage/emulated/0/DCIM/a.jpg");
        assert_eq!(m.map("/storage/self/primary/Download").unwrap(), "/nb/storage/emulated/0/Download");
        // app-specific dirs stay private to the guest
        assert_eq!(m.map("/sdcard/Android/data/com.game/files").unwrap(), "/v/0/com.game/sdcard/Android/data/com.game/files");
        // hybrid: real media still real, the rest goes to NekoCore storage
        let h = shared_mapper(SharedMode::Hybrid);
        assert!(h.map("/sdcard/DCIM/a.jpg").is_none());
        assert_eq!(h.map("/sdcard/Foo/b").unwrap(), "/nb/storage/emulated/0/Foo/b");
    }

    #[test]
    fn shared_storage_inside_android_data_is_not_mapped_twice() {
        let mut cfg = shared_mapper(SharedMode::Isolated).cfg.clone();
        cfg.shared_sdcard = "/storage/emulated/0/Android/data/h.p/storage/emulated/10".into();
        let m = PathMapper::new(cfg);
        assert!(m.map("/storage/emulated/0/Android/data/h.p/storage/emulated/10/DCIM/a.jpg").is_none());
        assert_eq!(
            m.map("/sdcard/DCIM/a.jpg").unwrap(),
            "/storage/emulated/0/Android/data/h.p/storage/emulated/10/DCIM/a.jpg"
        );
    }

    #[test]
    fn normalizes() {
        assert_eq!(normalize("/a//b/./c/../d").unwrap(), "/a/b/d");
        assert_eq!(normalize("/../../x").unwrap(), "/x");
        assert!(normalize("relative/path").is_none());
    }

    #[test]
    fn private_data_is_virtual() {
        let m = mapper(SharedMode::Hybrid);
        assert_eq!(m.map("/data/data/com.game/files/a.db").unwrap(), "/v/0/com.game/data/files/a.db");
        assert_eq!(m.map("/data/user/0/com.game").unwrap(), "/v/0/com.game/data");
        assert_eq!(m.map("/data/user_de/0/com.game/x").unwrap(), "/v/0/com.game/data_de/x");
        // other package and prefix lookalikes untouched
        assert!(m.map("/data/data/com.game2/x").is_none());
        assert!(m.map("/data/data/other/x").is_none());
    }

    #[test]
    fn dotdot_cannot_escape_into_real_data() {
        let m = mapper(SharedMode::Hybrid);
        assert_eq!(
            m.map("/sdcard/DCIM/../../data/data/com.game/x").unwrap(),
            "/v/0/com.game/data/x"
        );
    }

    #[test]
    fn hybrid_sees_real_media_but_not_random_dirs() {
        let m = mapper(SharedMode::Hybrid);
        assert!(m.map("/sdcard/DCIM/Camera/1.jpg").is_none());
        assert!(m.map("/storage/emulated/0/Download/a.pdf").is_none());
        assert!(m.map("/sdcard").is_none());
        assert_eq!(m.map("/sdcard/MyGame/save.dat").unwrap(), "/v/0/com.game/sdcard/MyGame/save.dat");
        assert_eq!(
            m.map("/storage/self/primary/Android/data/com.game/files/x").unwrap(),
            "/v/0/com.game/sdcard/Android/data/com.game/files/x"
        );
    }

    #[test]
    fn other_apps_android_data_is_hidden_in_every_mode() {
        for mode in [SharedMode::Isolated, SharedMode::Hybrid, SharedMode::Passthrough] {
            let m = mapper(mode);
            assert!(m.map("/sdcard/Android/data/com.bank.app/files/t").unwrap().starts_with("/v/0/com.game/sdcard/"));
            assert!(m.map("/sdcard/Android/obb/com.x").unwrap().starts_with("/v/0/com.game/sdcard/"));
        }
    }

    #[test]
    fn isolated_hides_everything_even_with_allowlist() {
        let mut m = mapper(SharedMode::Isolated);
        m.add_passthrough("WhatsApp");
        assert!(m.map("/sdcard/DCIM/x.jpg").unwrap().starts_with("/v/0/com.game/sdcard/"));
        assert!(m.map("/sdcard/WhatsApp/x").unwrap().starts_with("/v/0/com.game/sdcard/"));
    }

    #[test]
    fn hybrid_allowlist_and_passthrough_mode() {
        let mut m = mapper(SharedMode::Hybrid);
        m.add_passthrough("/WhatsApp/Media/");
        assert!(m.map("/sdcard/WhatsApp/Media/img.jpg").is_none());
        assert!(m.map("/sdcard/WhatsApp/Databases/x").is_some());
        assert!(m.map("/sdcard/WhatsAppX").is_some());

        let p = mapper(SharedMode::Passthrough);
        assert!(p.map("/sdcard/Anything/x").is_none());
        assert!(p.map("/sdcard/Android/data/com.game/x").is_some());
        assert!(p.map("/data/data/com.game/x").is_some());
    }

    #[test]
    fn explicit_redirect_longest_prefix() {
        let mut m = mapper(SharedMode::Hybrid);
        m.add_redirect("/proc/cpuinfo", "/v/fake/cpuinfo");
        m.add_redirect("/proc", "/v/proc");
        assert_eq!(m.map("/proc/cpuinfo").unwrap(), "/v/fake/cpuinfo");
        assert_eq!(m.map("/proc/self/maps").unwrap(), "/v/proc/self/maps");
    }

    #[test]
    fn relative_paths_untouched() {
        assert!(mapper(SharedMode::Hybrid).map("files/x").is_none());
    }
}
