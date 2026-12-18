use bbcore::{hooks, pathmap::*};
use std::fs;

#[test]
fn guest_writes_land_in_virtual_root_and_real_media_passes_through() {
    let root = std::env::temp_dir().join(format!("bbrs-{}", std::process::id()));
    let _ = fs::remove_dir_all(&root);
    let vr = root.to_str().unwrap().to_string();
    let mut m = PathMapper::new(Config {
        guest_pkg: "com.game".into(),
        host_pkg: "nafa.nekolabs.nekocore".into(),
        user: 0,
        virtual_root: vr.clone(),
        mode: SharedMode::Hybrid,
        shared_sdcard: String::new(),
    });
    // pretend the "real" Download dir is a temp dir via passthrough of a path we own
    m.add_passthrough("Download");
    *hooks::MAPPER.write().unwrap() = Some(m);
    assert!(hooks::enable() >= 1);

    // private data -> redirected, parents auto-created
    fs::write("/data/data/com.game/files/save.dat", b"hello").expect("write via hook");
    assert_eq!(fs::read(format!("{vr}/data/files/save.dat")).unwrap(), b"hello");
    assert_eq!(fs::read("/data/data/com.game/files/save.dat").unwrap(), b"hello");

    // random sdcard dir -> virtual sdcard
    fs::write("/sdcard/MyGame/cfg.ini", b"x=1").expect("write sdcard via hook");
    assert_eq!(fs::read(format!("{vr}/sdcard/MyGame/cfg.ini")).unwrap(), b"x=1");

    // Download is passthrough: not redirected (real /sdcard doesn't exist on the CI host => error, not virtual)
    let r = fs::write("/sdcard/Download/a.txt", b"y");
    assert!(r.is_err());
    assert!(!std::path::Path::new(&format!("{vr}/sdcard/Download/a.txt")).exists());

    let _ = fs::remove_dir_all(&root);
}
