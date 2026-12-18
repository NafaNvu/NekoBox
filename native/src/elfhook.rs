//! Minimal PLT/GOT hooker (64-bit ELF only).
//!
//! For every loaded shared object we walk its relocation tables and, wherever a slot
//! currently points at libc's implementation of a symbol we care about, overwrite it
//! with our replacement. Calls made *inside* libc (e.g. fopen -> open) are not seen,
//! which is why hooks.rs also hooks the higher-level entry points.

use std::ffi::{c_char, c_int, c_void, CStr, CString};
use std::sync::atomic::{AtomicUsize, Ordering};
use std::sync::Mutex;

#[repr(C)]
struct Phdr {
    p_type: u32,
    p_flags: u32,
    p_offset: u64,
    p_vaddr: u64,
    p_paddr: u64,
    p_filesz: u64,
    p_memsz: u64,
    p_align: u64,
}
#[repr(C)]
struct Dyn {
    d_tag: i64,
    d_val: u64,
}
#[repr(C)]
struct Sym {
    st_name: u32,
    st_info: u8,
    st_other: u8,
    st_shndx: u16,
    st_value: u64,
    st_size: u64,
}
#[repr(C)]
struct Rela {
    r_offset: u64,
    r_info: u64,
    r_addend: i64,
}
#[repr(C)]
struct Rel {
    r_offset: u64,
    r_info: u64,
}

const PT_DYNAMIC: u32 = 2;
const PT_GNU_RELRO: u32 = 0x6474_e552;
const DT_NULL: i64 = 0;
const DT_PLTRELSZ: i64 = 2;
const DT_STRTAB: i64 = 5;
const DT_SYMTAB: i64 = 6;
const DT_RELA: i64 = 7;
const DT_RELASZ: i64 = 8;
const DT_REL: i64 = 17;
const DT_RELSZ: i64 = 18;
const DT_PLTREL: i64 = 20;
const DT_JMPREL: i64 = 23;

#[cfg(target_arch = "aarch64")]
const RELOC_OK: [u32; 3] = [1025 /*GLOB_DAT*/, 1026 /*JUMP_SLOT*/, 257 /*ABS64*/];
#[cfg(target_arch = "x86_64")]
const RELOC_OK: [u32; 3] = [6 /*GLOB_DAT*/, 7 /*JUMP_SLOT*/, 1 /*64*/];
#[cfg(not(any(target_arch = "aarch64", target_arch = "x86_64")))]
const RELOC_OK: [u32; 3] = [u32::MAX; 3];

pub struct HookEntry {
    pub name: &'static str,
    pub replacement: usize,
    /// Filled from dlsym(RTLD_DEFAULT) at install time.
    pub original: &'static AtomicUsize,
}

struct Ctx<'a> {
    entries: &'a [HookEntry],
    skip_main: bool,
    patched: usize,
}

