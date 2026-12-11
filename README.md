# hyper-util-kotlin in Kotlin

[![GitHub link](https://img.shields.io/badge/GitHub-KotlinMania%2Fhyper--util--kotlin-blue.svg)](https://github.com/KotlinMania/hyper-util-kotlin)
[![Maven Central](https://img.shields.io/maven-central/v/io.github.kotlinmania/hyper-util-kotlin)](https://central.sonatype.com/artifact/io.github.kotlinmania/hyper-util-kotlin)
[![Build status](https://img.shields.io/github/actions/workflow/status/KotlinMania/hyper-util-kotlin/ci.yml?branch=main)](https://github.com/KotlinMania/hyper-util-kotlin/actions)

This is a Kotlin Multiplatform line-by-line transliteration port of [`hyperium/hyper-util`](https://github.com/hyperium/hyper-util).

**Original Project:** This port is based on [`hyperium/hyper-util`](https://github.com/hyperium/hyper-util). All design credit and project intent belong to the upstream authors; this repository is a faithful port to Kotlin Multiplatform with no behavioural changes intended.

### Porting status

This is an **in-progress port** at its first step. The Kotlin here is the unedited first pass of `rust-kotlin.kexe` over `hyper-util` `0.1.22`, whose source is in `tmp/hyper-util-0.1.22/`. It has not been built or tested. The goal is feature parity with the upstream Rust crate while providing a native Kotlin Multiplatform API. Where a Kotlin file carries a `// port-lint: source <path>` header, it names the upstream Rust file it was translated from, so the AST-distance tool can track provenance.

- Upstream dependencies with no Kotlin port in the workspace yet: `futures-channel`, `futures-util`, `ipnet`, `percent-encoding`, `pin-project-lite`, `slab`, `sync_wrapper`, `system-configuration`, `tower-layer`, `tower-service`, `windows-registry`.

---

## Upstream README — `hyperium/hyper-util`

> The text below is reproduced and lightly edited from [`https://github.com/hyperium/hyper-util`](https://github.com/hyperium/hyper-util). It is the upstream project's own description and remains under the upstream authors' authorship; links have been rewritten to absolute upstream URLs so they continue to resolve from this repository.

## hyper-util

[![crates.io](https://img.shields.io/crates/v/hyper-util.svg)](https://crates.io/crates/hyper-util)
[![Released API docs](https://docs.rs/hyper-util/badge.svg)](https://docs.rs/hyper-util)
[![MIT licensed](https://img.shields.io/badge/license-MIT-blue.svg)](https://github.com/hyperium/hyper-util/blob/HEAD/LICENSE)

A collection of utilities to do common things with [hyper](https://hyper.rs).

## License

This project is licensed under the [MIT license](https://github.com/hyperium/hyper-util/blob/HEAD/LICENSE).

---

## About this Kotlin port

### Installation

Not yet published to Maven Central. Once it is, the coordinates are:

```kotlin
dependencies {
    implementation("io.github.kotlinmania:hyper-util-kotlin:0.1.1")
}
```

The Kotlin package is `io.github.kotlinmania.hyperutil`.

### Building

```bash
./gradlew build
./gradlew test
```

The build uses Kotlin `2.4.21` (`versions.kotlin` in `gradle.properties`). This port has not been built yet.

### Targets

The build configures the workspace's 17 targets:

- `jvm`
- `android`
- `js`
- `wasmJs`
- `wasmWasi`
- `macosArm64`
- `linuxX64`
- `linuxArm64`
- `mingwX64`
- `androidNativeArm64`
- `androidNativeX64`
- `iosArm64`
- `iosSimulatorArm64`
- `tvosArm64`
- `tvosSimulatorArm64`
- `watchosDeviceArm64`
- `watchosSimulatorArm64`

### Porting guidelines

See [AGENTS.md](AGENTS.md) for translator discipline, port-lint header convention, and Rust → Kotlin idiom mapping.

### License

This Kotlin port is distributed under the same `MIT` terms as the upstream [`hyperium/hyper-util`](https://github.com/hyperium/hyper-util). See [LICENSE](LICENSE) (and [NOTICE](NOTICE)) for the full text.

Original work copyrighted by the hyper-util authors.  
Kotlin port: Copyright (c) 2026 Sydney Renee and The Solace Project.

### Acknowledgments

Thanks to the [`hyperium/hyper-util`](https://github.com/hyperium/hyper-util) maintainers and contributors for the original Rust implementation. This port reproduces their work in Kotlin Multiplatform; bug reports about upstream design or behavior should go to the upstream repository.
