use core::ffi::{c_char, c_int, c_void};
use core::sync::atomic::{AtomicBool, AtomicU32, Ordering};

use libc::c_void as libc_void;

use crate::layout::{
    get_u32, put_u32, Crumb, Frame, Header, MapEntry, ModuleEntry, ABI_ARM64, ABI_ARMV7,
    ABI_X86_64, FLAG_CRUMB_OVERFLOW, FLAG_FRAME_OVERFLOW, FLAG_MAP_OVERFLOW, MAP_INDEX_UNMAPPED,
    MAX_CRUMBS, MAX_FRAMES, MAX_MAPS, MAX_MODULES, RECORD_SIZE, VERSION,
};

#[cfg(target_os = "android")]
pub type SignalContext = libc::ucontext_t;

#[cfg(not(target_os = "android"))]
pub type SignalContext = core::ffi::c_void;

pub const CRASH_DIR_FD: AtomicI32Alias = AtomicI32Alias::new(-1);

pub struct AtomicI32Alias {
    value: AtomicU32,
}

impl AtomicI32Alias {
    pub const fn new(value: i32) -> Self {
        AtomicI32Alias {
            value: AtomicU32::new(value as u32),
        }
    }

    pub fn load(&self) -> i32 {
        self.value.load(Ordering::Relaxed) as i32
    }

    pub fn store(&self, value: i32) {
        self.value.store(value as u32, Ordering::Relaxed);
    }
}

pub static IN_HANDLER: AtomicBool = AtomicBool::new(false);
pub static INITIALIZED: AtomicBool = AtomicBool::new(false);
pub static CRUMB_HEAD: AtomicU32 = AtomicU32::new(0);
pub static CRUMB_COUNT: AtomicU32 = AtomicU32::new(0);
pub static CRUMB_OVERFLOW: AtomicBool = AtomicBool::new(false);
pub static MODULE_COUNT: AtomicU32 = AtomicU32::new(0);
pub static NEXT_MODULE_ID: AtomicU32 = AtomicU32::new(1);

pub static mut CRUMBS: [Crumb; MAX_CRUMBS] = [Crumb {
    ts_ms: 0,
    kind: 0,
    code: 0,
    payload: 0,
}; MAX_CRUMBS];

pub static mut MODULES: [ModuleEntry; MAX_MODULES] = [ModuleEntry {
    id: 0,
    kind: 0,
    package: [0; 64],
    version_code: 0,
    fingerprint: 0,
}; MAX_MODULES];

pub static mut MAPS: [MapEntry; MAX_MAPS] = [MapEntry {
    start: 0,
    end: 0,
    offset: 0,
    module_id: 0,
    build_id: [0; 20],
}; MAX_MAPS];

pub static mut BUFFER: [u8; RECORD_SIZE] = [0; RECORD_SIZE];

#[derive(Clone, Copy)]
pub struct PreviousAction {
    pub handler: usize,
    pub flags: u32,
    pub restorer: usize,
    pub mask: u64,
}

pub static mut PREVIOUS: [PreviousAction; 6] = [PreviousAction {
    handler: 0,
    flags: 0,
    restorer: 0,
    mask: 0,
}; 6];

pub static mut OLD_STACK: *mut libc_void = core::ptr::null_mut();
pub static mut OLD_STACK_SIZE: usize = 0;

#[cfg(target_os = "android")]
pub static SIGNAL_LIST: [c_int; 6] = [
    libc::SIGSEGV,
    libc::SIGBUS,
    libc::SIGILL,
    libc::SIGFPE,
    libc::SIGABRT,
    libc::SIGTRAP,
];

#[cfg(not(target_os = "android"))]
pub static SIGNAL_LIST: [c_int; 6] = [0, 0, 0, 0, 0, 0];

pub fn signal_index(sig: c_int) -> Option<usize> {
    SIGNAL_LIST.iter().position(|&s| s == sig)
}

