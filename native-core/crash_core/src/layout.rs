use zerocopy::byteorder::little_endian::{U16, U32, U64};

pub const HEADER_SIZE: usize = 144;
pub const FRAME_SIZE: usize = 28;
pub const MAP_SIZE: usize = 48;
pub const MODULE_SIZE: usize = 85;
pub const CRUMB_SIZE: usize = 19;
pub const FOOTER_SIZE: usize = 8;

pub const MAX_FRAMES: usize = 64;
pub const MAX_MAPS: usize = 128;
pub const MAX_MODULES: usize = 16;
pub const MAX_CRUMBS: usize = 64;

pub const RECORD_SIZE: usize = HEADER_SIZE
    + MAX_FRAMES * FRAME_SIZE
    + MAX_MAPS * MAP_SIZE
    + MAX_MODULES * MODULE_SIZE
    + MAX_CRUMBS * CRUMB_SIZE
    + FOOTER_SIZE;

pub const MAGIC: [u8; 4] = *b"XPCR";
pub const VERSION: u16 = 1;

pub const ABI_ARM64: u8 = 1;
pub const ABI_ARMV7: u8 = 2;
pub const ABI_X86_64: u8 = 3;

pub const MAP_INDEX_UNMAPPED: u32 = 0xFFFF;

pub const KIND_HOOK_CORE: u8 = 1;
pub const KIND_MODULE: u8 = 2;
pub const KIND_SYSTEM: u8 = 3;

pub const FLAG_CRUMB_OVERFLOW: u32 = 0x0000_0001;
pub const FLAG_FRAME_OVERFLOW: u32 = 0x0000_0002;
pub const FLAG_MAP_OVERFLOW: u32 = 0x0000_0004;

#[derive(Clone, Copy)]
pub struct Header {
    pub version: u16,
    pub abi: u8,
    pub ptr_width: u8,
    pub flags: u32,
    pub pid: u32,
    pub uid: u32,
    pub tid: u32,
    pub sdk_int: u32,
    pub ts_ms: u64,
    pub signal: u32,
    pub sigcode: u32,
    pub fault_addr: u64,
    pub process: [u8; 64],
    pub thread_name: [u8; 16],
    pub frames_len: u16,
    pub maps_len: u16,
    pub modules_len: u16,
    pub crumbs_len: u16,
    pub record_size: u32,
}

impl Header {
    pub fn write(&self, out: &mut [u8]) {
        out[0..4].copy_from_slice(&MAGIC);
        put_u16(&mut out[4..6], self.version);
        out[6] = self.abi;
        out[7] = self.ptr_width;
        put_u32(&mut out[8..12], self.flags);
        put_u32(&mut out[12..16], self.pid);
        put_u32(&mut out[16..20], self.uid);
        put_u32(&mut out[20..24], self.tid);
        put_u32(&mut out[24..28], self.sdk_int);
        put_u64(&mut out[28..36], self.ts_ms);
        put_u32(&mut out[36..40], self.signal);
        put_u32(&mut out[40..44], self.sigcode);
        put_u64(&mut out[44..52], self.fault_addr);
        out[52..116].copy_from_slice(&self.process);
        out[116..132].copy_from_slice(&self.thread_name);
        put_u16(&mut out[132..134], self.frames_len);
        put_u16(&mut out[134..136], self.maps_len);
        put_u16(&mut out[136..138], self.modules_len);
        put_u16(&mut out[138..140], self.crumbs_len);
        put_u32(&mut out[140..144], self.record_size);
    }
}

#[derive(Clone, Copy)]
pub struct Frame {
    pub pc: u64,
    pub sp: u64,
    pub fp: u64,
    pub map_index: u32,
}

impl Frame {
    pub fn write(&self, out: &mut [u8]) {
        put_u64(&mut out[0..8], self.pc);
        put_u64(&mut out[8..16], self.sp);
        put_u64(&mut out[16..24], self.fp);
        put_u32(&mut out[24..28], self.map_index);
    }
}

