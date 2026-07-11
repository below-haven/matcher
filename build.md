# Build

## Requirements

- macOS, Linux, or Windows with a shell capable of running the Gradle wrapper.
- Java Development Kit (JDK) installed through `asdf`.
  - This repository pins `openjdk-25.0.2` in `.tool-versions`.
  - `.envrc` uses `direnv` to set `JAVA_HOME` and add the JDK to `PATH`.
  - Gradle runs the build; matcher modules compile Java 21 bytecode.
- `direnv` enabled for the repository.
- Network access for the first build so Gradle can download its wrapper distribution and dependencies.

## Recommended setup

From the repository root:

```sh
asdf install
direnv allow
```

After that, `direnv` loads the pinned JDK automatically when you enter the repository.

## Create the jar

From the repository root, build the CLI fat jar with:

```sh
./gradlew :matcher-cli:fatJar
```

The CLI runnable jar is written to:

```text
matcher-cli/build/libs/matcher-cli-0.1.0-all.jar
```

Run it with:

```sh
java -jar matcher-cli/build/libs/matcher-cli-0.1.0-all.jar
```

## GUI jars

The GUI is packaged per platform. For Apple Silicon macOS:

```sh
./gradlew :matcher-gui:mac-aarch64FatJar
```

The jar is written to:

```text
matcher-gui/build/libs/matcher-gui-0.1.0-mac-aarch64-all.jar
```

Other GUI platform tasks are:

```sh
./gradlew :matcher-gui:winFatJar
./gradlew :matcher-gui:linuxFatJar
./gradlew :matcher-gui:macFatJar
./gradlew :matcher-gui:mac-aarch64FatJar
```
