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
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.util.Locale;
import java.util.jar.JarEntry;
import java.util.jar.JarFile;
import java.util.jar.JarOutputStream;

import org.gradle.api.DefaultTask;
import org.gradle.api.file.RegularFileProperty;
import org.gradle.api.tasks.InputFile;
import org.gradle.api.tasks.OutputFile;
import org.gradle.api.tasks.PathSensitive;
import org.gradle.api.tasks.PathSensitivity;
import org.gradle.api.tasks.TaskAction;
import org.gradle.work.DisableCachingByDefault;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.Opcodes;

import net.fabricmc.accesswidener.AccessWidener;
import net.fabricmc.accesswidener.AccessWidenerClassVisitor;
import net.fabricmc.accesswidener.AccessWidenerReader;

/** Widens a private compile-time copy; the starter's installed JAR is never changed. */
@DisableCachingByDefault(because = "Produces a copy of a locally installed launcher that should not be uploaded to a shared build cache")
public abstract class WidenTLauncherJar extends DefaultTask {
	@InputFile
	@PathSensitive(PathSensitivity.NONE)
	public abstract RegularFileProperty getLauncherJar();

	@InputFile
	@PathSensitive(PathSensitivity.NONE)
	public abstract RegularFileProperty getAccessWidener();

	@OutputFile
	public abstract RegularFileProperty getWidenedJar();

	@TaskAction
	public void widen() throws IOException {
		AccessWidener widener = new AccessWidener();
		new AccessWidenerReader(widener).read(Files.readAllBytes(getAccessWidener().get().getAsFile().toPath()), "official");
		var output = getWidenedJar().get().getAsFile().toPath();
		Files.createDirectories(output.getParent());

		var temporary = Files.createTempFile(output.getParent(), "tlauncher-", ".jar");

		try {
			try (var source = new JarFile(getLauncherJar().get().getAsFile());
					var target = new JarOutputStream(Files.newOutputStream(temporary))) {
				var entries = source.entries();

				while (entries.hasMoreElements()) {
					var entry = entries.nextElement();

					String name = entry.getName();

					if (isSignature(name)) {
						continue;
					}

					var copy = new JarEntry(name);
					copy.setTime(0);

					target.putNextEntry(copy);

					try (var contents = source.getInputStream(entry)) {
						if (name.endsWith(".class")) {
							byte[] original = contents.readAllBytes();

							var reader = new ClassReader(original);

							if (widener.getTargets().contains(reader.getClassName().replace('/', '.'))) {
								var writer = new ClassWriter(reader, 0);
								reader.accept(AccessWidenerClassVisitor.createClassVisitor(Opcodes.ASM9, writer, widener), 0);
								target.write(writer.toByteArray());
							} else {
								target.write(original);
							}
						} else {
							contents.transferTo(target);
						}
					}

					target.closeEntry();
				}
			}

			Files.move(temporary, output, StandardCopyOption.REPLACE_EXISTING);
		} finally {
			Files.deleteIfExists(temporary);
		}
	}

	private static boolean isSignature(String name) {
		String upper = name.toUpperCase(Locale.ROOT);

		if (!upper.startsWith("META-INF/")) {
			return false;
		}

		String leaf = upper.substring("META-INF/".length());
		return !leaf.contains("/") && (leaf.endsWith(".SF") || leaf.endsWith(".RSA")
				|| leaf.endsWith(".DSA") || leaf.endsWith(".EC") || leaf.startsWith("SIG-"));
	}
}