#[derive(Clone, Copy)]
pub struct MapEntry {
    pub start: u64,
    pub end: u64,
    pub offset: u64,
    pub module_id: u32,
    pub build_id: [u8; 20],
}

impl MapEntry {
    pub fn write(&self, out: &mut [u8]) {
        put_u64(&mut out[0..8], self.start);
        put_u64(&mut out[8..16], self.end);
        put_u64(&mut out[16..24], self.offset);
        put_u32(&mut out[24..28], self.module_id);
        out[28..48].copy_from_slice(&self.build_id);
    }
}

#[derive(Clone, Copy)]
pub struct ModuleEntry {
    pub id: u32,
    pub kind: u8,
    pub package: [u8; 64],
    pub version_code: u64,
    pub fingerprint: u64,
}

impl ModuleEntry {
    pub fn write(&self, out: &mut [u8]) {
        put_u32(&mut out[0..4], self.id);
        out[4] = self.kind;
        out[5..69].copy_from_slice(&self.package);
        put_u64(&mut out[69..77], self.version_code);
        put_u64(&mut out[77..85], self.fingerprint);
    }
}

#[derive(Clone, Copy)]
pub struct Crumb {
    pub ts_ms: u64,
    pub kind: u8,
    pub code: u16,
    pub payload: u64,
}

impl Crumb {
    pub fn write(&self, out: &mut [u8]) {
        put_u64(&mut out[0..8], self.ts_ms);
        out[8] = self.kind;
        put_u16(&mut out[9..11], self.code);
        put_u64(&mut out[11..19], self.payload);
    }
}

pub fn put_u16(out: &mut [u8], value: u16) {
    out[..2].copy_from_slice(&value.to_le_bytes());
}

pub fn put_u32(out: &mut [u8], value: u32) {
    out[..4].copy_from_slice(&value.to_le_bytes());
}

pub fn put_u64(out: &mut [u8], value: u64) {
    out[..8].copy_from_slice(&value.to_le_bytes());
}

pub fn get_u16(buf: &[u8]) -> u16 {
    u16::from_le_bytes([buf[0], buf[1]])
}

pub fn get_u32(buf: &[u8]) -> u32 {
    u32::from_le_bytes([buf[0], buf[1], buf[2], buf[3]])
}

pub fn get_u64(buf: &[u8]) -> u64 {
    u64::from_le_bytes([
        buf[0], buf[1], buf[2], buf[3], buf[4], buf[5], buf[6], buf[7],
    ])
}

