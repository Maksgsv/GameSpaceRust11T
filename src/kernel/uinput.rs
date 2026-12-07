#[cfg(unix)]
use std::io::Write;
#[cfg(unix)]
use std::sync::atomic::{AtomicBool, Ordering};

use crate::error::{GameSpaceError, Result};

#[cfg(unix)]
static UINPUT_STOP_REQUESTED: AtomicBool = AtomicBool::new(false);

#[cfg(unix)]
extern "C" fn handle_uinput_stop_signal(_sig: libc::c_int) {
    UINPUT_STOP_REQUESTED.store(true, Ordering::SeqCst);
}

#[cfg(unix)]
fn install_uinput_signal_handlers() {
    UINPUT_STOP_REQUESTED.store(false, Ordering::SeqCst);
    unsafe {
        let mut act: libc::sigaction = std::mem::zeroed();
        act.sa_sigaction = handle_uinput_stop_signal as *const () as usize;
        libc::sigemptyset(&mut act.sa_mask);
        act.sa_flags = 0;
        libc::sigaction(libc::SIGTERM, &act, std::ptr::null_mut());
        libc::sigaction(libc::SIGINT, &act, std::ptr::null_mut());
        libc::sigaction(libc::SIGHUP, &act, std::ptr::null_mut());
        libc::prctl(
            libc::PR_SET_PDEATHSIG,
            libc::SIGTERM as libc::c_ulong,
            0 as libc::c_ulong,
            0 as libc::c_ulong,
            0 as libc::c_ulong,
        );
    }
}

pub const UINPUT_DEV_PATH: &str = "/dev/uinput";
pub const MAX_SLOTS: usize = 10;
pub const DEFAULT_PANEL_WIDTH: i32 = 10800;
pub const DEFAULT_PANEL_HEIGHT: i32 = 24000;

const EV_SYN: u16 = 0x00;
const EV_KEY: u16 = 0x01;
const EV_ABS: u16 = 0x03;

const SYN_REPORT: u16 = 0;
const SYN_DROPPED: u16 = 3;
#[cfg(unix)]
const MAX_PHYS_FRAME_EVENTS: usize = 256;

const BTN_TOOL_FINGER: u16 = 0x145;
const BTN_TOUCH: u16 = 0x14a;

const ABS_MT_SLOT: u16 = 0x2f;
const ABS_MT_TOUCH_MAJOR: u16 = 0x30;
#[cfg(unix)]
const ABS_MT_TOUCH_MINOR: u16 = 0x31;
#[cfg(unix)]
const ABS_MT_WIDTH_MAJOR: u16 = 0x32;
#[cfg(unix)]
const ABS_MT_WIDTH_MINOR: u16 = 0x33;
const ABS_MT_POSITION_X: u16 = 0x35;
const ABS_MT_POSITION_Y: u16 = 0x36;
const ABS_MT_TRACKING_ID: u16 = 0x39;
#[allow(dead_code)]
const ABS_MT_PRESSURE: u16 = 0x3a;
#[cfg(unix)]
const ABS_MT_DISTANCE: u16 = 0x3b;

#[cfg(unix)]
const INPUT_PROP_DIRECT: i32 = 0x01;
#[cfg(unix)]
const BUS_VIRTUAL: u16 = 0x06;

const UINPUT_MAX_NAME_SIZE: usize = 80;
#[cfg(any(unix, test))]
const UINPUT_MAGIC: u32 = b'U' as u32;

#[cfg(any(unix, test))]
const fn io_uinput(nr: u32) -> u32 {
    (UINPUT_MAGIC << 8) | nr
}

#[cfg(any(unix, test))]
const fn iow_uinput(nr: u32, size: u32) -> u32 {
    (1u32 << 30) | (size << 16) | (UINPUT_MAGIC << 8) | nr
}

#[cfg(any(unix, test))]
const UI_DEV_CREATE: u32 = io_uinput(1);
#[cfg(any(unix, test))]
const UI_DEV_DESTROY: u32 = io_uinput(2);
#[cfg(unix)]
const UI_SET_EVBIT: u32 = iow_uinput(100, std::mem::size_of::<i32>() as u32);
#[cfg(unix)]
const UI_SET_KEYBIT: u32 = iow_uinput(101, std::mem::size_of::<i32>() as u32);
#[cfg(unix)]
const UI_SET_ABSBIT: u32 = iow_uinput(103, std::mem::size_of::<i32>() as u32);
#[cfg(unix)]
const UI_SET_PROPBIT: u32 = iow_uinput(110, std::mem::size_of::<i32>() as u32);

#[cfg(unix)]
const fn ioc_evdev(dir: u32, nr: u32, size: u32) -> u32 {
    (dir << 30) | (size << 16) | ((b'E' as u32) << 8) | nr
}

#[cfg(unix)]
const EVIOCGNAME_64: u32 = ioc_evdev(2, 0x06, 64);
#[cfg(unix)]
const EVIOCGPROP_8: u32 = ioc_evdev(2, 0x09, 8);
#[cfg(unix)]
const EVIOCGMTSLOTS_11: u32 = ioc_evdev(2, 0x0a, ((1 + MAX_SLOTS) * 4) as u32);
#[cfg(unix)]
const EVIOCGRAB: u32 = ioc_evdev(1, 0x90, 4);

#[allow(dead_code)]
#[repr(C)]
#[derive(Clone, Copy)]
struct InputId {
    bustype: u16,
    vendor: u16,
    product: u16,
    version: u16,
}

#[allow(dead_code)]
#[repr(C)]
#[derive(Clone, Copy)]
struct UinputSetup {
    id: InputId,
    name: [u8; UINPUT_MAX_NAME_SIZE],
    ff_effects_max: u32,
}

#[allow(dead_code)]
#[repr(C)]
#[derive(Clone, Copy, Default, Debug, PartialEq, Eq)]
struct InputAbsInfo {
    value: i32,
    minimum: i32,
    maximum: i32,
    fuzz: i32,
    flat: i32,
    resolution: i32,
}

#[cfg(any(unix, test))]
fn default_abs_info(min: i32, max: i32) -> InputAbsInfo {
    InputAbsInfo {
        value: 0,
        minimum: min,
        maximum: max,
        fuzz: 0,
        flat: 0,
        resolution: 0,
    }
}

#[cfg(any(unix, test))]
fn normalize_cloned_abs_axes(
    axes: &[(u16, InputAbsInfo)],
    max_x: i32,
    max_y: i32,
) -> Vec<(u16, InputAbsInfo)> {
    let min_slot_max = (MAX_SLOTS - 1) as i32;
    let mut out = Vec::with_capacity(axes.len() + 5);
    let mut seen_slot = false;
    let mut seen_x = false;
    let mut seen_y = false;
    let mut seen_tid = false;
    let mut seen_major = false;

    for &(code, mut info) in axes {
        match code {
            ABS_MT_SLOT => {
                info.minimum = 0;
                info.maximum = info.maximum.max(min_slot_max);
                seen_slot = true;
            }
            ABS_MT_POSITION_X => {
                info.maximum = info.maximum.max(max_x);
                seen_x = true;
            }
            ABS_MT_POSITION_Y => {
                info.maximum = info.maximum.max(max_y);
                seen_y = true;
            }
            ABS_MT_TRACKING_ID => {
                info.minimum = 0;
                info.maximum = info.maximum.max(65535);
                seen_tid = true;
            }
            ABS_MT_TOUCH_MAJOR => {
                seen_major = true;
            }
            _ => {}
        }
        out.push((code, info));
    }

    if !seen_slot {
        out.push((ABS_MT_SLOT, default_abs_info(0, min_slot_max)));
    }
    if !seen_major {
        out.push((ABS_MT_TOUCH_MAJOR, default_abs_info(0, 127)));
    }
    if !seen_x {
        out.push((ABS_MT_POSITION_X, default_abs_info(0, max_x)));
    }
    if !seen_y {
        out.push((ABS_MT_POSITION_Y, default_abs_info(0, max_y)));
    }
    if !seen_tid {
        out.push((ABS_MT_TRACKING_ID, default_abs_info(0, 65535)));
    }
    out
}

#[cfg(any(unix, test))]
struct StdinLineFramer {
    buf: Vec<u8>,
    discarding_until_newline: bool,
    max_line_bytes: usize,
}

#[cfg(any(unix, test))]
impl StdinLineFramer {
    fn new(max_line_bytes: usize) -> Self {
        Self {
            buf: Vec::with_capacity(512),
            discarding_until_newline: false,
            max_line_bytes,
        }
    }

    fn push_bytes(&mut self, mut rem: &[u8], out_lines: &mut Vec<Vec<u8>>) {
        while !rem.is_empty() {
            if self.discarding_until_newline {
                if let Some(nl_pos) = rem.iter().position(|&b| b == b'\n') {
                    self.discarding_until_newline = false;
                    rem = &rem[nl_pos + 1..];
                } else {
                    break;
                }
                continue;
            }

            if let Some(nl_pos) = rem.iter().position(|&b| b == b'\n') {
                let total_len = self.buf.len().saturating_add(nl_pos);
                if total_len <= self.max_line_bytes {
                    self.buf.extend_from_slice(&rem[..nl_pos]);
                    out_lines.push(std::mem::take(&mut self.buf));
                } else {
                    log::warn!(
                        "uinput stdin line exceeded {} bytes; discarding line",
                        self.max_line_bytes
                    );
                    self.buf.clear();
                }
                rem = &rem[nl_pos + 1..];
            } else {
                let total_len = self.buf.len().saturating_add(rem.len());
                if total_len > self.max_line_bytes {
                    log::warn!(
                        "uinput stdin exceeded {} bytes without newline; discarding until newline",
                        self.max_line_bytes
                    );
                    self.buf.clear();
                    self.discarding_until_newline = true;
                } else {
                    self.buf.extend_from_slice(rem);
                }
                break;
            }
        }
    }
}

#[allow(dead_code)]
#[repr(C)]
#[derive(Clone, Copy)]
struct UinputAbsSetup {
    code: u16,
    _pad: u16,
    absinfo: InputAbsInfo,
}

#[cfg(any(unix, test))]
const UI_DEV_SETUP: u32 = iow_uinput(3, std::mem::size_of::<UinputSetup>() as u32);
#[cfg(any(unix, test))]
const UI_ABS_SETUP: u32 = iow_uinput(4, std::mem::size_of::<UinputAbsSetup>() as u32);

