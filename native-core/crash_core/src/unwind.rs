use crate::handler::map_index_for;
use crate::layout::{Frame, MAP_INDEX_UNMAPPED};

const MAX_FRAMES: usize = 64;

#[cfg(target_arch = "aarch64")]
mod native {
    use alloc::vec::Vec;
    use framehop::aarch64::{CacheAarch64, UnwindRegsAarch64, UnwinderAarch64};
    use framehop::MayAllocateDuringUnwind;

    pub type Cache = CacheAarch64<MayAllocateDuringUnwind>;
    pub type Unwinder = UnwinderAarch64<Vec<u8>, MayAllocateDuringUnwind>;

    pub fn regs(pc: u64, sp: u64, fp: u64) -> UnwindRegsAarch64 {
        let mut regs = UnwindRegsAarch64::new(0, sp, fp);
        regs.set_lr(pc);
        regs
    }
}

#[cfg(target_arch = "x86_64")]
mod native {
    use alloc::vec::Vec;
    use framehop::x86_64::{CacheX86_64, UnwindRegsX86_64, UnwinderX86_64};
    use framehop::MayAllocateDuringUnwind;

    pub type Cache = CacheX86_64<MayAllocateDuringUnwind>;
    pub type Unwinder = UnwinderX86_64<Vec<u8>, MayAllocateDuringUnwind>;

    pub fn regs(pc: u64, sp: u64, fp: u64) -> UnwindRegsX86_64 {
        let mut regs = UnwindRegsX86_64::new(pc, sp, fp);
        regs.set_ip(pc);
        regs.set_sp(sp);
        regs.set_bp(fp);
        regs
    }
}

#[cfg(any(target_arch = "aarch64", target_arch = "x86_64"))]
pub struct State {
    unwinder: native::Unwinder,
    cache: native::Cache,
}

#[cfg(any(target_arch = "aarch64", target_arch = "x86_64"))]
static mut STATE: Option<State> = None;

#[cfg(any(target_arch = "aarch64", target_arch = "x86_64"))]
pub fn init_unwinder() {
    unsafe {
        STATE = Some(State {
            unwinder: native::Unwinder::new(),
            cache: native::Cache::new(),
        });
    }
}

#[cfg(not(any(target_arch = "aarch64", target_arch = "x86_64")))]
pub fn init_unwinder() {}

pub struct Frames {
    items: [Frame; MAX_FRAMES],
    len: usize,
    truncated: bool,
}

impl Frames {
    pub fn new() -> Self {
        Frames {
            items: [Frame {
                pc: 0,
                sp: 0,
                fp: 0,
                map_index: MAP_INDEX_UNMAPPED,
            }; MAX_FRAMES],
            len: 0,
            truncated: false,
        }
    }

    pub fn len(&self) -> usize {
        self.len
    }

    pub fn is_truncated(&self) -> bool {
        self.truncated
    }

    fn push(&mut self, frame: Frame) {
        if self.len < MAX_FRAMES {
            self.items[self.len] = frame;
            self.len += 1;
        } else {
            self.truncated = true;
        }
    }
}

impl core::ops::Deref for Frames {
    type Target = [Frame];

    fn deref(&self) -> &[Frame] {
        &self.items[..self.len]
    }
}

pub fn capture_frames(pc: u64, sp: u64, fp: u64) -> Frames {
    let mut frames = Frames::new();
    if pc != 0 {
        frames.push(Frame {
            pc,
            sp,
            fp,
            map_index: MAP_INDEX_UNMAPPED,
        });
    }
    #[cfg(any(target_arch = "aarch64", target_arch = "x86_64"))]
    capture_framehop(pc, sp, fp, &mut frames);
    if frames.len() < 3 {
        capture_frame_pointer(fp, &mut frames);
    }
    for index in 0..frames.len {
        let pc = frames.items[index].pc;
        frames.items[index].map_index = map_index_for(pc);
    }
    frames
}

#[cfg(any(target_arch = "aarch64", target_arch = "x86_64"))]
fn capture_framehop(pc: u64, sp: u64, fp: u64, frames: &mut Frames) {
    use framehop::{FrameAddress, UnwindIterator};
    let state = unsafe {
        match &mut *core::ptr::addr_of_mut!(STATE) {
            Some(state) => state,
            None => return,
        }
    };
    let regs = native::regs(pc, sp, fp);
    let mut read_stack = |addr: u64| -> Result<u64, ()> { Ok(read_u64(addr)) };
    let mut iter = UnwindIterator::new(&state.unwinder, pc, regs, &mut state.cache, &mut read_stack);
    loop {
        let address = match iter.next() {
            Ok(Some(FrameAddress::InstructionPointer(address))) => address,
            Ok(Some(FrameAddress::ReturnAddress(address))) => address.get(),
            Ok(None) => break,
            Err(_) => break,
        };
        frames.push(Frame {
            pc: address,
            sp: 0,
            fp: 0,
            map_index: MAP_INDEX_UNMAPPED,
        });
        if frames.len() >= MAX_FRAMES {
            break;
        }
    }
}

fn capture_frame_pointer(fp: u64, frames: &mut Frames) {
    #[cfg(any(target_arch = "aarch64", target_arch = "x86_64"))]
    {
        let mut current_fp = fp;
        let mut previous = 0u64;
        let mut count = 0usize;
        while current_fp != 0 && count < MAX_FRAMES {
            if current_fp % 8 != 0 || current_fp < 0x1000 {
                break;
            }
            let next_fp = read_u64(current_fp);
            let return_pc = read_u64(current_fp + 8);
            if return_pc == 0 || return_pc == previous {
                break;
            }
            frames.push(Frame {
                pc: return_pc,
                sp: 0,
                fp: current_fp,
                map_index: MAP_INDEX_UNMAPPED,
            });
            previous = current_fp;
            current_fp = next_fp;
            count += 1;
        }
    }
    #[cfg(not(any(target_arch = "aarch64", target_arch = "x86_64")))]
    {
        let _ = (fp, frames);
    }
}

#[cfg(any(target_arch = "aarch64", target_arch = "x86_64"))]
fn read_u64(address: u64) -> u64 {
    unsafe { core::ptr::read_unaligned(address as *const u64) }
}

#[cfg(not(any(target_arch = "aarch64", target_arch = "x86_64")))]
fn read_u64(_address: u64) -> u64 {
    0
}
