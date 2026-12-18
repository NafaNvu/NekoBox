//! NekoCore native core.
//!
//! JNI surface (class `nafa.nekolabs.nekocore.nativebridge.NativeCore`):
//!   nativeInit(virtualRoot, guestPkg, hostPkg, user, sharedMode, sharedSdcard) -> boolean
//!   nativeAddPassthrough(relPath), nativeAddRedirect(from, to)
//!   nativeEnable() -> int          // GOT slots patched
//!   nativeMapPath(path) -> String? // for UI / debugging

pub mod elfhook;
pub mod hooks;
pub mod pathmap;

use jni::objects::{JClass, JString};
use jni::sys::{jboolean, jint, jstring, JNI_FALSE, JNI_TRUE};
use jni::JNIEnv;
use pathmap::{Config, PathMapper, SharedMode};

fn s(env: &mut JNIEnv, j: &JString) -> Option<String> {
    env.get_string(j).ok().map(|v| v.into())
}

#[no_mangle]
pub extern "system" fn Java_nafa_nekolabs_nekocore_nativebridge_NativeCore_nativeInit(
    mut env: JNIEnv,
    _c: JClass,
    root: JString,
    guest: JString,
    host: JString,
    user: jint,
    mode: jint,
    shared: JString,
) -> jboolean {
    #[cfg(target_os = "android")]
    android_logger::init_once(android_logger::Config::default().with_tag("bbcore"));
    let (Some(root), Some(guest), Some(host)) = (s(&mut env, &root), s(&mut env, &guest), s(&mut env, &host)) else {
        return JNI_FALSE;
    };
    let m = PathMapper::new(Config {
        guest_pkg: guest,
        host_pkg: host,
        user: user.max(0) as u32,
        virtual_root: root.trim_end_matches('/').to_string(),
        mode: SharedMode::from_i32(mode),
        shared_sdcard: s(&mut env, &shared).unwrap_or_default().trim_end_matches('/').to_string(),
    });
    *hooks::MAPPER.write().unwrap() = Some(m);
    JNI_TRUE
}

#[no_mangle]
pub extern "system" fn Java_nafa_nekolabs_nekocore_nativebridge_NativeCore_nativeAddPassthrough(
    mut env: JNIEnv,
    _c: JClass,
    rel: JString,
) {
    if let (Some(r), Some(m)) = (s(&mut env, &rel), hooks::MAPPER.write().unwrap().as_mut()) {
        m.add_passthrough(&r);
    }
}

#[no_mangle]
pub extern "system" fn Java_nafa_nekolabs_nekocore_nativebridge_NativeCore_nativeAddRedirect(
    mut env: JNIEnv,
    _c: JClass,
    from: JString,
    to: JString,
) {
    if let (Some(f), Some(t), Some(m)) = (s(&mut env, &from), s(&mut env, &to), hooks::MAPPER.write().unwrap().as_mut()) {
        m.add_redirect(&f, &t);
    }
}

#[no_mangle]
pub extern "system" fn Java_nafa_nekolabs_nekocore_nativebridge_NativeCore_nativeEnable(_e: JNIEnv, _c: JClass) -> jint {
    hooks::enable() as jint
}

#[no_mangle]
pub extern "system" fn Java_nafa_nekolabs_nekocore_nativebridge_NativeCore_nativeMapPath(
    mut env: JNIEnv,
    _c: JClass,
    path: JString,
) -> jstring {
    let out = s(&mut env, &path).and_then(|p| hooks::MAPPER.read().unwrap().as_ref().and_then(|m| m.map(&p)));
    match out {
        Some(v) => env.new_string(v).map(|j| j.into_raw()).unwrap_or(std::ptr::null_mut()),
        None => std::ptr::null_mut(),
    }
}
