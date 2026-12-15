//! libc replacements that consult the PathMapper before calling the real function.

use crate::elfhook::{self, HookEntry};
use crate::pathmap::PathMapper;
use std::ffi::{c_char, c_int, c_void, CStr, CString};
use std::sync::atomic::{AtomicUsize, Ordering};
use std::sync::RwLock;

pub static MAPPER: RwLock<Option<PathMapper>> = RwLock::new(None);

/// mkdir -p for the parent of `p` using libc directly (our own lib is never patched).
fn ensure_parent(p: &str) {
    let Some(idx) = p.rfind('/') else { return };
    let parent = &p[..idx];
    let mut cur = String::new();
    for seg in parent.split('/').filter(|s| !s.is_empty()) {
        cur.push('/');
        cur.push_str(seg);
        if let Ok(c) = CString::new(cur.as_str()) {
            unsafe { libc::mkdir(c.as_ptr(), 0o771) };
        }
    }
}

unsafe fn redir(path: *const c_char, create: bool) -> Option<CString> {
    if path.is_null() || *path != b'/' as c_char {
        return None;
    }
    let s = CStr::from_ptr(path).to_str().ok()?;
    let g = MAPPER.read().ok()?;
    let out = g.as_ref()?.map(s)?;
    if create {
        ensure_parent(&out);
    }
    CString::new(out).ok()
}

macro_rules! orig {
    ($st:ident, $ty:ty) => {
        std::mem::transmute::<usize, $ty>($st.load(Ordering::Relaxed))
    };
}

/// f(path, ...rest)
macro_rules! hook_p {
    ($fname:ident, $ost:ident, $create:expr, ($($an:ident : $at:ty),*) -> $ret:ty) => {
        static $ost: AtomicUsize = AtomicUsize::new(0);
        unsafe extern "C" fn $fname(path: *const c_char $(, $an: $at)*) -> $ret {
            let f = orig!($ost, unsafe extern "C" fn(*const c_char $(, $at)*) -> $ret);
            match redir(path, $create) {
                Some(c) => f(c.as_ptr() $(, $an)*),
                None => f(path $(, $an)*),
            }
        }
    };
}

/// f(dirfd, path, ...rest)
macro_rules! hook_at {
    ($fname:ident, $ost:ident, $create:expr, ($($an:ident : $at:ty),*) -> $ret:ty) => {
        static $ost: AtomicUsize = AtomicUsize::new(0);
        unsafe extern "C" fn $fname(dirfd: c_int, path: *const c_char $(, $an: $at)*) -> $ret {
            let f = orig!($ost, unsafe extern "C" fn(c_int, *const c_char $(, $at)*) -> $ret);
            match redir(path, $create) {
                Some(c) => f(dirfd, c.as_ptr() $(, $an)*),
                None => f(dirfd, path $(, $an)*),
            }
        }
    };
}

// `open`/`openat` are variadic in C; declaring a fixed 3rd arg is ABI-compatible on
// aarch64/x86_64 and the mode is only read when O_CREAT is set.
static O_OPEN: AtomicUsize = AtomicUsize::new(0);
static O_OPEN64: AtomicUsize = AtomicUsize::new(0);
static O_OPEN2: AtomicUsize = AtomicUsize::new(0);
static O_OPENAT: AtomicUsize = AtomicUsize::new(0);
static O_OPENAT64: AtomicUsize = AtomicUsize::new(0);
static O_OPENAT2: AtomicUsize = AtomicUsize::new(0);

macro_rules! hook_open {
    ($fname:ident, $ost:ident) => {
        unsafe extern "C" fn $fname(path: *const c_char, flags: c_int, mode: libc::mode_t) -> c_int {
            let f = orig!($ost, unsafe extern "C" fn(*const c_char, c_int, libc::mode_t) -> c_int);
            match redir(path, flags & libc::O_CREAT != 0) {
                Some(c) => f(c.as_ptr(), flags, mode),
                None => f(path, flags, mode),
            }
        }
    };
}
macro_rules! hook_openat {
    ($fname:ident, $ost:ident) => {
        unsafe extern "C" fn $fname(dirfd: c_int, path: *const c_char, flags: c_int, mode: libc::mode_t) -> c_int {
            let f = orig!($ost, unsafe extern "C" fn(c_int, *const c_char, c_int, libc::mode_t) -> c_int);
            match redir(path, flags & libc::O_CREAT != 0) {
                Some(c) => f(dirfd, c.as_ptr(), flags, mode),
                None => f(dirfd, path, flags, mode),
            }
        }
    };
}
hook_open!(h_open, O_OPEN);
hook_open!(h_open64, O_OPEN64);
hook_open!(h_open_2, O_OPEN2);
hook_openat!(h_openat, O_OPENAT);
hook_openat!(h_openat64, O_OPENAT64);
hook_openat!(h_openat_2, O_OPENAT2);

