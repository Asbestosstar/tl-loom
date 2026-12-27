/*
 * This file is part of fabric-loom, licensed under the MIT License (MIT).
 *
 * Copyright (c) 2026 FabricMC
 *
 * Permission is hereby granted, free of charge, to any person obtaining a copy
 * of this software and associated documentation files (the "Software"), to deal
 * in the Software without restriction, including without limitation the rights
 * to use, copy, modify, merge, publish, distribute, sublicense, and/or sell
 * copies of the Software, and to permit persons to whom the Software is
 * furnished to do so, subject to the following conditions:
 *
 * The above copyright notice and this permission notice shall be included in all
 * copies or substantial portions of the Software.
 *
 * THE SOFTWARE IS PROVIDED "AS IS", WITHOUT WARRANTY OF ANY KIND, EXPRESS OR
 * IMPLIED, INCLUDING BUT NOT LIMITED TO THE WARRANTIES OF MERCHANTABILITY,
 * FITNESS FOR A PARTICULAR PURPOSE AND NONINFRINGEMENT. IN NO EVENT SHALL THE
 * AUTHORS OR COPYRIGHT HOLDERS BE LIABLE FOR ANY CLAIM, DAMAGES OR OTHER
 * LIABILITY, WHETHER IN AN ACTION OF CONTRACT, TORT OR OTHERWISE, ARISING FROM,
 * OUT OF OR IN CONNECTION WITH THE SOFTWARE OR THE USE OR OTHER DEALINGS IN THE
 * SOFTWARE.
 */

package com.asbestosstar.tlloom;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.jar.JarFile;
import java.util.stream.Stream;

import com.google.gson.JsonObject;
import org.gradle.api.GradleException;
import org.gradle.api.file.DuplicatesStrategy;
import org.gradle.api.Plugin;
import org.gradle.api.Project;
import org.gradle.api.plugins.JavaPlugin;
import org.gradle.api.tasks.JavaExec;
import org.gradle.api.tasks.Sync;
import org.gradle.api.tasks.bundling.Jar;

/** Development plugin for launcher-level mods, independent of Fabric Loader. */
public final class TLLoomPlugin implements Plugin<Project> {
	public static final String DEFAULT_TLAUNCHER_VERSION = "2.9391";
	public static final String DEFAULT_LOADER_VERSION = "1.0.2";

	private record LauncherSelection(String version, String directory) { }

