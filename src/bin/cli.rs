use gamespace_agate::kernel::thermal::ThermalController;
use gamespace_agate::kernel::KernelManager;
use std::env;

fn print_usage() {
    println!("GameSpace Agate (100% Rust Engine) CLI");
    println!("Usage:");
    println!("  gamespace_cli extreme          - Apply extreme performance profile");
    println!("  gamespace_cli balanced         - Apply balanced profile");
    println!("  gamespace_cli restore          - Restore all hardware to stock defaults");
    println!("  gamespace_cli status           - Inspect current battery and SoC temps");
    println!("  gamespace_cli charge-stop on   - Engage charge suspension");
    println!("  gamespace_cli charge-stop off  - Resume charging");
}

fn main() {
    let args: Vec<String> = env::args().collect();
    if args.len() < 2 {
        print_usage();
        return;
    }

    let mut kernel = KernelManager::new();

    match args[1].as_str() {
        "extreme" => {
            println!("Applying Extreme Performance Mode...");
            match kernel.apply_extreme_mode() {
                Ok(_) => println!("Extreme mode applied successfully!"),
                Err(e) => eprintln!("Error applying extreme mode: {}", e),
            }
        }
        "balanced" => {
            println!("Applying Balanced Mode...");
            match kernel.apply_balanced_mode() {
                Ok(_) => println!("Balanced mode applied successfully!"),
                Err(e) => eprintln!("Error applying balanced mode: {}", e),
            }
        }
        "restore" => {
            println!("Restoring stock defaults...");
            match kernel.restore_default_mode() {
                Ok(_) => println!("Stock defaults restored successfully!"),
                Err(e) => eprintln!("Error restoring defaults: {}", e),
            }
        }
        "status" => {
            let batt_temp = kernel
                .power
                .read_battery_temperature()
                .unwrap_or_else(|_| ThermalController::get_battery_temp_c());
            let batt_cap = kernel.power.read_battery_capacity().unwrap_or(0);
            let batt_status = kernel
                .power
                .read_battery_status()
                .unwrap_or_else(|_| "Unknown".into());
            let soc_temp = ThermalController::get_soc_temp_c();

            println!("--- Hardware Telemetry ---");
            println!("Battery Capacity: {}%", batt_cap);
            println!("Battery Status:   {}", batt_status);
            println!("Battery Temp:     {:.1} C", batt_temp);
            println!("SoC Temp:         {:.1} C", soc_temp);
            println!(
                "Charge-Stop:      {}",
                if kernel.power.is_suspended() {
                    "Active"
                } else {
                    "Inactive"
                }
            );
        }
        "charge-stop" => {
            if args.len() > 2 && args[2] == "on" {
                match kernel.power.enable_charge_stop() {
                    Ok(true) => println!("Charge-stop engaged successfully."),
                    Ok(false) => println!("Charge-stop blocked (battery <= floor)."),
                    Err(e) => eprintln!("Error engaging charge-stop: {}", e),
                }
            } else {
                match kernel.power.disable_charge_stop() {
                    Ok(_) => println!("Charge-stop disengaged."),
                    Err(e) => eprintln!("Error disengaging charge-stop: {}", e),
                }
            }
        }
        _ => print_usage(),
    }
}
