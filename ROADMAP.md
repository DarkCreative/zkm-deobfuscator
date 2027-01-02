# Roadmap

A planning document, not a promise. Priorities follow maintainer capacity and
user reports. Released changes are listed in [CHANGELOG.md](CHANGELOG.md).

## Next

- **Stop guessing salted seeds.** For `(III)` string decryptors with an unknown
  seed, `StringRecovery` still scores candidates and takes the most readable
  one. Derive the seed, or leave the site encrypted.
- **Follow reflective reference resolvers statically.** This is why
  `demo2-zkm27` keeps its obfuscated names without `--dyn`.
- **A `--strict` mode** that exits non-zero when any site is left unresolved.
- **English diagnostics.** Some recovery notes are still in Turkish.

## Later

- **Remove the leftover guess-based recovery code** (`LookupRecovery` layout
  search, `TableExtractor` chunk splitting) once nothing but old tests uses it.
- **Split `AllTests`** into focused JUnit suites without losing assertions.
- **Count swallowed failures** in recovery passes and report them.
- **Reduce global mutable state** (debug fields in `MiniInterpreter`,
  `FlowSimplifier`) so runs can be concurrent.
- **Propagate seeds that enter from outside the jar**, the main source of
  `int_unresolved`.
- **Better names without a changelog**, keeping ambiguous members unnamed.
- **More ZKM versions** in the sample set, as they are legitimately available.

## Ideas

- Cross-check output with a decompiler to catch behaviour drift.
- Plugin API for custom recovery passes.
- Streaming processing for very large jars.
- Reproducible-build check in CI.

## Good first contributions

- Translate the remaining Turkish test messages and diagnostics.
- Add malformed-input fixtures to `ArchiveValidationTest`.
- Document `MiniInterpreter`, `Rewriter` and `FlowSimplifier`.