#[cfg(unix)]
#[repr(C)]
#[derive(Clone, Copy)]
struct InputEvent {
    time: libc::timeval,
    type_: u16,
    code: u16,
    value: i32,
}

#[derive(Debug, Clone, PartialEq, Eq)]
pub enum UinputCommand {
    Down { slot: usize, x: i32, y: i32 },
    Move { slot: usize, x: i32, y: i32 },
    Up { slot: usize },
    Batch(Vec<UinputCommand>),
    ReleaseAll,
    Quit,
}

fn parse_single_op(tokens: &[&str]) -> std::result::Result<UinputCommand, String> {
    match tokens.first().copied() {
        Some("D") => {
            if tokens.len() != 4 {
                return Err("Usage: D <slot> <x> <y>".into());
            }
            let slot = tokens[1].parse::<usize>().map_err(|_| "Invalid slot")?;
            let x = tokens[2].parse::<i32>().map_err(|_| "Invalid x")?;
            let y = tokens[3].parse::<i32>().map_err(|_| "Invalid y")?;
            if slot >= MAX_SLOTS {
                return Err(format!("Slot {} exceeds max {}", slot, MAX_SLOTS - 1));
            }
            Ok(UinputCommand::Down { slot, x, y })
        }
        Some("M") => {
            if tokens.len() != 4 {
                return Err("Usage: M <slot> <x> <y>".into());
            }
            let slot = tokens[1].parse::<usize>().map_err(|_| "Invalid slot")?;
            let x = tokens[2].parse::<i32>().map_err(|_| "Invalid x")?;
            let y = tokens[3].parse::<i32>().map_err(|_| "Invalid y")?;
            if slot >= MAX_SLOTS {
                return Err(format!("Slot {} exceeds max {}", slot, MAX_SLOTS - 1));
            }
            Ok(UinputCommand::Move { slot, x, y })
        }
        Some("U") => {
            if tokens.len() != 2 {
                return Err("Usage: U <slot>".into());
            }
            let slot = tokens[1].parse::<usize>().map_err(|_| "Invalid slot")?;
            if slot >= MAX_SLOTS {
                return Err(format!("Slot {} exceeds max {}", slot, MAX_SLOTS - 1));
            }
            Ok(UinputCommand::Up { slot })
        }
        Some("R") => Ok(UinputCommand::ReleaseAll),
        Some("Q") => Ok(UinputCommand::Quit),
        other => Err(format!("Unknown command: {:?}", other)),
    }
}

pub fn parse_command_line(line: &str) -> std::result::Result<Option<UinputCommand>, String> {
    let trimmed = line.trim();
    if trimmed.is_empty() || trimmed.starts_with('#') {
        return Ok(None);
    }

    if let Some(rest) = trimmed.strip_prefix("B ") {
        let mut ops = Vec::new();
        for segment in rest.split(';') {
            let seg = segment.trim();
            if seg.is_empty() {
                continue;
            }
            let sub_tokens: Vec<&str> = seg.split(':').map(str::trim).collect();
            let op = parse_single_op(&sub_tokens)?;
            ops.push(op);
        }
        return Ok(Some(UinputCommand::Batch(ops)));
    }

    let tokens: Vec<&str> = trimmed.split_whitespace().collect();
    parse_single_op(&tokens).map(Some)
}

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub struct RawEvent {
    pub type_: u16,
    pub code: u16,
    pub value: i32,
}

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
enum SlotOwner {
    Free,
    Physical {
        orig_slot: usize,
        tracking_id: i32,
    },
    Virtual {
        client_slot: usize,
        tracking_id: i32,
    },
}

pub fn command_contains_quit(cmd: &UinputCommand) -> bool {
    match cmd {
        UinputCommand::Quit => true,
        UinputCommand::Batch(subs) => subs.iter().any(command_contains_quit),
        _ => false,
    }
}

#[derive(Clone)]
pub struct SlotMultiplexer {
    max_x: i32,
    max_y: i32,
    emit_pressure: bool,
    slots: [SlotOwner; MAX_SLOTS],
    phys_to_unified: [Option<usize>; MAX_SLOTS],
    virt_to_unified: [Option<usize>; MAX_SLOTS],
    last_phys_pos: [(Option<i32>, Option<i32>); MAX_SLOTS],
    phys_current_slot: usize,
    phys_slot_valid: bool,
    next_tracking_id: i32,
    current_uinput_slot: Option<usize>,
    btn_touch_down: bool,
}

impl SlotMultiplexer {
    pub fn new(max_x: i32, max_y: i32) -> Self {
        Self::new_with_pressure(max_x, max_y, true)
    }

    pub fn new_with_pressure(max_x: i32, max_y: i32, emit_pressure: bool) -> Self {
        Self {
            max_x: max_x.max(99),
            max_y: max_y.max(99),
            emit_pressure,
            slots: [SlotOwner::Free; MAX_SLOTS],
            phys_to_unified: [None; MAX_SLOTS],
            virt_to_unified: [None; MAX_SLOTS],
            last_phys_pos: [(None, None); MAX_SLOTS],
            phys_current_slot: 0,
            phys_slot_valid: true,
            next_tracking_id: 1,
            current_uinput_slot: None,
            btn_touch_down: false,
        }
    }

    pub fn set_phys_current_slot(&mut self, slot: usize) {
        if slot < MAX_SLOTS {
            self.phys_current_slot = slot;
            self.phys_slot_valid = true;
        } else {
            self.phys_slot_valid = false;
        }
    }

    pub fn active_count(&self) -> usize {
        self.slots
            .iter()
            .filter(|s| !matches!(s, SlotOwner::Free))
            .count()
    }

    fn is_tracking_id_in_use(&self, candidate: i32) -> bool {
        self.slots.iter().any(|owner| match *owner {
            SlotOwner::Physical { tracking_id, .. } | SlotOwner::Virtual { tracking_id, .. } => {
                tracking_id == candidate
            }
            SlotOwner::Free => false,
        })
    }

    fn alloc_tracking_id(&mut self) -> i32 {
        for _ in 0..=MAX_SLOTS {
            let id = self.next_tracking_id;
            self.next_tracking_id = if self.next_tracking_id >= 65500 {
                1
            } else {
                self.next_tracking_id + 1
            };
            if !self.is_tracking_id_in_use(id) {
                return id;
            }
        }
        let fallback = self.next_tracking_id;
        self.next_tracking_id = if self.next_tracking_id >= 65500 {
            1
        } else {
            self.next_tracking_id + 1
        };
        fallback
    }

    fn select_unified_slot(&mut self, owner: SlotOwner, prefer_top: bool) -> Option<(usize, i32)> {
        for step in 0..MAX_SLOTS {
            let u = if prefer_top {
                MAX_SLOTS - 1 - step
            } else {
                step
            };
            if matches!(self.slots[u], SlotOwner::Free) {
                let tid = self.alloc_tracking_id();
                self.slots[u] = match owner {
                    SlotOwner::Physical { orig_slot, .. } => SlotOwner::Physical {
                        orig_slot,
                        tracking_id: tid,
                    },
                    SlotOwner::Virtual { client_slot, .. } => SlotOwner::Virtual {
                        client_slot,
                        tracking_id: tid,
                    },
                    SlotOwner::Free => SlotOwner::Free,
                };
                return Some((u, tid));
            }
        }
        None
    }

    fn emit_slot_select(&mut self, u_slot: usize, out: &mut Vec<RawEvent>) {
        if self.current_uinput_slot != Some(u_slot) {
            self.current_uinput_slot = Some(u_slot);
            out.push(RawEvent {
                type_: EV_ABS,
                code: ABS_MT_SLOT,
                value: u_slot as i32,
            });
        }
    }

    fn sync_btn_touch(&mut self, out: &mut Vec<RawEvent>) {
        let any_down = self.active_count() > 0;
        if any_down && !self.btn_touch_down {
            self.btn_touch_down = true;
            out.push(RawEvent {
                type_: EV_KEY,
                code: BTN_TOUCH,
                value: 1,
            });
            out.push(RawEvent {
                type_: EV_KEY,
                code: BTN_TOOL_FINGER,
                value: 1,
            });
        } else if !any_down && self.btn_touch_down {
            self.btn_touch_down = false;
            out.push(RawEvent {
                type_: EV_KEY,
                code: BTN_TOUCH,
                value: 0,
            });
            out.push(RawEvent {
                type_: EV_KEY,
                code: BTN_TOOL_FINGER,
                value: 0,
            });
        }
    }