pub fn abi_of_target() -> u8 {
    #[cfg(target_arch = "aarch64")]
    {
        ABI_ARM64
    }
    #[cfg(target_arch = "arm")]
    {
        ABI_ARMV7
    }
    #[cfg(target_arch = "x86_64")]
    {
        ABI_X86_64
    }
    #[cfg(not(any(target_arch = "aarch64", target_arch = "arm", target_arch = "x86_64")))]
    {
        0
    }
}

pub fn now_ms() -> u64 {
    #[cfg(target_os = "android")]
    {
        let mut ts = core::mem::MaybeUninit::<libc::timespec>::uninit();
        unsafe {
            libc::clock_gettime(libc::CLOCK_REALTIME, ts.as_mut_ptr());
            let ts = ts.assume_init();
            (ts.tv_sec as u64)
                .wrapping_mul(1000)
                .wrapping_add((ts.tv_nsec as u64) / 1_000_000)
        }
    }
    #[cfg(not(target_os = "android"))]
    {
        0
    }
}

pub fn thread_id() -> u32 {
    unsafe { libc::gettid() as u32 }
}

pub fn record_crumb(kind: u8, code: u16, payload: u64) -> i32 {
    let head = CRUMB_HEAD.load(Ordering::Relaxed);
    let index = (head as usize) % MAX_CRUMBS;
    let count = CRUMB_COUNT.load(Ordering::Relaxed);
    if count < MAX_CRUMBS as u32 {
        CRUMB_COUNT.store(count + 1, Ordering::Relaxed);
    } else {
        CRUMB_OVERFLOW.store(true, Ordering::Relaxed);
    }
    unsafe {
        CRUMBS[index] = Crumb {
            ts_ms: now_ms(),
            kind,
            code,
            payload,
        };
    }
    CRUMB_HEAD.store(head.wrapping_add(1), Ordering::Relaxed);
    0
}

pub fn register_module(
    start: u64,
    end: u64,
    kind: u8,
    package: &[u8],
    version_code: u64,
    fingerprint: u64,
) -> i32 {
    let count = MODULE_COUNT.load(Ordering::Relaxed);
    if count as usize >= MAX_MODULES {
        return -1;
    }
    let id = NEXT_MODULE_ID.fetch_add(1, Ordering::Relaxed);
    let mut entry = ModuleEntry {
        id,
        kind,
        package: [0; 64],
        version_code,
        fingerprint,
    };
    crate::layout::copy_c_str(package, &mut entry.package);
    unsafe {
        MODULES[count as usize] = entry;
    }
    MODULE_COUNT.store(count + 1, Ordering::Relaxed);
    0
}

pub fn module_for_address(pc: u64) -> (u32, u32, u64) {
    let count = MODULE_COUNT.load(Ordering::Relaxed);
    for i in 0..count as usize {
        let module = unsafe { MODULES[i] };
        return (module.id, module.kind as u32, module.fingerprint);
    }
    (0, 0, 0)
}

pub fn map_for_address(pc: u64) -> Option<(usize, u32)> {
    let count = (MAP_COUNT.load(Ordering::Relaxed) as usize).min(MAX_MAPS);
    for i in 0..count {
        let map = unsafe { MAPS[i] };
        if pc >= map.start && pc < map.end {
            return Some((i, map.module_id));
        }
    }
    None
}

pub static MAP_COUNT: AtomicU32 = AtomicU32::new(0);

const KIND_SYSTEM_RANGE: u8 = 255;

pub fn install_handlers() {
    #[cfg(target_os = "android")]
    {
        for sig in SIGNAL_LIST.iter() {
            let mut action: libc::sigaction = unsafe { core::mem::zeroed() };
            action.sa_flags = libc::SA_SIGINFO | libc::SA_ONSTACK;
            unsafe { libc::sigemptyset(&mut action.sa_mask) };
            action.sa_sigaction = crate::xp_crash_handler as usize;
            let mut previous: libc::sigaction = unsafe { core::mem::zeroed() };
            let rc = unsafe { libc::sigaction(*sig, &action, &mut previous) };
            if rc != 0 {
                continue;
            }
            set_prev_action(
                *sig,
                PreviousAction {
                    handler: previous.sa_sigaction,
                    flags: previous.sa_flags as u32,
                    restorer: 0,
                    mask: 0,
                },
            );
        }
    }
}

