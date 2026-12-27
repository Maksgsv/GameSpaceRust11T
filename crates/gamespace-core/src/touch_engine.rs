use crate::macro_dsl::{parse_macro_script, MacroOp, ParsedMacroProgram};
use crate::mapping::{
    is_in_failure_cooldown, parse_ready_dimensions_or_none, screen_to_raw_panel_coords, ActionMode,
    MappingNodeConfig, MIN_RAPID_FIRE_INTERVAL_MS, MAX_RAPID_FIRE_INTERVAL_MS,
    MIN_SWIPE_DURATION_MS, MAX_SWIPE_DURATION_MS,
};
use crate::root_shell::quote_shell_arg;
use std::collections::HashMap;
use std::io::{BufRead, BufReader, Read, Write};
use std::process::{Child, ChildStdin, Command, Stdio};
use std::sync::atomic::{AtomicBool, AtomicI64, AtomicU64, Ordering};
use std::sync::{mpsc, Arc, Condvar, Mutex};
use std::thread;
use std::time::{Duration, Instant};

pub const ACTION_DOWN: i32 = 0;
pub const ACTION_UP: i32 = 1;
pub const ACTION_CANCEL: i32 = 3;

pub const TAP_HOLD_MS: u64 = 24;
pub const SWIPE_FRAME_INTERVAL_MS: u64 = 8;
pub const MAX_MACRO_CACHE_ENTRIES: usize = 64;

pub const PANEL_RAW_WIDTH: i32 = 10_800;
pub const PANEL_RAW_HEIGHT: i32 = 24_000;
pub const READY_TIMEOUT_MS: u64 = 2500;
pub const PREPARE_FAILURE_COOLDOWN_MS: i64 = 3000;
pub const MAX_ERR_SNIPPET_CHARS: usize = 240;
pub const MAX_READY_LINE_BYTES: usize = 4096;

pub trait TouchInjector: Send + Sync {
    fn max_slots(&self) -> usize {
        10
    }
    fn prepare(&self) -> bool;
    fn dispatch_down(&self, pointer_id: usize, screen_x: f32, screen_y: f32);
    fn dispatch_move(&self, pointer_id: usize, screen_x: f32, screen_y: f32);
    fn dispatch_up(&self, pointer_id: usize);
    fn dispatch_simultaneous_down(&self, pointers: &[(usize, (f32, f32))]) {
        for &(id, (x, y)) in pointers {
            self.dispatch_down(id, x, y);
        }
    }
    fn dispatch_simultaneous_up(&self, pointer_ids: &[usize]) {
        for &id in pointer_ids {
            self.dispatch_up(id);
        }
    }
    fn release_all(&self);
    fn shutdown(&self);
    fn current_error(&self) -> Option<String> {
        None
    }
}

#[derive(Debug, Clone, Copy)]
pub struct DisplayBounds {
    pub screen_w: i32,
    pub screen_h: i32,
    pub rotation: i32,
    pub profile_w: i32,
    pub profile_h: i32,
}

impl Default for DisplayBounds {
    fn default() -> Self {
        Self {
            screen_w: 2400,
            screen_h: 1080,
            rotation: 1,
            profile_w: 2400,
            profile_h: 1080,
        }
    }
}

pub fn read_ready_line_with_timeout<R, FAlive, FTimeout>(
    mut input: R,
    is_alive: FAlive,
    timeout_ms: u64,
    on_timeout: FTimeout,
) -> Option<String>
where
    R: Read + Send + 'static,
    FAlive: Fn() -> bool,
    FTimeout: FnOnce(),
{
    let (tx, rx) = mpsc::channel::<Option<String>>();
    let _reader = thread::Builder::new()
        .name("UinputDaemon-ReadyReader".to_string())
        .spawn(move || {
            let mut line_buf: Vec<u8> = Vec::with_capacity(128);
            let mut byte = [0u8; 1];
            loop {
                match input.read(&mut byte) {
                    Ok(0) => {
                        if !line_buf.is_empty() {
                            let s = String::from_utf8_lossy(&line_buf).trim().to_string();
                            if s == "READY" || s.starts_with("READY ") {
                                let _ = tx.send(Some(s));
                                return;
                            }
                        }
                        let _ = tx.send(None);
                        return;
                    }
                    Ok(_) => {
                        if byte[0] == b'\n' {
                            let s = String::from_utf8_lossy(&line_buf).trim().to_string();
                            line_buf.clear();
                            if s == "READY" || s.starts_with("READY ") {
                                let _ = tx.send(Some(s));
                                return;
                            }
                        } else if byte[0] != b'\r' && line_buf.len() < MAX_READY_LINE_BYTES {
                            line_buf.push(byte[0]);
                        }
                    }
                    Err(_) => {
                        let _ = tx.send(None);
                        return;
                    }
                }
            }
        });

    let deadline = Instant::now() + Duration::from_millis(timeout_ms);
    let slice = Duration::from_millis(50);
    loop {
        let now = Instant::now();
        if now >= deadline {
            on_timeout();
            return None;
        }
        let wait = (deadline - now).min(slice);
        match rx.recv_timeout(wait) {
            Ok(res) => return res,
            Err(mpsc::RecvTimeoutError::Disconnected) => return None,
            Err(mpsc::RecvTimeoutError::Timeout) => {
                if !is_alive() {
                    if let Ok(res) = rx.recv_timeout(Duration::from_millis(25)) {
                        return res;
                    }
                    on_timeout();
                    return None;
                }
            }
        }
    }
}

struct DaemonProcess {
    child: Child,
    stdin: ChildStdin,
    panel_w: i32,
    panel_h: i32,
}

pub struct UinputPipeInjector {
    cli_path: Mutex<Option<String>>,
    bounds: Arc<Mutex<DisplayBounds>>,
    pipe: Mutex<Option<DaemonProcess>>,
    last_error: Mutex<Option<String>>,
    last_failure_epoch: Instant,
    last_failure_ns: AtomicI64,
    has_failure: AtomicBool,
}

impl UinputPipeInjector {
    pub fn new(bounds: Arc<Mutex<DisplayBounds>>) -> Self {
        Self {
            cli_path: Mutex::new(None),
            bounds,
            pipe: Mutex::new(None),
            last_error: Mutex::new(None),
            last_failure_epoch: Instant::now(),
            last_failure_ns: AtomicI64::new(0),
            has_failure: AtomicBool::new(false),
        }
    }

    pub fn set_cli_path(&self, path: Option<String>) {
        *self.cli_path.lock().unwrap_or_else(|e| e.into_inner()) = path;
    }

    fn now_rel_ns(&self) -> i64 {
        self.last_failure_epoch.elapsed().as_nanos().min(i64::MAX as u128) as i64
    }

    fn set_error(&self, err: Option<String>) {
        *self.last_error.lock().unwrap_or_else(|e| e.into_inner()) = err;
    }