    fn encode_virtual_op(&mut self, cmd: &UinputCommand, out: &mut Vec<RawEvent>) {
        match *cmd {
            UinputCommand::Down { slot, x, y } => {
                if slot >= MAX_SLOTS {
                    return;
                }
                let cx = x.clamp(0, self.max_x);
                let cy = y.clamp(0, self.max_y);
                if let Some(existing) = self.virt_to_unified[slot] {

                    self.emit_slot_select(existing, out);
                    out.push(RawEvent {
                        type_: EV_ABS,
                        code: ABS_MT_POSITION_X,
                        value: cx,
                    });
                    out.push(RawEvent {
                        type_: EV_ABS,
                        code: ABS_MT_POSITION_Y,
                        value: cy,
                    });
                    return;
                }
                let (u_slot, tid) = match self.select_unified_slot(
                    SlotOwner::Virtual {
                        client_slot: slot,
                        tracking_id: 0,
                    },
                    true,
                ) {
                    Some((u, t)) => {
                        self.virt_to_unified[slot] = Some(u);
                        (u, t)
                    }
                    None => return,
                };
                self.emit_slot_select(u_slot, out);
                out.push(RawEvent {
                    type_: EV_ABS,
                    code: ABS_MT_TRACKING_ID,
                    value: tid,
                });
                out.push(RawEvent {
                    type_: EV_ABS,
                    code: ABS_MT_POSITION_X,
                    value: cx,
                });
                out.push(RawEvent {
                    type_: EV_ABS,
                    code: ABS_MT_POSITION_Y,
                    value: cy,
                });
                out.push(RawEvent {
                    type_: EV_ABS,
                    code: ABS_MT_TOUCH_MAJOR,
                    value: 12,
                });
                if self.emit_pressure {
                    out.push(RawEvent {
                        type_: EV_ABS,
                        code: ABS_MT_PRESSURE,
                        value: 55,
                    });
                }
            }
            UinputCommand::Move { slot, x, y } => {
                if slot >= MAX_SLOTS {
                    return;
                }
                let u_slot = match self.virt_to_unified[slot] {
                    Some(u) => u,
                    None => return,
                };
                let cx = x.clamp(0, self.max_x);
                let cy = y.clamp(0, self.max_y);
                self.emit_slot_select(u_slot, out);
                out.push(RawEvent {
                    type_: EV_ABS,
                    code: ABS_MT_POSITION_X,
                    value: cx,
                });
                out.push(RawEvent {
                    type_: EV_ABS,
                    code: ABS_MT_POSITION_Y,
                    value: cy,
                });
            }
            UinputCommand::Up { slot } => {
                if slot >= MAX_SLOTS {
                    return;
                }
                if let Some(u_slot) = self.virt_to_unified[slot].take() {
                    self.slots[u_slot] = SlotOwner::Free;
                    self.emit_slot_select(u_slot, out);
                    out.push(RawEvent {
                        type_: EV_ABS,
                        code: ABS_MT_TRACKING_ID,
                        value: -1,
                    });
                }
            }
            UinputCommand::ReleaseAll => {

                for client_slot in 0..MAX_SLOTS {
                    if let Some(u_slot) = self.virt_to_unified[client_slot].take() {
                        self.slots[u_slot] = SlotOwner::Free;
                        self.emit_slot_select(u_slot, out);
                        out.push(RawEvent {
                            type_: EV_ABS,
                            code: ABS_MT_TRACKING_ID,
                            value: -1,
                        });
                    }
                }
            }
            UinputCommand::Batch(ref subs) => {
                for sub in subs {
                    self.encode_virtual_op(sub, out);
                }
            }
            UinputCommand::Quit => {}
        }
    }

    pub fn process_virtual_command(&mut self, cmd: &UinputCommand) -> Vec<RawEvent> {
        let mut out = Vec::with_capacity(24);
        self.encode_virtual_op(cmd, &mut out);
        if !out.is_empty() {
            self.sync_btn_touch(&mut out);
            out.push(RawEvent {
                type_: EV_SYN,
                code: SYN_REPORT,
                value: 0,
            });
        }
        out
    }

    pub fn process_physical_frame(&mut self, frame: &[RawEvent]) -> Vec<RawEvent> {
        if frame
            .iter()
            .any(|ev| ev.type_ == EV_SYN && ev.code == SYN_DROPPED)
        {
            return self.release_all_physical();
        }
        let mut out = Vec::with_capacity(frame.len() + 6);
        let mut released_in_frame = [false; MAX_SLOTS];
        let mut frame_has_x = [false; MAX_SLOTS];
        let mut frame_has_y = [false; MAX_SLOTS];
        let mut scan_slot = self.phys_current_slot;
        let mut scan_valid = self.phys_slot_valid;
        for &ev in frame {
            if ev.type_ == EV_ABS {
                if ev.code == ABS_MT_SLOT {
                    if ev.value >= 0 && (ev.value as usize) < MAX_SLOTS {
                        scan_slot = ev.value as usize;
                        scan_valid = true;
                    } else {
                        scan_valid = false;
                    }
                } else if scan_valid {
                    if ev.code == ABS_MT_POSITION_X {
                        frame_has_x[scan_slot] = true;
                    } else if ev.code == ABS_MT_POSITION_Y {
                        frame_has_y[scan_slot] = true;
                    }
                }
            }
        }
        for &ev in frame {
            match (ev.type_, ev.code) {
                (EV_SYN, _) => {}
                (EV_KEY, BTN_TOUCH) | (EV_KEY, BTN_TOOL_FINGER) => {

                }
                (EV_ABS, ABS_MT_SLOT) => {
                    if ev.value >= 0 && (ev.value as usize) < MAX_SLOTS {
                        self.phys_current_slot = ev.value as usize;
                        self.phys_slot_valid = true;
                    } else {
                        self.phys_slot_valid = false;
                    }
                }
                (EV_ABS, ABS_MT_TRACKING_ID) => {
                    if !self.phys_slot_valid {
                        continue;
                    }
                    let p_slot = self.phys_current_slot;
                    if ev.value >= 0 {
                        released_in_frame[p_slot] = false;
                        let (u_slot, tid) = match self.phys_to_unified[p_slot] {
                            Some(existing) => {
                                let existing_tid = match self.slots[existing] {
                                    SlotOwner::Physical { tracking_id, .. } => tracking_id,
                                    _ => self.alloc_tracking_id(),
                                };
                                (existing, existing_tid)
                            }
                            None => match self.select_unified_slot(
                                SlotOwner::Physical {
                                    orig_slot: p_slot,
                                    tracking_id: 0,
                                },
                                false,
                            ) {
                                Some((u, t)) => {
                                    self.phys_to_unified[p_slot] = Some(u);
                                    (u, t)
                                }
                                None => continue,
                            },
                        };
                        self.emit_slot_select(u_slot, &mut out);
                        out.push(RawEvent {
                            type_: EV_ABS,
                            code: ABS_MT_TRACKING_ID,
                            value: tid,
                        });
                    } else {
                        released_in_frame[p_slot] = true;
                        self.last_phys_pos[p_slot] = (None, None);
                        if let Some(u_slot) = self.phys_to_unified[p_slot].take() {
                            self.slots[u_slot] = SlotOwner::Free;
                            self.emit_slot_select(u_slot, &mut out);
                            out.push(RawEvent {
                                type_: EV_ABS,
                                code: ABS_MT_TRACKING_ID,
                                value: -1,
                            });
                        }
                    }
                }
                (EV_ABS, code) if (0x30..=0x3f).contains(&code) => {
                    if !self.phys_slot_valid {
                        continue;
                    }
                    let p_slot = self.phys_current_slot;
                    if code == ABS_MT_POSITION_X {
                        self.last_phys_pos[p_slot].0 = Some(ev.value);
                    } else if code == ABS_MT_POSITION_Y {
                        self.last_phys_pos[p_slot].1 = Some(ev.value);
                    }
                    let u_slot = match self.phys_to_unified[p_slot] {
                        Some(u) => u,
                        None => {
                            if released_in_frame[p_slot]
                                || (code != ABS_MT_POSITION_X && code != ABS_MT_POSITION_Y)
                            {
                                continue;
                            }

                            match self.select_unified_slot(
                                SlotOwner::Physical {
                                    orig_slot: p_slot,
                                    tracking_id: 0,
                                },
                                false,
                            ) {
                                Some((u, tid)) => {
                                    self.phys_to_unified[p_slot] = Some(u);
                                    self.emit_slot_select(u, &mut out);
                                    out.push(RawEvent {
                                        type_: EV_ABS,
                                        code: ABS_MT_TRACKING_ID,
                                        value: tid,
                                    });
                                    // If resuming a held finger after SYN_DROPPED with only one
                                    // axis updated, replay the last known orthogonal coordinate.
                                    if code == ABS_MT_POSITION_X && !frame_has_y[p_slot] {
                                        if let Some(prev_y) = self.last_phys_pos[p_slot].1 {
                                            out.push(RawEvent {
                                                type_: EV_ABS,
                                                code: ABS_MT_POSITION_Y,
                                                value: prev_y,
                                            });
                                        }
                                    } else if code == ABS_MT_POSITION_Y && !frame_has_x[p_slot] {
                                        if let Some(prev_x) = self.last_phys_pos[p_slot].0 {
                                            out.push(RawEvent {
                                                type_: EV_ABS,
                                                code: ABS_MT_POSITION_X,
                                                value: prev_x,
                                            });
                                        }
                                    }
                                    u
                                }
                                None => continue,
                            }
                        }
                    };
                    self.emit_slot_select(u_slot, &mut out);
                    out.push(ev);
                }
                _ => {
                    // Drop unregistered event types (e.g. EV_MSC) so we do not emit empty SYN_REPORTs.
                }
            }
        }
        if !out.is_empty() {
            self.sync_btn_touch(&mut out);
            out.push(RawEvent {
                type_: EV_SYN,
                code: SYN_REPORT,
                value: 0,
            });
        }
        out
    }

    pub fn release_all_physical(&mut self) -> Vec<RawEvent> {
        let mut out = Vec::new();
        for p_slot in 0..MAX_SLOTS {
            if let Some(u_slot) = self.phys_to_unified[p_slot].take() {
                self.slots[u_slot] = SlotOwner::Free;
                self.emit_slot_select(u_slot, &mut out);
                out.push(RawEvent {
                    type_: EV_ABS,
                    code: ABS_MT_TRACKING_ID,
                    value: -1,
                });
            }
        }
        if !out.is_empty() {
            self.sync_btn_touch(&mut out);
            out.push(RawEvent {
                type_: EV_SYN,
                code: SYN_REPORT,
                value: 0,
            });
        }
        out
    }

    pub fn release_all_every_owner(&mut self) -> Vec<RawEvent> {
        let mut out = Vec::new();
        self.phys_to_unified.fill(None);
        self.virt_to_unified.fill(None);
        self.last_phys_pos.fill((None, None));
        for u in 0..MAX_SLOTS {
            if !matches!(self.slots[u], SlotOwner::Free) {
                self.slots[u] = SlotOwner::Free;
                self.emit_slot_select(u, &mut out);
                out.push(RawEvent {
                    type_: EV_ABS,
                    code: ABS_MT_TRACKING_ID,
                    value: -1,
                });
            }
        }
        self.sync_btn_touch(&mut out);
        if !out.is_empty() {
            out.push(RawEvent {
                type_: EV_SYN,
                code: SYN_REPORT,
                value: 0,
            });
        }
        out
    }
}

#[cfg(unix)]
const MAX_GRAB_BACKOFF_RETRIES: u32 = 6;

#[cfg(unix)]
struct PhysicalTouchSource {
    fd: i32,
    path: String,
    name: String,
    max_x: i32,
    max_y: i32,
    has_pressure: bool,
    abs_axes: Vec<(u16, InputAbsInfo)>,
    grabbed: bool,
    grab_permanently_failed: bool,
    grab_retry_failures: u32,
    next_grab_retry_at: Option<std::time::Instant>,
}

