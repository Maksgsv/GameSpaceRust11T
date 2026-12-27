# Port rules

Behavior the port must keep exactly, learned from corrections. Every agent prompt rust-anything writes includes these rules. Edit them by hand, or add one with `rust-anything rules --add`.

- Keep UTF-16 code unit semantics (String.length, take, substring) when porting Kotlin string checks unless the original explicitly computes UTF-8 bytes.
- Match JVM Float (f32) arithmetic and widening to f64, and match Math.round / Float.roundToInt tie-breaking (halves toward +infinity) rather than Rust f32::round.
- Match Locale.ROOT ASCII case-folding and Java regex \\s/\\w ASCII classes instead of Rust Unicode defaults where the original uses Locale.ROOT or Java Pattern.
- Return deterministic sorted output wherever original Kotlin uses HashSet/HashMap before output.