    fn ensure_started_locked(&self, guard: &mut Option<DaemonProcess>, auto_start: bool) -> bool {
        if let Some(ref mut proc) = guard {
            if matches!(proc.child.try_wait(), Ok(None)) {
                return true;
            }
            Self::cleanup_dead_locked(guard);
            self.set_error(Some("Touch daemon connection lost".to_string()));
        }
        if !auto_start {
            return false;
        }
        let now_ns = self.now_rel_ns();
        if is_in_failure_cooldown(
            now_ns,
            self.last_failure_ns.load(Ordering::Relaxed),
            self.has_failure.load(Ordering::Relaxed),
            PREPARE_FAILURE_COOLDOWN_MS,
        ) {
            return false;
        }
        let cli_path = match self
            .cli_path
            .lock()
            .unwrap_or_else(|e| e.into_inner())
            .clone()
        {
            Some(p) if !p.trim().is_empty() => p,
            _ => {
                self.record_failure("Touch daemon binary unavailable".to_string());
                return false;
            }
        };

        let cmd_str = format!(
            "exec {} uinput-daemon {} {}",
            quote_shell_arg(&cli_path),
            PANEL_RAW_WIDTH,
            PANEL_RAW_HEIGHT
        );
        let mut child = match Command::new("su")
            .args(["-c", &cmd_str])
            .stdin(Stdio::piped())
            .stdout(Stdio::piped())
            .stderr(Stdio::piped())
            .spawn()
        {
            Ok(c) => c,
            Err(e) => {
                self.record_failure(format!("Touch daemon failed: {}", e));
                return false;
            }
        };

        let Some(stdin) = child.stdin.take() else {
            let _ = child.kill();
            let _ = child.wait();
            self.record_failure("Touch daemon missing stdin".to_string());
            return false;
        };
        let Some(stdout) = child.stdout.take() else {
            let _ = child.kill();
            let _ = child.wait();
            self.record_failure("Touch daemon missing stdout".to_string());
            return false;
        };
        let stderr = child.stderr.take();
        let err_snippet = Arc::new(Mutex::new(String::new()));
        if let Some(err_stream) = stderr {
            let err_clone = Arc::clone(&err_snippet);
            let _ = thread::Builder::new()
                .name("UinputDaemon-StderrDrain".to_string())
                .spawn(move || {
                    let reader = BufReader::new(err_stream);
                    for line in reader.lines().map_while(Result::ok) {
                        let t = line.trim();
                        if t.is_empty() {
                            continue;
                        }
                        let mut buf = err_clone.lock().unwrap_or_else(|e| e.into_inner());
                        if buf.len() < MAX_ERR_SNIPPET_CHARS {
                            if !buf.is_empty() {
                                buf.push_str("; ");
                            }
                            let remain = MAX_ERR_SNIPPET_CHARS.saturating_sub(buf.len());
                            for ch in t.chars().take(remain) {
                                buf.push(ch);
                            }
                        }
                    }
                });
        }

        let timed_out = AtomicBool::new(false);
        let ready = read_ready_line_with_timeout(
            stdout,
            || true,
            READY_TIMEOUT_MS,
            || {
                timed_out.store(true, Ordering::Relaxed);
            },
        );
        if ready.is_none() || timed_out.load(Ordering::Relaxed) {
            let _ = child.kill();
            let _ = child.wait();
            let snippet = err_snippet
                .lock()
                .unwrap_or_else(|e| e.into_inner())
                .clone();
            let msg = if snippet.is_empty() {
                "Touch daemon failed startup check".to_string()
            } else {
                format!("Touch daemon failed: {}", snippet)
            };
            self.record_failure(msg);
            return false;
        }
        let ready_line = ready.unwrap_or_default();
        let (panel_w, panel_h) = parse_ready_dimensions_or_none(&ready_line)
            .unwrap_or((PANEL_RAW_WIDTH, PANEL_RAW_HEIGHT));

        self.has_failure.store(false, Ordering::Relaxed);
        self.set_error(None);
        *guard = Some(DaemonProcess {
            child,
            stdin,
            panel_w,
            panel_h,
        });
        true
    }

    fn record_failure(&self, msg: String) {
        self.last_failure_ns
            .store(self.now_rel_ns(), Ordering::Relaxed);
        self.has_failure.store(true, Ordering::Relaxed);
        self.set_error(Some(msg));
    }

    fn cleanup_dead_locked(guard: &mut Option<DaemonProcess>) {
        if let Some(mut proc) = guard.take() {
            drop(proc.stdin);
            let _ = proc.child.kill();
            let _ = proc.child.wait();
        }
    }

    fn send_line(&self, line: &str, auto_start: bool) {
        let mut guard = self.pipe.lock().unwrap_or_else(|e| e.into_inner());
        if !self.ensure_started_locked(&mut guard, auto_start) {
            return;
        }
        if let Some(ref mut proc) = *guard {
            if proc
                .stdin
                .write_all(line.as_bytes())
                .and_then(|_| proc.stdin.flush())
                .is_err()
            {
                Self::cleanup_dead_locked(&mut guard);
                self.set_error(Some("Touch daemon connection lost".to_string()));
            }
        }
    }

    fn map_coords(&self, screen_x: f32, screen_y: f32, panel_w: i32, panel_h: i32) -> (i32, i32) {
        let b = *self.bounds.lock().unwrap_or_else(|e| e.into_inner());
        screen_to_raw_panel_coords(
            screen_x, screen_y, b.screen_w, b.screen_h, b.rotation, panel_w, panel_h,
        )
    }
}

impl TouchInjector for UinputPipeInjector {
    fn max_slots(&self) -> usize {
        10
    }

    fn prepare(&self) -> bool {
        let mut guard = self.pipe.lock().unwrap_or_else(|e| e.into_inner());
        self.ensure_started_locked(&mut guard, true)
    }

    fn dispatch_down(&self, pointer_id: usize, screen_x: f32, screen_y: f32) {
        let slot = pointer_id.min(9);
        let mut guard = self.pipe.lock().unwrap_or_else(|e| e.into_inner());
        if !self.ensure_started_locked(&mut guard, true) {
            return;
        }
        let (pw, ph) = guard
            .as_ref()
            .map(|p| (p.panel_w, p.panel_h))
            .unwrap_or((PANEL_RAW_WIDTH, PANEL_RAW_HEIGHT));
        let (rx, ry) = self.map_coords(screen_x, screen_y, pw, ph);
        let line = format!("D {} {} {}\n", slot, rx, ry);
        if let Some(ref mut proc) = *guard {
            if proc
                .stdin
                .write_all(line.as_bytes())
                .and_then(|_| proc.stdin.flush())
                .is_err()
            {
                Self::cleanup_dead_locked(&mut guard);
                self.set_error(Some("Touch daemon connection lost".to_string()));
            }
        }
    }

    fn dispatch_move(&self, pointer_id: usize, screen_x: f32, screen_y: f32) {
        let slot = pointer_id.min(9);
        let mut guard = self.pipe.lock().unwrap_or_else(|e| e.into_inner());
        if !self.ensure_started_locked(&mut guard, false) {
            return;
        }
        let (pw, ph) = guard
            .as_ref()
            .map(|p| (p.panel_w, p.panel_h))
            .unwrap_or((PANEL_RAW_WIDTH, PANEL_RAW_HEIGHT));
        let (rx, ry) = self.map_coords(screen_x, screen_y, pw, ph);
        let line = format!("M {} {} {}\n", slot, rx, ry);
        if let Some(ref mut proc) = *guard {
            if proc
                .stdin
                .write_all(line.as_bytes())
                .and_then(|_| proc.stdin.flush())
                .is_err()
            {
                Self::cleanup_dead_locked(&mut guard);
                self.set_error(Some("Touch daemon connection lost".to_string()));
            }
        }
    }

    fn dispatch_up(&self, pointer_id: usize) {
        let slot = pointer_id.min(9);
        self.send_line(&format!("U {}\n", slot), false);
    }

    fn dispatch_simultaneous_down(&self, pointers: &[(usize, (f32, f32))]) {
        if pointers.is_empty() {
            return;
        }
        let mut guard = self.pipe.lock().unwrap_or_else(|e| e.into_inner());
        if !self.ensure_started_locked(&mut guard, true) {
            return;
        }
        let (pw, ph) = guard
            .as_ref()
            .map(|p| (p.panel_w, p.panel_h))
            .unwrap_or((PANEL_RAW_WIDTH, PANEL_RAW_HEIGHT));
        let ops: Vec<String> = pointers
            .iter()
            .map(|&(id, (sx, sy))| {
                let (rx, ry) = self.map_coords(sx, sy, pw, ph);
                format!("D:{}:{}:{}", id.min(9), rx, ry)
            })
            .collect();
        let line = format!("B {}\n", ops.join(";"));
        if let Some(ref mut proc) = *guard {
            if proc
                .stdin
                .write_all(line.as_bytes())
                .and_then(|_| proc.stdin.flush())
                .is_err()
            {
                Self::cleanup_dead_locked(&mut guard);
                self.set_error(Some("Touch daemon connection lost".to_string()));
            }
        }
    }

    fn dispatch_simultaneous_up(&self, pointer_ids: &[usize]) {
        if pointer_ids.is_empty() {
            return;
        }
        let ops: Vec<String> = pointer_ids
            .iter()
            .map(|&id| format!("U:{}", id.min(9)))
            .collect();
        self.send_line(&format!("B {}\n", ops.join(";")), false);
    }

    fn release_all(&self) {
        self.send_line("R\n", false);
    }

    fn shutdown(&self) {
        let mut guard = self.pipe.lock().unwrap_or_else(|e| e.into_inner());
        self.has_failure.store(false, Ordering::Relaxed);
        if let Some(mut proc) = guard.take() {
            let _ = proc.stdin.write_all(b"R\nQ\n");
            let _ = proc.stdin.flush();
            drop(proc.stdin);
            let deadline = Instant::now() + Duration::from_millis(120);
            while Instant::now() < deadline {
                if matches!(proc.child.try_wait(), Ok(Some(_))) {
                    return;
                }
                thread::sleep(Duration::from_millis(10));
            }
            let _ = proc.child.kill();
            let _ = proc.child.wait();
        }
    }