#[cfg(unix)]
impl PhysicalTouchSource {
    fn discover_and_open() -> Option<Self> {
        const PROBED_MT_AXES: &[u16] = &[
            ABS_MT_SLOT,
            ABS_MT_TOUCH_MAJOR,
            ABS_MT_TOUCH_MINOR,
            ABS_MT_WIDTH_MAJOR,
            ABS_MT_WIDTH_MINOR,
            ABS_MT_POSITION_X,
            ABS_MT_POSITION_Y,
            ABS_MT_TRACKING_ID,
            ABS_MT_PRESSURE,
            ABS_MT_DISTANCE,
        ];

        for idx in 0..32 {
            let path = format!("/dev/input/event{}", idx);
            let c_path = match std::ffi::CString::new(path.as_str()) {
                Ok(c) => c,
                Err(_) => continue,
            };
            let fd = unsafe {
                libc::open(
                    c_path.as_ptr(),
                    libc::O_RDONLY | libc::O_NONBLOCK | libc::O_CLOEXEC,
                )
            };
            if fd < 0 {
                continue;
            }

            let mut name_buf = [0u8; 64];
            let rc_name =
                unsafe { libc::ioctl(fd, EVIOCGNAME_64 as libc::Ioctl, name_buf.as_mut_ptr()) };
            let name = if rc_name >= 0 {
                let end = name_buf
                    .iter()
                    .position(|&b| b == 0)
                    .unwrap_or(name_buf.len());
                String::from_utf8_lossy(&name_buf[..end]).into_owned()
            } else {
                String::new()
            };

            if name.starts_with("agate-") {
                unsafe { libc::close(fd) };
                continue;
            }

            let mut props = [0u8; 8];
            let rc_prop =
                unsafe { libc::ioctl(fd, EVIOCGPROP_8 as libc::Ioctl, props.as_mut_ptr()) };
            let has_direct_prop = rc_prop >= 0 && (props[0] & (1 << INPUT_PROP_DIRECT)) != 0;

            let mut abs_bits = [0u8; 8];
            let rc_abs = unsafe {
                libc::ioctl(
                    fd,
                    ioc_evdev(2, 0x20 + EV_ABS as u32, 8) as libc::Ioctl,
                    abs_bits.as_mut_ptr(),
                )
            };
            let has_bit = |code: u16| -> bool {
                rc_abs >= 0 && ((abs_bits[(code / 8) as usize] >> (code % 8)) & 1) != 0
            };
            let has_mt_x = has_bit(ABS_MT_POSITION_X);
            let has_mt_y = has_bit(ABS_MT_POSITION_Y);

            if has_direct_prop && has_mt_x && has_mt_y {
                let mut abs_axes = Vec::with_capacity(PROBED_MT_AXES.len());
                for &code in PROBED_MT_AXES {
                    if has_bit(code) {
                        if let Some(info) = Self::probe_abs_info(fd, code) {
                            abs_axes.push((code, info));
                        }
                    }
                }
                let max_x = Self::probe_abs_info(fd, ABS_MT_POSITION_X)
                    .map(|i| i.maximum)
                    .filter(|&m| m > 0)
                    .unwrap_or(DEFAULT_PANEL_WIDTH - 1);
                let max_y = Self::probe_abs_info(fd, ABS_MT_POSITION_Y)
                    .map(|i| i.maximum)
                    .filter(|&m| m > 0)
                    .unwrap_or(DEFAULT_PANEL_HEIGHT - 1);
                let has_pressure = has_bit(ABS_MT_PRESSURE);
                return Some(Self {
                    fd,
                    path,
                    name,
                    max_x,
                    max_y,
                    has_pressure,
                    abs_axes,
                    grabbed: false,
                    grab_permanently_failed: false,
                    grab_retry_failures: 0,
                    next_grab_retry_at: None,
                });
            }
            unsafe { libc::close(fd) };
        }
        None
    }

    fn probe_abs_info(fd: i32, code: u16) -> Option<InputAbsInfo> {
        let mut info = InputAbsInfo::default();
        let req = ioc_evdev(
            2,
            0x40 + code as u32,
            std::mem::size_of::<InputAbsInfo>() as u32,
        );
        let rc = unsafe { libc::ioctl(fd, req as libc::Ioctl, &mut info as *mut InputAbsInfo) };
        if rc >= 0 {
            Some(info)
        } else {
            None
        }
    }

    fn read_current_slot(&self) -> usize {
        Self::probe_abs_info(self.fd, ABS_MT_SLOT)
            .map(|info| info.value.clamp(0, (MAX_SLOTS as i32) - 1) as usize)
            .unwrap_or(0)
    }

    fn wait_fingers_lifted_and_grab(&mut self) -> bool {
        let deadline = std::time::Instant::now() + std::time::Duration::from_millis(350);
        while std::time::Instant::now() < deadline {
            if !self.has_any_active_finger() {
                break;
            }
            std::thread::sleep(std::time::Duration::from_millis(12));
        }
        if self.has_any_active_finger() {
            log::warn!("Physical fingers still held after 350ms; deferring EVIOCGRAB until lift");
            return false;
        }
        self.try_acquire_grab()
    }

    fn try_acquire_grab(&mut self) -> bool {
        if self.grabbed {
            return true;
        }
        if self.grab_permanently_failed {
            return false;
        }
        if let Some(retry_at) = self.next_grab_retry_at {
            if std::time::Instant::now() < retry_at {
                return false;
            }
        }
        if self.has_any_active_finger() {
            return false;
        }
        let grab_val: libc::c_ulong = 1;
        let rc = unsafe { libc::ioctl(self.fd, EVIOCGRAB as libc::Ioctl, grab_val) };
        if rc < 0 {
            let err = std::io::Error::last_os_error();
            let errno = err.raw_os_error().unwrap_or(0);
            match errno {
                libc::EPERM | libc::EACCES | libc::ENODEV | libc::ENOTTY | libc::EINVAL => {
                    log::warn!(
                        "EVIOCGRAB permanently unavailable on {} ({}); stopping grab retries",
                        self.path,
                        err
                    );
                    self.grab_permanently_failed = true;
                }
                libc::EINTR | libc::EAGAIN => {
                    self.next_grab_retry_at = None;
                }
                _ => {
                    self.grab_retry_failures = self.grab_retry_failures.saturating_add(1);
                    if self.grab_retry_failures >= MAX_GRAB_BACKOFF_RETRIES {
                        log::warn!(
                            "EVIOCGRAB failed {} times on {} ({}); stopping grab retries",
                            self.grab_retry_failures,
                            self.path,
                            err
                        );
                        self.grab_permanently_failed = true;
                    } else {
                        let shift = (self.grab_retry_failures - 1).min(4);
                        let backoff_ms = 100u64 << shift;
                        self.next_grab_retry_at = Some(
                            std::time::Instant::now() + std::time::Duration::from_millis(backoff_ms),
                        );
                        log::debug!(
                            "EVIOCGRAB attempt {} failed on {} ({}); backing off {}ms",
                            self.grab_retry_failures,
                            self.path,
                            err,
                            backoff_ms
                        );
                    }
                }
            }
            return false;
        }

        self.grabbed = true;
        self.grab_retry_failures = 0;
        self.next_grab_retry_at = None;
        let mut trash = [0u8; 24 * 32];
        for _ in 0..64 {
            let n = unsafe {
                libc::read(
                    self.fd,
                    trash.as_mut_ptr() as *mut libc::c_void,
                    trash.len(),
                )
            };
            if n <= 0 {
                break;
            }
        }
        // Re-check after grab + drain to close the TOCTOU window where a finger went down
        // right before EVIOCGRAB (DOWN delivered to InputReader while UP would be grabbed).
        if self.has_any_active_finger() {
            log::debug!(
                "Physical finger touched down during EVIOCGRAB race on {}; ungrabbing to retry",
                self.path
            );
            self.ungrab();
            return false;
        }
        true
    }

    fn deferred_grab_poll_timeout_ms(&self) -> i32 {
        if let Some(retry_at) = self.next_grab_retry_at {
            let now = std::time::Instant::now();
            if retry_at > now {
                let rem = (retry_at - now).as_millis();
                return rem.clamp(40, 200) as i32;
            }
        }
        40
    }

    fn has_any_active_finger(&self) -> bool {
        // Initialize to -1 so unused trailing slots on < MAX_SLOTS panels are not
        // treated as active tracking ID 0 when EVIOCGMTSLOTS writes fewer slots.
        let mut slots_req = [-1i32; 1 + MAX_SLOTS];
        slots_req[0] = ABS_MT_TRACKING_ID as i32;
        let rc = unsafe {
            libc::ioctl(
                self.fd,
                EVIOCGMTSLOTS_11 as libc::Ioctl,
                slots_req.as_mut_ptr(),
            )
        };
        if rc < 0 {
            return false;
        }
        slots_req[1..].iter().any(|&tid| tid >= 0)
    }

    fn ungrab(&mut self) {
        if self.grabbed {
            let ungrab_val: libc::c_ulong = 0;
            unsafe {
                libc::ioctl(self.fd, EVIOCGRAB as libc::Ioctl, ungrab_val);
            }
            self.grabbed = false;
        }
    }
}

#[cfg(unix)]
impl Drop for PhysicalTouchSource {
    fn drop(&mut self) {
        self.ungrab();
        unsafe {
            libc::close(self.fd);
        }
    }
}

#[cfg(unix)]
pub struct VirtualTouchDevice {
    fd: i32,
    max_x: i32,
    max_y: i32,
    mux: SlotMultiplexer,
    phys: Option<PhysicalTouchSource>,
}

