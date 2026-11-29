#![cfg_attr(not(test), no_std)]

extern crate alloc;

mod layout;

#[cfg(target_os = "android")]
mod handler;
#[cfg(target_os = "android")]
mod unwind;

#[cfg(target_os = "android")]
use core::ffi::{c_char, c_int};
#[cfg(target_os = "android")]
use core::sync::atomic::Ordering;

#[cfg(target_os = "android")]
use handler::{
    collect_maps, compute_flags, fill_header, init_alt_stack, install_handlers, now_ms,
    prev_action, publish_record, record_crumb, register_module, thread_id, write_crumbs,
    write_footer, write_frames, write_maps, write_modules, BUFFER, INITIALIZED, IN_HANDLER,
    MODULE_COUNT,
};
#[cfg(target_os = "android")]
use layout::{MAX_CRUMBS, MAX_FRAMES, MAX_MAPS, MAX_MODULES};

const CRASH_DIR_FD: i32 = -1;

static mut DIR_FD: i32 = CRASH_DIR_FD;
static mut PROCESS_NAME: [u8; 64] = [0; 64];
static mut SDK_INT: u32 = 0;

#[cfg(not(test))]
#[panic_handler]
fn panic_handler(_info: &core::panic::PanicInfo) -> ! {
    unsafe { libc::abort() }
}

#[cfg(not(test))]
struct LibcAllocator;

#[cfg(not(test))]
unsafe impl core::alloc::GlobalAlloc for LibcAllocator {
    unsafe fn alloc(&self, layout: core::alloc::Layout) -> *mut u8 {
        let size = if layout.size() == 0 { 1 } else { layout.size() };
        libc::malloc(size) as *mut u8
    }

    unsafe fn alloc_zeroed(&self, layout: core::alloc::Layout) -> *mut u8 {
        let size = if layout.size() == 0 { 1 } else { layout.size() };
        libc::calloc(1, size) as *mut u8
    }

    unsafe fn dealloc(&self, ptr: *mut u8, _layout: core::alloc::Layout) {
        libc::free(ptr as *mut libc::c_void)
    }

    unsafe fn realloc(
        &self,
        ptr: *mut u8,
        _layout: core::alloc::Layout,
        new_size: usize,
    ) -> *mut u8 {
        let size = if new_size == 0 { 1 } else { new_size };
        libc::realloc(ptr as *mut libc::c_void, size) as *mut u8
    }
}

#[cfg(not(test))]
#[global_allocator]
static GLOBAL_ALLOCATOR: LibcAllocator = LibcAllocator;

#[no_mangle]
#[cfg(target_os = "android")]
pub extern "C" fn xp_crash_init(dir: *const c_char, sdk_int: u32, process: *const c_char) -> c_int {
    if INITIALIZED.load(Ordering::SeqCst) {
        return 0;
    }
    if dir.is_null() {
        return -1;
    }
    let fd = unsafe {
        libc::open(
            dir,
            libc::O_RDONLY | libc::O_DIRECTORY | libc::O_CLOEXEC,
        )
    };
    if fd < 0 {
        return -2;
    }
    let probe = unsafe {
        libc::openat(
            fd,
            b".probe\0".as_ptr() as *const c_char,
            libc::O_WRONLY | libc::O_CREAT | libc::O_EXCL | libc::O_CLOEXEC,
            0o600,
        )
    };
    if probe < 0 {
        unsafe { libc::close(fd) };
        return -3;
    }
    unsafe {
        libc::unlinkat(fd, b".probe\0".as_ptr() as *const c_char, 0);
    }
    unsafe {
        DIR_FD = fd;
        SDK_INT = sdk_int;
        if !process.is_null() {
            let mut len = 0usize;
            while len < 64 && *process.add(len) != 0 {
                len += 1;
            }
            core::ptr::copy_nonoverlapping(
                process as *const u8,
                PROCESS_NAME.as_mut_ptr(),
                len,
            );
        }
    }
    collect_maps();
    install_handlers();
    init_alt_stack();
    INITIALIZED.store(true, Ordering::SeqCst);
    0
}

#[no_mangle]
#[cfg(target_os = "android")]
pub extern "C" fn xp_crash_crumb(kind: u8, code: u16, payload: u64) -> c_int {
    if !INITIALIZED.load(Ordering::SeqCst) {
        return -1;
    }
    record_crumb(kind, code, payload)
}

#[no_mangle]
#[cfg(target_os = "android")]
pub extern "C" fn xp_crash_register_module(
    start: u64,
    end: u64,
    kind: u8,
    package: *const c_char,
    version_code: u64,
    fingerprint: u64,
) -> c_int {
    if package.is_null() {
        return -1;
    }
    let mut len = 0usize;
    unsafe {
        while len < 64 && *package.add(len) != 0 {
            len += 1;
        }
    }
    let mut buf = [0u8; 64];
    unsafe {
        core::ptr::copy_nonoverlapping(package as *const u8, buf.as_mut_ptr(), len);
    }
    let result = register_module(start, end, kind, &buf, version_code, fingerprint);
    if result == 0 {
        collect_maps();
    }
    result
}

