pub const DEFAULT_GYRO_WINDOW_NS: i64 = 500_000_000;

#[derive(Debug, Clone)]
pub struct GyroRateEstimator {
    safe_window_ns: i64,
    window_start_ns: i64,
    sample_count: i64,
}

impl Default for GyroRateEstimator {
    fn default() -> Self {
        Self::new(DEFAULT_GYRO_WINDOW_NS)
    }
}

impl GyroRateEstimator {
    pub fn new(window_ns: i64) -> Self {
        Self {
            safe_window_ns: window_ns.max(1),
            window_start_ns: 0,
            sample_count: 0,
        }
    }

    pub fn reset(&mut self) {
        self.window_start_ns = 0;
        self.sample_count = 0;
    }

    pub fn on_sample(&mut self, timestamp_ns: i64) -> Option<i32> {
        if timestamp_ns <= 0 {
            return None;
        }
        if self.window_start_ns == 0 || timestamp_ns < self.window_start_ns {
            self.window_start_ns = timestamp_ns;
            self.sample_count = 0;
            return None;
        }
        self.sample_count = self.sample_count.saturating_add(1);
        let elapsed_ns = timestamp_ns - self.window_start_ns;
        if elapsed_ns >= self.safe_window_ns {
            let hz = ((self.sample_count as i128 * 1_000_000_000i128) / elapsed_ns as i128)
                .clamp(0, i32::MAX as i128) as i32;
            self.window_start_ns = timestamp_ns;
            self.sample_count = 0;
            Some(hz)
        } else {
            None
        }
    }
}

#[derive(Debug, Clone, Default, PartialEq, Eq)]
pub struct GyroLockRequests {
    pub manual_lock_requested: bool,
    pub game_session_lock_requested: bool,
    pub screen_paused: bool,
}

impl GyroLockRequests {
    pub fn should_be_active(&self) -> bool {
        self.manual_lock_requested || self.game_session_lock_requested
    }

    pub fn set_manual<F>(&mut self, enabled: bool, sync_active: F) -> bool
    where
        F: FnOnce() -> bool,
    {
        self.manual_lock_requested = enabled;
        if enabled && self.screen_paused {
            return false;
        }
        let active = sync_active();
        if enabled && !active {
            self.manual_lock_requested = false;
        }
        active
    }

    pub fn start_game_session<F>(&mut self, sync_active: F) -> bool
    where
        F: FnOnce() -> bool,
    {
        self.game_session_lock_requested = true;
        if self.screen_paused {
            return false;
        }
        let active = sync_active();
        if !active {
            self.game_session_lock_requested = false;
        }
        active
    }

    pub fn set_game_session<F>(&mut self, enabled: bool, sync_active: F) -> bool
    where
        F: FnOnce() -> bool,
    {
        self.game_session_lock_requested = enabled;
        if !enabled {
            self.manual_lock_requested = false;
        }
        if enabled && self.screen_paused {
            return false;
        }
        let active = sync_active();
        if enabled && !active {
            self.game_session_lock_requested = false;
        }
        active
    }

    pub fn stop_game_session<F>(&mut self, unregister_if_idle: F)
    where
        F: FnOnce(),
    {
        self.game_session_lock_requested = false;
        if !self.should_be_active() {
            unregister_if_idle();
        }
    }