#[cfg(unix)]
impl VirtualTouchDevice {
    pub fn create(panel_width: i32, panel_height: i32) -> Result<Self> {
        let mut phys = PhysicalTouchSource::discover_and_open();
        let max_x = phys
            .as_ref()
            .map(|p| p.max_x)
            .unwrap_or_else(|| panel_width.max(100) - 1);
        let max_y = phys
            .as_ref()
            .map(|p| p.max_y)
            .unwrap_or_else(|| panel_height.max(100) - 1);

        let c_path = std::ffi::CString::new(UINPUT_DEV_PATH)
            .map_err(|_| GameSpaceError::InvalidConfiguration("Invalid uinput path".into()))?;
        let fd = unsafe {
            libc::open(
                c_path.as_ptr(),
                libc::O_WRONLY | libc::O_NONBLOCK | libc::O_CLOEXEC,
            )
        };
        if fd < 0 {
            let err = std::io::Error::last_os_error();
            return match err.kind() {
                std::io::ErrorKind::NotFound => {
                    Err(GameSpaceError::NodeNotFound(UINPUT_DEV_PATH.into()))
                }
                std::io::ErrorKind::PermissionDenied => {
                    Err(GameSpaceError::PermissionDenied(UINPUT_DEV_PATH.into()))
                }
                _ => Err(GameSpaceError::KernelIo(UINPUT_DEV_PATH.into(), err)),
            };
        }

        let init_res = (|| -> Result<()> {
            Self::ioctl_int(fd, UI_SET_EVBIT, EV_SYN as i32)?;
            Self::ioctl_int(fd, UI_SET_EVBIT, EV_KEY as i32)?;
            Self::ioctl_int(fd, UI_SET_EVBIT, EV_ABS as i32)?;

            Self::ioctl_int(fd, UI_SET_KEYBIT, BTN_TOUCH as i32)?;
            Self::ioctl_int(fd, UI_SET_KEYBIT, BTN_TOOL_FINGER as i32)?;

            if let Some(ref p) = phys {
                let normalized = normalize_cloned_abs_axes(&p.abs_axes, max_x, max_y);
                for (code, info) in normalized {
                    Self::ioctl_int(fd, UI_SET_ABSBIT, code as i32)?;
                    Self::setup_abs_info(fd, code, info)?;
                }
            } else {
                for abs in [
                    ABS_MT_SLOT,
                    ABS_MT_TOUCH_MAJOR,
                    ABS_MT_WIDTH_MAJOR,
                    ABS_MT_POSITION_X,
                    ABS_MT_POSITION_Y,
                    ABS_MT_TRACKING_ID,
                    ABS_MT_PRESSURE,
                ] {
                    Self::ioctl_int(fd, UI_SET_ABSBIT, abs as i32)?;
                }
                Self::setup_abs(fd, ABS_MT_SLOT, 0, (MAX_SLOTS - 1) as i32)?;
                Self::setup_abs(fd, ABS_MT_TOUCH_MAJOR, 0, 127)?;
                Self::setup_abs(fd, ABS_MT_WIDTH_MAJOR, 0, 127)?;
                Self::setup_abs(fd, ABS_MT_POSITION_X, 0, max_x)?;
                Self::setup_abs(fd, ABS_MT_POSITION_Y, 0, max_y)?;
                Self::setup_abs(fd, ABS_MT_TRACKING_ID, 0, 65535)?;
                Self::setup_abs(fd, ABS_MT_PRESSURE, 0, 127)?;
            }

            Self::ioctl_int(fd, UI_SET_PROPBIT, INPUT_PROP_DIRECT)?;

            let mut setup = UinputSetup {
                id: InputId {
                    bustype: BUS_VIRTUAL,
                    vendor: 0x18d1,
                    product: 0xa9a7,
                    version: 0x0100,
                },
                name: [0u8; UINPUT_MAX_NAME_SIZE],
                ff_effects_max: 0,
            };
            let label = b"agate-virtual-touch";
            setup.name[..label.len()].copy_from_slice(label);

            let rc = unsafe {
                libc::ioctl(
                    fd,
                    UI_DEV_SETUP as libc::Ioctl,
                    &setup as *const UinputSetup,
                )
            };
            if rc < 0 {
                let errno = std::io::Error::last_os_error().raw_os_error().unwrap_or(-1);
                return Err(GameSpaceError::IoctlFailed(UINPUT_DEV_PATH.into(), errno));
            }

            let rc_create = unsafe { libc::ioctl(fd, UI_DEV_CREATE as libc::Ioctl) };
            if rc_create < 0 {
                let errno = std::io::Error::last_os_error().raw_os_error().unwrap_or(-1);
                return Err(GameSpaceError::IoctlFailed(UINPUT_DEV_PATH.into(), errno));
            }
            Ok(())
        })();

        if let Err(e) = init_res {
            unsafe { libc::close(fd) };
            return Err(e);
        }

        std::thread::sleep(std::time::Duration::from_millis(300));

        let emit_pressure = phys.as_ref().map(|p| p.has_pressure).unwrap_or(true);
        let mut initial_phys_slot = 0usize;
        if let Some(ref mut p) = phys {
            let grabbed = p.wait_fingers_lifted_and_grab();
            if grabbed {
                initial_phys_slot = p.read_current_slot();
            }
            log::info!(
                "Unified touch mux bound {} ('{}', max={}x{}, pressure={}, slot={}, EVIOCGRAB={})",
                p.path,
                p.name,
                p.max_x,
                p.max_y,
                p.has_pressure,
                initial_phys_slot,
                grabbed
            );

        } else {
            log::info!("Running standalone /dev/uinput touch device without physical EVIOCGRAB");
        }

        let mut mux = SlotMultiplexer::new_with_pressure(max_x, max_y, emit_pressure);
        mux.set_phys_current_slot(initial_phys_slot);

        Ok(Self {
            fd,
            max_x,
            max_y,
            mux,
            phys,
        })
    }

    fn ioctl_int(fd: i32, request: u32, val: i32) -> Result<()> {
        let rc = unsafe { libc::ioctl(fd, request as libc::Ioctl, val as libc::c_ulong) };
        if rc < 0 {
            let errno = std::io::Error::last_os_error().raw_os_error().unwrap_or(-1);
            return Err(GameSpaceError::IoctlFailed(UINPUT_DEV_PATH.into(), errno));
        }
        Ok(())
    }

    fn setup_abs(fd: i32, code: u16, min: i32, max: i32) -> Result<()> {
        Self::setup_abs_info(
            fd,
            code,
            InputAbsInfo {
                value: 0,
                minimum: min,
                maximum: max,
                fuzz: 0,
                flat: 0,
                resolution: 0,
            },
        )
    }

    fn setup_abs_info(fd: i32, code: u16, mut absinfo: InputAbsInfo) -> Result<()> {
        absinfo.value = 0;
        let abs = UinputAbsSetup {
            code,
            _pad: 0,
            absinfo,
        };
        let rc = unsafe {
            libc::ioctl(
                fd,
                UI_ABS_SETUP as libc::Ioctl,
                &abs as *const UinputAbsSetup,
            )
        };
        if rc < 0 {
            let errno = std::io::Error::last_os_error().raw_os_error().unwrap_or(-1);
            return Err(GameSpaceError::IoctlFailed(UINPUT_DEV_PATH.into(), errno));
        }
        Ok(())
    }

    fn write_input_events_slice_tracked(
        &self,
        events: &[InputEvent],
    ) -> std::result::Result<(), (GameSpaceError, bool)> {
        let byte_ptr = events.as_ptr() as *const u8;
        let byte_len = std::mem::size_of_val(events);
        let mut offset = 0usize;
        let mut would_block_retries = 0u32;
        while offset < byte_len {
            let written = unsafe {
                libc::write(
                    self.fd,
                    byte_ptr.add(offset) as *const libc::c_void,
                    byte_len - offset,
                )
            };
            if written > 0 {
                offset += written as usize;
                would_block_retries = 0;
            } else if written == 0 {
                return Err((
                    GameSpaceError::KernelIo(
                        UINPUT_DEV_PATH.into(),
                        std::io::Error::new(
                            std::io::ErrorKind::WriteZero,
                            "uinput write returned 0",
                        ),
                    ),
                    offset > 0,
                ));
            } else {
                let err = std::io::Error::last_os_error();
                match err.kind() {
                    std::io::ErrorKind::Interrupted => continue,
                    std::io::ErrorKind::WouldBlock if would_block_retries < 50 => {
                        would_block_retries += 1;
                        std::thread::sleep(std::time::Duration::from_micros(200));
                    }
                    _ => {
                        return Err((
                            GameSpaceError::KernelIo(UINPUT_DEV_PATH.into(), err),
                            offset > 0,
                        ));
                    }
                }
            }
        }
        Ok(())
    }

    fn write_raw_events_tracked(
        &self,
        raw: &[RawEvent],
    ) -> std::result::Result<(), (GameSpaceError, bool)> {
        if raw.is_empty() {
            return Ok(());
        }
        let mut tv = libc::timeval {
            tv_sec: 0,
            tv_usec: 0,
        };
        unsafe {
            libc::gettimeofday(&mut tv, std::ptr::null_mut());
        }
        if raw.len() <= 64 {
            let mut stack_buf = [InputEvent {
                time: tv,
                type_: 0,
                code: 0,
                value: 0,
            }; 64];
            for (dst, r) in stack_buf[..raw.len()].iter_mut().zip(raw.iter()) {
                dst.type_ = r.type_;
                dst.code = r.code;
                dst.value = r.value;
            }
            return self.write_input_events_slice_tracked(&stack_buf[..raw.len()]);
        }
        let events: Vec<InputEvent> = raw
            .iter()
            .map(|r| InputEvent {
                time: tv,
                type_: r.type_,
                code: r.code,
                value: r.value,
            })
            .collect();
        self.write_input_events_slice_tracked(&events)
    }

    fn write_raw_events(&self, raw: &[RawEvent]) -> Result<()> {
        self.write_raw_events_tracked(raw).map_err(|(e, _)| e)
    }

    pub fn execute(&mut self, cmd: &UinputCommand) -> Result<bool> {
        if command_contains_quit(cmd) {
            let rel = self.mux.release_all_every_owner();
            self.write_raw_events(&rel)?;
            return Ok(false);
        }
        let prev = self.mux.clone();
        let raw = self.mux.process_virtual_command(cmd);
        if let Err((e, wrote_any)) = self.write_raw_events_tracked(&raw) {
            if !wrote_any {
                self.mux = prev;
            }
            return Err(e);
        }
        Ok(true)
    }

    pub fn forward_physical_frame(&mut self, frame: &[RawEvent]) -> Result<()> {
        let prev = self.mux.clone();
        let raw = self.mux.process_physical_frame(frame);
        if let Err((e, wrote_any)) = self.write_raw_events_tracked(&raw) {
            if !wrote_any {
                self.mux = prev;
            }
            return Err(e);
        }
        Ok(())
    }