    fn current_error(&self) -> Option<String> {
        self.last_error
            .lock()
            .unwrap_or_else(|e| e.into_inner())
            .clone()
    }
}

// --- Serial IO worker for TouchEngine ---

enum IoCmd {
    Prepare,
    Down {
        slot: usize,
        x: f32,
        y: f32,
        gen: u64,
        done: Option<mpsc::Sender<bool>>,
    },
    Move {
        slot: usize,
        x: f32,
        y: f32,
        gen: u64,
        done: mpsc::Sender<()>,
    },
    Up {
        slot: usize,
        gen: u64,
        done: Option<mpsc::Sender<()>>,
    },
    SimDown {
        pointers: Vec<(usize, (f32, f32))>,
        cancel: Arc<CancelSignal>,
        gen: u64,
        done: mpsc::Sender<bool>,
    },
    SimUp {
        slots: Vec<usize>,
        gen: u64,
        done: mpsc::Sender<()>,
    },
    ReleaseAll,
    Shutdown {
        exit_worker: bool,
    },
}

struct CancelSignal {
    cancelled: Mutex<bool>,
    cvar: Condvar,
}

impl CancelSignal {
    fn new() -> Arc<Self> {
        Arc::new(Self {
            cancelled: Mutex::new(false),
            cvar: Condvar::new(),
        })
    }

    fn cancel(&self) {
        let mut g = self.cancelled.lock().unwrap_or_else(|e| e.into_inner());
        *g = true;
        self.cvar.notify_all();
    }

    fn is_cancelled(&self) -> bool {
        *self.cancelled.lock().unwrap_or_else(|e| e.into_inner())
    }

    fn sleep_interruptible(&self, dur: Duration) -> bool {
        if dur.is_zero() {
            return !self.is_cancelled();
        }
        let deadline = Instant::now() + dur;
        let mut g = self.cancelled.lock().unwrap_or_else(|e| e.into_inner());
        while !*g {
            let now = Instant::now();
            if now >= deadline {
                return true;
            }
            let (ng, _) = self
                .cvar
                .wait_timeout(g, deadline - now)
                .unwrap_or_else(|e| e.into_inner());
            g = ng;
        }
        false
    }
}

#[derive(Clone, Copy, Default)]
struct TouchSlot {
    reserved: bool,
    // An UP in the FIFO allows reuse, but the slot is still active until dispatch.
    pending_ups: usize,
}

struct EngineInner {
    injector: Arc<dyn TouchInjector>,
    bounds: Arc<Mutex<DisplayBounds>>,
    io_tx: mpsc::Sender<IoCmd>,
    paused: Arc<AtomicBool>,
    destroyed: Arc<AtomicBool>,
    slot_gen: Arc<AtomicU64>,
    slots: Arc<Mutex<Vec<TouchSlot>>>,
    state_lock: Mutex<NodeRuntimeState>,
    macro_cache: Mutex<HashMap<String, (String, ParsedMacroProgram)>>,
    macro_error: Mutex<Option<String>>,
}

struct NodeRuntimeState {
    held_remap: HashMap<String, usize>,
    order_indices: HashMap<String, usize>,
    node_held: HashMap<String, Arc<AtomicBool>>,
    press_cancels: HashMap<String, Arc<CancelSignal>>,
    imm_loop_cancels: HashMap<String, Arc<CancelSignal>>,
    release_cancels: HashMap<String, Arc<CancelSignal>>,
    press_done: HashMap<String, Arc<(Mutex<bool>, Condvar)>>,
}

impl NodeRuntimeState {
    fn new() -> Self {
        Self {
            held_remap: HashMap::new(),
            order_indices: HashMap::new(),
            node_held: HashMap::new(),
            press_cancels: HashMap::new(),
            imm_loop_cancels: HashMap::new(),
            release_cancels: HashMap::new(),
            press_done: HashMap::new(),
        }
    }
}

pub struct TouchEngine {
    inner: Arc<EngineInner>,
    worker: Mutex<Option<thread::JoinHandle<()>>>,
}

impl TouchEngine {
    pub fn new(injector: Arc<dyn TouchInjector>, bounds: Arc<Mutex<DisplayBounds>>) -> Self {
        let max_slots = injector.max_slots().clamp(1, 10);
        let paused = Arc::new(AtomicBool::new(false));
        let destroyed = Arc::new(AtomicBool::new(false));
        let slot_gen = Arc::new(AtomicU64::new(0));
        let slots = Arc::new(Mutex::new(vec![TouchSlot::default(); max_slots]));
        let (io_tx, io_rx) = mpsc::channel::<IoCmd>();

        let w_inj = Arc::clone(&injector);
        let w_paused = Arc::clone(&paused);
        let w_destroyed = Arc::clone(&destroyed);
        let w_gen = Arc::clone(&slot_gen);
        let w_slots = Arc::clone(&slots);

        let handle = thread::Builder::new()
            .name("TouchEngine-SerialIO".to_string())
            .spawn(move || {
                while let Ok(cmd) = io_rx.recv() {
                    let guard_ok = |gen: u64| {
                        w_gen.load(Ordering::SeqCst) == gen
                            && !w_paused.load(Ordering::SeqCst)
                            && !w_destroyed.load(Ordering::SeqCst)
                    };
                    match cmd {
                        IoCmd::Prepare => {
                            let _ = std::panic::catch_unwind(std::panic::AssertUnwindSafe(|| {
                                w_inj.prepare()
                            }));
                        }
                        IoCmd::Down {
                            slot,
                            x,
                            y,
                            gen,
                            done,
                        } => {
                            let ran = if guard_ok(gen) {
                                let _ = std::panic::catch_unwind(std::panic::AssertUnwindSafe(
                                    || w_inj.dispatch_down(slot, x, y),
                                ));
                                true
                            } else {
                                false
                            };
                            if let Some(done) = done {
                                let _ = done.send(ran);
                            }
                        }
                        IoCmd::Move {
                            slot,
                            x,
                            y,
                            gen,
                            done,
                        } => {
                            if guard_ok(gen) {
                                let _ = std::panic::catch_unwind(std::panic::AssertUnwindSafe(
                                    || w_inj.dispatch_move(slot, x, y),
                                ));
                            }
                            let _ = done.send(());
                        }
                        IoCmd::Up { slot, gen, done } => {
                            if w_gen.load(Ordering::SeqCst) == gen {
                                let _ = std::panic::catch_unwind(std::panic::AssertUnwindSafe(
                                    || w_inj.dispatch_up(slot),
                                ));
                            }
                            if let Some(done) = done {
                                let _ = done.send(());
                            } else {
                                let mut slots = w_slots.lock().unwrap_or_else(|e| e.into_inner());
                                if w_gen.load(Ordering::SeqCst) == gen {
                                    slots[slot].pending_ups -= 1;
                                }
                            }
                        }
                        IoCmd::SimDown {
                            pointers,
                            gen,
                            cancel,
                            done,
                        } => {
                            let ran = if guard_ok(gen) && !cancel.is_cancelled() {
                                let _ = std::panic::catch_unwind(std::panic::AssertUnwindSafe(
                                    || w_inj.dispatch_simultaneous_down(&pointers),
                                ));
                                true
                            } else {
                                false
                            };
                            let _ = done.send(ran);
                        }
                        IoCmd::SimUp { slots, gen, done } => {
                            if w_gen.load(Ordering::SeqCst) == gen {
                                let _ = std::panic::catch_unwind(std::panic::AssertUnwindSafe(
                                    || w_inj.dispatch_simultaneous_up(&slots),
                                ));
                            }
                            let _ = done.send(());
                        }
                        IoCmd::ReleaseAll => {
                            let _ = std::panic::catch_unwind(std::panic::AssertUnwindSafe(|| {
                                w_inj.release_all()
                            }));
                        }
                        IoCmd::Shutdown { exit_worker } => {
                            let _ = std::panic::catch_unwind(std::panic::AssertUnwindSafe(|| {
                                w_inj.shutdown()
                            }));
                            if exit_worker {
                                break;
                            }
                        }
                    }
                }
            })
            .expect("spawn TouchEngine-SerialIO");

        Self {
            inner: Arc::new(EngineInner {
                injector,
                bounds,
                io_tx,
                paused,
                destroyed,
                slot_gen,
                slots,
                state_lock: Mutex::new(NodeRuntimeState::new()),
                macro_cache: Mutex::new(HashMap::new()),
                macro_error: Mutex::new(None),
            }),
            worker: Mutex::new(Some(handle)),
        }
    }