    pub fn set_screen_interactive<FSync, FUnreg>(
        &mut self,
        interactive: bool,
        sync_active: FSync,
        unregister: FUnreg,
    ) where
        FSync: FnOnce() -> bool,
        FUnreg: FnOnce(),
    {
        if !interactive {
            self.screen_paused = true;
            unregister();
        } else {
            self.screen_paused = false;
            if self.should_be_active() {
                let active = sync_active();
                if !active {
                    self.manual_lock_requested = false;
                    self.game_session_lock_requested = false;
                }
            }
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn computes_400hz_across_half_second_window() {
        let mut est = GyroRateEstimator::new(500_000_000);
        let start = 1_000_000_000i64;
        assert_eq!(est.on_sample(start), None);
        for i in 1..200 {
            assert_eq!(est.on_sample(start + i * 2_500_000), None);
        }
        assert_eq!(est.on_sample(start + 200 * 2_500_000), Some(400));
    }

    #[test]
    fn resets_cleanly_on_non_monotonic_timestamp() {
        let mut est = GyroRateEstimator::new(500_000_000);
        assert_eq!(est.on_sample(5_000_000_000), None);
        assert_eq!(est.on_sample(5_100_000_000), None);
        assert_eq!(est.on_sample(2_000_000_000), None);
        let mut emitted = Vec::new();
        for i in 1..=100 {
            if let Some(hz) = est.on_sample(2_000_000_000 + i * 5_000_000) {
                emitted.push(hz);
            }
        }
        assert_eq!(emitted, vec![200]);
    }

    #[test]
    fn ignores_non_positive_timestamps_and_clamps_window() {
        let mut est = GyroRateEstimator::new(500_000_000);
        assert_eq!(est.on_sample(0), None);
        assert_eq!(est.on_sample(-100), None);
        assert_eq!(est.on_sample(1_000_000_000), None);
        assert_eq!(est.on_sample(1_500_000_000), Some(2));

        est.reset();
        assert_eq!(est.on_sample(3_000_000_000), None);
        assert_eq!(est.on_sample(3_500_000_000), Some(2));

        let mut zero_win = GyroRateEstimator::new(0);
        assert_eq!(zero_win.on_sample(1_000_000_000), None);
        assert_eq!(zero_win.on_sample(1_010_000_000), Some(100));
    }

    #[test]
    fn lock_requests_rollback_manual_preservation_and_screen_pause() {
        let mut req = GyroLockRequests::default();
        assert!(!req.set_manual(true, || false));
        assert!(!req.manual_lock_requested);
        assert!(!req.start_game_session(|| false));
        assert!(!req.game_session_lock_requested);
        assert!(!req.set_game_session(true, || false));
        assert!(!req.game_session_lock_requested);

        assert!(req.start_game_session(|| true));
        assert!(req.set_manual(true, || true));
        let mut unregistered = false;
        req.stop_game_session(|| unregistered = true);
        assert!(!unregistered);
        assert!(req.should_be_active());
        assert!(req.manual_lock_requested);

        req.set_manual(false, || {
            unregistered = true;
            false
        });
        assert!(unregistered);
        assert!(!req.should_be_active());

        // set_game_session(false) clears manual too
        assert!(req.start_game_session(|| true));
        assert!(req.set_manual(true, || true));
        let mut sync_calls = 0;
        req.set_game_session(false, || {
            sync_calls += 1;
            false
        });
        assert_eq!(sync_calls, 1);
        assert!(!req.manual_lock_requested);
        assert!(!req.game_session_lock_requested);

        // Screen off pauses & resumes; failed resume rolls back both
        assert!(req.start_game_session(|| true));
        let mut paused_unreg = false;
        req.set_screen_interactive(false, || true, || paused_unreg = true);
        assert!(paused_unreg);
        assert!(req.screen_paused);
        assert!(req.game_session_lock_requested);

        let mut registered_while_paused = false;
        assert!(!req.set_manual(true, || {
            registered_while_paused = true;
            true
        }));
        assert!(!registered_while_paused);
        assert!(req.manual_lock_requested);

        let mut resumed = false;
        req.set_screen_interactive(
            true,
            || {
                resumed = true;
                true
            },
            || {},
        );
        assert!(resumed);
        assert!(!req.screen_paused);
        assert!(req.should_be_active());

        req.set_screen_interactive(false, || true, || {});
        req.set_screen_interactive(true, || false, || {});
        assert!(!req.manual_lock_requested);
        assert!(!req.game_session_lock_requested);
    }
}