pub fn init_alt_stack() {
    #[cfg(target_os = "android")]
    {
        let size = if libc::SIGSTKSZ > 16 * 1024 {
            libc::SIGSTKSZ
        } else {
            16 * 1024
        };
        unsafe {
            let stack = libc::malloc(size);
            if stack.is_null() {
                return;
            }
            let alt: libc::stack_t = libc::stack_t {
                ss_sp: stack,
                ss_flags: 0,
                ss_size: size,
            };
            if libc::sigaltstack(&alt, core::ptr::null_mut()) != 0 {
                libc::free(stack);
                return;
            }
            OLD_STACK = alt.ss_sp;
            OLD_STACK_SIZE = size;
        }
    }
}

pub fn collect_maps() -> usize {
    let mut count = 0usize;
    let fd = unsafe { libc::open(b"/proc/self/maps\0".as_ptr() as *const c_char, libc::O_RDONLY) };
    if fd < 0 {
        return 0;
    }
    let mut buf = [0u8; 8192];
    let mut carry = [0u8; 256];
    let mut carry_len = 0usize;
    loop {
        let n = unsafe { libc::read(fd, buf.as_mut_ptr() as *mut c_void, buf.len()) };
        if n <= 0 {
            break;
        }
        let mut data = [0u8; 8448];
        data[..carry_len].copy_from_slice(&carry[..carry_len]);
        data[carry_len..carry_len + n as usize].copy_from_slice(&buf[..n as usize]);
        let total = carry_len + n as usize;
        let mut start = 0usize;
        while start < total {
            let mut end = start;
            while end < total && data[end] != b'\n' {
                end += 1;
            }
            if end > start {
                if let Some(map) = parse_map_line(&data[start..end]) {
                    if count < MAX_MAPS {
                        unsafe {
                            MAPS[count] = map;
                        }
                        count += 1;
                    } else {
                        MAP_OVERFLOW_FLAG.store(true, Ordering::Relaxed);
                    }
                }
            }
            if end < total {
                start = end + 1;
            } else {
                carry_len = total - start;
                if carry_len > carry.len() {
                    carry_len = carry.len();
                }
                carry[..carry_len].copy_from_slice(&data[start..start + carry_len]);
                break;
            }
        }
    }
    unsafe { libc::close(fd) };
    MAP_COUNT.store(count as u32, Ordering::Relaxed);
    count
}

pub static MAP_OVERFLOW_FLAG: AtomicBool = AtomicBool::new(false);

fn parse_map_line(line: &[u8]) -> Option<MapEntry> {
    if line.len() < 10 {
        return None;
    }
    if line[0] != b'0' && line[0] != b'1' && line[0] != b'2' && line[0] != b'3' && line[0] != b'4'
        && line[0] != b'5' && line[0] != b'6' && line[0] != b'7' && line[0] != b'8'
        && line[0] != b'9' && line[0] != b'a' && line[0] != b'b' && line[0] != b'c'
        && line[0] != b'd' && line[0] != b'e' && line[0] != b'f'
    {
        return None;
    }
    let mut pos = 0usize;
    let start = parse_hex(line, &mut pos)?;
    if pos >= line.len() || line[pos] != b'-' {
        return None;
    }
    pos += 1;
    let end = parse_hex(line, &mut pos)?;
    if pos >= line.len() || line[pos] != b' ' {
        return None;
    }
    pos += 1;
    let perms = &line[pos..(pos + 4).min(line.len())];
    if perms.len() < 4 {
        return None;
    }
    if perms[2] != b'x' {
        return None;
    }
    pos += 4;
    if pos >= line.len() || line[pos] != b' ' {
        return None;
    }
    pos += 1;
    let offset = parse_hex(line, &mut pos)?;
    while pos < line.len() && line[pos] == b' ' {
        pos += 1;
    }
    let dev_start = pos;
    while pos < line.len() && line[pos] != b' ' {
        pos += 1;
    }
    let _dev = &line[dev_start..pos];
    while pos < line.len() && line[pos] == b' ' {
        pos += 1;
    }
    let inode = parse_dec(line, &mut pos)?;
    let _ = inode;
    while pos < line.len() && line[pos] == b' ' {
        pos += 1;
    }
    let path_start = pos;
    while pos < line.len() && line[pos] != b' ' {
        pos += 1;
    }
    let path = &line[path_start..pos];
    let module_id = module_id_for_path(path);
    Some(MapEntry {
        start,
        end,
        offset,
        module_id,
        build_id: build_id_for_path(path),
    })
}

