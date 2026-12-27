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

import java.io.IOException;
import java.net.HttpURLConnection;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.stream.Stream;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParseException;
import com.google.gson.JsonParser;

/** Resolves the same repository format as TLModded Starter, without installing a JDK. */
final class TLauncherDownload {
	static final String REPOSITORIES = "https://repo.tlauncher.org/tlauncher-sources/prod/release/tlauncher/,"
			+ "https://repo.fastrepo.org/tlauncher-sources/prod/release/tlauncher/";

	private final Path root;
	private final boolean offline;

	private TLauncherDownload(Path root, boolean offline) {
		this.root = root;
		this.offline = offline;
	}

	static TLauncherInstallation resolve(Path cache, String version, String mirrors, boolean offline) throws IOException {
		if (!version.matches("[0-9][0-9A-Za-z._-]*")) {
			throw new IOException("Expected a pinned TLauncher version, got " + version);
		}

		var root = cache.resolve(Integer.toUnsignedString(mirrors.hashCode(), 16)).resolve(version);
		var download = new TLauncherDownload(root, offline);
		var descriptor = download.target("appConfig.json");
		var urls = Stream.of(mirrors.split(",")).map(String::trim).filter(s -> !s.isEmpty())
				.map(base -> join(base, version + "/appConfig.json")).toList();
		download.acquire(descriptor, urls, -1, "", file -> {
			if (!version.equals(text(json(file), "appVersion", ""))) {
				throw new IOException("Descriptor does not describe requested TLauncher " + version);
			}
		});
		var config = json(descriptor);
		var cp = new ArrayList<>(download.materialize(config.get("appFileRepo"), false));

		if (cp.stream().noneMatch(TLauncherDownload::jar)) {
			throw new IOException("TLauncher descriptor has no application JAR");
		}

		cp.addAll(download.materialize(config.get("appDependencies"), true));
		var resources = download.materialize(config.get("appResources"), true);
		return new TLauncherInstallation(version, text(config, "mainClass", "org.tlauncher.tlauncher.rmo.TLauncher"),
				cp.stream().filter(TLauncherDownload::jar).distinct().toList(), strings(config.get("jvmArguments")),
				strings(config.get("appArguments")), root, resources);
	}

	private List<Path> materialize(JsonElement repo, boolean manifest) throws IOException {
		if (repo == null || repo.isJsonNull()) return List.of();
		var object = repo.getAsJsonObject();
		var resources = list(object.get("resources"));

		if (resources.isEmpty()) return List.of();

		if (manifest) {
			return materialize(json(resource(object, resources.getFirst().getAsJsonObject())), false);
		}

		var result = new ArrayList<Path>();

		for (var entry : resources) {
			var item = entry.getAsJsonObject();

			if (text(item, "link", "").isEmpty()) {
				var javafx = platformJavaFx(item);

				if (javafx == null) {
					result.add(resource(object, item));
				} else {
					result.add(javafx);
				}
			}
		}

		for (var entry : resources) {
			var item = entry.getAsJsonObject();
			var link = text(item, "link", "");
			if (link.isEmpty()) continue;
			var from = target(link);
			var to = target(text(item, "path", ""));

			if (!Files.isRegularFile(from)) throw new IOException("Missing repository link target " + from);

			if (!from.equals(to) && (!Files.isRegularFile(to) || Files.mismatch(from, to) != -1)) {
				publish(to, temp -> Files.copy(from, temp, StandardCopyOption.REPLACE_EXISTING));
			}

			result.add(to);
		}

		return result;
	}

	private Path platformJavaFx(JsonObject item) throws IOException {
		var path = text(item, "path", "");
		var pattern = java.util.regex.Pattern.compile("(javafx-[a-z]+)-([0-9.]+)-(win|mac|linux)(-aarch64)?[.]jar$");
		var match = pattern.matcher(path);
		if (!match.find()) return null;
		var os = System.getProperty("os.name").toLowerCase(java.util.Locale.ROOT);
		var arch = System.getProperty("os.arch");
		var arm = arch.equals("aarch64") || arch.equals("arm64");

		var platform = os.contains("mac") ? "mac" : os.startsWith("windows") ? "win" : os.contains("linux") ? "linux" : "";

		if (platform.isEmpty() || (arm && platform.equals("win")) || (!arm && !arch.equals("x86_64") && !arch.equals("amd64"))) {
			throw new IOException("Unsupported JavaFX platform: " + os + "/" + arch);
		}

		var classifier = platform + (arm ? "-aarch64" : "");
		if (classifier.equals(match.group(3) + (match.group(4) == null ? "" : match.group(4)))) return null;
		var artifact = match.group(1);
		var version = match.group(2);
		var name = artifact + "-" + version + "-" + classifier + ".jar";
		var url = "https://repo.maven.apache.org/maven2/org/openjfx/" + artifact + "/" + version + "/" + name;
		var checksum = target("openjfx/" + name + ".sha1");
		acquire(checksum, List.of(url + ".sha1"), -1, "", file -> {
			if (!Files.readString(file).trim().matches("(?i)[0-9a-f]{40}")) throw new IOException("Invalid JavaFX checksum: " + file);
		});
		var output = target("openjfx/" + name);
		acquire(output, List.of(url), -1, Files.readString(checksum).trim(), ignored -> { });
		return output;
	}