    pub fn grabbed_physical_fd(&self) -> Option<i32> {
        self.phys.as_ref().filter(|p| p.grabbed).map(|p| p.fd)
    }

    pub fn has_pending_deferred_grab(&self) -> bool {
        self.phys
            .as_ref()
            .is_some_and(|p| !p.grabbed && !p.grab_permanently_failed)
    }

    pub fn deferred_grab_timeout_ms(&self) -> i32 {
        match self.phys.as_ref() {
            Some(p) if !p.grabbed && !p.grab_permanently_failed => {
                p.deferred_grab_poll_timeout_ms()
            }
            _ => 200,
        }
    }

    pub fn try_deferred_grab(&mut self) -> bool {
        if let Some(ref mut p) = self.phys {
            if !p.grabbed && p.try_acquire_grab() {
                let slot = p.read_current_slot();
                self.mux.set_phys_current_slot(slot);
                log::info!("Deferred EVIOCGRAB acquired on {} (slot={})", p.path, slot);
                return true;
            }
        }
        false
    }

    pub fn detach_physical(&mut self) {
        let rel = self.mux.release_all_physical();
        let _ = self.write_raw_events(&rel);
        self.phys.take();
    }

    pub fn recover_physical_after_syn_dropped(&mut self) {
        let rel = self.mux.release_all_physical();
        if let Err(e) = self.write_raw_events(&rel) {
            log::warn!("phys SYN_DROPPED release err: {}", e);
        }
        if let Some(ref p) = self.phys {
            self.mux.set_phys_current_slot(p.read_current_slot());
        }
    }
}

#[cfg(unix)]
impl Drop for VirtualTouchDevice {
    fn drop(&mut self) {
        let rel = self.mux.release_all_every_owner();
        let _ = self.write_raw_events(&rel);
        self.phys.take();
        unsafe {
            libc::ioctl(self.fd, UI_DEV_DESTROY as libc::Ioctl);
            libc::close(self.fd);
        }
    }
}

