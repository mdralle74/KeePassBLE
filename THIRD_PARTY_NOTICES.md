# Third-party notices

The project source and Android app use the dependencies below. This list is
based on the resolved `debugRuntimeClasspath` and test dependencies in
`app/build.gradle.kts`. The project license does not replace the licenses of
these third-party components.

## Android app runtime

### Apache License 2.0

The following components and their listed transitive dependencies are licensed
under Apache-2.0. The license text is in [LICENSE](./LICENSE).

- AndroidX Biometric 1.1.0 and AndroidX runtime dependencies
- Apache Geronimo STAX API 1.2
- KeePassJava2 3.1.0 (`database`, `kdbx-io`, and `kdbx-database`)
- Jackson XML, Core, Databind, and Annotations (2.22.x)
- Woodstox Core 7.3.0 and StAX2 API 4.3.1
- Kotlin Standard Library 2.0.21 and JetBrains Annotations 13.0
- Guava 33.7.2-jre and its runtime support/annotation artifacts
- JSR 305 annotations 3.0.2
- Commons Codec 1.22.1

### Bouncy Castle Licence

- Bouncy Castle 1.86 (`bcprov-jdk18on`, `bcutil-jdk18on`, and
  `bcpkix-jdk18on`) — see the
  [Bouncy Castle Licence](./LICENSES/Bouncy-Castle-LICENSE.txt) and
  [upstream terms](https://www.bouncycastle.org/licence.html).

## Test-only dependencies

These are used for local tests and are not part of the Android app runtime:

- JUnit 4.13.2 — Eclipse Public License 1.0:
  <https://www.eclipse.org/legal/epl-1.0/>
- Hamcrest Core 1.3 — New BSD License:
  <https://repo.maven.apache.org/maven2/org/hamcrest/hamcrest-parent/1.3/hamcrest-parent-1.3.pom>

## Arduino toolchain

The firmware includes headers from the Arduino/ESP32 and NimBLE toolchains.
Those toolchains are not vendored in this repository; their own licenses apply
when installing or redistributing them.

For a release, re-check this list against the resolved dependency graph and
include any upstream license or attribution notices required by updated
dependencies.