	@Override
	public void apply(Project project) {
		project.getPluginManager().apply(JavaPlugin.class);
		project.getRepositories().mavenCentral();
		project.getRepositories().maven(repository -> {
			repository.setUrl("https://maven.fabricmc.net/");
			repository.content(content -> content.includeGroup("net.fabricmc"));
		});

		var launcher = project.getConfigurations().create("tlauncher", configuration -> {
			configuration.setCanBeConsumed(false);
			configuration.setDescription("The provisioned TLauncher and its libraries");
		});
		var loader = project.getConfigurations().create("tlmodloader", configuration -> {
			configuration.setCanBeConsumed(false);
			configuration.setDescription("TLModLoader and its launcher transformation libraries");
		});
		project.getConfigurations().named(JavaPlugin.COMPILE_ONLY_CONFIGURATION_NAME,
				configuration -> configuration.extendsFrom(launcher, loader));
		var providers = project.getProviders();
		var launcherVersion = providers.gradleProperty("tlauncher-version").orElse(DEFAULT_TLAUNCHER_VERSION);
		var starterPath = providers.gradleProperty("tlauncher-starter-dir");
		var projectDirectory = project.getLayout().getProjectDirectory().getAsFile();
		var repositories = providers.gradleProperty("tlauncher-repositories").orElse(TLauncherDownload.REPOSITORIES);
		var cache = project.getGradle().getGradleUserHomeDir().toPath().resolve("caches/tl-loom/launcher");
		var offline = project.getGradle().getStartParameter().isOffline();
		var installation = launcherVersion.zip(starterPath.orElse(""), LauncherSelection::new).zip(repositories, (selection, mirrors) -> {
			try {
				if (selection.directory().isBlank() && !selection.version().equalsIgnoreCase("installed")) {
					return TLauncherDownload.resolve(cache, selection.version(), mirrors, offline);
				}

				var path = selection.directory().isBlank() ? TLauncherInstallation.defaultDirectory()
						: projectDirectory.toPath().resolve(selection.directory());
				return TLauncherInstallation.load(path, selection.version());
			} catch (IOException e) {
				throw new GradleException("Cannot provision TLauncher " + selection.version() + ": " + e.getMessage(), e);
			}
		});
		var installedFiles = installation.map(TLauncherInstallation::classpath);

		var accessWidenerPath = providers.gradleProperty("tlauncher-access-widener");

		if (accessWidenerPath.isPresent()) {
			var widener = project.file(accessWidenerPath.get());
			var layout = project.getLayout();
			var widen = project.getTasks().register("widenTLauncherJar", WidenTLauncherJar.class, task -> {
				task.getLauncherJar().set(layout.file(installation.map(value -> value.classpath().getFirst().toFile())));
				task.getAccessWidener().fileValue(widener);
				task.getWidenedJar().set(layout.getBuildDirectory().file("tl-loom/tlauncher-widened.jar"));
			});
			project.getDependencies().add(launcher.getName(), project.files(widen.flatMap(WidenTLauncherJar::getWidenedJar)));
			installedFiles = installedFiles.map(files -> files.subList(1, files.size()));
		}

		project.getDependencies().add(launcher.getName(), project.files(installedFiles));

		var loaderVersion = providers.gradleProperty("tlmodloader-version").orElse(DEFAULT_LOADER_VERSION);
		loader.getDependencies().addLater(loaderVersion.map(version ->
				project.getDependencies().create("com.asbestosstar:tlmodloader:" + version)));
		project.getDependencies().add(loader.getName(), "net.fabricmc:sponge-mixin:0.17.2+mixin.0.8.7");
		project.getDependencies().add(loader.getName(), "net.fabricmc:access-widener:2.1.0");
		// Gson is needed on the bootstrap classpath before loading TLauncher.
		project.getDependencies().add(loader.getName(), "com.google.code.gson:gson:2.13.2");
		project.getDependencies().add(loader.getName(), "io.github.llamalad7:mixinextras-common:0.5.4");

		var build = project.getLayout().getBuildDirectory();
		var runDirectory = build.dir("tl-loom/run");
		var exportDirectory = build.dir("tl-loom/source-transform");
		var modJar = project.getTasks().named(JavaPlugin.JAR_TASK_NAME, Jar.class);
		var runtime = project.getConfigurations().getByName(JavaPlugin.RUNTIME_CLASSPATH_CONFIGURATION_NAME);
		org.gradle.process.CommandLineArgumentProvider runtimeArguments = () -> List.of(
				"-Dtlmodloader.libraryClasspath=" + String.join(File.pathSeparator, runtime.getFiles().stream()
						.filter(file -> !file.getName().endsWith(".jar") || !isModJar(file))
						.map(File::getAbsolutePath).toList()));
		var stageMod = project.getTasks().register("stageTLauncherMod", Sync.class, task -> {
			task.from(modJar.flatMap(Jar::getArchiveFile));
			task.from(runtime, spec -> spec.eachFile(details -> {
				if (!details.getFile().getName().endsWith(".jar") || !isModJar(details.getFile())) details.exclude();
			}));
			task.setIncludeEmptyDirs(false);
			task.setDuplicatesStrategy(DuplicatesStrategy.FAIL);
			task.into(runDirectory.map(directory -> directory.dir("mods")));
		});
		project.getTasks().register("runTLauncher", JavaExec.class, task -> {
			task.setGroup("application");
			task.setDescription("Runs TLauncher in a project-local profile with the project mod and its runtime mod dependencies.");
			task.dependsOn(stageMod);
			task.setClasspath(loader);
			task.getMainClass().set("com.asbestosstar.tlmodloader.TLLaunchWrapper");
			task.getJvmArgumentProviders().add(() -> launcherProperties(installation.get()));
			task.getJvmArgumentProviders().add(runtimeArguments);
			task.getInputs().files(runtime);
			task.doFirst(ignored -> {
				var run = runDirectory.get().getAsFile().toPath();

				var installed = installation.get();

				try {
					var home = run.resolve("home");

					for (var name : List.of("home", "game", "config", "data", "cache", "appdata", "localappdata", "tmp")) {
						Files.createDirectories(run.resolve(name));
					}

					for (var resource : installed.resources()) {
						var target = run.resolve(installed.resourceRoot().relativize(resource));
						Files.createDirectories(target.getParent());
						Files.copy(resource, target, StandardCopyOption.REPLACE_EXISTING);
					}

					var starter = new JsonObject();
					starter.addProperty("currentAppVersion", installed.version());
					starter.addProperty("updaterDelay", 0);
					starter.addProperty("lang", "en");
					starter.addProperty("country", "");
					starter.addProperty("skipUpdateVersion", installed.version());
					var launcherJar = run.resolve("launcher.jar");
					Files.copy(installed.classpath().getFirst(), launcherJar, StandardCopyOption.REPLACE_EXISTING);
					var config = run.resolve("starter.json");
					var domains = run.resolve("domainAvailability.json");
					Files.writeString(config, starter.toString());
					if (Files.notExists(domains)) Files.writeString(domains, "{}\n");
					task.setWorkingDir(run.toFile());
					task.jvmArgs(installed.jvmArguments());
					task.systemProperty("user.home", home.toString());
					task.systemProperty("java.io.tmpdir", run.resolve("tmp").toString());
					task.environment(Map.of("HOME", home.toString(), "USERPROFILE", home.toString(),
							"APPDATA", run.resolve("appdata").toString(), "LOCALAPPDATA", run.resolve("localappdata").toString(),
							"XDG_CONFIG_HOME", run.resolve("config").toString(), "XDG_DATA_HOME", run.resolve("data").toString(),
							"XDG_CACHE_HOME", run.resolve("cache").toString()));
					task.getEnvironment().remove("JAVA_TOOL_OPTIONS");
					task.getEnvironment().remove("JDK_JAVA_OPTIONS");
					task.getEnvironment().remove("_JAVA_OPTIONS");
					var replacements = Map.of("starterConfig", config.toString(), "requireUpdate", "false",
							"currentAppVersion", installed.version(), "starterDomainAvailabilityV1", domains.toString(),
							"country", "", "starterJVM", task.getJavaLauncher().get().getExecutablePath().getAsFile().getPath(),
							"starterWorkingDirectory", run.toString(), "starterJarFile", launcherJar.toString(),
							"starterFileEncoding", "UTF-8", "runVersionWithServer", "empty");

					var arguments = new ArrayList<String>();

					for (var argument : installed.appArguments()) {
						if (argument.startsWith("-workingDirectory=")) continue;
						for (var entry : replacements.entrySet()) argument = argument.replace("${" + entry.getKey() + "}", entry.getValue());
						arguments.add(argument.replace("${workingDirectory}", run.resolve("game").toString()));
					}

					arguments.add("-workingDirectory=" + run.resolve("game"));
					task.setArgs(arguments);
				} catch (IOException e) {
					throw new GradleException("Cannot prepare isolated TLauncher profile " + run, e);
				}
			});
		});

		var exportJar = build.file("tl-loom/source-transform/tlauncher-transformed.jar");
		var stageExport = project.getTasks().register("stageTLauncherSourceMod", Sync.class, task -> {
			task.from(modJar.flatMap(Jar::getArchiveFile));
			task.from(runtime, spec -> spec.eachFile(details -> {
				if (!details.getFile().getName().endsWith(".jar") || !isModJar(details.getFile())) details.exclude();
			}));
			task.setIncludeEmptyDirs(false);
			task.setDuplicatesStrategy(DuplicatesStrategy.FAIL);
			task.into(exportDirectory.map(directory -> directory.dir("mods")));
		});
		var export = project.getTasks().register("transformTLauncherForSources", JavaExec.class, task -> {
			task.dependsOn(stageExport);
			task.setClasspath(loader);
			task.setWorkingDir(exportDirectory);
			task.getMainClass().set("com.asbestosstar.tlmodloader.TLTransformExport");
			task.getJvmArgumentProviders().add(() -> launcherProperties(installation.get()));
			task.getJvmArgumentProviders().add(runtimeArguments);
			task.getInputs().files(runtime);
			task.getArgumentProviders().add(() -> List.of(installation.get().classpath().getFirst().toString(), exportJar.get().getAsFile().getPath()));
		});
		var decompiler = project.getConfigurations().create("tlauncherDecompiler", configuration -> configuration.setCanBeConsumed(false));
		project.getDependencies().add(decompiler.getName(), "org.vineflower:vineflower:1.12.0");
		var sourceInput = accessWidenerPath.isPresent()
				? project.getTasks().named("widenTLauncherJar", WidenTLauncherJar.class).flatMap(WidenTLauncherJar::getWidenedJar)
				: project.getLayout().file(installation.map(value -> value.classpath().getFirst().toFile()));
		project.getTasks().register("genSources", JavaExec.class, task -> {
			if (accessWidenerPath.isPresent()) task.dependsOn("widenTLauncherJar");
			configureDecompile(task, decompiler, sourceInput, build.dir("tl-loom/sources"), installation.map(TLauncherInstallation::classpath));
			task.setDescription("Decompiles TLauncher with the configured access widener, if any.");
		});
		project.getTasks().register("genTransformedSources", JavaExec.class, task -> {
			task.dependsOn(export);
			configureDecompile(task, decompiler, exportJar, build.dir("tl-loom/transformed-sources"), installation.map(TLauncherInstallation::classpath));
			task.setDescription("Decompiles TLauncher after applying loader, project and dependency transformations.");
		});
	}