hook_p!(h_stat, O_STAT, false, (buf: *mut c_void) -> c_int);
hook_p!(h_stat64, O_STAT64, false, (buf: *mut c_void) -> c_int);
hook_p!(h_lstat, O_LSTAT, false, (buf: *mut c_void) -> c_int);
hook_p!(h_lstat64, O_LSTAT64, false, (buf: *mut c_void) -> c_int);
hook_at!(h_fstatat, O_FSTATAT, false, (buf: *mut c_void, flags: c_int) -> c_int);
hook_at!(h_fstatat64, O_FSTATAT64, false, (buf: *mut c_void, flags: c_int) -> c_int);
hook_p!(h_access, O_ACCESS, false, (mode: c_int) -> c_int);
hook_at!(h_faccessat, O_FACCESSAT, false, (mode: c_int, flags: c_int) -> c_int);
hook_p!(h_mkdir, O_MKDIR, true, (mode: libc::mode_t) -> c_int);
hook_p!(h_rmdir, O_RMDIR, false, () -> c_int);
hook_p!(h_unlink, O_UNLINK, false, () -> c_int);
hook_p!(h_chmod, O_CHMOD, false, (mode: libc::mode_t) -> c_int);
hook_p!(h_truncate, O_TRUNCATE, false, (len: libc::off_t) -> c_int);
hook_p!(h_readlink, O_READLINK, false, (buf: *mut c_char, n: usize) -> isize);
hook_p!(h_opendir, O_OPENDIR, false, () -> *mut c_void);
hook_p!(h_statfs, O_STATFS, false, (buf: *mut c_void) -> c_int);
hook_p!(h_statfs64, O_STATFS64, false, (buf: *mut c_void) -> c_int);

static O_FOPEN: AtomicUsize = AtomicUsize::new(0);
static O_FOPEN64: AtomicUsize = AtomicUsize::new(0);
macro_rules! hook_fopen {
    ($fname:ident, $ost:ident) => {
        unsafe extern "C" fn $fname(path: *const c_char, mode: *const c_char) -> *mut c_void {
            let f = orig!($ost, unsafe extern "C" fn(*const c_char, *const c_char) -> *mut c_void);
            let writes = !mode.is_null() && CStr::from_ptr(mode).to_bytes().iter().any(|b| matches!(b, b'w' | b'a' | b'+'));
            match redir(path, writes) {
                Some(c) => f(c.as_ptr(), mode),
                None => f(path, mode),
            }
        }
    };
}
hook_fopen!(h_fopen, O_FOPEN);
hook_fopen!(h_fopen64, O_FOPEN64);

static O_RENAME: AtomicUsize = AtomicUsize::new(0);
unsafe extern "C" fn h_rename(a: *const c_char, b: *const c_char) -> c_int {
    let f = orig!(O_RENAME, unsafe extern "C" fn(*const c_char, *const c_char) -> c_int);
    let (ra, rb) = (redir(a, false), redir(b, true));
    f(ra.as_ref().map_or(a, |c| c.as_ptr()), rb.as_ref().map_or(b, |c| c.as_ptr()))
}

// Libraries the guest dlopen()s later must be patched too.
static O_DLOPEN: AtomicUsize = AtomicUsize::new(0);
static O_DLOPEN_EXT: AtomicUsize = AtomicUsize::new(0);
unsafe extern "C" fn h_dlopen(name: *const c_char, flags: c_int) -> *mut c_void {
    let f = orig!(O_DLOPEN, unsafe extern "C" fn(*const c_char, c_int) -> *mut c_void);
    let r = f(name, flags);
    if !r.is_null() {
        elfhook::rescan();
    }
    r
}
unsafe extern "C" fn h_dlopen_ext(name: *const c_char, flags: c_int, ext: *const c_void) -> *mut c_void {
    let f = orig!(O_DLOPEN_EXT, unsafe extern "C" fn(*const c_char, c_int, *const c_void) -> *mut c_void);
    let r = f(name, flags, ext);
    if !r.is_null() {
        elfhook::rescan();
    }
    r
}

fn entries() -> Vec<HookEntry> {
    macro_rules! e {
        ($n:expr, $f:expr, $o:expr) => {
            HookEntry { name: $n, replacement: $f as *const () as usize, original: &$o }
        };
    }
    vec![
        e!("open", h_open, O_OPEN),
        e!("open64", h_open64, O_OPEN64),
        e!("__open_2", h_open_2, O_OPEN2),
        e!("openat", h_openat, O_OPENAT),
        e!("openat64", h_openat64, O_OPENAT64),
        e!("__openat_2", h_openat_2, O_OPENAT2),
        e!("stat", h_stat, O_STAT),
        e!("stat64", h_stat64, O_STAT64),
        e!("lstat", h_lstat, O_LSTAT),
        e!("lstat64", h_lstat64, O_LSTAT64),
        e!("fstatat", h_fstatat, O_FSTATAT),
        e!("fstatat64", h_fstatat64, O_FSTATAT64),
        e!("access", h_access, O_ACCESS),
        e!("faccessat", h_faccessat, O_FACCESSAT),
        e!("mkdir", h_mkdir, O_MKDIR),
        e!("rmdir", h_rmdir, O_RMDIR),
        e!("unlink", h_unlink, O_UNLINK),
        e!("chmod", h_chmod, O_CHMOD),
        e!("truncate", h_truncate, O_TRUNCATE),
        e!("readlink", h_readlink, O_READLINK),
        e!("opendir", h_opendir, O_OPENDIR),
        e!("statfs", h_statfs, O_STATFS),
        e!("statfs64", h_statfs64, O_STATFS64),
        e!("fopen", h_fopen, O_FOPEN),
        e!("fopen64", h_fopen64, O_FOPEN64),
        e!("rename", h_rename, O_RENAME),
        e!("dlopen", h_dlopen, O_DLOPEN),
        e!("android_dlopen_ext", h_dlopen_ext, O_DLOPEN_EXT),
    ]
}

/// Install hooks into every loaded library. Returns number of GOT slots patched.
pub fn enable() -> usize {
    static TABLE: std::sync::OnceLock<Vec<HookEntry>> = std::sync::OnceLock::new();
    let t = TABLE.get_or_init(entries);
    // OnceLock gives us a &'static for the lifetime of the process.
    elfhook::install(t.as_slice(), cfg!(target_os = "android"))
}
