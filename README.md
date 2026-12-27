# TL Loom

TLModded Starter is not required to use TL Loom. Pin a release with `tlauncher-version` in `gradle.properties` (for example, `tlauncher-version=2.9391`), and TL Loom downloads TLauncher and its dependencies without using a local installation. Use `tlauncher-version=installed` only when you want to use an existing installation.

TL Loom provides a Gradle plugin for developing **TLauncher** mods against **TLModLoader** rather than Minecraft and Fabric Loader. The TL Loom plugin does not apply Fabric Loom; the inherited Fabric plugin IDs are separate.

## Set up a mod project

TL Loom downloads the pinned TLauncher release and its platform libraries using the [TLModded Starter](https://github.com/TLauncherModding/tlmodded-starter) release layout. You do not need to install TLModded Starter or TLauncher to build mods, generate sources, or run the downloaded launcher with TL Loom. Downloads are cached under `caches/tl-loom/launcher` in the Gradle user home. When using `--offline`, the launcher and libraries must already be cached.

Add the checkout in your mod's `settings.gradle`:

```groovy
pluginManagement {
    includeBuild('../tl-loom')
}
```

Apply the plugin in `build.gradle`:

```groovy
plugins {
    id 'com.asbestosstar.tl-loom'
}
```

Configure versions in `gradle.properties`:

```properties
tlauncher-version=2.9391
tlmodloader-version=1.0.2
# tlauncher-starter-dir=/path/to/starter
# tlauncher-access-widener=src/main/resources/example.accesswidener
```

These versions are the defaults. `2.9391` is a fixed release, not a floating `latest` selector. To opt out of downloads and use your local Starter installation, set `tlauncher-version=installed`. To use a custom Starter installation directory, set `tlauncher-starter-dir`; any pinned version must then match that directory's manifest. TLModLoader resolves from Maven Central as `com.asbestosstar:tlmodloader`. The launcher, loader, and transformation libraries are compile-only dependencies and are not bundled in your mod JAR.

## Mixins and access wideners

Use actual launcher names and descriptors; TL Loom does not remap them. Mixin annotations are available to compile against. Write mixins for those names (for example, set `remap = false` on a mixin targeting a launcher class). For access widening at compile time, set `tlauncher-access-widener` and start the file with `accessWidener v2 official`. TL Loom widens a private copy under `build/tl-loom/` and never changes the installed JAR.

Put `tlmod.json` at the root of your mod JAR to declare resources for TLModLoader. For example, use the following in `src/main/resources/tlmod.json`, with both resource paths matching files in your mod:

```json
{
  "id": "example",
  "version": "1.0.0",
  "mixins": ["example.mixins.json"],
  "accessWideners": ["example.accesswidener"]
}
```

The declarations are for the loader at runtime; compile-time widening is not runtime widening.

## Run and inspect launcher sources

- `./gradlew runTLauncher` stages the mod JAR and starts a separate development profile under `build/tl-loom/run`, with its own home, game directory, and cache. This is profile isolation, not a security sandbox.
- `./gradlew genSources` decompiles TLauncher into `build/tl-loom/sources`. The output includes compile-time widening if `tlauncher-access-widener` is set. Remove that setting and regenerate to inspect the original declarations.
- `./gradlew genTransformedSources` decompiles launcher classes after applying runtime Mixins and access wideners from TLModLoader, the packaged mod, and runtime dependencies declared as mods. Open `build/tl-loom/transformed-sources` to inspect the result. Edit the mod's sources and resources, not the generated files. Only export transformations from mods you trust.

`runTLauncher` and `genTransformedSources` use TLModLoader 1.0.2 from Maven Central by default. The sibling example also accepts `-Ptlmodloader-build=../tlmodloader` for testing a local loader checkout.

## Working on TL Loom

Run targeted Gradle checks while iterating. To verify the build without the full test suite:

```sh
./gradlew build -x test
```

## Publishing TL Loom

### GitHub Releases

The Linux release workflow builds the standalone plugin and attaches its JAR to a GitHub Release when you push a `vX.Y.Z` tag. The tag sets the plugin version. After committing the workflow and plugin changes, tag that commit and push the tag from the TL Loom repository:

```sh
git tag -a v0.1.0 -m 'TL Loom 0.1.0'
git push origin refs/tags/v0.1.0
```

Use the next unused version for later releases. This workflow does not publish to Maven Central.

### Maven Central

The standalone `central/` Gradle build publishes only TL Loom and the `com.asbestosstar.tl-loom` plugin marker. It uses the same NMCP Central Portal setup as FCDependencies. Supply Central Portal credentials through the `CENTRAL_PORTAL_USERNAME` and `CENTRAL_PORTAL_PASSWORD` environment variables or the `centralPortalUsername` and `centralPortalPassword` user-level Gradle properties. Release artifacts are signed with GPG. Pass a new, non-snapshot version with `-PtlLoomReleaseVersion`.

To verify the publication locally without uploading it:

```sh
./gradlew -p central clean publishAllPublicationsToLocalStagingRepository -PtlLoomReleaseVersion=0.1.0-SNAPSHOT
```

The staged Maven repository is `central/build/staging-deploy/`. Verify the example mod and inspect the staged plugin and marker before submitting a release to Central.