#[cfg(target_os = "android")]
pub extern "C" fn xp_crash_handler(sig: c_int, info: *mut libc::siginfo_t, context: *mut libc::ucontext_t) {
    if IN_HANDLER.swap(true, Ordering::SeqCst) {
        forward_default(sig, info, context);
        return;
    }
    let (pc, sp, fp) = handler::read_signal_context(context);
    let fault = handler::fault_address(context);
    let sigcode = if info.is_null() {
        0
    } else {
        unsafe { (*info).si_code as u32 }
    };
    let frames = unwind::capture_frames(pc, sp, fp);
    let map_count = (handler::MAP_COUNT.load(Ordering::Relaxed) as usize).min(MAX_MAPS);
    let module_count = (MODULE_COUNT.load(Ordering::Relaxed) as usize).min(MAX_MODULES);
    let crumb_count = (handler::CRUMB_COUNT.load(Ordering::Relaxed) as usize).min(MAX_CRUMBS);
    let mut flags = compute_flags();
    if frames.is_truncated() {
        flags |= layout::FLAG_FRAME_OVERFLOW;
    }
    let frames_len = frames.len().min(MAX_FRAMES);
    let record_size = (layout::HEADER_SIZE
        + frames_len * layout::FRAME_SIZE
        + map_count * layout::MAP_SIZE
        + module_count * layout::MODULE_SIZE
        + crumb_count * layout::CRUMB_SIZE
        + layout::FOOTER_SIZE) as u32;
    unsafe {
        let buffer = &mut *core::ptr::addr_of_mut!(BUFFER);
        let process = &*core::ptr::addr_of!(PROCESS_NAME);
        let thread_name = current_thread_name();
        fill_header(
            buffer,
            sig as u32,
            sigcode,
            fault,
            process,
            &thread_name,
            SDK_INT,
            frames_len as u16,
            map_count as u16,
            module_count as u16,
            crumb_count as u16,
            record_size,
            flags,
        );
        write_frames(buffer, &frames);
        write_maps(buffer, map_count);
        write_modules(buffer, module_count);
        write_crumbs(buffer, crumb_count);
        write_footer(buffer, record_size as usize, frames.is_truncated());
        let dir_fd = DIR_FD;
        publish_record(buffer, record_size as usize, dir_fd, unsafe { libc::getpid() as u32 }, thread_id(), now_ms());
    }
    forward_previous(sig, info, context);
}

#[cfg(target_os = "android")]
fn forward_previous(sig: c_int, info: *mut libc::siginfo_t, context: *mut libc::ucontext_t) {
    let previous = prev_action(sig);
    if previous.handler == 0 {
        forward_default(sig, info, context);
        return;
    }
    if previous.handler == libc::SIG_DFL || previous.handler == libc::SIG_IGN {
        forward_default(sig, info, context);
        return;
    }
    unsafe {
        let func: extern "C" fn(c_int, *mut libc::siginfo_t, *mut libc::ucontext_t) =
            core::mem::transmute(previous.handler);
        func(sig, info, context);
    }
}

#[cfg(target_os = "android")]
fn forward_default(sig: c_int, info: *mut libc::siginfo_t, context: *mut libc::ucontext_t) {
    unsafe {
        let mut action: libc::sigaction = core::mem::zeroed();
        action.sa_sigaction = libc::SIG_DFL;
        libc::sigemptyset(&mut action.sa_mask);
        action.sa_flags = 0;
        libc::sigaction(sig, &action, core::ptr::null_mut());
        let pid = libc::getpid();
        let tid = libc::gettid();
        libc::tgkill(pid, tid, sig);
    }
    let _ = (info, context);
    unsafe {
        libc::_exit(128 + sig);
    }
}

#[cfg(target_os = "android")]
fn current_thread_name() -> [u8; 16] {
    let mut name = [0u8; 16];
    unsafe {
        let rc = libc::syscall(libc::SYS_gettid);
        let tid = rc as i32;
        let path = b"/proc/self/task/";
        let mut digits = [0u8; 12];
        let mut index = digits.len();
        let mut value = tid;
        if value > 0 {
            while value > 0 && index > 0 {
                index -= 1;
                digits[index] = b'0' + (value % 10) as u8;
                value /= 10;
            }
        }
        let mut path_buf = [0u8; 64];
        path_buf[..path.len()].copy_from_slice(path);
        let mut cursor = path.len();
        for i in index..digits.len() {
            path_buf[cursor] = digits[i];
            cursor += 1;
        }
        path_buf[cursor] = b'c';
        cursor += 1;
        path_buf[cursor] = b'o';
        cursor += 1;
        path_buf[cursor] = b'm';
        cursor += 1;
        path_buf[cursor] = b'm';
        cursor += 1;
        path_buf[cursor] = 0;
        let fd = libc::open(path_buf.as_ptr() as *const c_char, libc::O_RDONLY);
        if fd >= 0 {
            let mut buffer = [0u8; 256];
            let n = libc::read(fd, buffer.as_mut_ptr() as *mut libc::c_void, buffer.len());
            libc::close(fd);
            if n > 0 {
                let length = (n as usize).min(name.len());
                name[..length].copy_from_slice(&buffer[..length]);
                for slot in name.iter_mut() {
                    if *slot == b'\n' || *slot == b'\r' {
                        *slot = 0;
                        break;
                    }
                }
            }
        }
    }
    name
}
