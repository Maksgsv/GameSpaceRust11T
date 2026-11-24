use gamespace_agate::guard::WatchdogDaemon;

fn main() {
    let mut daemon = WatchdogDaemon::new();
    daemon.run_loop();
}