pub fn run_uinput_daemon(panel_width: i32, panel_height: i32) -> Result<()> {
    #[cfg(not(unix))]
    {
        let _ = (panel_width, panel_height);
        Err(GameSpaceError::NodeNotFound(UINPUT_DEV_PATH.into()))
    }
    #[cfg(unix)]
    {
        install_uinput_signal_handlers();
        if unsafe { libc::getppid() } <= 1 {
            return Ok(());
        }
        let mut dev = VirtualTouchDevice::create(panel_width, panel_height)?;
        let mut stdout = std::io::stdout();
        writeln!(stdout, "READY {} {}", dev.max_x, dev.max_y)
            .map_err(|e| GameSpaceError::KernelIo("stdout".into(), e))?;
        stdout
            .flush()
            .map_err(|e| GameSpaceError::KernelIo("stdout".into(), e))?;

        let stdin_fd = 0;
        let orig_flags = unsafe { libc::fcntl(stdin_fd, libc::F_GETFL) };
        if orig_flags >= 0 {
            unsafe { libc::fcntl(stdin_fd, libc::F_SETFL, orig_flags | libc::O_NONBLOCK) };
        }

        const MAX_STDIN_LINE_BYTES: usize = 8192;
        const MAX_STDIN_BYTES_PER_POLL: usize = 8192;
        let mut stdin_framer = StdinLineFramer::new(MAX_STDIN_LINE_BYTES);
        let mut pending_lines = Vec::<Vec<u8>>::with_capacity(16);
        let mut phys_frame = Vec::<RawEvent>::with_capacity(32);
        let mut dropping_until_sync = false;
        let ev_size = std::mem::size_of::<InputEvent>();

        while !UINPUT_STOP_REQUESTED.load(Ordering::Relaxed) {
            if dev.has_pending_deferred_grab() {
                dev.try_deferred_grab();
            }
            let phys_fd_opt = dev.grabbed_physical_fd();
            let mut fds = [
                libc::pollfd {
                    fd: stdin_fd,
                    events: libc::POLLIN,
                    revents: 0,
                },
                libc::pollfd {
                    fd: phys_fd_opt.unwrap_or(-1),
                    events: libc::POLLIN,
                    revents: 0,
                },
            ];
            let nfds: libc::nfds_t = if phys_fd_opt.is_some() { 2 } else { 1 };
            let timeout_ms = dev.deferred_grab_timeout_ms();
            let rc = unsafe { libc::poll(fds.as_mut_ptr(), nfds, timeout_ms) };
            if rc < 0 {
                let err = std::io::Error::last_os_error();
                if err.kind() == std::io::ErrorKind::Interrupted {
                    continue;
                }
                break;
            }
            if UINPUT_STOP_REQUESTED.load(Ordering::Relaxed) {
                break;
            }

            if let Some(p_fd) = phys_fd_opt {
                if (fds[1].revents & (libc::POLLERR | libc::POLLHUP | libc::POLLNVAL)) != 0 {
                    log::warn!(
                        "Physical touch node signaled error/HUP (revents={}); detaching cleanly",
                        fds[1].revents
                    );
                    phys_frame.clear();
                    dropping_until_sync = false;
                    dev.detach_physical();
                } else if (fds[1].revents & libc::POLLIN) != 0 {
                    let mut raw_evs = [InputEvent {
                        time: libc::timeval {
                            tv_sec: 0,
                            tv_usec: 0,
                        },
                        type_: 0,
                        code: 0,
                        value: 0,
                    }; 64];
                    loop {
                        let read_bytes = unsafe {
                            libc::read(
                                p_fd,
                                raw_evs.as_mut_ptr() as *mut libc::c_void,
                                raw_evs.len() * ev_size,
                            )
                        };
                        if read_bytes == 0 {
                            break;
                        }
                        if read_bytes < 0 {
                            let err = std::io::Error::last_os_error();
                            match err.kind() {
                                std::io::ErrorKind::Interrupted => continue,
                                std::io::ErrorKind::WouldBlock => break,
                                _ => {
                                    log::warn!(
                                        "Physical touch read fatal error ({}); detaching cleanly",
                                        err
                                    );
                                    phys_frame.clear();
                                    dropping_until_sync = false;
                                    dev.detach_physical();
                                    break;
                                }
                            }
                        }
                        let count = (read_bytes as usize) / ev_size;
                        for ev in &raw_evs[..count] {
                            if ev.type_ == EV_SYN && ev.code == SYN_DROPPED {
                                log::warn!(
                                    "Physical touch evdev SYN_DROPPED; releasing physical slots and resyncing"
                                );
                                phys_frame.clear();
                                dropping_until_sync = true;
                                dev.recover_physical_after_syn_dropped();
                                continue;
                            }
                            if dropping_until_sync {
                                if ev.type_ == EV_SYN && ev.code == SYN_REPORT {
                                    dropping_until_sync = false;
                                    phys_frame.clear();
                                }
                                continue;
                            }
                            if ev.type_ == EV_SYN && ev.code == SYN_REPORT {
                                phys_frame.push(RawEvent {
                                    type_: ev.type_,
                                    code: ev.code,
                                    value: ev.value,
                                });
                                if let Err(e) = dev.forward_physical_frame(&phys_frame) {
                                    log::warn!("phys forward err: {}", e);
                                }
                                phys_frame.clear();
                            } else {
                                if phys_frame.len() >= MAX_PHYS_FRAME_EVENTS {
                                    log::warn!(
                                        "Physical touch frame exceeded {} events without SYN_REPORT; resetting state",
                                        MAX_PHYS_FRAME_EVENTS
                                    );
                                    phys_frame.clear();
                                    dropping_until_sync = true;
                                    dev.recover_physical_after_syn_dropped();
                                    continue;
                                }
                                phys_frame.push(RawEvent {
                                    type_: ev.type_,
                                    code: ev.code,
                                    value: ev.value,
                                });
                            }
                        }
                    }
                }
            }

            if (fds[0].revents & (libc::POLLIN | libc::POLLHUP | libc::POLLERR)) != 0 {
                let mut chunk = [0u8; 512];
                let mut bytes_this_poll = 0usize;
                let mut eof = false;
                pending_lines.clear();
                while bytes_this_poll < MAX_STDIN_BYTES_PER_POLL {
                    let to_read = chunk.len().min(MAX_STDIN_BYTES_PER_POLL - bytes_this_poll);
                    let n = unsafe {
                        libc::read(
                            stdin_fd,
                            chunk.as_mut_ptr() as *mut libc::c_void,
                            to_read,
                        )
                    };
                    if n > 0 {
                        let count = n as usize;
                        bytes_this_poll += count;
                        stdin_framer.push_bytes(&chunk[..count], &mut pending_lines);
                    } else if n == 0 {
                        eof = true;
                        break;
                    } else {
                        let err = std::io::Error::last_os_error();
                        if err.kind() == std::io::ErrorKind::Interrupted {
                            continue;
                        }
                        if err.kind() == std::io::ErrorKind::WouldBlock {
                            break;
                        }
                        eof = true;
                        break;
                    }
                }

                let mut quit = false;
                for line_bytes in pending_lines.drain(..) {
                    let line = String::from_utf8_lossy(&line_bytes);
                    match parse_command_line(&line) {
                        Ok(Some(cmd)) => match dev.execute(&cmd) {
                            Ok(true) => {}
                            Ok(false) => {
                                quit = true;
                                break;
                            }
                            Err(e) => log::warn!("uinput execute warning: {}", e),
                        },
                        Ok(None) => {}
                        Err(msg) => log::debug!("uinput ignored '{}': {}", line.trim(), msg),
                    }
                }
                if quit || eof {
                    break;
                }
            }
        }
        Ok(())
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn test_uinput_ioctl_constants_and_struct_sizes() {
        assert_eq!(UI_DEV_CREATE, 0x5501);
        assert_eq!(UI_DEV_DESTROY, 0x5502);
        assert_eq!(std::mem::size_of::<InputId>(), 8);
        assert_eq!(std::mem::size_of::<UinputSetup>(), 92);
        assert_eq!(std::mem::size_of::<InputAbsInfo>(), 24);
        assert_eq!(std::mem::size_of::<UinputAbsSetup>(), 28);
        assert_eq!(UI_DEV_SETUP, (1u32 << 30) | (92u32 << 16) | (0x55 << 8) | 3);
        assert_eq!(UI_ABS_SETUP, (1u32 << 30) | (28u32 << 16) | (0x55 << 8) | 4);
    }

    #[test]
    fn test_uinput_protocol_parsing() {
        assert_eq!(
            parse_command_line("D 0 5400 12000").unwrap(),
            Some(UinputCommand::Down {
                slot: 0,
                x: 5400,
                y: 12000,
            })
        );
        assert_eq!(
            parse_command_line("M 2 6000 11000").unwrap(),
            Some(UinputCommand::Move {
                slot: 2,
                x: 6000,
                y: 11000,
            })
        );
        assert_eq!(
            parse_command_line("U 2").unwrap(),
            Some(UinputCommand::Up { slot: 2 })
        );
        assert_eq!(
            parse_command_line("B D:0:100:200;D:1:300:400").unwrap(),
            Some(UinputCommand::Batch(vec![
                UinputCommand::Down {
                    slot: 0,
                    x: 100,
                    y: 200
                },
                UinputCommand::Down {
                    slot: 1,
                    x: 300,
                    y: 400
                },
            ]))
        );
        assert!(parse_command_line("D 10 100 200").is_err());
        assert_eq!(parse_command_line("").unwrap(), None);
        assert_eq!(
            parse_command_line("R").unwrap(),
            Some(UinputCommand::ReleaseAll)
        );
        assert_eq!(parse_command_line("Q").unwrap(), Some(UinputCommand::Quit));
    }

    #[test]
    fn test_slot_multiplexer_preserves_physical_touch_during_virtual_up_and_release_all() {
        let mut mux = SlotMultiplexer::new(10799, 23999);

        let phys_down = mux.process_physical_frame(&[
            RawEvent {
                type_: EV_ABS,
                code: ABS_MT_SLOT,
                value: 0,
            },
            RawEvent {
                type_: EV_ABS,
                code: ABS_MT_TRACKING_ID,
                value: 42,
            },
            RawEvent {
                type_: EV_ABS,
                code: ABS_MT_POSITION_X,
                value: 1200,
            },
            RawEvent {
                type_: EV_ABS,
                code: ABS_MT_POSITION_Y,
                value: 18000,
            },
            RawEvent {
                type_: EV_KEY,
                code: BTN_TOUCH,
                value: 1,
            },
            RawEvent {
                type_: EV_SYN,
                code: SYN_REPORT,
                value: 0,
            },
        ]);
        assert!(phys_down
            .iter()
            .any(|e| e.type_ == EV_KEY && e.code == BTN_TOUCH && e.value == 1));
        assert_eq!(mux.active_count(), 1);

        let virt_down = mux.process_virtual_command(&UinputCommand::Down {
            slot: 0,
            x: 5000,
            y: 5000,
        });
        assert_eq!(mux.active_count(), 2);

        assert!(virt_down
            .iter()
            .any(|e| e.type_ == EV_ABS && e.code == ABS_MT_SLOT && e.value == 9));
        assert!(!virt_down
            .iter()
            .any(|e| e.type_ == EV_KEY && e.code == BTN_TOUCH));

        let virt_up = mux.process_virtual_command(&UinputCommand::Up { slot: 0 });
        assert_eq!(mux.active_count(), 1);
        assert!(!virt_up
            .iter()
            .any(|e| e.type_ == EV_KEY && e.code == BTN_TOUCH && e.value == 0));

        let _ = mux.process_virtual_command(&UinputCommand::Down {
            slot: 0,
            x: 4000,
            y: 4000,
        });
        let rel_all = mux.process_virtual_command(&UinputCommand::ReleaseAll);
        assert_eq!(mux.active_count(), 1);
        assert!(!rel_all
            .iter()
            .any(|e| e.type_ == EV_KEY && e.code == BTN_TOUCH && e.value == 0));

        let phys_up = mux.process_physical_frame(&[
            RawEvent {
                type_: EV_ABS,
                code: ABS_MT_TRACKING_ID,
                value: -1,
            },
            RawEvent {
                type_: EV_KEY,
                code: BTN_TOUCH,
                value: 0,
            },
            RawEvent {
                type_: EV_SYN,
                code: SYN_REPORT,
                value: 0,
            },
        ]);
        assert_eq!(mux.active_count(), 0);
        assert!(phys_up
            .iter()
            .any(|e| e.type_ == EV_KEY && e.code == BTN_TOUCH && e.value == 0));
    }

    #[test]
    fn test_trailing_axis_after_tracking_id_lift_does_not_resurrect_ghost_finger() {
        let mut mux = SlotMultiplexer::new_with_pressure(10799, 23999, false);

        let _ = mux.process_physical_frame(&[
            RawEvent {
                type_: EV_ABS,
                code: ABS_MT_TRACKING_ID,
                value: 10,
            },
            RawEvent {
                type_: EV_ABS,
                code: ABS_MT_POSITION_X,
                value: 3000,
            },
            RawEvent {
                type_: EV_ABS,
                code: ABS_MT_POSITION_Y,
                value: 8000,
            },
            RawEvent {
                type_: EV_SYN,
                code: SYN_REPORT,
                value: 0,
            },
        ]);
        assert_eq!(mux.active_count(), 1);

        let lift_with_trailing = mux.process_physical_frame(&[
            RawEvent {
                type_: EV_ABS,
                code: ABS_MT_TRACKING_ID,
                value: -1,
            },
            RawEvent {
                type_: EV_ABS,
                code: ABS_MT_TOUCH_MAJOR,
                value: 0,
            },
            RawEvent {
                type_: EV_KEY,
                code: BTN_TOUCH,
                value: 0,
            },
            RawEvent {
                type_: EV_SYN,
                code: SYN_REPORT,
                value: 0,
            },
        ]);
        assert_eq!(mux.active_count(), 0);
        assert!(!lift_with_trailing
            .iter()
            .any(|e| e.type_ == EV_ABS && e.code == ABS_MT_TRACKING_ID && e.value >= 0));
        assert!(lift_with_trailing
            .iter()
            .any(|e| e.type_ == EV_KEY && e.code == BTN_TOUCH && e.value == 0));

        let vdown = mux.process_virtual_command(&UinputCommand::Down {
            slot: 0,
            x: 500,
            y: 500,
        });
        assert!(!vdown
            .iter()
            .any(|e| e.type_ == EV_ABS && e.code == ABS_MT_PRESSURE));
    }

    #[test]
    fn test_repeated_virtual_down_moves_cleanly_and_invalid_phys_slot_is_ignored() {
        let mut mux = SlotMultiplexer::new(10799, 23999);
        let first_down = mux.process_virtual_command(&UinputCommand::Down {
            slot: 0,
            x: 1000,
            y: 2000,
        });
        assert!(first_down
            .iter()
            .any(|e| e.type_ == EV_ABS && e.code == ABS_MT_TRACKING_ID && e.value >= 0));

        let repeat_down = mux.process_virtual_command(&UinputCommand::Down {
            slot: 0,
            x: 1500,
            y: 2500,
        });
        assert_eq!(mux.active_count(), 1);
        assert!(!repeat_down
            .iter()
            .any(|e| e.type_ == EV_ABS && e.code == ABS_MT_TRACKING_ID));
        assert!(repeat_down
            .iter()
            .any(|e| e.type_ == EV_ABS && e.code == ABS_MT_POSITION_X && e.value == 1500));

        let bad_slot = mux.process_physical_frame(&[
            RawEvent {
                type_: EV_ABS,
                code: ABS_MT_SLOT,
                value: 10,
            },
            RawEvent {
                type_: EV_ABS,
                code: ABS_MT_TRACKING_ID,
                value: -1,
            },
            RawEvent {
                type_: EV_SYN,
                code: SYN_REPORT,
                value: 0,
            },
        ]);
        assert_eq!(mux.active_count(), 1);
        assert!(bad_slot.is_empty());
    }

    #[test]
    fn test_release_all_physical_clears_ghost_fingers_and_preserves_virtual() {
        let mut mux = SlotMultiplexer::new(10799, 23999);
        let _ = mux.process_physical_frame(&[
            RawEvent {
                type_: EV_ABS,
                code: ABS_MT_SLOT,
                value: 0,
            },
            RawEvent {
                type_: EV_ABS,
                code: ABS_MT_TRACKING_ID,
                value: 7,
            },
            RawEvent {
                type_: EV_ABS,
                code: ABS_MT_POSITION_X,
                value: 1000,
            },
            RawEvent {
                type_: EV_ABS,
                code: ABS_MT_POSITION_Y,
                value: 2000,
            },
            RawEvent {
                type_: EV_SYN,
                code: SYN_REPORT,
                value: 0,
            },
        ]);
        let _ = mux.process_virtual_command(&UinputCommand::Down {
            slot: 0,
            x: 5000,
            y: 6000,
        });
        assert_eq!(mux.active_count(), 2);

        let phys_rel = mux.release_all_physical();
        assert_eq!(mux.active_count(), 1);
        assert!(phys_rel
            .iter()
            .any(|e| e.type_ == EV_ABS && e.code == ABS_MT_TRACKING_ID && e.value == -1));
        assert!(!phys_rel
            .iter()
            .any(|e| e.type_ == EV_KEY && e.code == BTN_TOUCH && e.value == 0));

        assert!(mux.release_all_physical().is_empty());

        let virt_rel = mux.process_virtual_command(&UinputCommand::Up { slot: 0 });
        assert_eq!(mux.active_count(), 0);
        assert!(virt_rel
            .iter()
            .any(|e| e.type_ == EV_KEY && e.code == BTN_TOUCH && e.value == 0));
    }

    #[test]
    fn test_syn_dropped_releases_physical_slots_and_preserves_virtual_touches() {
        let mut mux = SlotMultiplexer::new(10799, 23999);
        let _ = mux.process_physical_frame(&[
            RawEvent {
                type_: EV_ABS,
                code: ABS_MT_SLOT,
                value: 0,
            },
            RawEvent {
                type_: EV_ABS,
                code: ABS_MT_TRACKING_ID,
                value: 11,
            },
            RawEvent {
                type_: EV_ABS,
                code: ABS_MT_POSITION_X,
                value: 1200,
            },
            RawEvent {
                type_: EV_ABS,
                code: ABS_MT_POSITION_Y,
                value: 2400,
            },
            RawEvent {
                type_: EV_SYN,
                code: SYN_REPORT,
                value: 0,
            },
        ]);
        let _ = mux.process_virtual_command(&UinputCommand::Down {
            slot: 0,
            x: 5000,
            y: 6000,
        });
        assert_eq!(mux.active_count(), 2);

        let dropped_out = mux.process_physical_frame(&[
            RawEvent {
                type_: EV_ABS,
                code: ABS_MT_POSITION_X,
                value: 1800,
            },
            RawEvent {
                type_: EV_SYN,
                code: SYN_DROPPED,
                value: 0,
            },
        ]);
        assert_eq!(mux.active_count(), 1);
        assert!(dropped_out
            .iter()
            .any(|e| e.type_ == EV_ABS && e.code == ABS_MT_TRACKING_ID && e.value == -1));
        assert!(!dropped_out
            .iter()
            .any(|e| e.type_ == EV_KEY && e.code == BTN_TOUCH && e.value == 0));
        assert!(!dropped_out
            .iter()
            .any(|e| e.type_ == EV_SYN && e.code == SYN_DROPPED));
    }

    #[test]
    fn test_non_report_ev_syn_not_forwarded() {
        let mut mux = SlotMultiplexer::new(10799, 23999);
        let out = mux.process_physical_frame(&[RawEvent {
            type_: EV_SYN,
            code: 1,
            value: 0,
        }]);
        assert!(out.is_empty());
    }

    #[test]
    fn test_unhandled_ev_msc_does_not_emit_empty_syn_report() {
        let mut mux = SlotMultiplexer::new(10799, 23999);
        let out = mux.process_physical_frame(&[
            RawEvent {
                type_: 0x04, // EV_MSC
                code: 0x05,  // MSC_TIMESTAMP
                value: 12345,
            },
            RawEvent {
                type_: EV_SYN,
                code: SYN_REPORT,
                value: 0,
            },
        ]);
        assert!(out.is_empty());
    }

    #[test]
    fn test_ten_slot_saturation_drops_eleventh_finger_cleanly() {
        let mut mux = SlotMultiplexer::new(10799, 23999);
        for slot in 0..MAX_SLOTS {
            let out = mux.process_virtual_command(&UinputCommand::Down {
                slot,
                x: (slot as i32) * 100,
                y: 500,
            });
            assert!(!out.is_empty());
        }
        assert_eq!(mux.active_count(), MAX_SLOTS);

        // 11th simultaneous finger (physical slot 0) cannot evict any active virtual slot.
        let eleventh = mux.process_physical_frame(&[
            RawEvent {
                type_: EV_ABS,
                code: ABS_MT_SLOT,
                value: 0,
            },
            RawEvent {
                type_: EV_ABS,
                code: ABS_MT_TRACKING_ID,
                value: 99,
            },
            RawEvent {
                type_: EV_ABS,
                code: ABS_MT_POSITION_X,
                value: 10,
            },
            RawEvent {
                type_: EV_ABS,
                code: ABS_MT_POSITION_Y,
                value: 20,
            },
            RawEvent {
                type_: EV_SYN,
                code: SYN_REPORT,
                value: 0,
            },
        ]);
        assert!(eleventh.is_empty());
        assert_eq!(mux.active_count(), MAX_SLOTS);
    }

    #[test]
    fn test_tracking_id_wraparound_skips_active_ids() {
        let mut mux = SlotMultiplexer::new(10799, 23999);
        let first = mux.process_virtual_command(&UinputCommand::Down {
            slot: 0,
            x: 100,
            y: 200,
        });
        let active_tid = first
            .iter()
            .find(|e| e.type_ == EV_ABS && e.code == ABS_MT_TRACKING_ID)
            .unwrap()
            .value;
        assert_eq!(active_tid, 1);

        // Force wraparound right at 65500 -> next allocation would be 1, which is held by slot 0.
        mux.next_tracking_id = 65500;
        let second = mux.process_virtual_command(&UinputCommand::Down {
            slot: 1,
            x: 300,
            y: 400,
        });
        let tid_65500 = second
            .iter()
            .find(|e| e.type_ == EV_ABS && e.code == ABS_MT_TRACKING_ID)
            .unwrap()
            .value;
        assert_eq!(tid_65500, 65500);

        let third = mux.process_virtual_command(&UinputCommand::Down {
            slot: 2,
            x: 500,
            y: 600,
        });
        let wrapped_tid = third
            .iter()
            .find(|e| e.type_ == EV_ABS && e.code == ABS_MT_TRACKING_ID)
            .unwrap()
            .value;
        assert_ne!(wrapped_tid, active_tid, "must not reuse active tracking ID");
        assert_eq!(wrapped_tid, 2);
    }

    #[test]
    fn test_batch_commands_and_quit_detection() {
        let batch_quit = parse_command_line("B R;Q").unwrap().unwrap();
        assert!(command_contains_quit(&batch_quit));
        assert!(command_contains_quit(&UinputCommand::Quit));

        let batch_ops = parse_command_line("B D:0:100:200;M:0:150:250;U:0;R")
            .unwrap()
            .unwrap();
        assert!(!command_contains_quit(&batch_ops));
        let mut mux = SlotMultiplexer::new(1000, 2000);
        let out = mux.process_virtual_command(&batch_ops);
        assert!(out
            .iter()
            .any(|e| e.type_ == EV_ABS && e.code == ABS_MT_POSITION_X && e.value == 150));
        assert!(out
            .iter()
            .any(|e| e.type_ == EV_ABS && e.code == ABS_MT_TRACKING_ID && e.value == -1));
        assert_eq!(mux.active_count(), 0);
    }

    #[test]
    fn test_coord_clamping_and_min_max_99_boundary() {
        let mut mux = SlotMultiplexer::new(99, 99);
        let neg = mux.process_virtual_command(&UinputCommand::Down {
            slot: 0,
            x: -50,
            y: -1,
        });
        assert!(neg
            .iter()
            .any(|e| e.type_ == EV_ABS && e.code == ABS_MT_POSITION_X && e.value == 0));
        assert!(neg
            .iter()
            .any(|e| e.type_ == EV_ABS && e.code == ABS_MT_POSITION_Y && e.value == 0));

        let over = mux.process_virtual_command(&UinputCommand::Move {
            slot: 0,
            x: 100,
            y: 5000,
        });
        assert!(over
            .iter()
            .any(|e| e.type_ == EV_ABS && e.code == ABS_MT_POSITION_X && e.value == 99));
        assert!(over
            .iter()
            .any(|e| e.type_ == EV_ABS && e.code == ABS_MT_POSITION_Y && e.value == 99));
    }

    #[test]
    fn test_normalize_cloned_abs_axes_expands_small_slot_panels_and_adds_required_axes() {
        let small_panel = vec![
            (ABS_MT_SLOT, default_abs_info(0, 4)),
            (ABS_MT_POSITION_X, default_abs_info(0, 1079)),
        ];
        let normalized = normalize_cloned_abs_axes(&small_panel, 1079, 2399);
        let slot_axis = normalized.iter().find(|(c, _)| *c == ABS_MT_SLOT).unwrap().1;
        assert_eq!(slot_axis.minimum, 0);
        assert_eq!(slot_axis.maximum, (MAX_SLOTS - 1) as i32);
        assert!(normalized.iter().any(|(c, _)| *c == ABS_MT_POSITION_X));
        assert!(normalized.iter().any(|(c, _)| *c == ABS_MT_POSITION_Y));
        assert!(normalized.iter().any(|(c, _)| *c == ABS_MT_TRACKING_ID));
        assert!(normalized.iter().any(|(c, _)| *c == ABS_MT_TOUCH_MAJOR));
    }

    #[test]
    fn test_stdin_line_framer_discards_oversized_line_tail_until_newline() {
        let mut framer = StdinLineFramer::new(16);
        let mut lines = Vec::new();

        // Feed an oversized line split across two chunks whose tail looks like a valid command.
        framer.push_bytes(b"XXXXXXXXXXXXXXXXXXXX", &mut lines);
        assert!(lines.is_empty());
        assert!(framer.discarding_until_newline);

        framer.push_bytes(b"D 0 100 200\nU 0\n", &mut lines);
        assert!(!framer.discarding_until_newline);
        assert_eq!(lines, vec![b"U 0".to_vec()]);

        // Also reject a single chunk containing an oversized line with embedded newline.
        lines.clear();
        framer.push_bytes(b"01234567890123456789\nR\n", &mut lines);
        assert_eq!(lines, vec![b"R".to_vec()]);
    }

    #[test]
    fn test_post_syn_dropped_x_only_replays_cached_y() {
        let mut mux = SlotMultiplexer::new(10799, 23999);
        let _ = mux.process_physical_frame(&[
            RawEvent {
                type_: EV_ABS,
                code: ABS_MT_SLOT,
                value: 0,
            },
            RawEvent {
                type_: EV_ABS,
                code: ABS_MT_TRACKING_ID,
                value: 5,
            },
            RawEvent {
                type_: EV_ABS,
                code: ABS_MT_POSITION_X,
                value: 1000,
            },
            RawEvent {
                type_: EV_ABS,
                code: ABS_MT_POSITION_Y,
                value: 7777,
            },
            RawEvent {
                type_: EV_SYN,
                code: SYN_REPORT,
                value: 0,
            },
        ]);
        let _ = mux.process_physical_frame(&[RawEvent {
            type_: EV_SYN,
            code: SYN_DROPPED,
            value: 0,
        }]);
        assert_eq!(mux.active_count(), 0);

        let x_only = mux.process_physical_frame(&[
            RawEvent {
                type_: EV_ABS,
                code: ABS_MT_POSITION_X,
                value: 1050,
            },
            RawEvent {
                type_: EV_SYN,
                code: SYN_REPORT,
                value: 0,
            },
        ]);
        assert_eq!(mux.active_count(), 1);
        assert!(x_only
            .iter()
            .any(|e| e.type_ == EV_ABS && e.code == ABS_MT_POSITION_Y && e.value == 7777));
        assert!(x_only
            .iter()
            .any(|e| e.type_ == EV_ABS && e.code == ABS_MT_POSITION_X && e.value == 1050));
    }
}
