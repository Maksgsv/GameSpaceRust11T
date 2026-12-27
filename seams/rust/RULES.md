# Port rules

Behavior the port must keep exactly, learned from corrections. Every agent prompt rust-anything writes includes these rules. Edit them by hand, or add one with `rust-anything rules --add`.

- Keep UTF-16 code unit semantics (String.length, take, substring) when porting Kotlin string checks unless the original explicitly computes UTF-8 bytes.
- Match JVM Float (f32) arithmetic and widening to f64, and match Math.round / Float.roundToInt tie-breaking (halves toward +infinity) rather than Rust f32::round.
- Match Locale.ROOT ASCII case-folding and Java regex \\s/\\w ASCII classes instead of Rust Unicode defaults where the original uses Locale.ROOT or Java Pattern.
- Return deterministic sorted output wherever original Kotlin uses HashSet/HashMap before output.
- Kotlin `String.trim()` and `String.isBlank()` both use `Char.isWhitespace()` (`Character.isWhitespace || Character.isSpaceChar`, stripping `\u00A0` and `\u3000`, keeping `\u0000`, `\u0001`, and `\u0085`) — verified empirically on `kotlinc 2.5.0` / JDK 17.
- Kotlin String.toIntOrNull() / toLongOrNull() accept BMP Unicode decimal digits (Character.digit <= U+FFFF such as Arabic-Indic and Fullwidth), and toFloatOrNull() accepts Java hex floats (0x1.0p0).
- Java String.format(Locale.US, "%.4f", v) rounds ties HALF_UP (away from zero), whereas Rust format!("{:.4}") rounds HALF_EVEN; JVM startsWith(ignoreCase=true) also folds U+0130/U+0131 to i/I, U+212A to k/K, and U+017F to s/S.