    pub fn update_bounds(&self, bounds: DisplayBounds) {
        *self.inner.bounds.lock().unwrap_or_else(|e| e.into_inner()) = bounds;
    }

    pub fn is_paused(&self) -> bool {
        self.inner.paused.load(Ordering::SeqCst)
    }

    pub fn active_slot_count(&self) -> usize {
        self.inner
            .slots
            .lock()
            .unwrap_or_else(|e| e.into_inner())
            .iter()
            .filter(|slot| slot.reserved || slot.pending_ups > 0)
            .count()
    }

    pub fn last_error(&self) -> Option<String> {
        self.inner
            .macro_error
            .lock()
            .unwrap_or_else(|e| e.into_inner())
            .clone()
            .or_else(|| self.inner.injector.current_error())
    }

    pub fn prepare_async(&self) {
        if self.inner.destroyed.load(Ordering::SeqCst) {
            return;
        }
        self.inner.paused.store(false, Ordering::SeqCst);
        self.set_macro_error(None);
        // Read daemon errors from the injector itself so reconnecting clears them.
        let _ = self.inner.io_tx.send(IoCmd::Prepare);
    }

    fn set_macro_error(&self, error: Option<String>) {
        *self.inner.macro_error.lock().unwrap_or_else(|e| e.into_inner()) = error;
    }

    pub fn pause_injection(&self) {
        if self.inner.destroyed.load(Ordering::SeqCst) {
            return;
        }
        let was_paused = self.inner.paused.swap(true, Ordering::SeqCst);
        self.clear_runtime_state(!was_paused);
        let _ = self
            .inner
            .io_tx
            .send(IoCmd::Shutdown { exit_worker: false });
    }

    pub fn cancel_all(&self) {
        if self.inner.destroyed.load(Ordering::SeqCst) {
            return;
        }
        self.clear_runtime_state(true);
    }

    pub fn destroy(&self) {
        if self
            .inner
            .destroyed
            .compare_exchange(false, true, Ordering::SeqCst, Ordering::SeqCst)
            .is_err()
        {
            return;
        }
        self.inner.paused.store(true, Ordering::SeqCst);
        self.clear_runtime_state(false);
        self.inner
            .macro_cache
            .lock()
            .unwrap_or_else(|e| e.into_inner())
            .clear();
        let _ = self
            .inner
            .io_tx
            .send(IoCmd::Shutdown { exit_worker: true });
        if let Some(handle) = self.worker.lock().unwrap_or_else(|e| e.into_inner()).take() {
            let _ = handle.join();
        }
    }

    fn clear_runtime_state(&self, force_release: bool) {
        let mut st = self
            .inner
            .state_lock
            .lock()
            .unwrap_or_else(|e| e.into_inner());
        let had_active = !st.held_remap.is_empty()
            || !st.press_cancels.is_empty()
            || !st.release_cancels.is_empty();
        for (_, sig) in st.press_cancels.drain() {
            sig.cancel();
        }
        for (_, sig) in st.imm_loop_cancels.drain() {
            sig.cancel();
        }
        for (_, sig) in st.release_cancels.drain() {
            sig.cancel();
        }
        for (_, held) in st.node_held.drain() {
            held.store(false, Ordering::SeqCst);
        }
        st.held_remap.clear();
        st.order_indices.clear();
        st.press_done.clear();

        // Queue the reset before allowing allocations from the new generation.
        let mut slots = self.inner.slots.lock().unwrap_or_else(|e| e.into_inner());
        self.inner.slot_gen.fetch_add(1, Ordering::SeqCst);
        self.set_macro_error(None);
        if force_release || had_active || slots.iter().any(|s| s.reserved || s.pending_ups > 0) {
            let _ = self.inner.io_tx.send(IoCmd::ReleaseAll);
        }
        slots.fill(TouchSlot::default());
    }

    pub fn clamp_px(&self, x: f32, y: f32) -> (f32, f32) {
        clamp_px_with_bounds(
            x,
            y,
            *self.inner.bounds.lock().unwrap_or_else(|e| e.into_inner()),
        )
    }

    pub fn on_trigger_touch(&self, node: &MappingNodeConfig, action_masked: i32) {
        if self.inner.destroyed.load(Ordering::SeqCst) || self.inner.paused.load(Ordering::SeqCst) {
            return;
        }
        if action_masked == ACTION_DOWN {
            self.set_macro_error(None);
        }
        match node.mode {
            ActionMode::TouchRemap | ActionMode::Order => self.handle_remap(node, action_masked),
            ActionMode::Multiply => match action_masked {
                ACTION_DOWN => {
                    let Some(target) = node.targets.first().cloned() else {
                        return;
                    };
                    let (cancel, held) = self.reset_node_jobs(&node.id);
                    let interval_ms = node
                        .rapid_fire_interval_ms
                        .clamp(MIN_RAPID_FIRE_INTERVAL_MS, MAX_RAPID_FIRE_INTERVAL_MS)
                        as u64;
                    let hold_ms = (interval_ms / 2).clamp(10, TAP_HOLD_MS);
                    let gap_ms = interval_ms.saturating_sub(hold_ms).max(10);
                    let inner = Arc::clone(&self.inner);
                    let _ = thread::Builder::new()
                        .name(format!("TouchRapid-{}", node.id))
                        .spawn(move || {
                            while !cancel.is_cancelled()
                                && held.load(Ordering::SeqCst)
                                && !inner.paused.load(Ordering::SeqCst)
                                && !inner.destroyed.load(Ordering::SeqCst)
                            {
                                let b = *inner.bounds.lock().unwrap_or_else(|e| e.into_inner());
                                let (sx, sy) = to_screen_px(target.x, target.y, b);
                                execute_single_tap(&inner, sx, sy, hold_ms, &cancel);
                                if !cancel.sleep_interruptible(Duration::from_millis(gap_ms)) {
                                    break;
                                }
                            }
                        });
                }
                ACTION_UP | ACTION_CANCEL => self.cancel_node_jobs(&node.id),
                _ => {}
            },
            ActionMode::Swipe => match action_masked {
                ACTION_DOWN => {
                    if node.targets.len() < 2 {
                        return;
                    }
                    let t0 = node.targets[0].clone();
                    let t1 = node.targets[1].clone();
                    let (cancel, _) = self.reset_node_jobs(&node.id);
                    let dur_ms = node
                        .swipe_duration_ms
                        .clamp(MIN_SWIPE_DURATION_MS, MAX_SWIPE_DURATION_MS)
                        as u64;
                    let inner = Arc::clone(&self.inner);
                    let _ = thread::Builder::new()
                        .name(format!("TouchSwipe-{}", node.id))
                        .spawn(move || {
                            let b = *inner.bounds.lock().unwrap_or_else(|e| e.into_inner());
                            let (x1, y1) = to_screen_px(t0.x, t0.y, b);
                            let (x2, y2) = to_screen_px(t1.x, t1.y, b);
                            execute_raw_swipe(&inner, x1, y1, x2, y2, dur_ms, &cancel);
                        });
                }
                ACTION_CANCEL => self.cancel_node_jobs(&node.id),
                _ => {}
            },
            ActionMode::MultiTouchMacro => match action_masked {
                ACTION_DOWN => {
                    let program = self.get_or_parse_macro(&node.id, &node.macro_script);
                    if !program.errors.is_empty() {
                        let msg = format!(
                            "Macro '{}' invalid: {}",
                            node.label, program.errors[0]
                        );
                        self.set_macro_error(Some(msg));
                        return;
                    }
                    if program.press_ops.is_empty() && program.release_ops.is_empty() {
                        return;
                    }
                    let (cancel, held) = self.reset_node_jobs(&node.id);
                    let imm_cancel = CancelSignal::new();
                    let done_pair = Arc::new((Mutex::new(false), Condvar::new()));
                    {
                        let mut st = self
                            .inner
                            .state_lock
                            .lock()
                            .unwrap_or_else(|e| e.into_inner());
                        st.imm_loop_cancels
                            .insert(node.id.clone(), Arc::clone(&imm_cancel));
                        st.press_done
                            .insert(node.id.clone(), Arc::clone(&done_pair));
                    }
                    if program.press_ops.is_empty() {
                        let (lock, cvar) = &*done_pair;
                        *lock.lock().unwrap_or_else(|e| e.into_inner()) = true;
                        cvar.notify_all();
                        return;
                    }
                    let inner = Arc::clone(&self.inner);
                    let press_ops = program.press_ops;
                    let _ = thread::Builder::new()
                        .name(format!("TouchMacroP-{}", node.id))
                        .spawn(move || {
                            run_macro_ops(&inner, &press_ops, &held, &cancel, &imm_cancel);
                            let (lock, cvar) = &*done_pair;
                            *lock.lock().unwrap_or_else(|e| e.into_inner()) = true;
                            cvar.notify_all();
                        });
                }
                ACTION_CANCEL => {
                    self.cancel_node_jobs(&node.id);
                }
                ACTION_UP => {
                    let (was_held, press_done) = {
                        let mut st = self
                            .inner
                            .state_lock
                            .lock()
                            .unwrap_or_else(|e| e.into_inner());
                        if let Some(imm) = st.imm_loop_cancels.remove(&node.id) {
                            imm.cancel();
                        }
                        let held_prev = st
                            .node_held
                            .get(&node.id)
                            .map(|h| h.swap(false, Ordering::SeqCst))
                            .unwrap_or(false);
                        let done = st.press_done.get(&node.id).cloned();
                        (held_prev, done)
                    };
                    if !was_held
                        || self.inner.paused.load(Ordering::SeqCst)
                        || self.inner.destroyed.load(Ordering::SeqCst)
                    {
                        return;
                    }
                    let program = self.get_or_parse_macro(&node.id, &node.macro_script);
                    if !program.errors.is_empty() {
                        self.cancel_node_jobs(&node.id);
                        return;
                    }
                    if program.release_ops.is_empty() {
                        return;
                    }
                    let rel_cancel = CancelSignal::new();
                    {
                        let mut st = self
                            .inner
                            .state_lock
                            .lock()
                            .unwrap_or_else(|e| e.into_inner());
                        if let Some(prev_rel) =
                            st.release_cancels.insert(node.id.clone(), Arc::clone(&rel_cancel))
                        {
                            prev_rel.cancel();
                        }
                    }
                    let inner = Arc::clone(&self.inner);
                    let rel_ops = program.release_ops;
                    let _ = thread::Builder::new()
                        .name(format!("TouchMacroR-{}", node.id))
                        .spawn(move || {
                            if let Some(done_pair) = press_done {
                                let (lock, cvar) = &*done_pair;
                                let mut done = lock.lock().unwrap_or_else(|e| e.into_inner());
                                while !*done && !rel_cancel.is_cancelled() {
                                    let (ng, _) = cvar
                                        .wait_timeout(done, Duration::from_millis(25))
                                        .unwrap_or_else(|e| e.into_inner());
                                    done = ng;
                                }
                            }
                            if rel_cancel.is_cancelled()
                                || inner.paused.load(Ordering::SeqCst)
                                || inner.destroyed.load(Ordering::SeqCst)
                            {
                                return;
                            }
                            let no_hold = Arc::new(AtomicBool::new(false));
                            let dummy_imm = CancelSignal::new();
                            run_macro_ops(&inner, &rel_ops, &no_hold, &rel_cancel, &dummy_imm);
                        });
                }
                _ => {}
            },
        }
    }