fn parse_hex(line: &[u8], pos: &mut usize) -> Option<u64> {
    let mut value = 0u64;
    let mut digits = 0usize;
    while *pos < line.len() {
        let c = line[*pos];
        let digit = match c {
            b'0'..=b'9' => (c - b'0') as u64,
            b'a'..=b'f' => (c - b'a' + 10) as u64,
            b'A'..=b'F' => (c - b'A' + 10) as u64,
            _ => break,
        };
        value = value.checked_mul(16)?.checked_add(digit)?;
        digits += 1;
        *pos += 1;
    }
    if digits == 0 {
        None
    } else {
        Some(value)
    }
}

fn parse_dec(line: &[u8], pos: &mut usize) -> Option<u64> {
    let mut value = 0u64;
    let mut digits = 0usize;
    while *pos < line.len() {
        let c = line[*pos];
        if !c.is_ascii_digit() {
            break;
        }
        value = value.checked_mul(10)?.checked_add((c - b'0') as u64)?;
        digits += 1;
        *pos += 1;
    }
    if digits == 0 {
        None
    } else {
        Some(value)
    }
}

fn module_id_for_path(path: &[u8]) -> u32 {
    if path.is_empty() {
        return 0;
    }
    let count = MODULE_COUNT.load(Ordering::Relaxed);
    for i in 0..count as usize {
        let module = unsafe { MODULES[i] };
        let mut module_path = [0u8; 64];
        crate::layout::copy_c_str(&module.package, &mut module_path);
        if !module_path.is_empty() && path.starts_with(&module_path) {
            return module.id;
        }
    }
    0
}

fn build_id_for_path(_path: &[u8]) -> [u8; 20] {
    [0u8; 20]
}

pub fn fill_header(
    buffer: &mut [u8],
    signal: u32,
    sigcode: u32,
    fault_addr: u64,
    process: &[u8],
    thread_name: &[u8],
    sdk_int: u32,
    frames_len: u16,
    maps_len: u16,
    modules_len: u16,
    crumbs_len: u16,
    record_size: u32,
    flags: u32,
) {
    let mut proc_buf = [0u8; 64];
    crate::layout::copy_c_str(process, &mut proc_buf);
    let mut name_buf = [0u8; 16];
    crate::layout::copy_c_str(thread_name, &mut name_buf);
    let header = Header {
        version: VERSION,
        abi: abi_of_target(),
        ptr_width: core::mem::size_of::<usize>() as u8,
        flags,
        pid: unsafe { libc::getpid() as u32 },
        uid: unsafe { libc::getuid() as u32 },
        tid: thread_id(),
        sdk_int,
        ts_ms: now_ms(),
        signal,
        sigcode,
        fault_addr,
        process: proc_buf,
        thread_name: name_buf,
        frames_len,
        maps_len,
        modules_len,
        crumbs_len,
        record_size,
    };
    header.write(&mut buffer[..144]);
}

pub fn write_frames(buffer: &mut [u8], frames: &[Frame]) {
    let mut offset = 144usize;
    for frame in frames {
        frame.write(&mut buffer[offset..offset + 28]);
        offset += 28;
    }
}