	private Path resource(JsonObject repo, JsonObject item) throws IOException {
		var relative = text(item, "relativeUrl", text(item, "path", ""));
		var output = target(text(item, "path", relative));
		var urls = new ArrayList<>(strings(item.get("urls")));
		for (var base : strings(repo.get("repositories"))) urls.add(join(base, relative));
		var size = item.has("size") ? item.get("size").getAsLong() : -1;
		acquire(output, urls, size, text(item, "sha1", ""), ignored -> { });
		if (item.has("executable") && item.get("executable").getAsBoolean()) output.toFile().setExecutable(true);
		return output;
	}

	private Path target(String relative) throws IOException {
		var path = Path.of(relative.replace('\\', '/'));

		var target = root.resolve(path).normalize();

		if (path.isAbsolute() || !target.startsWith(root) || target.equals(root)) {
			throw new IOException("Unsafe TLauncher repository path: " + relative);
		}

		for (var current = target; current.startsWith(root); current = current.getParent()) {
			if (Files.isSymbolicLink(current)) throw new IOException("Unexpected symbolic link: " + current);
		}

		return target;
	}

	private void acquire(Path output, List<String> urls, long size, String sha1, FileAction extra) throws IOException {
		try {
			verify(output, size, sha1);
			extra.apply(output);
			return;
		} catch (IOException invalid) {
			if (offline) throw new IOException("TLauncher file unavailable with --offline: " + output, invalid);
		}

		var failure = new IOException("Cannot download TLauncher file " + output + " from " + urls);

		for (var url : urls) {
			try {
				publish(output, temp -> {
					var uri = URI.create(url);

					if (!"https".equals(uri.getScheme()) && !"http".equals(uri.getScheme())) {
						throw new IOException("Unsupported repository URL: " + url);
					}

					var connection = (HttpURLConnection) uri.toURL().openConnection();
					connection.setConnectTimeout(8000);
					connection.setReadTimeout(30000);

					connection.setRequestProperty("User-Agent", "TL-Loom");

					try (var input = connection.getInputStream()) {
						Files.copy(input, temp, StandardCopyOption.REPLACE_EXISTING);
					} finally {
						connection.disconnect();
					}

					verify(temp, size, sha1);
					extra.apply(temp);
				});
				return;
			} catch (IOException | IllegalArgumentException e) {
				failure.addSuppressed(e);
			}
		}

		throw failure;
	}

	private static void publish(Path output, FileAction action) throws IOException {
		Files.createDirectories(output.getParent());

		var temp = Files.createTempFile(output.getParent(), ".download-", ".tmp");

		try {
			action.apply(temp);
			Files.move(temp, output, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
		} finally {
			Files.deleteIfExists(temp);
		}
	}

	private static void verify(Path path, long size, String sha1) throws IOException {
		if (!Files.isRegularFile(path) || (size >= 0 && Files.size(path) != size)) {
			throw new IOException("Missing file or incorrect size: " + path);
		}

		if (sha1.isEmpty()) return;

		try (var input = Files.newInputStream(path)) {
			var digest = MessageDigest.getInstance("SHA-1");
			var bytes = new byte[64 * 1024];

			for (int n; (n = input.read(bytes)) != -1;) digest.update(bytes, 0, n);

			if (!sha1.equalsIgnoreCase(HexFormat.of().formatHex(digest.digest()))) {
				throw new IOException("Checksum mismatch: " + path);
			}
		} catch (NoSuchAlgorithmException e) {
			throw new AssertionError(e);
		}
	}

	private static JsonObject json(Path file) throws IOException {
		try (var reader = Files.newBufferedReader(file)) {
			return JsonParser.parseReader(reader).getAsJsonObject();
		} catch (JsonParseException | IllegalStateException e) {
			throw new IOException("Invalid launcher JSON: " + file, e);
		}
	}

	private static String text(JsonObject object, String key, String fallback) {
		var value = object.get(key);
		return value == null || value.isJsonNull() ? fallback : value.getAsString();
	}

	private static List<JsonElement> list(JsonElement value) {
		return value == null || value.isJsonNull() ? List.of() : value.getAsJsonArray().asList();
	}

	private static List<String> strings(JsonElement value) {
		return list(value).stream().filter(v -> !v.isJsonNull()).map(JsonElement::getAsString).toList();
	}

	private static String join(String base, String relative) {
		return base.replaceFirst("/+$", "") + "/" + relative.replaceFirst("^/+", "");
	}

	private static boolean jar(Path file) {
		return file.getFileName().toString().endsWith(".jar");
	}

	@FunctionalInterface
	private interface FileAction {
		void apply(Path path) throws IOException;
	}
}