    fn get_or_parse_macro(&self, node_id: &str, script: &str) -> ParsedMacroProgram {
        let mut cache = self
            .inner
            .macro_cache
            .lock()
            .unwrap_or_else(|e| e.into_inner());
        if let Some((cached_script, prog)) = cache.get(node_id) {
            if cached_script == script {
                return prog.clone();
            }
        }
        if !cache.contains_key(node_id) && cache.len() >= MAX_MACRO_CACHE_ENTRIES {
            cache.clear();
        }
        let parsed = parse_macro_script(script);
        cache.insert(node_id.to_string(), (script.to_string(), parsed.clone()));
        parsed
    }

    fn handle_remap(&self, node: &MappingNodeConfig, action: i32) {
        if !matches!(action, ACTION_DOWN | ACTION_UP | ACTION_CANCEL)
            || (action == ACTION_DOWN && node.targets.is_empty())
        {
            return;
        }
        let mut state = self
            .inner
            .state_lock
            .lock()
            .unwrap_or_else(|e| e.into_inner());
        let mut slots = self.inner.slots.lock().unwrap_or_else(|e| e.into_inner());
        if self.is_paused() || self.inner.destroyed.load(Ordering::SeqCst) {
            return;
        }
        let gen = self.inner.slot_gen.load(Ordering::SeqCst);

        // Both commands enter the same FIFO on the caller's thread. A new press can
        // immediately reuse the slot, even while the worker is finishing its UP.
        if let Some(slot) = state.held_remap.remove(&node.id) {
            slots[slot].reserved = false;
            let up = IoCmd::Up {
                slot,
                gen,
                done: None,
            };
            if self.inner.io_tx.send(up).is_err() {
                return;
            }
            slots[slot].pending_ups += 1;
        }
        if action != ACTION_DOWN {
            return;
        }
        let Some(slot) = slots.iter().position(|s| !s.reserved) else {
            return;
        };
        let index = if node.mode == ActionMode::Order {
            state.order_indices.get(&node.id).copied().unwrap_or(0) % node.targets.len()
        } else {
            0
        };
        let target = &node.targets[index];
        let bounds = *self.inner.bounds.lock().unwrap_or_else(|e| e.into_inner());
        let (x, y) = to_screen_px(target.x, target.y, bounds);
        let down = IoCmd::Down {
            slot,
            x,
            y,
            gen,
            done: None,
        };
        if self.inner.io_tx.send(down).is_err() {
            return;
        }
        slots[slot].reserved = true;
        state.held_remap.insert(node.id.clone(), slot);
        if node.mode == ActionMode::Order {
            state
                .order_indices
                .insert(node.id.clone(), (index + 1) % node.targets.len());
        }
    }

    fn reset_node_jobs(&self, node_id: &str) -> (Arc<CancelSignal>, Arc<AtomicBool>) {
        let mut st = self
            .inner
            .state_lock
            .lock()
            .unwrap_or_else(|e| e.into_inner());
        if let Some(prev) = st.press_cancels.remove(node_id) {
            prev.cancel();
        }
        if let Some(prev) = st.imm_loop_cancels.remove(node_id) {
            prev.cancel();
        }
        if let Some(prev) = st.release_cancels.remove(node_id) {
            prev.cancel();
        }
        if let Some(prev_h) = st.node_held.remove(node_id) {
            prev_h.store(false, Ordering::SeqCst);
        }
        let cancel = CancelSignal::new();
        let held = Arc::new(AtomicBool::new(true));
        st.press_cancels
            .insert(node_id.to_string(), Arc::clone(&cancel));
        st.node_held.insert(node_id.to_string(), Arc::clone(&held));
        (cancel, held)
    }

    fn cancel_node_jobs(&self, node_id: &str) {
        let mut st = self
            .inner
            .state_lock
            .lock()
            .unwrap_or_else(|e| e.into_inner());
        if let Some(prev) = st.press_cancels.remove(node_id) {
            prev.cancel();
        }
        if let Some(prev) = st.imm_loop_cancels.remove(node_id) {
            prev.cancel();
        }
        if let Some(prev) = st.release_cancels.remove(node_id) {
            prev.cancel();
        }
        if let Some(prev_h) = st.node_held.remove(node_id) {
            prev_h.store(false, Ordering::SeqCst);
        }
    }
}

impl Drop for TouchEngine {
    fn drop(&mut self) {
        self.destroy();
    }
}

fn allocate_slot(inner: &EngineInner, cancel: &CancelSignal) -> Option<(usize, u64)> {
    let mut slots = inner.slots.lock().unwrap_or_else(|e| e.into_inner());
    if cancel.is_cancelled()
        || inner.paused.load(Ordering::SeqCst)
        || inner.destroyed.load(Ordering::SeqCst)
    {
        return None;
    }
    let gen = inner.slot_gen.load(Ordering::SeqCst);
    for (idx, slot) in slots.iter_mut().enumerate() {
        if !slot.reserved {
            slot.reserved = true;
            return Some((idx, gen));
        }
    }
    None
}

fn free_slot(inner: &EngineInner, slot: usize, expected_gen: u64) {
    let mut slots = inner.slots.lock().unwrap_or_else(|e| e.into_inner());
    if inner.slot_gen.load(Ordering::SeqCst) == expected_gen {
        if let Some(entry) = slots.get_mut(slot) {
            entry.reserved = false;
        }
    }
}