static LOCK: Mutex<()> = Mutex::new(());
static INSTALLED: Mutex<Option<(&'static [HookEntry], bool)>> = Mutex::new(None);

/// Resolve originals and patch every currently loaded library. Returns slots patched.
pub fn install(entries: &'static [HookEntry], skip_main: bool) -> usize {
    for e in entries {
        if e.original.load(Ordering::Relaxed) == 0 {
            if let Ok(c) = CString::new(e.name) {
                let p = unsafe { libc::dlsym(libc::RTLD_DEFAULT, c.as_ptr()) };
                e.original.store(p as usize, Ordering::Relaxed);
            }
        }
    }
    *INSTALLED.lock().unwrap() = Some((entries, skip_main));
    rescan()
}

/// Idempotent; call again after new libraries are loaded.
pub fn rescan() -> usize {
    let (entries, skip_main) = match *INSTALLED.lock().unwrap() {
        Some(v) => v,
        None => return 0,
    };
    let _g = LOCK.lock().unwrap();
    let mut ctx = Ctx { entries, skip_main, patched: 0 };
    unsafe { libc::dl_iterate_phdr(Some(each_lib), &mut ctx as *mut _ as *mut c_void) };
    ctx.patched
}

/// On Android only touch the libs that actually perform file IO for Java/SQLite/assets and the
/// guest's own native libs. Patching every system library (art, hwui, GL drivers...) is both
/// unnecessary and a crash risk.
#[cfg(target_os = "android")]
fn lib_allowed(name: &str) -> bool {
    const ALLOW: [&str; 5] = ["libjavacore", "libopenjdk", "libandroid_runtime", "libsqlite", "libandroidfw"];
    !skip_lib(name) && (ALLOW.iter().any(|s| name.contains(s)) || name.contains("/files/apps/") || name.starts_with("/data/"))
}
#[cfg(not(target_os = "android"))]
fn lib_allowed(name: &str) -> bool {
    !skip_lib(name)
}

fn skip_lib(name: &str) -> bool {
    // libc & friends export the real implementations; the linker must stay untouched.
    const SKIP: [&str; 6] = ["libc.so", "libdl.so", "libm.so", "libbbcore", "/linker", "ld-linux"];
    SKIP.iter().any(|s| name.contains(s)) || name.contains("libc.so.6")
}

unsafe extern "C" fn each_lib(info: *mut libc::dl_phdr_info, _sz: usize, data: *mut c_void) -> c_int {
    let ctx = &mut *(data as *mut Ctx);
    let info = &*info;
    let name = if info.dlpi_name.is_null() {
        String::new()
    } else {
        CStr::from_ptr(info.dlpi_name as *const c_char).to_string_lossy().into_owned()
    };
    if (name.is_empty() && ctx.skip_main) || !lib_allowed(&name) {
        return 0;
    }
    ctx.patched += patch_lib(ctx.entries, info.dlpi_addr as u64, info.dlpi_phdr as *const Phdr, info.dlpi_phnum as usize);
    0
}

unsafe fn patch_lib(entries: &[HookEntry], bias: u64, phdrs: *const Phdr, phnum: usize) -> usize {
    let mut dynamic: *const Dyn = std::ptr::null();
    let mut relro: Option<(u64, u64)> = None;
    for i in 0..phnum {
        let ph = &*phdrs.add(i);
        match ph.p_type {
            PT_DYNAMIC => dynamic = (bias + ph.p_vaddr) as *const Dyn,
            PT_GNU_RELRO => relro = Some((bias + ph.p_vaddr, bias + ph.p_vaddr + ph.p_memsz)),
            _ => {}
        }
    }
    if dynamic.is_null() {
        return 0;
    }
    // d_ptr values are absolute on glibc but plain vaddrs on some bionic versions.
    let fix = |v: u64| if v < bias { v + bias } else { v };

    let (mut strtab, mut symtab) = (0u64, 0u64);
    let (mut rela, mut relasz, mut rel, mut relsz) = (0u64, 0u64, 0u64, 0u64);
    let (mut jmprel, mut pltrelsz, mut pltrel) = (0u64, 0u64, 0i64);
    let mut d = dynamic;
    while (*d).d_tag != DT_NULL {
        let v = (*d).d_val;
        match (*d).d_tag {
            DT_STRTAB => strtab = fix(v),
            DT_SYMTAB => symtab = fix(v),
            DT_RELA => rela = fix(v),
            DT_RELASZ => relasz = v,
            DT_REL => rel = fix(v),
            DT_RELSZ => relsz = v,
            DT_JMPREL => jmprel = fix(v),
            DT_PLTRELSZ => pltrelsz = v,
            DT_PLTREL => pltrel = v as i64,
            _ => {}
        }
        d = d.add(1);
    }
    if strtab == 0 || symtab == 0 {
        return 0;
    }
    let mut n = 0;
    let mut scan = |base: u64, size: u64, is_rela: bool| {
        if base == 0 || size == 0 {
            return;
        }
        let esz = if is_rela { std::mem::size_of::<Rela>() } else { std::mem::size_of::<Rel>() } as u64;
        let mut off = 0;
        while off + esz <= size {
            let (r_off, r_info) = if is_rela {
                let r = &*((base + off) as *const Rela);
                (r.r_offset, r.r_info)
            } else {
                let r = &*((base + off) as *const Rel);
                (r.r_offset, r.r_info)
            };
            off += esz;
            let (rtype, sidx) = ((r_info & 0xffff_ffff) as u32, (r_info >> 32) as usize);
            if sidx == 0 || !RELOC_OK.contains(&rtype) {
                continue;
            }
            let sym = &*((symtab as *const Sym).add(sidx));
            let nm = CStr::from_ptr((strtab + sym.st_name as u64) as *const c_char).to_bytes();
            if let Some(e) = entries.iter().find(|e| e.name.as_bytes() == nm) {
                if patch_slot((bias + r_off) as *mut usize, e, relro) {
                    n += 1;
                }
            }
        }
    };
    scan(rela, relasz, true);
    scan(rel, relsz, false);
    scan(jmprel, pltrelsz, pltrel == DT_RELA);
    n
}

unsafe fn patch_slot(slot: *mut usize, e: &HookEntry, relro: Option<(u64, u64)>) -> bool {
    let orig = e.original.load(Ordering::Relaxed);
    // Only touch slots bound to libc's symbol; never ones bound to some other lib's `open`.
    if orig == 0 || *slot != orig {
        return false;
    }
    let page = 4096usize;
    let start = (slot as usize) & !(page - 1);
    if libc::mprotect(start as *mut c_void, page, libc::PROT_READ | libc::PROT_WRITE) != 0 {
        return false;
    }
    std::ptr::write_volatile(slot, e.replacement);
    let a = slot as u64;
    if matches!(relro, Some((s, en)) if a >= s && a < en) {
        libc::mprotect(start as *mut c_void, page, libc::PROT_READ);
    }
    true
}

#[cfg(test)]
mod tests {
    use super::*;

    static ORIG_GETPID: AtomicUsize = AtomicUsize::new(0);
    extern "C" fn fake_getpid() -> libc::pid_t {
        4242
    }

    #[test]
    fn hooks_a_symbol_in_the_main_executable() {
        // The test binary links libc dynamically and std imports getpid.
        let entries: &'static [HookEntry] = Box::leak(Box::new([HookEntry {
            name: "getpid",
            replacement: fake_getpid as *const () as usize,
            original: &ORIG_GETPID,
        }]));
        let before = std::process::id();
        assert_ne!(before, 4242);
        let n = install(entries, false);
        assert!(n >= 1, "no slot patched");
        assert_eq!(std::process::id(), 4242);
        // original pointer must still be the real getpid
        let real: extern "C" fn() -> libc::pid_t = unsafe { std::mem::transmute(ORIG_GETPID.load(Ordering::Relaxed)) };
        assert_eq!(real() as u32, before);
    }
}
