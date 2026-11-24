# Game Space Agate

Game Space Agate is a dedicated gaming performance optimizer designed specifically for the Xiaomi 11T. It helps the phone maintain consistent frame rates and responsive touch controls during gaming sessions while preventing excessive heat buildup.

## What the App Does

During prolonged gaming sessions, modern phones often throttle processor speeds to manage rising temperatures. This sudden drop in processor frequency results in frame drops and stuttering. Game Space Agate interacts directly with system-level governors to manage processor clocks, touch polling rates, and thermal thresholds in an organized manner, helping games run smoothly without sudden slowdowns.

## Features

### Gaming Performance Profiles
Adjusts processor clusters to sustained operating frequencies while a game is running. The active game receives dedicated CPU resources without interference from background tasks.

### Charge-Stop Thermal Protection
Temporarily suspends battery charging when the phone is connected to a power cable during gameplay. Incoming power runs the phone directly rather than charging the battery cell, which significantly reduces heat accumulation during long gaming sessions. If battery level drops to 20%, charging resumes automatically to prevent accidental shutdown.

### Enhanced Touch Responsiveness
Reduces touch input latency and increases screen sampling rates up to 480 Hz. This provides quicker finger tracking and more precise aiming in fast-paced games.

### Automated Temperature Safety Monitor
Monitors battery and processor temperatures continuously in the background. If temperatures reach established safety limits (48°C for the battery or 85°C for the processor), the system automatically steps down performance levels until temperatures cool down.

### Automatic Game Detection
Detects when a game is launched and applies optimal settings automatically. After you finish playing and exit the game, the app waits briefly before restoring all system settings to standard factory defaults, preserving battery life for daily use.

### In-Game Floating Overlay
Provides a pull-out side panel accessible directly within games. The panel displays current battery percentage, live temperatures, and allows you to adjust performance modes on the fly without closing your game.

## Requirements

This application is built specifically for Xiaomi 11T (codename `agate`) running Android with root access (via Magisk or KernelSU). Root permissions are required because the app directly communicates with system-level hardware controllers to manage power and processor states.
