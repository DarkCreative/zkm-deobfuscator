# zkm-deobfuscator

[![Release](https://img.shields.io/github/v/release/DarkCreative/zkm-deobfuscator)](https://github.com/DarkCreative/zkm-deobfuscator/releases/latest)
[![CI](https://github.com/DarkCreative/zkm-deobfuscator/actions/workflows/ci.yml/badge.svg)](https://github.com/DarkCreative/zkm-deobfuscator/actions/workflows/ci.yml)
[![Java](https://img.shields.io/badge/java-17%2B-ED8B00?logo=openjdk&logoColor=white)](https://adoptium.net/)
[![License](https://img.shields.io/badge/license-MIT-2ea44f.svg)](LICENSE)

Turns a jar protected with **Zelix KlassMaster** (ZKM) back into readable,
runnable bytecode. By default it only analyses the jar: none of its code is
loaded or executed.

Current version: **v1.0.5**

[Quick start](#quick-start) ·
[Options](#options) ·
[Static or `--dyn`](#static-or---dyn) ·
[Safety](#safety) ·
[Results](#results) ·
[Limitations](docs/LIMITATIONS.md) ·
[Changelog](CHANGELOG.md)

## What it recovers

| ZKM protection | What you get back |
| --- | --- |
| Encrypted strings and integers | The constants, inlined where they are used |
| Renamed classes, fields and methods | Original names with a ZKM changelog, readable generated names without one |
| Control-flow obfuscation | Fake exception handlers and opaque predicates removed |
| Reference and parameter obfuscation | Direct calls and restored signatures |

Every output jar is verified before it is written: each class is re-parsed, its
stack frames are recomputed and its in-jar references are resolved.

## Before and after

The bundled `demo1-zkm27` sample, deobfuscated with its ZKM changelog.

Obfuscated `main` in class `a.a.a` (`javap -c`): the string comes out of an
encrypted array through a decrypt call.

```text
getstatic     Field a:[Ljava/lang/String;
astore_2
aload_2
iconst_0
aaload
invokestatic  Method a/a/b.a:(Ljava/lang/String;)Ljava/lang/String;
```

After, in `com.demo.Main`: the constant and the real call are back.

```text
ldc           String ZKM-E2E
invokestatic  Method com/demo/Worker.run:(Ljava/lang/String;)Ljava/lang/String;
```

## Quick start

You need JDK 17 or newer. Download the `-all.jar` from the
[latest release](https://github.com/DarkCreative/zkm-deobfuscator/releases/latest);
it has no other dependencies.

```bash
java -jar zkm-deobfuscator-1.0.5-all.jar input.jar -o output.jar
```

If you have the changelog ZKM wrote when it obfuscated the jar, pass it to get
the exact original names back:

```bash
java -jar zkm-deobfuscator-1.0.5-all.jar input.jar -o output.jar --map changelog.txt
```

To try it on the bundled sample, from a clone of this repository:

```bash
java -jar zkm-deobfuscator-1.0.5-all.jar corpus/jars/demo1-zkm27/obf.jar \
    -o out.jar --map corpus/changelogs/demo1-zkm27.txt
java -cp out.jar com.demo.Main
```

```text
class: 2
  str_patched=21 int_patched=18 handlers_removed=8 flow_folded=30 dead_removed=38 ref_inlined=0 param_calls=0 param_callees=0 renamed=10
output: out.jar
verify: OK 2 classes parse+frames OK
classes: 2 read
```

## Options

```text
java -jar zkm-deobfuscator.jar <input.jar> [options]
```

| Option | Effect |
| --- | --- |
| `-o, --output <file>` | Write the deobfuscated jar. Without it the jar is only analysed |
| `--map <file>` | Restore original names from a ZKM changelog |
| `--rename` / `--no-rename` | Generate readable names (default: on). Names from `--map` apply either way |
| `--dyn` | Also execute the input jar's code to recover values (default: off) |
| `--no-dyn` | Keep static-only analysis (the default) |
| `--run <main>` | Run a class from the output jar afterwards; needs `--output` |
| `--run-timeout <s>` | Time limit for `--run` (default: 120) |
| `--json <file>` | Write a machine-readable report |
| `-h, --help` | Show help |
| `-V, --version` | Show the version |

## Static or `--dyn`

| | Static (default) | `--dyn` |
| --- | --- | --- |
| Runs code from the input jar | No | **Yes, without a sandbox** |
| How values are recovered | A restricted interpreter emulates the jar's initializers and decryptors | The JVM executes them, with the interpreter as fallback |
| Reflective reference calls | Often cannot be followed | Resolved in the bundled samples |

Start with static mode. Use `--dyn` only if values are left unrecovered **and**
you trust the jar.

## Reading the output

| Counter | Meaning |
| --- | --- |
| `str_patched`, `int_patched` | Constants restored |
| `str_guessed` | Part of `str_patched`: the decryptor seed was unknown and only one reading looked like text. Check these |
| `str_skipped`, `int_unresolved` | Sites left encrypted |
| `ref_unresolved` | Reference calls left in place. Renaming, signature restoration and member removal are then skipped so that the jar keeps working |
| `salted_groups` | Seeds recovered for salted string decryptors |
| `handlers_removed`, `flow_folded`, `dead_removed` | Control-flow cleanup |
| `ref_inlined`, `param_calls`, `param_callees` | Calls and signatures restored |
| `renamed` | Members renamed |

`verify: OK` means the output is a well-formed jar. It does **not** prove that
it behaves like the original, so compare behaviour before relying on it.

Exit codes: `0` verification passed (sites may still be skipped, so read the
counters), `1` processing, verification, write or `--run` failure, `2` bad
command line.

## Safety

- Static mode loads and executes nothing from the input jar.
- `--dyn` and `--run` execute jar code on your machine **without sandboxing**.
  Use them only on jars you wrote or fully trust.
- Output is written atomically and only after verification. A failed run leaves
  no partial jar, and the input file is never overwritten.
- Use this tool on your own software, or software you are authorized to
  analyse: recovering lost sources, or auditing your own protected builds. See
  [SECURITY.md](SECURITY.md).

## Results

Six bundled sample jars, built from the sources in `corpus/src/` and protected
with ZKM 13.0.0 and 27.0.0. The test suite deobfuscates each one with its
changelog, runs it and compares the program output with the original's.

| Sample | ZKM | Static: same output | Static: names restored | `--dyn`: same output and names |
| --- | --- | --- | --- | --- |
| `demo1-zkm13` | 13.0.0 | yes | yes | yes |
| `demo1-zkm27` | 27.0.0 | yes | yes | yes |
| `demo2-zkm13` | 13.0.0 | yes | yes | yes |
| `demo2-zkm27` | 27.0.0 | yes | **no** (`ref_unresolved`) | yes |
| `demo3-zkm13` | 13.0.0 | yes | yes | yes |
| `demo3-zkm27` | 27.0.0 | yes | yes | yes |

On `demo3-zkm27` one generic return type is not restored (`List` instead of
`List<String>`), and static mode leaves two sites encrypted.

These results describe the bundled samples only. They are not a claim about
arbitrary jars; other ZKM versions and settings may recover less. See
[docs/LIMITATIONS.md](docs/LIMITATIONS.md). If a jar you are allowed to share
comes out wrong, please
[open an issue](https://github.com/DarkCreative/zkm-deobfuscator/issues/new/choose).

## How it works

```text
read jar (validated, size-capped)
  -> propagate seeds across the call graph
  -> decrypt strings and integers (interpreter, or the JVM with --dyn)
  -> inline reference resolvers
  -> simplify control flow and remove dead code
  -> restore parameters, members and names
  -> verify
  -> write atomically
```

The module map is in [docs/ARCHITECTURE.md](docs/ARCHITECTURE.md).

## Build and test

```bash
./gradlew build    # compile, run all tests, build jars
./gradlew fatJar   # build/libs/zkm-deobfuscator-1.0.5-all.jar
```

ASM and JUnit are vendored under `lib/`. The Gradle wrapper downloads Gradle
itself on first use. CI runs on Ubuntu and Windows with JDK 17 and 21; see
[docs/TESTING.md](docs/TESTING.md).

| Path | Contents |
| --- | --- |
| `src/main/java/com/zkmdeobf/` | Implementation |
| `src/test/java/com/zkmdeobf/` | Tests |
| `corpus/` | Sample sources, jars, changelogs and ZKM scripts |
| `docs/` | Architecture, testing, limitations, benchmarks, release process |

## Contributing

See [CONTRIBUTING.md](CONTRIBUTING.md) and [ROADMAP.md](ROADMAP.md).

## License

MIT, see [LICENSE](LICENSE). Bundled ASM (BSD-3-Clause) and test-only JUnit
(EPL-2.0) are listed in [THIRD_PARTY_NOTICES.md](THIRD_PARTY_NOTICES.md).

Zelix KlassMaster is a product of Zelix Pty Ltd. This project is not affiliated
with or endorsed by Zelix.