pub fn write_maps(buffer: &mut [u8], count: usize) {
    let count = count.min(MAX_MAPS);
    let mut offset = 144 + MAX_FRAMES * 28;
    for i in 0..count {
        unsafe { MAPS[i] }.write(&mut buffer[offset..offset + 48]);
        offset += 48;
    }
}

pub fn write_modules(buffer: &mut [u8], count: usize) {
    let count = count.min(MAX_MODULES);
    let mut offset = 144 + MAX_FRAMES * 28 + MAX_MAPS * 48;
    for i in 0..count {
        unsafe { MODULES[i] }.write(&mut buffer[offset..offset + 85]);
        offset += 85;
    }
}

pub fn write_crumbs(buffer: &mut [u8], count: usize) {
    let mut offset = 144 + MAX_FRAMES * 28 + MAX_MAPS * 48 + MAX_MODULES * 85;
    let head = CRUMB_HEAD.load(Ordering::Relaxed) as usize;
    let total = CRUMB_COUNT.load(Ordering::Relaxed) as usize;
    let available = total.min(MAX_CRUMBS);
    let start = head.wrapping_sub(available);
    for i in 0..available {
        let index = (start.wrapping_add(i)) % MAX_CRUMBS;
        unsafe { CRUMBS[index] }.write(&mut buffer[offset..offset + 19]);
        offset += 19;
    }
}

pub fn compute_flags() -> u32 {
    let mut flags = 0u32;
    if CRUMB_OVERFLOW.load(Ordering::Relaxed) {
        flags |= FLAG_CRUMB_OVERFLOW;
    }
    if MAP_OVERFLOW_FLAG.load(Ordering::Relaxed) {
        flags |= FLAG_MAP_OVERFLOW;
    }
    if FRAME_OVERFLOW_FLAG.load(Ordering::Relaxed) {
        flags |= FLAG_FRAME_OVERFLOW;
    }
    flags
}

pub static FRAME_OVERFLOW_FLAG: AtomicBool = AtomicBool::new(false);

pub fn map_index_for(pc: u64) -> u32 {
    match map_for_address(pc) {
        Some((index, _)) => index as u32,
        None => MAP_INDEX_UNMAPPED,
    }
}

pub fn read_signal_context(context: *mut SignalContext) -> (u64, u64, u64) {
    #[cfg(target_os = "android")]
    {
        if context.is_null() {
            return (0, 0, 0);
        }
        unsafe {
            #[cfg(target_arch = "aarch64")]
            {
                let uc = &*context;
                (
                    uc.uc_mcontext.pc as u64,
                    uc.uc_mcontext.sp as u64,
                    uc.uc_mcontext.regs[29] as u64,
                )
            }
            #[cfg(target_arch = "x86_64")]
            {
                let uc = &*context;
                (
                    uc.uc_mcontext.gregs[libc::REG_RIP as usize] as u64,
                    uc.uc_mcontext.gregs[libc::REG_RSP as usize] as u64,
                    uc.uc_mcontext.gregs[libc::REG_RBP as usize] as u64,
                )
            }
            #[cfg(target_arch = "arm")]
            {
                let uc = &*context;
                (
                    uc.uc_mcontext.arm_pc as u64,
                    uc.uc_mcontext.arm_sp as u64,
                    uc.uc_mcontext.arm_fp as u64,
                )
            }
        }
    }
    #[cfg(not(target_os = "android"))]
    {
        let _ = context;
        (0, 0, 0)
    }
}

pub fn fault_address(context: *mut SignalContext) -> u64 {
    #[cfg(target_arch = "aarch64")]
    {
        if context.is_null() {
            return 0;
        }
        unsafe {
            let uc = &*context;
            uc.uc_mcontext.fault_address as u64
        }
    }
    #[cfg(target_arch = "x86_64")]
    {
        if context.is_null() {
            return 0;
        }
        unsafe {
            let uc = &*context;
            uc.uc_mcontext.gregs[libc::REG_CR2 as usize] as u64
        }
    }
    #[cfg(not(any(target_arch = "aarch64", target_arch = "x86_64")))]
    {
        let _ = context;
        0
    }
}

