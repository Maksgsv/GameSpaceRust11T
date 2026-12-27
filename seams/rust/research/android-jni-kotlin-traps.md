# Kotlin/JVM -> Rust Semantic Traps & Android JNI Build Risks (`Rework_Game_Space_Lite`)

Research reference for the `rust-anything` whole-app port in `PureRustGameSpace` (`aarch64-linux-android` API 29+ & Windows host JDK 17 + `kotlinc`). Every claim is grounded in primary vendor/stdlib documentation and `rust-anything`'s Java/Kotlin bridge specifications.

---

## 1. `rust-anything` Java/Kotlin JNI Wire Contract

`rust-anything` bridges Kotlin through the typed binary Java JNI wire targeting top-level `<File>Kt` functions and `@JvmStatic` members ([`kotlin.md`](file:///C:/Users/Administrator/.gemini/config/skills/rust-anything/languages/kotlin.md#L3-L11), [`java.md`](file:///C:/Users/Administrator/.gemini/config/skills/rust-anything/languages/java.md#L3-L10)).

| Kotlin / JVM Construct | Wire / Port Representation | Porting Rule |
| :--- | :--- | :--- |
| `Byte`, `Short`, `Int`, `Long` | `i64` | Cast to declared width (`i32`, etc.) and use `wrapping_*` where JVM overflow can occur ([`kotlin.md`](file:///C:/Users/Administrator/.gemini/config/skills/rust-anything/languages/kotlin.md#L17-L19)). |
| `Float`, `Double` | `f64` | Narrow `Float` params with `as f32`, compute in `f32`, widen `as f64` at return ([`kotlin.md`](file:///C:/Users/Administrator/.gemini/config/skills/rust-anything/languages/kotlin.md#L19)). |
| `T?` / `List<Int?>` | `Option<T>` / `Vec<Option<i64>>` | Non-null Java `String` receiving `null` throws `NullPointerException` in wrapper before Rust runs ([`kotlin.md`](file:///C:/Users/Administrator/.gemini/config/skills/rust-anything/languages/kotlin.md#L16), [`java.md`](file:///C:/Users/Administrator/.gemini/config/skills/rust-anything/languages/java.md#L29-L30)). |
| `UInt`, `ULong`, `Char`, `Any`, `Set`, `Pair`, lambdas, `Sequence`, `ByteArray`/`ShortArray`/`FloatArray` | Not wire-supported | Keep in Kotlin or cross a `@JvmStatic` seam via primitives, `List`, or JSON ([`kotlin.md`](file:///C:/Users/Administrator/.gemini/config/skills/rust-anything/languages/kotlin.md#L19-L21)). |
| Exceptions (`require`, `check`, `!!`, checked `Throwable`) | `Err("ClassName: message")` or `Err("ClassName")` | Match exact class + message; Rust panics map to an unmatchable `RuntimeException`. On Android (no `sun.reflect.ReflectionFactory`), only `(String)` / `(String, Throwable)` constructors are used ([`kotlin.md`](file:///C:/Users/Administrator/.gemini/config/skills/rust-anything/languages/kotlin.md#L12-L15), [`java.md`](file:///C:/Users/Administrator/.gemini/config/skills/rust-anything/languages/java.md#L16-L28)). |
| Held-out `gate` cases | Skipped for Java/Kotlin | `cases.jsonl` is the sole proof; feed every trap below via `record --inputs` ([`java.md`](file:///C:/Users/Administrator/.gemini/config/skills/rust-anything/languages/java.md#L70-L71)). |

---

## 2. UTF-16 Code Units vs UTF-8 Bytes (`string-offsets`)

### Spec Facts
- **UTF-16 indexing**: `java.lang.String` stores 16-bit UTF-16 `char` code units; `length()`, `substring(begin, end)`, `indexOf`/`lastIndexOf`, and Kotlin `CharSequence.take(n)` count/index UTF-16 code units, **not** UTF-8 bytes (`str::len()`) and **not** Unicode scalar values (`str::chars().count()`) ([Java 17 `String`](https://docs.oracle.com/en/java/javase/17/docs/api/java.base/java/lang/String.html), [Kotlin `take`](https://kotlinlang.org/api/core/kotlin-stdlib/kotlin.text/take.html), [`java.md`](file:///C:/Users/Administrator/.gemini/config/skills/rust-anything/languages/java.md#L36-L37)).
- **Surrogate pairs**: Supplementary code points (`> U+FFFF`, e.g., `"😀"` `U+1F600`) occupy **2** UTF-16 code units (`\uD83D\uDE00`), **1** Rust `char`, **4** standard UTF-8 bytes, and **6** bytes in JNI Modified UTF-8 (`GetStringUTFChars` encodes each surrogate separately as 3 bytes; `U+0000` is `0xC0 0x80`) ([Java 17 JNI Spec §3: Modified UTF-8](https://docs.oracle.com/en/java/javase/17/docs/specs/jni/types.html)).
- **Lone surrogates**: `substring`/`take` can bisect a surrogate pair (e.g., `"a😀".take(2)` yields `"a\uD83D"`). `String.getBytes(StandardCharsets.UTF_8)` silently replaces malformed/lone surrogates with `U+FFFD` (3 UTF-8 bytes `EF BF BD`) rather than throwing ([Java 17 `String`](https://docs.oracle.com/en/java/javase/17/docs/api/java.base/java/lang/String.html)). The `rust-anything` wrapper converts lone surrogates to `U+FFFD` on ingress ([`java.md`](file:///C:/Users/Administrator/.gemini/config/skills/rust-anything/languages/java.md#L37)); Rust `String` cannot hold unpaired surrogates at all.

### Codebase Sites & Porting Rules
1. **`MacroScriptParser.exceedsUtf8ByteLimit(text, maxBytes)`** ([`MacroScriptParser.kt`](file:///C:/Users/Administrator/Documents/Rework_Game_Space_Lite/app/src/main/java/com/agate/gamebooster/mapping/MacroScriptParser.kt#L71-L91)):
   - Manually walks UTF-16 code units, adding `1` (`<0x80`), `2` (`<0x800`), `4` (valid high+low surrogate pair `0xD800..0xDBFF` + `0xDC00..0xDFFF`), and `3` (`else`, covering BMP `>=0x800` **and lone surrogates**, matching `U+FFFD`'s 3-byte UTF-8 size).
   - Because `utf8_bytes >= utf16_units` always holds and the JNI wire replaces lone surrogates with 3-byte `U+FFFD`, `(text.len() as i64) > max_bytes` matches `exceedsUtf8ByteLimit` **including negative `maxBytes`** (do **not** cast `max_bytes as usize`, which wraps negatives to huge positives and fails `exceedsUtf8ByteLimit("", -1) == true`).
2. **UTF-16 length & slicing sites** — [`MacroScriptParser.kt:160`](file:///C:/Users/Administrator/Documents/Rework_Game_Space_Lite/app/src/main/java/com/agate/gamebooster/mapping/MacroScriptParser.kt#L160) (`rawLine.length > 512`), [`JsonProfileManager.kt:68,73`](file:///C:/Users/Administrator/Documents/Rework_Game_Space_Lite/app/src/main/java/com/agate/gamebooster/mapping/JsonProfileManager.kt#L68-L73) (`uniqueId` `.take(MAX_ID_LENGTH)`), [`TelemetryCollector.kt:88`](file:///C:/Users/Administrator/Documents/Rework_Game_Space_Lite/app/src/main/java/com/agate/gamebooster/service/TelemetryCollector.kt#L88) (`body.substring(0, metaIdx)`), [`UinputTouchInjector.kt:527`](file:///C:/Users/Administrator/Documents/Rework_Game_Space_Lite/app/src/main/java/com/agate/gamebooster/mapping/UinputTouchInjector.kt#L527) (`.take(remaining)`):
   - Length check: `s.encode_utf16().count() > limit`.
   - Prefix/slice: collect `let u16s: Vec<u16> = s.encode_utf16().collect();` and decode with `String::from_utf16_lossy(&u16s[start..end])`. Note: if Kotlin splits a surrogate pair and returns a lone surrogate, `from_utf16_lossy` produces `U+FFFD` (unrepresentable in Rust `String`; requires explicit user-approved `known-diffs.jsonl` only if recorded).
   - `JsonProfileManager.sanitizePackageFilename` ([`JsonProfileManager.kt:98-112`](file:///C:/Users/Administrator/Documents/Rework_Game_Space_Lite/app/src/main/java/com/agate/gamebooster/mapping/JsonProfileManager.kt#L98-L112)) strips non-`[A-Za-z0-9._-]` before `.length`/`.take()`, so `safePkg` is pure ASCII, though the SHA-256 digest hashes `packageName.toByteArray(Charsets.UTF_8)` (standard UTF-8, matching `package_name.as_bytes()`).

---

## 3. Collection Iteration Order (`unordered-iteration`)

### Spec Facts
- **JVM unordered collections**: `java.util.HashMap` and `java.util.HashSet` make *"no guarantees as to the order... in particular, it does not guarantee that the order will remain constant over time"* ([Java 17 `HashMap`](https://docs.oracle.com/en/java/javase/17/docs/api/java.base/java/util/HashMap.html)).
- **JVM insertion-ordered collections**: `java.util.LinkedHashSet` / `LinkedHashMap` maintain a doubly-linked list in insertion order ([Java 17 `LinkedHashSet`](https://docs.oracle.com/en/java/javase/17/docs/api/java.base/java/util/LinkedHashSet.html)). Crucially, Kotlin's `mutableSetOf()` and `mutableMapOf()` instantiate `LinkedHashSet` and `LinkedHashMap` on JVM ([Kotlin `mutableSetOf`](https://kotlinlang.org/api/core/kotlin-stdlib/kotlin.collections/mutable-set-of.html)).
- **Rust collections**:
  - `std::collections::HashMap` / `HashSet` default to per-process randomized `RandomState` (HashDoS protection); iteration order changes on every run and never matches JVM bucket order ([Rust `HashMap`](https://doc.rust-lang.org/std/collections/struct.HashMap.html)).
  - `std::collections::BTreeMap` / `BTreeSet` iterate in sorted `Ord` order ([Rust `BTreeMap`](https://doc.rust-lang.org/std/collections/struct.BTreeMap.html)); `serde_json::Map` uses `BTreeMap` by default (lexicographically sorted JSON keys) ([`serde_json::Map`](https://docs.rs/serde_json/latest/serde_json/struct.Map.html)).
  - `indexmap::IndexMap` / `IndexSet` preserve insertion order with `hashbrown` lookup speed, and `serde_json`'s `preserve_order` feature switches `serde_json::Map` to `IndexMap` ([`indexmap`](https://docs.rs/indexmap/latest/indexmap/), [`serde_json::Map`](https://docs.rs/serde_json/latest/serde_json/struct.Map.html)).

### Codebase Sites & Porting Rules
- **Insertion-ordered sites** — `GameConfigManager.kt:471,505` (`LinkedHashSet`, `mutableSetOf`), `TelemetryAndBackgroundController.kt:17,77,104` (`LinkedHashMap`): port to `indexmap::IndexSet` / `IndexMap` (or preserve insertion `Vec` + dedup set). On `rust-anything`'s wire, `LinkedHashSet`/`TreeSet`/`SortedSet` cross as `Vec` in set order ([`java.md`](file:///C:/Users/Administrator/.gemini/config/skills/rust-anything/languages/java.md#L38-L39)).
- **Membership-only `HashSet` sites** — `JsonProfileManager.kt:419,471,494,497,542,568` (`seenProfileIds`, `seenNodeIds`, `seenTargetIds`): safe to back with `HashSet` or `BTreeSet` because they are never iterated into output.
- **Any iterated `HashMap`/`HashSet`** (`TouchOverlayManager`, `FloatingOverlayService`, `AppIconView`): sort deterministically (or use `BTreeMap`/`BTreeSet`) before emitting output across the bridge ([`kotlin.md`](file:///C:/Users/Administrator/.gemini/config/skills/rust-anything/languages/kotlin.md#L22)).

---

## 4. Numeric, Rounding, Division, and `NaN`/`Infinity` Traps (`integer-semantics`, `division-semantics`)

### 4.1 `Float` (`f32`) vs `Double` (`f64`) Widening
- `rust-anything` widens Kotlin `Float` to `f64` on the wire ([`kotlin.md`](file:///C:/Users/Administrator/.gemini/config/skills/rust-anything/languages/kotlin.md#L19), [`java.md`](file:///C:/Users/Administrator/.gemini/config/skills/rust-anything/languages/java.md#L33-L34)). Computing in `f64` alters rounding (e.g., `1.0f / 3` is `0.33333334` in `f32`, not `0.3333333333333333`) and breaks overflow-to-infinity checks like [`TelemetryCollector.kt:100-103`](file:///C:/Users/Administrator/Documents/Rework_Game_Space_Lite/app/src/main/java/com/agate/gamebooster/service/TelemetryCollector.kt#L100-L103):
  ```kotlin
  internal fun sanitizeFiniteFloat(value: Double, fallback: Float = 0f): Float {
      val f = value.toFloat() // 1e40 -> Float.POSITIVE_INFINITY!
      return if (f.isFinite()) f else fallback
  }
  ```
  Checking `value.is_finite()` on `f64` before casting `as f32` wrongly keeps `1e40` instead of returning `fallback`. Always narrow `as f32` at the exact point Kotlin operates in `Float`, then widen `as f64` at the return boundary.

### 4.2 Rounding Tie-Breaking & Special Cases (`Math.round` / `Float.roundToInt` vs `f32::round`)
| Input | Java `Math.round(float)` | Kotlin `Float.roundToInt()` | Rust `f32::round() as i32` |
| :--- | :--- | :--- | :--- |
| `-2.5f` | **`-2`** (ties toward `+∞`) | **`-2`** (ties toward `+∞`) | **`-3`** (ties away from `0.0`) |
| `0x1.fffffep-2f` (`0.49999997f`) | **`0`** (OpenJDK edge-case guard) | **`0`** | `0` (but naive `(x + 0.5_f32).floor()` gives **`1`**!) |
| `Float.NaN` | **`0`** | **Throws `IllegalArgumentException`** (`Cannot round NaN value.`) | `0` (saturating `as i32`) |
| `±Infinity` / out-of-range | `Int.MAX_VALUE` / `Int.MIN_VALUE` | `Int.MAX_VALUE` / `Int.MIN_VALUE` | `i32::MAX` / `i32::MIN` |

Primary sources: [Java 17 `Math`](https://docs.oracle.com/en/java/javase/17/docs/api/java.base/java/lang/Math.html), [Kotlin `roundToInt`](https://kotlinlang.org/api/core/kotlin-stdlib/kotlin.math/round-to-int.html), [Rust `f32::round`](https://doc.rust-lang.org/std/primitive.f32.html#method.round), [`java.md`](file:///C:/Users/Administrator/.gemini/config/skills/rust-anything/languages/java.md#L44).

- **Exact Rust helper for Kotlin `Float.roundToInt()`**:
  ```rust
  fn jvm_float_round_to_int(x: f32) -> Result<i32, String> {
      if x.is_nan() {
          return Err("IllegalArgumentException: Cannot round NaN value.".into());
      }
      // Widening f32 -> f64 has 53 significand bits vs 24, so (x as f64 + 0.5).floor()
      // avoids the 0x1.fffffep-2f and odd-integer > 2^23 f32 addition rounding bugs,
      // and Rust's `as i32` saturates ±inf/overflow to i32::MAX / i32::MIN.
      Ok(((x as f64) + 0.5_f64).floor() as i32)
  }
  ```
  *(For `Double.roundToInt()` / `Math.round(double)`, guard `x.abs() >= 4_503_599_627_370_496.0` (`2^52`) -> `x as i32`/`i64` and `x == f64::from_bits(0x3fdfffffffffffff)` -> `0` before `(x + 0.5).floor()`.)*
- Sites in `Rework_Game_Space_Lite`: [`TouchOverlayManager.kt:46-57`](file:///C:/Users/Administrator/Documents/Rework_Game_Space_Lite/app/src/main/java/com/agate/gamebooster/mapping/TouchOverlayManager.kt#L46-L57) (`safeNormToPx`, `safeNormToCoordPx`), `SidebarToolsController.kt`, `MappingInspectorView.kt`.

### 4.3 `NaN` / `Infinity` Handling (`isFinite()`, `org.json` vs `serde_json`)
- Java `Float.isFinite` / `Double.isFinite` match Rust `f32::is_finite` / `f64::is_finite` (returning `false` for `NaN` and `±Infinity`) ([Java 17 `Float`](https://docs.oracle.com/en/java/javase/17/docs/api/java.base/java/lang/Float.html)).
- **Critical JSON divergence**: Android `org.json.JSONObject.put(key, double)` throws **`JSONException`** on `NaN`/`Infinity` ([Android `JSONObject`](https://developer.android.com/reference/org/json/JSONObject)), whereas `serde_json` silently serializes non-finite floats as JSON **`null`** and `serde_json::Number::from_f64` returns `None` ([`serde_json::Number`](https://docs.rs/serde_json/latest/serde_json/struct.Number.html)). Whenever porting `org.json` serialization, preserve Kotlin's `isFinite()` guards (e.g., `JsonProfileManager.sanitizeFinite`, `PowerController`, `MacroScriptParser.parseFiniteFloat`) or explicitly return `Err("org.json.JSONException: Forbidden numeric value: ...")` on unguarded paths.

### 4.4 Integer Wrapping & Division Semantics
- **Silent two's-complement wrapping**: JVM `Int`/`Long` wrap silently on overflow (`Int.MAX_VALUE + 1 == Int.MIN_VALUE`, `Math.abs(Int.MIN_VALUE) == Int.MIN_VALUE`), and shift counts are masked (`rhs & 0x1F` for `Int`, `rhs & 0x3F` for `Long`) ([JLS 17 §15](https://docs.oracle.com/javase/specs/jls/se17/html/jls-15.html), [`java.md`](file:///C:/Users/Administrator/.gemini/config/skills/rust-anything/languages/java.md#L31-L35), [`java.md`](file:///C:/Users/Administrator/.gemini/config/skills/rust-anything/languages/java.md#L61-L62)). Because `Int` crosses as `i64`, compute in `i32` with `wrapping_add`, `wrapping_sub`, `wrapping_mul`, `wrapping_abs`, `wrapping_shl`, `wrapping_shr` ([Rust `i32`](https://doc.rust-lang.org/std/primitive.i32.html)) — e.g., `MacroScriptParser.saturatingAdd` ([`MacroScriptParser.kt:93-96`](file:///C:/Users/Administrator/Documents/Rework_Game_Space_Lite/app/src/main/java/com/agate/gamebooster/mapping/MacroScriptParser.kt#L93-L96)) relies on signed overflow detection `(a + b)` wrapping before XOR bit-checks (in Rust, use `a.saturating_add(b)` or `wrapping_add` explicitly).
- **Division & remainder (`division-semantics`)**:
  - Both JVM (JLS 17 §15.17.2) and Rust truncate signed integer division toward zero (`-5 / 2 == -2`, `-5 % 2 == -1`) ([JLS 17 §15.17.2](https://docs.oracle.com/javase/specs/jls/se17/html/jls-15.html#jls-15.17.2)).
  - **Divisor `0`**: JVM throws `ArithmeticException: / by zero`; Rust **panics**. Guard `if b == 0 { return Err("ArithmeticException: / by zero".into()); }` ([`java.md`](file:///C:/Users/Administrator/.gemini/config/skills/rust-anything/languages/java.md#L35)).
  - **`MIN_VALUE / -1` and `MIN_VALUE % -1`**: Per JLS §15.17.2, JVM does **not** throw (`Int.MIN_VALUE / -1 == Int.MIN_VALUE`, `Int.MIN_VALUE % -1 == 0`). In Rust, `i32::MIN / -1` and `i32::MIN % -1` **always panic, even in release builds** ([Rust `i32::wrapping_div`](https://doc.rust-lang.org/std/primitive.i32.html#method.wrapping_div)). Always use `a.wrapping_div(b)` / `a.wrapping_rem(b)` after the `b == 0` check.

---

## 5. `Locale.ROOT` `lowercase()`, Whitespace `trim()`, and Regex `\s` / `\w` / `\d`

| Operation | Kotlin / JVM Behavior | Rust Default Behavior | Porting Fix |
| :--- | :--- | :--- | :--- |
| `s.lowercase(Locale.ROOT)` | **Locale-independent full Unicode** (`UnicodeData.txt` + `SpecialCasing.txt`: avoids Turkish `I -> ı`, still folds `É -> é`, Kelvin `K` `U+212A -> k`, final `Σ -> ς`) ([Java 17 `String`](https://docs.oracle.com/en/java/javase/17/docs/api/java.base/java/lang/String.html), [Kotlin `lowercase`](https://kotlinlang.org/api/core/kotlin-stdlib/kotlin.text/lowercase.html)). | `str::to_lowercase()` matches Unicode `UnicodeData.txt` + `SpecialCasing.txt` ([Rust `str::to_lowercase`](https://doc.rust-lang.org/std/primitive.str.html#method.to_lowercase)). **`to_ascii_lowercase()` does NOT** (leaves `K`, `É`, `İ` unchanged). | Use `s.to_lowercase()` (NOT `to_ascii_lowercase()`) wherever Kotlin calls `lowercase(Locale.ROOT)` (`MacroScriptParser.kt:168`, `GameConfigManager.kt:98-116`, `KernelTuner.kt:61`, `GameDetectorService.kt:68`). |
| `Regex("\\s+")`, `\\w`, `\\d` | Java `Pattern` defaults to **US-ASCII only**: `\s` = `[ \t\n\x0B\f\r]`, `\w` = `[a-zA-Z_0-9]`, `\d` = `[0-9]` unless `Pattern.UNICODE_CHARACTER_CLASS` / `(?U)` is set ([Java 17 `Pattern`](https://docs.oracle.com/en/java/javase/17/docs/api/java.base/java/util/regex/Pattern.html), [`java.md`](file:///C:/Users/Administrator/.gemini/config/skills/rust-anything/languages/java.md#L55-L57)). | Rust `regex` enables **Unicode mode by default**: `\s`, `\w`, `\d` match all Unicode whitespace (`U+00A0`), letters, and decimal digits (`١٢`, `１２`) ([`regex` crate docs](https://docs.rs/regex/latest/regex/#unicode)). | Disable Unicode on ASCII regexes via `(?-u)` / `RegexBuilder::unicode(false)` or explicit classes (`[ \t\n\x0B\f\r]+`, `[0-9]+`, `[A-Za-z0-9_]`) — required for `MacroScriptParser.kt:63`, `TelemetryCollector.kt:53-54`, `TouchOverlayManager.kt:42`. |
| `s.trim()` | **Kotlin** `String.trim()` uses `Char.isWhitespace()` = `Character.isWhitespace(c) \|\| Character.isSpaceChar(c)` on JVM: strips Unicode `Zs`/`Zl`/`Zp` (**including** `U+00A0`, `U+2007`, `U+202F`) **and** ASCII controls `\u001C`–`\u001F`, **excluding** `U+0085` (NEL). *(Differs from Java `String.trim()` which strips `<= '\u0020'` only!)* ([Java 17 `Character`](https://docs.oracle.com/en/java/javase/17/docs/api/java.base/java/lang/Character.html), [Kotlin `trim`](https://kotlinlang.org/api/core/kotlin-stdlib/kotlin.text/trim.html)). | Rust `str::trim()` strips Unicode `White_Space` (includes `U+00A0` & `U+0085`, **excludes** `\u001C`–`\u001F`) ([Rust `str::trim`](https://doc.rust-lang.org/std/primitive.str.html#method.trim)). | For strict parity on control/NEL edge cases, trim with a predicate matching Kotlin's `is_kotlin_whitespace(c)` (`matches!(c, '\u{0009}'..='\u{000D}' \| '\u{001C}'..='\u{0020}') \|\| matches!(unicode_category, Zs\|Zl\|Zp)` excluding `U+0085`), or verify inputs with `record --inputs`. |
| `s.split(regex)` | Java `Pattern.split(s, 0)` drops trailing empty strings (`"12.".split("\\.")` -> `["12"]`, `"".split("\\.")` -> `[""]`), while `limit = -1` keeps them; Kotlin `String.split(Regex)` defaults to `limit = 0` (keeps trailing empty strings — **differs from Java `String.split`!**) ([`java.md`](file:///C:/Users/Administrator/.gemini/config/skills/rust-anything/languages/java.md#L58-L60)). | Rust `Regex::split` keeps all trailing empty strings. | Verify whether the seam calls Kotlin `CharSequence.split(Regex)` (keeps trailing empties) vs `java.lang.String.split` (drops trailing empties). |

---

## 6. Android NDK API 29+ `arm64-v8a` 16 KB Page Alignment & `rusty_alloc`

### 6.1 16 KB ELF Page Alignment (`aarch64-linux-android`)
- **Requirement**: Android 15+ supports 16 KB (`0x4000`) memory page sizes on `arm64-v8a`; Google Play requires 16 KB compatibility for apps targeting API 35+ (effective November 1, 2025). Native `.so` libraries linked with legacy 4 KB (`0x1000`) `LOAD` alignment fail to load or crash with `SIGSEGV` on 16 KB devices ([Android Developers: Support 16 KB page sizes](https://developer.android.com/guide/practices/page-sizes)).
- **NDK & Cargo linker flags**:
  - **NDK r28+**: builds 16 KB-aligned ELF segments by default and undefines `PAGE_SIZE` on 64-bit ABIs to expose hardcoded 4 KB assumptions ([Android 16 KB guide](https://developer.android.com/guide/practices/page-sizes)).
  - **NDK r27 and earlier** (and explicit defense-in-depth for Cargo `aarch64-linux-android` targeting API 29+): pass linker flags in `.cargo/config.toml` or `RUSTFLAGS`:
    ```toml
    [target.aarch64-linux-android]
    rustflags = [
        "-C", "link-arg=-Wl,-z,max-page-size=16384",
        "-C", "link-arg=-Wl,-z,common-page-size=16384",
    ]
    ```
  - **ELF verification**: run `llvm-readelf -Wl lib*.so | grep -E 'LOAD|RELRO|Type'` and confirm every `LOAD` segment reports `Align 0x4000` (`2**14`) and any `GNU_RELRO` sharing a writable `LOAD` segment ends on a `0x4000` boundary (`(VirtAddr + MemSiz) % 0x4000 == 0`) ([Android 16 KB guide](https://developer.android.com/guide/practices/page-sizes)).
  - **APK packaging note**: [`app/build.gradle.kts:123-125`](file:///c:/Users/Administrator/Documents/PureRustGameSpace/app/build.gradle.kts#L123-L125) currently sets `packaging { jniLibs { useLegacyPackaging = true } }` (compressed `.so` extraction at install time). With AGP 8.5.1+ and uncompressed `.so` (`useLegacyPackaging = false`), APK/AAB zip entries must also be 16 KB `zipalign`ed; in **both** modes, the `.so` ELF `LOAD` alignment itself must be `0x4000`.
  - **Runtime page size**: never hardcode `4096` for `mmap`/page alignment; query `libc::sysconf(libc::_SC_PAGESIZE)` at runtime.

### 6.2 `--allocator rusty_alloc` (Pure-Rust Allocator Without `cc`)
- **Why needed**: `rust-anything` defaults to `mimalloc` (compiled from C via `cc`) for JVM/Kotlin bridge crates ([`SKILL.md`](file:///C:/Users/Administrator/.gemini/config/skills/rust-anything/SKILL.md#L274-L275)). Because this Windows host has no `cc` on `PATH` ([`DECISIONS.md` ADR-004](file:///c:/Users/Administrator/Documents/PureRustGameSpace/rust/DECISIONS.md#L28-L36)), C `mimalloc` compilation fails during `bridge`/`build`.
- **What `rusty_alloc` provides**: Passing `--allocator rusty_alloc` to every `rust-anything bridge` call selects **`rusty_alloc`** — a pure-Rust, lock-free `GlobalAlloc` reimplementation of the `mimalloc` v2.4.5 architecture with zero C compiler or FFI build dependency, supporting `x86_64` Windows/Linux and `aarch64` targets ([`rusty_alloc` on docs.rs](https://docs.rs/rusty_alloc/latest/rusty_alloc/), [`Remade-With-Rust/rusty_alloc`](https://github.com/Remade-With-Rust/rusty_alloc)).
- **Android integration check**: `rusty_alloc` unblocks pure-Rust host JVM `record`/`diff`/`gate` builds; when linking the final `aarch64-linux-android` `cdylib` (`gamespace-jni`), prefer Android's system Bionic allocator (default when `#[global_allocator]` is not overridden in `gamespace-jni`) to minimize `.so` footprint and inherit Bionic's native 16 KB page support, or verify `rusty_alloc`'s runtime OS page-size detection on 16 KB devices if enabled in the APK `.so`.

---

## Primary Sources Index
- `rust-anything` guides: [`kotlin.md`](file:///C:/Users/Administrator/.gemini/config/skills/rust-anything/languages/kotlin.md), [`java.md`](file:///C:/Users/Administrator/.gemini/config/skills/rust-anything/languages/java.md), [`SKILL.md`](file:///C:/Users/Administrator/.gemini/config/skills/rust-anything/SKILL.md)
- Java SE 17 Javadoc & Specs: [`String`](https://docs.oracle.com/en/java/javase/17/docs/api/java.base/java/lang/String.html), [`Character`](https://docs.oracle.com/en/java/javase/17/docs/api/java.base/java/lang/Character.html), [`Math`](https://docs.oracle.com/en/java/javase/17/docs/api/java.base/java/lang/Math.html), [`Float`](https://docs.oracle.com/en/java/javase/17/docs/api/java.base/java/lang/Float.html), [`HashMap`](https://docs.oracle.com/en/java/javase/17/docs/api/java.base/java/util/HashMap.html), [`LinkedHashSet`](https://docs.oracle.com/en/java/javase/17/docs/api/java.base/java/util/LinkedHashSet.html), [`Pattern`](https://docs.oracle.com/en/java/javase/17/docs/api/java.base/java/util/regex/Pattern.html), [JLS 17 §15](https://docs.oracle.com/javase/specs/jls/se17/html/jls-15.html), [JNI 17 §3 Types](https://docs.oracle.com/en/java/javase/17/docs/specs/jni/types.html)
- Kotlin Stdlib Docs: [`roundToInt`](https://kotlinlang.org/api/core/kotlin-stdlib/kotlin.math/round-to-int.html), [`lowercase`](https://kotlinlang.org/api/core/kotlin-stdlib/kotlin.text/lowercase.html), [`take`](https://kotlinlang.org/api/core/kotlin-stdlib/kotlin.text/take.html), [`trim`](https://kotlinlang.org/api/core/kotlin-stdlib/kotlin.text/trim.html), [`mutableSetOf`](https://kotlinlang.org/api/core/kotlin-stdlib/kotlin.collections/mutable-set-of.html)
- Android Docs: [Support 16 KB page sizes](https://developer.android.com/guide/practices/page-sizes), [`org.json.JSONObject`](https://developer.android.com/reference/org/json/JSONObject)
- Rust Std & Crates Docs: [`f32::round`](https://doc.rust-lang.org/std/primitive.f32.html#method.round), [`i32`](https://doc.rust-lang.org/std/primitive.i32.html), [`str`](https://doc.rust-lang.org/std/primitive.str.html), [`HashMap`](https://doc.rust-lang.org/std/collections/struct.HashMap.html), [`BTreeMap`](https://doc.rust-lang.org/std/collections/struct.BTreeMap.html), [`regex`](https://docs.rs/regex/latest/regex/), [`serde_json`](https://docs.rs/serde_json/latest/serde_json/), [`indexmap`](https://docs.rs/indexmap/latest/indexmap/), [`rusty_alloc`](https://docs.rs/rusty_alloc/latest/rusty_alloc/)