fn to_screen_px(norm_x: f32, norm_y: f32, b: DisplayBounds) -> (f32, f32) {
    let nx = if norm_x.is_finite() {
        norm_x.clamp(0.0, 1.0)
    } else {
        0.0
    };
    let ny = if norm_y.is_finite() {
        norm_y.clamp(0.0, 1.0)
    } else {
        0.0
    };
    (nx * b.screen_w.max(1) as f32, ny * b.screen_h.max(1) as f32)
}

fn clamp_px_with_bounds(x: f32, y: f32, b: DisplayBounds) -> (f32, f32) {
    let safe_x = if x.is_finite() { x } else { 0.0 };
    let safe_y = if y.is_finite() { y } else { 0.0 };
    let cur_w = b.screen_w.max(1);
    let cur_h = b.screen_h.max(1);
    let scaled_x = if b.profile_w > 0 && b.profile_w != cur_w {
        safe_x * (cur_w as f32 / b.profile_w as f32)
    } else {
        safe_x
    };
    let scaled_y = if b.profile_h > 0 && b.profile_h != cur_h {
        safe_y * (cur_h as f32 / b.profile_h as f32)
    } else {
        safe_y
    };
    (
        scaled_x.clamp(0.0, (cur_w - 1).max(0) as f32),
        scaled_y.clamp(0.0, (cur_h - 1).max(0) as f32),
    )
}

fn send_down_sync(inner: &EngineInner, slot: usize, x: f32, y: f32, gen: u64) -> bool {
    let (tx, rx) = mpsc::channel();
    if inner
        .io_tx
        .send(IoCmd::Down {
            slot,
            x,
            y,
            gen,
            done: Some(tx),
        })
        .is_err()
    {
        return false;
    }
    rx.recv().unwrap_or(false)
}

fn send_move_sync(inner: &EngineInner, slot: usize, x: f32, y: f32, gen: u64) {
    let (tx, rx) = mpsc::channel();
    if inner
        .io_tx
        .send(IoCmd::Move {
            slot,
            x,
            y,
            gen,
            done: tx,
        })
        .is_ok()
    {
        let _ = rx.recv();
    }
}

fn send_up_sync(inner: &EngineInner, slot: usize, gen: u64) {
    let (tx, rx) = mpsc::channel();
    if inner
        .io_tx
        .send(IoCmd::Up {
            slot,
            gen,
            done: Some(tx),
        })
        .is_ok()
    {
        let _ = rx.recv();
    }
}

fn execute_single_tap(
    inner: &EngineInner,
    sx: f32,
    sy: f32,
    hold_ms: u64,
    cancel: &CancelSignal,
) {
    let Some((slot, gen)) = allocate_slot(inner, cancel) else {
        let _ = cancel.sleep_interruptible(Duration::from_millis(SWIPE_FRAME_INTERVAL_MS));
        return;
    };
    let down_sent = send_down_sync(inner, slot, sx, sy, gen);
    if down_sent {
        let _ = cancel.sleep_interruptible(Duration::from_millis(hold_ms));
        send_up_sync(inner, slot, gen);
    }
    free_slot(inner, slot, gen);
}

fn execute_raw_swipe(
    inner: &EngineInner,
    x1: f32,
    y1: f32,
    x2: f32,
    y2: f32,
    duration_ms: u64,
    cancel: &CancelSignal,
) {
    let Some((slot, gen)) = allocate_slot(inner, cancel) else {
        let _ = cancel.sleep_interruptible(Duration::from_millis(SWIPE_FRAME_INTERVAL_MS));
        return;
    };
    let safe_dur = duration_ms.clamp(20, 5000);
    let steps = (safe_dur / SWIPE_FRAME_INTERVAL_MS).clamp(4, 500);
    let down_sent = send_down_sync(inner, slot, x1, y1, gen);
    if down_sent {
        let start = Instant::now();
        for i in 1..=steps {
            if cancel.is_cancelled()
                || inner.paused.load(Ordering::SeqCst)
                || inner.destroyed.load(Ordering::SeqCst)
            {
                break;
            }
            let target_elapsed = Duration::from_millis((safe_dur * i) / steps);
            let now_elapsed = start.elapsed();
            if target_elapsed > now_elapsed
                && !cancel.sleep_interruptible(target_elapsed - now_elapsed)
            {
                break;
            }
            let frac = i as f32 / steps as f32;
            let mx = x1 + (x2 - x1) * frac;
            let my = y1 + (y2 - y1) * frac;
            send_move_sync(inner, slot, mx, my, gen);
        }
        send_up_sync(inner, slot, gen);
    }
    free_slot(inner, slot, gen);
}

fn execute_multiclick(inner: &EngineInner, points: &[(f32, f32)], cancel: &Arc<CancelSignal>) {
    if points.is_empty() {
        return;
    }
    let b = *inner.bounds.lock().unwrap_or_else(|e| e.into_inner());
    // Reserve the entire gesture under one lock, so no other node or generation
    // can take some of the pointers halfway through a multiclick.
    let mut slots = inner.slots.lock().unwrap_or_else(|e| e.into_inner());
    if cancel.is_cancelled()
        || inner.paused.load(Ordering::SeqCst)
        || inner.destroyed.load(Ordering::SeqCst)
    {
        return;
    }
    let gen = inner.slot_gen.load(Ordering::SeqCst);
    let up_slots: Vec<usize> = slots
        .iter()
        .enumerate()
        .filter_map(|(index, slot)| (!slot.reserved).then_some(index))
        .take(points.len())
        .collect();
    if up_slots.len() < points.len() {
        *inner.macro_error.lock().unwrap_or_else(|e| e.into_inner()) = Some(format!(
            "Multiclick needs {} touch slots, only {} available",
            points.len(),
            up_slots.len()
        ));
        drop(slots);
        let _ = cancel.sleep_interruptible(Duration::from_millis(SWIPE_FRAME_INTERVAL_MS));
        return;
    }
    for &slot in &up_slots {
        slots[slot].reserved = true;
    }
    drop(slots);
    let down_ptrs = up_slots
        .iter()
        .zip(points)
        .map(|(&slot, &(x, y))| (slot, clamp_px_with_bounds(x, y, b)))
        .collect();

    let (tx, rx) = mpsc::channel();
    let down_sent = inner
        .io_tx
        .send(IoCmd::SimDown {
            pointers: down_ptrs,
            cancel: Arc::clone(cancel),
            gen,
            done: tx,
        })
        .is_ok()
        && rx.recv().unwrap_or(false);

    if down_sent {
        let _ = cancel.sleep_interruptible(Duration::from_millis(TAP_HOLD_MS));
        let (utx, urx) = mpsc::channel();
        if inner
            .io_tx
            .send(IoCmd::SimUp {
                slots: up_slots.clone(),
                gen,
                done: utx,
            })
            .is_ok()
        {
            let _ = urx.recv();
        }
    }
    let mut slots = inner.slots.lock().unwrap_or_else(|e| e.into_inner());
    if inner.slot_gen.load(Ordering::SeqCst) == gen {
        for slot in up_slots {
            slots[slot].reserved = false;
        }
    }
}

