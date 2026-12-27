use std::process::Command;

#[test]
fn test_cli_proc_check_binary_contract() {
    let bin = env!("CARGO_BIN_EXE_gamespace_cli");
    for args in [
        &["proc-check"][..],
        &["proc-check", "com.agate.nonexistent.game.pkg", "  "][..],
    ] {
        let out = Command::new(bin).args(args).output().unwrap();
        assert!(
            out.status.success(),
            "gamespace_cli {:?} failed: status={:?}, stderr={}",
            args,
            out.status,
            String::from_utf8_lossy(&out.stderr)
        );
        let stdout = String::from_utf8(out.stdout).unwrap();
        assert_eq!(
            stdout.lines().count(),
            1,
            "expected single-line JSON for {:?}, got {:?}",
            args,
            stdout
        );
        let json: serde_json::Value = serde_json::from_str(stdout.trim()).unwrap();
        assert_eq!(json["alive"], serde_json::json!([]));
        assert!(json["foreground"].is_null());
    }
}