pub fn copy_c_str(src: &[u8], dst: &mut [u8]) {
    let len = src.iter().position(|&b| b == 0).unwrap_or(src.len());
    let len = len.min(dst.len());
    dst[..len].copy_from_slice(&src[..len]);
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn section_sizes_match_spec() {
        assert_eq!(HEADER_SIZE, 144);
        assert_eq!(FRAME_SIZE, 28);
        assert_eq!(MAP_SIZE, 48);
        assert_eq!(MODULE_SIZE, 85);
        assert_eq!(CRUMB_SIZE, 19);
        assert_eq!(FOOTER_SIZE, 8);
    }

    #[test]
    fn record_size_is_within_buffer() {
        assert_eq!(RECORD_SIZE, 10664);
        assert!(RECORD_SIZE <= 16 * 1024);
    }

    #[test]
    fn header_roundtrip() {
        let mut process = [0u8; 64];
        process[..11].copy_from_slice(b"com.example");
        let mut thread_name = [0u8; 16];
        thread_name[..4].copy_from_slice(b"main");
        let header = Header {
            version: VERSION,
            abi: ABI_ARM64,
            ptr_width: 8,
            flags: 0x1122_3344,
            pid: 1234,
            uid: 1000,
            tid: 4321,
            sdk_int: 35,
            ts_ms: 1_700_000_000_123,
            signal: 11,
            sigcode: 22,
            fault_addr: 0x7fff_0000_1234,
            process,
            thread_name,
            frames_len: 2,
            maps_len: 3,
            modules_len: 4,
            crumbs_len: 5,
            record_size: RECORD_SIZE as u32,
        };
        let mut bytes = [0u8; HEADER_SIZE];
        header.write(&mut bytes);
        assert_eq!(&bytes[0..4], &MAGIC);
        assert_eq!(get_u16(&bytes[4..6]), VERSION);
        assert_eq!(bytes[6], ABI_ARM64);
        assert_eq!(bytes[7], 8);
        assert_eq!(get_u32(&bytes[8..12]), 0x1122_3344);
        assert_eq!(get_u32(&bytes[12..16]), 1234);
        assert_eq!(get_u32(&bytes[16..20]), 1000);
        assert_eq!(get_u32(&bytes[20..24]), 4321);
        assert_eq!(get_u32(&bytes[24..28]), 35);
        assert_eq!(get_u64(&bytes[28..36]), 1_700_000_000_123);
        assert_eq!(get_u32(&bytes[36..40]), 11);
        assert_eq!(get_u32(&bytes[40..44]), 22);
        assert_eq!(get_u64(&bytes[44..52]), 0x7fff_0000_1234);
        assert_eq!(&bytes[52..63], b"com.example");
        assert_eq!(&bytes[116..120], b"main");
        assert_eq!(get_u16(&bytes[132..134]), 2);
        assert_eq!(get_u16(&bytes[134..136]), 3);
        assert_eq!(get_u16(&bytes[136..138]), 4);
        assert_eq!(get_u16(&bytes[138..140]), 5);
        assert_eq!(get_u32(&bytes[140..144]), RECORD_SIZE as u32);
    }

    #[test]
    fn frame_roundtrip() {
        let frame = Frame {
            pc: 0x1000,
            sp: 0x2000,
            fp: 0x3000,
            map_index: MAP_INDEX_UNMAPPED,
        };
        let mut bytes = [0u8; FRAME_SIZE];
        frame.write(&mut bytes);
        assert_eq!(get_u64(&bytes[0..8]), 0x1000);
        assert_eq!(get_u64(&bytes[8..16]), 0x2000);
        assert_eq!(get_u64(&bytes[16..24]), 0x3000);
        assert_eq!(get_u32(&bytes[24..28]), MAP_INDEX_UNMAPPED);
    }

    #[test]
    fn map_roundtrip() {
        let map = MapEntry {
            start: 0x4000,
            end: 0x5000,
            offset: 0x6000,
            module_id: 7,
            build_id: [0xAB; 20],
        };
        let mut bytes = [0u8; MAP_SIZE];
        map.write(&mut bytes);
        assert_eq!(get_u64(&bytes[0..8]), 0x4000);
        assert_eq!(get_u64(&bytes[8..16]), 0x5000);
        assert_eq!(get_u64(&bytes[16..24]), 0x6000);
        assert_eq!(get_u32(&bytes[24..28]), 7);
        assert_eq!(&bytes[28..48], &[0xAB; 20]);
    }

    #[test]
    fn module_roundtrip() {
        let mut package = [0u8; 64];
        package[..8].copy_from_slice(b"com.test");
        let module = ModuleEntry {
            id: 1,
            kind: KIND_HOOK_CORE,
            package,
            version_code: 99,
            fingerprint: 123,
        };
        let mut bytes = [0u8; MODULE_SIZE];
        module.write(&mut bytes);
        assert_eq!(get_u32(&bytes[0..4]), 1);
        assert_eq!(bytes[4], KIND_HOOK_CORE);
        assert_eq!(&bytes[5..13], b"com.test");
        assert_eq!(get_u64(&bytes[69..77]), 99);
        assert_eq!(get_u64(&bytes[77..85]), 123);
    }

    #[test]
    fn crumb_roundtrip() {
        let crumb = Crumb {
            ts_ms: 55,
            kind: 3,
            code: 77,
            payload: 88,
        };
        let mut bytes = [0u8; CRUMB_SIZE];
        crumb.write(&mut bytes);
        assert_eq!(get_u64(&bytes[0..8]), 55);
        assert_eq!(bytes[8], 3);
        assert_eq!(get_u16(&bytes[9..11]), 77);
        assert_eq!(get_u64(&bytes[11..19]), 88);
    }
}
