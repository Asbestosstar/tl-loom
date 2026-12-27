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
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Properties;
import java.util.regex.Pattern;

/** Reads the launch-ready manifest written by TLModded Starter without changing the installation. */
record TLauncherInstallation(String version, String mainClass, List<Path> classpath, List<String> jvmArguments, List<String> appArguments, Path resourceRoot, List<Path> resources) {
	TLauncherInstallation(String version, String mainClass, List<Path> classpath, List<String> jvmArguments, List<String> appArguments) {
		this(version, mainClass, classpath, jvmArguments, appArguments, null, List.of());
	}

	static final String MANIFEST = "tlmodded-install.properties";

	static Path defaultDirectory() {
		var home = Path.of(System.getProperty("user.home"));

		var os = System.getProperty("os.name").toLowerCase(Locale.ROOT);

		if (os.contains("mac")) {
			var support = home.resolve("Library/Application Support");
			var lower = support.resolve("tlauncher/starter");
			var upper = support.resolve("TLauncher/starter");
			return Files.isRegularFile(lower.resolve(MANIFEST)) || !Files.isRegularFile(upper.resolve(MANIFEST)) ? lower : upper;
		}

		if (os.startsWith("windows")) {
			var appData = System.getenv("APPDATA");
			return (appData == null || appData.isBlank() ? home : Path.of(appData)).resolve(".tlauncher/starter");
		}

		return home.resolve(".tlauncher/starter");
	}

	static TLauncherInstallation load(Path directory, String requestedVersion) throws IOException {
		var manifest = directory.resolve(MANIFEST);

		var properties = new Properties();

		try (var input = Files.newInputStream(manifest)) {
			properties.load(input);
		}

		var version = properties.getProperty("version", "").trim();

		if (version.isEmpty()) {
			throw new IOException("Missing TLauncher version in " + manifest);
		}

		if (!requestedVersion.equalsIgnoreCase("installed") && !version.equals(requestedVersion)) {
			throw new IOException("Requested TLauncher " + requestedVersion + " but " + manifest + " describes " + version);
		}

		var classpath = split(properties, "classpath", File.pathSeparator).stream().map(Path::of).map(directory::resolve).toList();

		if (classpath.isEmpty()) {
			throw new IOException("Empty TLauncher classpath in " + manifest);
		}

		for (var jar : classpath) {
			if (!Files.isRegularFile(jar)) {
				throw new IOException("TLauncher classpath entry does not exist: " + jar);
			}
		}

		return new TLauncherInstallation(version, properties.getProperty("mainClass", "org.tlauncher.tlauncher.rmo.TLauncher"), classpath,
				split(properties, "jvmArguments", "\u001f"), split(properties, "appArguments", "\u001f"));
	}

	private static List<String> split(Properties properties, String name, String separator) {
		return Arrays.stream(properties.getProperty(name, "").split(Pattern.quote(separator), -1)).filter(value -> !value.isEmpty()).toList();
	}
}