fn run_macro_ops(
    inner: &EngineInner,
    ops: &[MacroOp],
    held: &AtomicBool,
    cancel: &Arc<CancelSignal>,
    imm_cancel: &Arc<CancelSignal>,
) {
    for op in ops {
        if cancel.is_cancelled()
            || inner.paused.load(Ordering::SeqCst)
            || inner.destroyed.load(Ordering::SeqCst)
        {
            return;
        }
        match op {
            MacroOp::Click { x, y } => {
                let b = *inner.bounds.lock().unwrap_or_else(|e| e.into_inner());
                let (cx, cy) = clamp_px_with_bounds(*x, *y, b);
                execute_single_tap(inner, cx, cy, TAP_HOLD_MS, cancel);
            }
            MacroOp::MultiClick { points } => {
                execute_multiclick(inner, points, cancel);
            }
            MacroOp::Slide {
                x1,
                y1,
                x2,
                y2,
                duration_ms,
            } => {
                let b = *inner.bounds.lock().unwrap_or_else(|e| e.into_inner());
                let (cx1, cy1) = clamp_px_with_bounds(*x1, *y1, b);
                let (cx2, cy2) = clamp_px_with_bounds(*x2, *y2, b);
                execute_raw_swipe(inner, cx1, cy1, cx2, cy2, (*duration_ms).max(20) as u64, cancel);
            }
            MacroOp::Delay { duration_ms } => {
                let ms = (*duration_ms).clamp(1, 15_000) as u64;
                if !cancel.sleep_interruptible(Duration::from_millis(ms)) {
                    return;
                }
            }
            MacroOp::Loop { count, body } => {
                if body.is_empty() {
                    continue;
                }
                if *count > 0 {
                    for _ in 0..*count {
                        if cancel.is_cancelled() {
                            return;
                        }
                        let start = Instant::now();
                        run_macro_ops(inner, body, held, cancel, imm_cancel);
                        if start.elapsed() < Duration::from_millis(1)
                            && !cancel.sleep_interruptible(Duration::from_millis(SWIPE_FRAME_INTERVAL_MS))
                        {
                            return;
                        }
                    }
                } else if *count == -1 {
                    // Immediate cancel on release
                    while held.load(Ordering::SeqCst)
                        && !cancel.is_cancelled()
                        && !imm_cancel.is_cancelled()
                    {
                        run_macro_ops(inner, body, held, imm_cancel, imm_cancel);
                    }
                } else if *count == -2 {
                    // Finish current iteration on release
                    while held.load(Ordering::SeqCst) && !cancel.is_cancelled() {
                        run_macro_ops(inner, body, held, cancel, imm_cancel);
                    }
                }
            }
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::mapping::TargetPoint;

    struct RecordingInjector {
        max_slots: usize,
        events: Mutex<Vec<String>>,
        panic_on_up: bool,
    }

    impl RecordingInjector {
        fn new(max_slots: usize) -> Arc<Self> {
            Arc::new(Self {
                max_slots,
                events: Mutex::new(Vec::new()),
                panic_on_up: false,
            })
        }

        fn snapshot(&self) -> Vec<String> {
            self.events.lock().unwrap().clone()
        }

        fn clear(&self) {
            self.events.lock().unwrap().clear();
        }
    }

    impl TouchInjector for RecordingInjector {
        fn max_slots(&self) -> usize {
            self.max_slots
        }
        fn prepare(&self) -> bool {
            self.events.lock().unwrap().push("PREPARE".to_string());
            true
        }
        fn dispatch_down(&self, id: usize, x: f32, y: f32) {
            self.events
                .lock()
                .unwrap()
                .push(format!("DOWN:{}:{}:{}", id, x as i32, y as i32));
        }
        fn dispatch_move(&self, id: usize, x: f32, y: f32) {
            self.events
                .lock()
                .unwrap()
                .push(format!("MOVE:{}:{}:{}", id, x as i32, y as i32));
        }
        fn dispatch_up(&self, id: usize) {
            self.events.lock().unwrap().push(format!("UP:{}", id));
            if self.panic_on_up {
                panic!("simulated uinput failure");
            }
        }
        fn dispatch_simultaneous_down(&self, pointers: &[(usize, (f32, f32))]) {
            self.events
                .lock()
                .unwrap()
                .push(format!("SIM_DOWN:{}", pointers.len()));
        }
        fn dispatch_simultaneous_up(&self, pointer_ids: &[usize]) {
            self.events
                .lock()
                .unwrap()
                .push(format!("SIM_UP:{}", pointer_ids.len()));
            if self.panic_on_up {
                panic!("simulated uinput failure");
            }
        }
        fn release_all(&self) {
            self.events.lock().unwrap().push("RELEASE_ALL".to_string());
        }
        fn shutdown(&self) {
            self.events.lock().unwrap().push("SHUTDOWN".to_string());
        }
    }

    fn wait_until<F: Fn() -> bool>(timeout_ms: u64, pred: F) -> bool {
        let deadline = Instant::now() + Duration::from_millis(timeout_ms);
        while Instant::now() < deadline {
            if pred() {
                return true;
            }
            thread::sleep(Duration::from_millis(10));
        }
        pred()
    }

    #[test]
    fn remap_reuses_one_slot_in_order_while_worker_is_busy() {
        let inj = RecordingInjector::new(1);
        let engine = TouchEngine::new(inj.clone(), Arc::new(Mutex::new(DisplayBounds::default())));
        let node = MappingNodeConfig {
            mode: ActionMode::Order,
            targets: vec![
                TargetPoint {
                    id: "a".into(),
                    x: 0.25,
                    y: 0.5,
                },
                TargetPoint {
                    id: "b".into(),
                    x: 0.75,
                    y: 0.5,
                },
            ],
            ..Default::default()
        };
        let blocked = inj.events.lock().unwrap();
        engine.prepare_async();
        for action in [ACTION_DOWN, ACTION_UP, ACTION_DOWN, ACTION_CANCEL] {
            engine.on_trigger_touch(&node, action);
        }
        assert_eq!(engine.active_slot_count(), 1);
        drop(blocked);
        assert!(wait_until(1000, || engine.active_slot_count() == 0));
        assert_eq!(
            inj.snapshot(),
            [
                "PREPARE",
                "DOWN:0:600:540",
                "UP:0",
                "DOWN:0:1800:540",
                "UP:0",
            ]
        );
    }

    #[test]
    fn cancelled_remap_cannot_free_a_new_generation_slot() {
        let inj = RecordingInjector::new(1);
        let engine = TouchEngine::new(inj.clone(), Arc::new(Mutex::new(DisplayBounds::default())));
        let node = MappingNodeConfig {
            targets: vec![TargetPoint {
                id: "a".into(),
                x: 0.5,
                y: 0.5,
            }],
            ..Default::default()
        };
        let blocked = inj.events.lock().unwrap();
        engine.prepare_async();
        engine.on_trigger_touch(&node, ACTION_DOWN);
        engine.on_trigger_touch(&node, ACTION_UP);
        engine.cancel_all();
        engine.on_trigger_touch(&node, ACTION_DOWN);
        drop(blocked);
        assert!(wait_until(1000, || inj.snapshot().len() >= 3));
        assert_eq!(
            inj.snapshot(),
            ["PREPARE", "RELEASE_ALL", "DOWN:0:1200:540"]
        );
        assert_eq!(engine.active_slot_count(), 1);
        engine.on_trigger_touch(&node, ACTION_UP);
        assert!(wait_until(1000, || engine.active_slot_count() == 0));
        assert_eq!(inj.snapshot().last().unwrap(), "UP:0");
    }

    #[test]
    fn multiclick_rejects_partial_capacity_and_honors_cancellation_before_dispatch() {
        let inj = RecordingInjector::new(3);
        let engine = TouchEngine::new(inj.clone(), Arc::new(Mutex::new(DisplayBounds::default())));
        let held = MappingNodeConfig {
            targets: vec![TargetPoint {
                id: "a".into(),
                x: 0.5,
                y: 0.5,
            }],
            ..Default::default()
        };
        let mut multi = MappingNodeConfig {
            mode: ActionMode::MultiTouchMacro,
            macro_script: "multiclick 10 10 20 20 30 30".into(),
            ..Default::default()
        };
        engine.on_trigger_touch(&held, ACTION_DOWN);
        engine.on_trigger_touch(&multi, ACTION_DOWN);
        assert!(wait_until(1000, || engine.last_error().is_some()));
        assert!(engine.last_error().unwrap().contains("only 2 available"));
        assert_eq!(engine.active_slot_count(), 1);

        let blocked = inj.events.lock().unwrap();
        engine.prepare_async();
        multi.macro_script = "multiclick 10 10 20 20".into();
        engine.on_trigger_touch(&multi, ACTION_DOWN);
        assert!(wait_until(1000, || engine.active_slot_count() == 3));
        engine.on_trigger_touch(&multi, ACTION_CANCEL);
        drop(blocked);
        assert!(wait_until(1000, || engine.active_slot_count() == 1));
        assert_eq!(inj.snapshot(), ["DOWN:0:1200:540", "PREPARE"]);

        engine.on_trigger_touch(&multi, ACTION_DOWN);
        assert!(wait_until(1000, || inj.snapshot().len() >= 4));
        assert_eq!(&inj.snapshot()[2..], ["SIM_DOWN:2", "SIM_UP:2"]);
        assert!(wait_until(1000, || engine.active_slot_count() == 1));
        assert!(engine.last_error().is_none());
    }

    #[test]
    fn swipe_multiply_order_remap_and_slot_release_match_contract() {
        let inj = RecordingInjector::new(10);
        let bounds = Arc::new(Mutex::new(DisplayBounds {
            screen_w: 1000,
            screen_h: 1000,
            rotation: 0,
            profile_w: 1000,
            profile_h: 1000,
        }));
        let engine = TouchEngine::new(inj.clone(), bounds);

        // Swipe
        let swipe = MappingNodeConfig {
            id: "s1".to_string(),
            mode: ActionMode::Swipe,
            swipe_duration_ms: 40,
            targets: vec![
                TargetPoint { id: "a".to_string(), x: 0.25, y: 0.5 },
                TargetPoint { id: "b".to_string(), x: 0.75, y: 0.5 },
            ],
            ..Default::default()
        };
        engine.on_trigger_touch(&swipe, ACTION_DOWN);
        assert!(wait_until(2000, || inj.snapshot().iter().any(|e| e.starts_with("UP:"))));
        thread::sleep(Duration::from_millis(30));
        let evs = inj.snapshot();
        assert_eq!(evs.iter().filter(|e| e.starts_with("DOWN:")).count(), 1);
        assert_eq!(evs.iter().filter(|e| e.starts_with("UP:")).count(), 1);
        assert!(evs.iter().filter(|e| e.starts_with("MOVE:")).count() >= 4);
        assert_eq!(engine.active_slot_count(), 0);

        // Multiply balanced DOWN/UP
        inj.clear();
        let rapid = MappingNodeConfig {
            id: "r1".to_string(),
            mode: ActionMode::Multiply,
            rapid_fire_interval_ms: 40,
            targets: vec![TargetPoint { id: "t".to_string(), x: 0.5, y: 0.5 }],
            ..Default::default()
        };
        engine.on_trigger_touch(&rapid, ACTION_DOWN);
        assert!(wait_until(2000, || inj.snapshot().iter().filter(|e| e.starts_with("UP:")).count() >= 2));
        engine.on_trigger_touch(&rapid, ACTION_UP);
        assert!(wait_until(2000, || engine.active_slot_count() == 0));
        thread::sleep(Duration::from_millis(50));
        let evs2 = inj.snapshot();
        let downs = evs2.iter().filter(|e| e.starts_with("DOWN:")).count();
        let ups = evs2.iter().filter(|e| e.starts_with("UP:")).count();
        assert!(downs >= 2);
        assert_eq!(downs, ups);

        // Order cycling & cancel_all reset
        inj.clear();
        let order = MappingNodeConfig {
            id: "o1".to_string(),
            mode: ActionMode::Order,
            targets: vec![
                TargetPoint { id: "t1".to_string(), x: 0.2, y: 0.2 },
                TargetPoint { id: "t2".to_string(), x: 0.8, y: 0.8 },
            ],
            ..Default::default()
        };
        engine.on_trigger_touch(&order, ACTION_DOWN);
        assert!(wait_until(1000, || inj.snapshot().iter().any(|e| e.contains(":200:200"))));
        engine.on_trigger_touch(&order, ACTION_UP);
        assert!(wait_until(1000, || engine.active_slot_count() == 0));
        engine.on_trigger_touch(&order, ACTION_DOWN);
        assert!(wait_until(1000, || inj.snapshot().iter().any(|e| e.contains(":800:800"))));
        engine.cancel_all();
        assert!(wait_until(1000, || inj.snapshot().contains(&"RELEASE_ALL".to_string())));
        inj.clear();
        engine.on_trigger_touch(&order, ACTION_DOWN);
        assert!(wait_until(1000, || inj.snapshot().iter().any(|e| e.contains(":200:200"))));
        engine.on_trigger_touch(&order, ACTION_UP);

        engine.destroy();
    }

    #[test]
    fn macro_loop_minus_one_and_minus_two_and_invalid_script_and_cancel() {
        let inj = RecordingInjector::new(10);
        let bounds = Arc::new(Mutex::new(DisplayBounds {
            screen_w: 2400,
            screen_h: 1080,
            rotation: 1,
            profile_w: 2400,
            profile_h: 1080,
        }));
        let engine = TouchEngine::new(inj.clone(), bounds);

        // Invalid macro rejected
        let broken = MappingNodeConfig {
            id: "bad".to_string(),
            label: "K9".to_string(),
            mode: ActionMode::MultiTouchMacro,
            macro_script: "dely 100\nclick 100 100".to_string(),
            ..Default::default()
        };
        engine.on_trigger_touch(&broken, ACTION_DOWN);
        thread::sleep(Duration::from_millis(40));
        assert!(inj.snapshot().iter().all(|e| !e.starts_with("DOWN:")));
        assert!(engine.last_error().unwrap_or_default().contains("K9"));
        let corrected = MappingNodeConfig {
            macro_script: "delay 10".to_string(),
            ..broken
        };
        engine.on_trigger_touch(&corrected, ACTION_DOWN);
        assert!(engine.last_error().is_none());
        engine.on_trigger_touch(&corrected, ACTION_UP);

        // loop -1 immediate cancel + releaseOps after UP cleanup
        inj.clear();
        let imm = MappingNodeConfig {
            id: "imm".to_string(),
            mode: ActionMode::MultiTouchMacro,
            macro_script: "loop -1\nclick 120 120\ndelay 5000\nendloop\nrelease\nclick 880 880"
                .to_string(),
            ..Default::default()
        };
        engine.on_trigger_touch(&imm, ACTION_DOWN);
        assert!(wait_until(1000, || inj.snapshot().iter().any(|e| e.contains(":120:120"))));
        let t0 = Instant::now();
        engine.on_trigger_touch(&imm, ACTION_UP);
        assert!(wait_until(1500, || inj.snapshot().iter().any(|e| e.contains(":880:880"))));
        assert!(t0.elapsed() < Duration::from_millis(1200));

        // Stray UP and ACTION_CANCEL skip releaseOps
        inj.clear();
        let rel = MappingNodeConfig {
            id: "rel".to_string(),
            mode: ActionMode::MultiTouchMacro,
            macro_script: "click 100 100\ndelay 150\nrelease\nclick 900 900".to_string(),
            ..Default::default()
        };
        engine.on_trigger_touch(&rel, ACTION_UP);
        thread::sleep(Duration::from_millis(40));
        assert!(inj.snapshot().iter().all(|e| !e.contains(":900:900")));
        engine.on_trigger_touch(&rel, ACTION_DOWN);
        assert!(wait_until(1000, || inj.snapshot().iter().any(|e| e.contains(":100:100"))));
        engine.on_trigger_touch(&rel, ACTION_CANCEL);
        thread::sleep(Duration::from_millis(60));
        assert!(inj.snapshot().iter().all(|e| !e.contains(":900:900")));

        // Scaling check
        engine.update_bounds(DisplayBounds {
            screen_w: 1200,
            screen_h: 540,
            rotation: 1,
            profile_w: 2400,
            profile_h: 1080,
        });
        let (sx, sy) = engine.clamp_px(1200.0, 540.0);
        assert!((sx - 600.0).abs() < 0.1);
        assert!((sy - 270.0).abs() < 0.1);
        assert_eq!(engine.clamp_px(f32::NAN, f32::INFINITY), (0.0, 0.0));

        engine.destroy();
        engine.destroy(); // idempotent
    }

    #[test]
    fn frees_slots_when_injector_panics_on_up_and_ready_reader_handles_eof() {
        let flaky = Arc::new(RecordingInjector {
            max_slots: 2,
            events: Mutex::new(Vec::new()),
            panic_on_up: true,
        });
        let bounds = Arc::new(Mutex::new(DisplayBounds::default()));
        let engine = TouchEngine::new(flaky.clone(), bounds);
        let multi = MappingNodeConfig {
            id: "mf".to_string(),
            mode: ActionMode::MultiTouchMacro,
            macro_script: "multiclick 100 100 200 200".to_string(),
            ..Default::default()
        };
        for i in 1..=3 {
            engine.on_trigger_touch(&multi, ACTION_DOWN);
            assert!(wait_until(1500, || {
                flaky.snapshot().iter().filter(|e| *e == "SIM_UP:2").count() >= i
            }));
            assert!(wait_until(500, || engine.active_slot_count() == 0));
        }
        engine.destroy();

        // READY line parsing via Read
        let ready = read_ready_line_with_timeout(
            std::io::Cursor::new(b"booting...\nREADY 10799 23999\n".to_vec()),
            || true,
            500,
            || {},
        );
        assert_eq!(ready.as_deref(), Some("READY 10799 23999"));
        let eof = read_ready_line_with_timeout(std::io::Cursor::new(Vec::<u8>::new()), || true, 500, || {});
        assert_eq!(eof, None);
    }
}
