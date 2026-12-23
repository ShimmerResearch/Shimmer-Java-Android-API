# shimmerble

The `shimmerble` native library: BLE for the Java driver, loaded into the JVM through JNI, in
place of the gRPC BLE servers (`ShimmerBLEGrpc` in Shimmer-C-API and SwiftAPI). It is written in
Rust on [btleplug](https://github.com/deviceplug/btleplug), which uses each platform's own Bluetooth
API: WinRT on Windows, CoreBluetooth on macOS, BlueZ on Linux. Background and the decision record:
DEV-1132.

The library compiles to plain machine code, so users need nothing installed - not Rust, not a
runtime. Only whoever changes the code here needs the Rust toolchain.

## How the pieces fit

```
ShimmerPC (pcDriver)                 Shimmer3 / Shimmer3R, over its COM port or, once
                                     setNativeBleDevice() is called, over BLE through:
  -> ByteCommunicationNativeBle      the ByteCommunication in place of the COM port's
     -> BleCentral                   one dispatcher thread; routes events to connections
        -> NativeBleRadio / NativeBle   JNI declarations
           -> shimmerble.dll / libshimmerble.dylib
              src/lib.rs                JNI entry points
              src/engine.rs             btleplug on a tokio runtime, behind a blocking API
```

The transport is all that changes. The device object, its protocol and its state are the same
whether the bytes go over Bluetooth Classic or BLE, so a Shimmer docked over USB and connected
over BLE is one object, as it is over Bluetooth Classic.

The Java side lives in `ShimmerDriverPC`, package `com.shimmerresearch.driver.ble.nativeble`, and
not in `ShimmerDriver`, which Android also consumes.

Design rules that matter when changing it:

- **Java pulls; Rust never calls into the JVM.** Events go into one queue that `BleCentral`'s
  dispatcher drains with `NativeBle.nextEvent`. No native thread is ever attached to the JVM.
- **No panic crosses into Java.** Every JNI entry point runs inside `guard()`, which turns errors
  and panics into a `NativeBleException`.
- **The JNI names are a contract.** Rust's function names are derived from
  `com.shimmerresearch.driver.ble.nativeble.NativeBle`, and Rust constructs `NativeBleEvent`
  through its constructor (`EVENT_CTOR_SIG` in `lib.rs`). Rename or move either Java class, or
  change that constructor, and the library breaks.
- **Devices are scanned before they are connected.** btleplug cannot connect to an address it has
  not seen advertising on Windows or macOS. A device already connected to this machine does not
  advertise; `retrieve_connected` reports those (see "Windows: devices it still holds").
- **The scan is shared.** The radio has one scan. `BleCentral.startScan()` and `stopScan()` count
  their callers, and the radio stops only when the last one stops, so two connections that scan
  at the same time don't end each other's scan. Pair every start with one stop.
- **Device IDs are opaque strings**: the MAC address on Windows, a CoreBluetooth UUID on macOS
  (macOS never exposes MAC addresses). Devices are matched by advertised name, which also picks
  the BLE service (`BleUartProfile`).
- **Where the MAC address is needed and the scan does not give it, ask the unit.** A Shimmer3 or
  Shimmer3R keeps its MAC address in its configuration bytes (InfoMem offset 224, 6 bytes).
  `BleMacIdReader.readMacId()` connects, reads those 6 bytes (`8E 06 E0 00`, answered by
  `FF 8D 06` and the address) and disconnects, in about 2 s. It writes nothing to the unit.
  Consensys uses it on macOS to list a scanned unit under its MAC address (DEV-1853).
- **Writes are split to fit the negotiated MTU** (MTU minus 3 bytes per write).

## Build

The compiler version is pinned in `rust-toolchain.toml`; rustup installs it on first use.

| | |
|---|---|
| Install Rust (once) | [rustup](https://rustup.rs). Windows also needs the MSVC build tools (Visual Studio Build Tools, "Desktop development with C++"). macOS needs the Xcode command line tools. |
| Build for this machine | `cargo build --release`, or `./gradlew buildNative` in `ShimmerDriverPC`, which also copies the library to `ShimmerDriverPC/src/main/resources/native/<platform>/` |
| Build for the other OS | Not possible locally: macOS builds need Apple's SDK, which is licensed for Apple hardware only. Use the **Native BLE library** workflow (`.github/workflows/native-ble.yml`), which builds Windows x64 and macOS arm64 on GitHub-hosted runners. |

The Windows library links the C runtime statically (`.cargo/config.toml`), so it needs no Visual
C++ redistributable.

**`LNK1104: cannot open file 'libcmt.lib'`** means Rust picked a Visual Studio install without the
desktop C++ libraries. This happens when there is more than one install (e.g. VS Community with
only some workloads, plus VS Build Tools). Build from the developer environment of the install that
has them, and Rust will use that one:

```
cmd /c "call "C:\Program Files (x86)\Microsoft Visual Studio\18\BuildTools\VC\Auxiliary\Build\vcvars64.bat" && cargo build --release"
```

The Windows x64 and macOS arm64 libraries are committed, in
`ShimmerDriverPC/src/main/resources/native/`, so every build of the driver carries them. They are
the **Native BLE library** workflow's builds of one commit. A change here means bumping the version,
then committing that workflow run's binaries with it; that folder's README has the steps.

## How Java finds the library

`NativeBleLoader` picks the platform folder from the **JVM's** `os.name` and `os.arch` (an Intel
JVM under Rosetta needs the Intel library), then looks, in order:

1. at the `-Dshimmer.ble.lib=<file>` system property, if set
2. next to the jar or classes folder: `shimmerble.dll` or `native/<platform>/shimmerble.dll`
3. in the jar at `/native/<platform>/`, extracted once to `~/.shimmer/native/shimmerble-<version>/`

After loading, it checks the library's version against `NativeBleLoader.EXPECTED_NATIVE_VERSION`
and fails loudly on a mismatch. **Bump both together**: `version` in `Cargo.toml` and that constant.

## Try it

`blecli` uses the same engine without Java, which separates a Bluetooth problem from a driver one:

```
cargo run --release --bin blecli -- scan
cargo run --release --bin blecli -- probe Shimmer3R-2F31      # inquiry 0x01: expects ACK 0xFF, then 0x02
cargo run --release --bin blecli -- stream Shimmer3R-2F31 20  # start 0x07 for 20 s, bytes/s, stop 0x20
```

From Java, a `ShimmerPC` (or Consensys's `ShimmerPCMSS`) uses the library once it is given a
scan result: `setNativeBleDevice(result)` before `connect`, and `setNativeBleDevice(null)` to go
back to the COM port. The device object, its protocol and its state are the same either way. In
Consensys this is the BT | BLE switch on a Shimmer3R row of the Live Data tab (Windows, alpha).
On macOS, Consensys connects its Live Data rows this way whenever the library loads, and through
the gRPC server otherwise. The Live Data tab's Scan for Shimmers dialog adds units from a scan,
so they need not be paired in macOS first (DEV-1853).
Build the library for this machine first, with `./gradlew buildNative` in `ShimmerDriverPC`.

### macOS

macOS asks for Bluetooth permission per application. Run from Terminal and allow Terminal under
System Settings > Privacy & Security > Bluetooth. Launching from an IDE may fail if the IDE does not
declare Bluetooth usage. A packaged app (Consensys) needs `NSBluetoothAlwaysUsageDescription` in its
`Info.plist`.

### Windows: indications and the connection interval

When a characteristic offers indications, btleplug on Windows subscribes with them, even if it offers
notifications too. Each indication is acknowledged before the next, so the data rate is bounded by
the connection interval. The Shimmer3's RN4678 offers both, and at Windows' default 60 ms interval it
cannot keep up with 51.2 Hz: it falls behind and drops whole buffers (75-94% received over 20 s). For
such links the library asks Windows for its throughput-optimized parameters (15 ms interval) and
holds the request while connected (`src/winrt_link.rs`; Windows 11). Measured: 100% over 60 s.

The Shimmer3R uses CA102, which offers notifications only, so it is not affected.

### Windows: devices it still holds

Windows keeps a BLE link open after the process that owned it is killed, and a connected device
does not advertise, so a scan alone never finds it again. `BleCentral.startScan()` therefore also
asks for the Shimmer devices already connected (`retrieve_connected`). btleplug 0.13.3's own lookup
fails outright on Windows if any connected device cannot be opened as a BLE device (HRESULT
0x80070057, "The provided device ID is not a valid BluetoothLEDevice object"), which an ordinary
PC's other Bluetooth devices cause, and then no held Shimmer is found at all. The library does that
lookup itself, skipping such devices, and passes the matches to btleplug by address
(`src/winrt_retrieve.rs`). It also reports their names, which btleplug does not know for a device
it never saw advertise, and by which Shimmers are recognised.

Such a link cannot be used at once: until Windows drops it, it denies a new process the old one's
services (the service shows no characteristics). Windows drops it once nothing uses the device,
13-23 s after the kill (measured, Windows 11), but any use restarts that wait, so retrying keeps
the link held: retries every second held it for over a minute. `connect` therefore releases the
link, listens for the device to advertise again (which it does as soon as Windows drops the link)
without touching it, and then connects afresh. If the caller's timeout ends first, the error says
so and to try again; the next attempt connects normally. Measured: with a 20 s timeout, an
immediate reconnect timed out at 20 s with that message, and the retry connected in 1 s.

## Third-party licences

btleplug is BSD-3-Clause (with MIT/Apache-2.0 parts), and its dependencies are permissively
licensed. Shipping the library means shipping their notices; generate them before the Consensys
integration, e.g. with `cargo about`.