pub fn prev_action(sig: c_int) -> PreviousAction {
    match signal_index(sig) {
        Some(index) => unsafe { PREVIOUS[index] },
        None => PreviousAction {
            handler: 0,
            flags: 0,
            restorer: 0,
            mask: 0,
        },
    }
}

pub fn set_prev_action(sig: c_int, action: PreviousAction) {
    if let Some(index) = signal_index(sig) {
        unsafe {
            PREVIOUS[index] = action;
        }
    }
}

pub fn publish_record(buffer: &[u8], length: usize, dir_fd: i32, pid: u32, tid: u32, ts: u64) {
    let name = format_name(ts, pid, tid);
    let fd = unsafe {
        libc::openat(
            dir_fd,
            name.as_ptr() as *const c_char,
            libc::O_WRONLY | libc::O_CREAT | libc::O_TRUNC | libc::O_CLOEXEC,
            0o600,
        )
    };
    if fd < 0 {
        logcat_line(b"openat failed");
        return;
    }
    let mut written = 0usize;
    while written < length {
        let n = unsafe {
            libc::write(
                fd,
                buffer[written..].as_ptr() as *const c_void,
                length - written,
            )
        };
        if n <= 0 {
            break;
        }
        written += n as usize;
    }
    unsafe { libc::close(fd) };
}

fn format_name(ts: u64, pid: u32, tid: u32) -> [u8; 64] {
    let mut out = [0u8; 64];
    let mut index = 0usize;
    let mut push = |value: u64, out: &mut [u8], index: &mut usize| {
        let mut digits = [0u8; 20];
        let mut count = 0usize;
        if value == 0 {
            digits[0] = b'0';
            count = 1;
        } else {
            let mut v = value;
            while v > 0 {
                digits[count] = b'0' + (v % 10) as u8;
                v /= 10;
                count += 1;
            }
        }
        let mut i = count;
        while i > 0 {
            i -= 1;
            if *index < out.len() {
                out[*index] = digits[i];
                *index += 1;
            }
        }
    };
    push(ts, &mut out, &mut index);
    if index < out.len() {
        out[index] = b'-';
        index += 1;
    }
    push(pid as u64, &mut out, &mut index);
    if index < out.len() {
        out[index] = b'-';
        index += 1;
    }
    push(tid as u64, &mut out, &mut index);
    if index < out.len() {
        out[index] = b'.';
        index += 1;
    }
    let suffix = b"xpcr";
    let mut i = 0usize;
    while i < suffix.len() && index < out.len() {
        out[index] = suffix[i];
        index += 1;
        i += 1;
    }
    out
}

pub fn logcat_line(message: &[u8]) {
    unsafe {
        let tag = b"XPatchCrash\0";
        let __android_log_print = libc::dlsym(
            libc::RTLD_DEFAULT,
            b"__android_log_print\0".as_ptr() as *const c_char,
        );
        if __android_log_print.is_null() {
            return;
        }
        let func: extern "C" fn(c_int, *const c_char, *const c_char, ...) -> c_int =
            core::mem::transmute(__android_log_print);
        let mut text = [0u8; 128];
        let length = message.len().min(text.len() - 1);
        text[..length].copy_from_slice(&message[..length]);
        func(6, tag.as_ptr() as *const c_char, text.as_ptr() as *const c_char);
    }
}

pub fn footer_crc(buffer: &[u8], length: usize) -> u32 {
    crc32fast::hash(&buffer[..length])
}

pub fn write_footer(buffer: &mut [u8], length: usize, truncated: bool) {
    let crc = crc32fast::hash(&buffer[..length - 8]);
    put_u32(&mut buffer[length - 8..length - 4], crc);
    buffer[length - 4] = if truncated { 1 } else { 0 };
    buffer[length - 3] = 0;
    buffer[length - 2] = 0;
    buffer[length - 1] = 0;
}

pub fn read_record_size(buffer: &[u8]) -> u32 {
    get_u32(&buffer[140..144])
}