	private static boolean isModJar(File file) {
		try (var jar = new JarFile(file)) {
			return jar.getJarEntry("tlmod.json") != null;
		} catch (IOException e) {
			throw new GradleException("Cannot inspect runtime dependency " + file, e);
		}
	}

	private static List<String> launcherProperties(TLauncherInstallation installed) {
		var classpath = String.join(File.pathSeparator, installed.classpath().stream().map(Path::toString).toList());
		return List.of("-Dtlmodloader.launcherClasspath=" + classpath, "-Dtlmodloader.launcherMainClass=" + installed.mainClass());
	}

	private static void configureDecompile(JavaExec task, org.gradle.api.file.FileCollection decompiler,
			org.gradle.api.provider.Provider<org.gradle.api.file.RegularFile> input,
			org.gradle.api.provider.Provider<org.gradle.api.file.Directory> output,
			org.gradle.api.provider.Provider<List<Path>> classpath) {
		task.setGroup("tl loom");
		task.setClasspath(decompiler);
		task.getMainClass().set("org.jetbrains.java.decompiler.main.decompiler.ConsoleDecompiler");
		task.getArgumentProviders().add(() -> Stream.concat(Stream.of("--folder", "--log-level=WARN"), Stream.concat(
				classpath.get().stream().skip(1).map(path -> "-e=" + path),
				Stream.of(input.get().getAsFile().getPath(), output.get().getAsFile().getPath()))).toList());
		task.doFirst(ignored -> {
			try {
				var directory = output.get().getAsFile().toPath();

				if (Files.exists(directory)) {
					try (var files = Files.walk(directory)) {
						for (var file : files.sorted(java.util.Comparator.reverseOrder()).toList()) Files.delete(file);
					}
				}

				Files.createDirectories(directory);
			} catch (IOException e) {
				throw new GradleException("Cannot prepare decompiled source directory", e);
			}
		});
	}
}
