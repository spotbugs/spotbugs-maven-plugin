/*
 * SPDX-License-Identifier: Apache-2.0
 * See LICENSE file for details.
 *
 * Copyright 2005-2026 the original author or authors.
 */
package org.codehaus.mojo.spotbugs

import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.util.regex.Pattern

import org.apache.maven.plugin.logging.Log
import org.apache.maven.plugin.MojoExecutionException
import org.codehaus.plexus.resource.ResourceManager

/**
 * The Class ResourceHelper.
 */
final class ResourceHelper {

    /** The log. */
    private final Log log

    /** The output directory. */
    private final File outputDirectory

    /** The resource manager. */
    private final ResourceManager resourceManager

    /** Precompiled regex pattern for resource name sanitization. */
    private static final Pattern SANITIZE_PATTERN = Pattern.compile('[?:&=%]')

    /**
     * Instantiates a new resource helper.
     *
     * @param log the log
     * @param outputDirectory the output directory
     * @param resourceManager the resource manager
     */
    ResourceHelper(final Log log, final File outputDirectory, final ResourceManager resourceManager) {
        this.log = Objects.requireNonNull(log, "log must not be null")
        this.outputDirectory = outputDirectory
        this.resourceManager = Objects.requireNonNull(resourceManager, "resourceManager must not be null")
    }

    /**
     * Get the File reference for a File passed in as a string reference.
     *
     * @param resource
     *            The file for the resource manager to locate
     * @return The File of the resource
     *
     */
    File getResourceFile(final String resource) {
        Objects.requireNonNull(resource, "resource must not be null")

        String location = null
        String artifact = null

        // Normalize path separator to always use forward slash for resource lookup
        String normalizedResource = resource.replace('\\', '/')
        int lastSeparatorIndex = normalizedResource.lastIndexOf('/')
        if (lastSeparatorIndex != -1) {
            location = normalizedResource.substring(0, lastSeparatorIndex)
            artifact = normalizedResource.substring(lastSeparatorIndex + 1)
        } else {
            artifact = normalizedResource
        }

        // replace all occurrences of the following characters:  ? : & =
        location = location != null ? SANITIZE_PATTERN.matcher(location).replaceAll('_') : null
        artifact = SANITIZE_PATTERN.matcher(artifact).replaceAll('_')

        if (log.isDebugEnabled()) {
            log.debug("resource is '${normalizedResource}'" + ", location is '${location}'" +
                ", artifact is '${artifact}'" + ", outputDirectory is '${outputDirectory}'")
        }

        Path resourcePath = getResourceAsFile(normalizedResource, artifact)

        if (log.isDebugEnabled()) {
            log.debug("location of resourceFile file is ${resourcePath.toAbsolutePath()}")
        }

        return resourcePath.toFile()
    }

    /**
     * Get resource as file.
     *
     * @param name the name
     * @param outputPath the output path
     * @return the path
     */
    private Path getResourceAsFile(final String name, final String outputPath) {
        Path outputResourcePath = outputDirectory == null ? Path.of(outputPath) : outputDirectory.toPath().resolve(outputPath)

        // Checking if the resource is already a file
        if (new File(name).exists()) {
            // Avoid copying the file onto itself
            if (Path.of(name).toAbsolutePath().normalize().equals(outputResourcePath.toAbsolutePath().normalize())) {
                return outputResourcePath
            }

            createParentDirectories(outputResourcePath)

            // Copy existing file (not a URL)
            return Files.copy(Path.of(name), outputResourcePath, StandardCopyOption.REPLACE_EXISTING,
                StandardCopyOption.COPY_ATTRIBUTES)
        }

        // Copying resource from classpath to a file
        try {
            // The resource search path can include the output directory.
            if (Files.exists(outputResourcePath)) {
                File source = resourceManager.getResource(name).getFile()
                if (source != null && Files.isSameFile(source.toPath(), outputResourcePath)) {
                    return outputResourcePath
                }
            }

            createParentDirectories(outputResourcePath)

            resourceManager.getResourceAsInputStream(name).withCloseable { InputStream is ->
                new BufferedInputStream(is).withCloseable { BufferedInputStream bis ->
                    Files.newOutputStream(outputResourcePath).withCloseable { OutputStream os ->
                        new BufferedOutputStream(os).withCloseable { BufferedOutputStream bos ->
                            bos << bis
                        }
                    }
                }
            }
        } catch (IOException e) {
            log.error('Unable to create file-based resource for ' + name + ' in ' + outputResourcePath, e)
            throw new MojoExecutionException('Cannot create file-based resource.', e)
        }

        return outputResourcePath
    }

    /**
     * Create parent directories.
     *
     * @param outputResourcePath the output resource path
     */
    private static createParentDirectories(Path outputResourcePath) {
        Path parent = outputResourcePath.getParent()
        if (parent != null && Files.notExists(parent)) {
            Files.createDirectories(parent)
        }
    }

}
