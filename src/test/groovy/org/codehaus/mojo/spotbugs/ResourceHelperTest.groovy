/*
 * SPDX-License-Identifier: Apache-2.0
 * See LICENSE file for details.
 *
 * Copyright 2005-2026 the original author or authors.
 */
package org.codehaus.mojo.spotbugs

import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardOpenOption
import org.codehaus.mojo.spotbugs.ResourceHelper
import org.codehaus.mojo.spotbugs.SpotBugsInfo
import org.codehaus.plexus.resource.ResourceManager
import org.codehaus.plexus.resource.loader.FileResourceLoader
import org.apache.maven.plugin.logging.Log

import spock.lang.Specification

/**
 * The Class ResourceHelperTest.
 */
class ResourceHelperTest extends Specification {

    void 'getResourceFile returns a file with content from resource and logs debug info'() {
        given:
        Log log = Mock(Log) {
            isDebugEnabled() >> true
        }
        Path outputDirectory = Files.createTempDirectory('ResourceHelperTest')
        ResourceManager resourceManager = Mock(ResourceManager) {
            getResourceAsInputStream(_) >> new ByteArrayInputStream('test'.bytes)
        }
        ResourceHelper helper = new ResourceHelper(log, outputDirectory.toFile(), resourceManager)
        String resource = 'test/path/resource.txt'

        when:
        File result = helper.getResourceFile(resource)

        then:
        result.exists()
        result.toPath() == outputDirectory.resolve('resource.txt')
        Files.readString(result.toPath()) == 'test'
        1 * log.debug({ String msg -> msg.contains("resource is 'test/path/resource.txt'") && msg.contains("location is 'test/path'") && msg.contains("artifact is 'resource.txt'") })

        cleanup:
        result?.delete()
        Files.deleteIfExists(outputDirectory)
    }

    void 'getResourceFile returns an existing file in output directory'() {
        // https://github.com/spotbugs/spotbugs-maven-plugin/issues/1163
        given:
        Log log = Mock(Log) {
            isDebugEnabled() >> true
        }
        Path outputDirectory = Files.createTempDirectory('ResourceHelperTest')
        Path existingFile = outputDirectory.resolve('resource.txt')
        Files.writeString(existingFile, 'originalContent', StandardOpenOption.CREATE, StandardOpenOption.TRUNCATE_EXISTING)
        ResourceManager resourceManager = Mock(ResourceManager) {
            getResourceAsInputStream(_) >> null
        }
        ResourceHelper helper = new ResourceHelper(log, outputDirectory.toFile(), resourceManager)
        String resource = existingFile.toAbsolutePath().toString()

        when:
        File result = helper.getResourceFile(resource)

        then:
        result.exists()
        result.toPath() == existingFile
        Files.readString(result.toPath()) == 'originalContent'

        cleanup:
        result?.delete()
        Files.deleteIfExists(outputDirectory)
    }

    void 'getResourceFile preserves a resource resolved to the output file'() {
        given:
        Path outputDirectory = Files.createTempDirectory('ResourceHelperTest-resolved-output')
        String name = outputDirectory.fileName.toString() + '.xml'
        Path existingFile = Files.writeString(outputDirectory.resolve(name), '<FindBugsFilter/>')
        FileResourceLoader loader = new FileResourceLoader()
        loader.addSearchPath(outputDirectory.toString())
        ResourceManager resourceManager = Mock(ResourceManager) {
            getResource(_) >> { String resource -> loader.getResource(resource) }
            getResourceAsInputStream(_) >> { String resource -> loader.getResource(resource).getInputStream() }
        }
        ResourceHelper helper = new ResourceHelper(Mock(Log), outputDirectory.toFile(), resourceManager)

        expect:
        helper.getResourceFile(name).toPath() == existingFile
        Files.readString(existingFile) == '<FindBugsFilter/>'

        cleanup:
        outputDirectory.toFile().deleteDir()
    }

    void 'getResourceFile sanitizes special characters in path components'() {
        given:
        Log log = Mock(Log) {
            isDebugEnabled() >> true
        }
        Path outputDirectory = Files.createTempDirectory('ResourceHelperTest-special')
        ResourceManager resourceManager = Mock(ResourceManager) {
            getResourceAsInputStream(_) >> new ByteArrayInputStream('data'.bytes)
        }
        ResourceHelper helper = new ResourceHelper(log, outputDirectory.toFile(), resourceManager)
        // Path with special chars that should be sanitized to underscores
        String resource = 'http://example.com:8080/path?param=value/output.xml'

        when:
        File result = helper.getResourceFile(resource)

        then:
        result.exists()
        result.name == 'output.xml'

        cleanup:
        result?.delete()
        outputDirectory.toFile().deleteDir()
    }

   void 'constructor throws NullPointerException when log is null'() {
        given:
        Path outputDirectory = Files.createTempDirectory('ResourceHelperTest-null-log')
        ResourceManager resourceManager = Mock(ResourceManager)

        when:
        new ResourceHelper(null, outputDirectory.toFile(), resourceManager)

        then:
        thrown(NullPointerException)

        cleanup:
        Files.deleteIfExists(outputDirectory)
    }

    void 'constructor throws NullPointerException when resourceManager is null'() {
        given:
        Log log = Mock(Log)
        Path outputDirectory = Files.createTempDirectory('ResourceHelperTest-null-rm')

        when:
        new ResourceHelper(log, outputDirectory.toFile(), null)

        then:
        thrown(NullPointerException)

        cleanup:
        Files.deleteIfExists(outputDirectory)
    }

    void 'getResourceFile throws NullPointerException when resource is null'() {
        given:
        Log log = Mock(Log)
        Path outputDirectory = Files.createTempDirectory('ResourceHelperTest-null-res')
        ResourceManager resourceManager = Mock(ResourceManager)
        ResourceHelper helper = new ResourceHelper(log, outputDirectory.toFile(), resourceManager)

        when:
        helper.getResourceFile(null)

        then:
        thrown(NullPointerException)

        cleanup:
        Files.deleteIfExists(outputDirectory)
    }

    void 'getResourceFile handles resource without path separator'() {
        given:
        Log log = Mock(Log) {
            isDebugEnabled() >> false
        }
        Path outputDirectory = Files.createTempDirectory('ResourceHelperTest-no-sep')
        ResourceManager resourceManager = Mock(ResourceManager) {
            getResourceAsInputStream(_) >> new ByteArrayInputStream('content'.bytes)
        }
        ResourceHelper helper = new ResourceHelper(log, outputDirectory.toFile(), resourceManager)

        when:
        File result = helper.getResourceFile('resource.txt')

        then:
        result.exists()
        Files.readString(result.toPath()) == 'content'

        cleanup:
        result?.delete()
        Files.deleteIfExists(outputDirectory)
    }

    void 'getResourceFile sanitizes special characters in resource path'() {
        given:
        Log log = Mock(Log) {
            isDebugEnabled() >> true
        }
        Path outputDirectory = Files.createTempDirectory('ResourceHelperTest-sanitize')
        ResourceManager resourceManager = Mock(ResourceManager) {
            getResourceAsInputStream(_) >> new ByteArrayInputStream('data'.bytes)
        }
        ResourceHelper helper = new ResourceHelper(log, outputDirectory.toFile(), resourceManager)
        // Resource path contains characters that should be sanitized: ? : & =
        String resource = 'http://example.com?key=val&other=x/filter.xml'

        when:
        File result = helper.getResourceFile(resource)

        then:
        result.exists()

        cleanup:
        result?.delete()
        Files.deleteIfExists(outputDirectory)
    }

    void 'getResourceFile throws MojoExecutionException when reading the resource stream throws IOException'() {
        given:
        Log log = Mock(Log) {
            isDebugEnabled() >> false
            isErrorEnabled() >> true
        }
        Path outputDirectory = Files.createTempDirectory('ResourceHelperTest-ioex')
        // Return an InputStream whose read() immediately throws IOException
        InputStream failingStream = new InputStream() {
            @Override
            int read() throws IOException {
                throw new IOException('simulated read error')
            }
        }
        ResourceManager resourceManager = Mock(ResourceManager) {
            getResourceAsInputStream(_) >> failingStream
        }
        ResourceHelper helper = new ResourceHelper(log, outputDirectory.toFile(), resourceManager)

        when:
        helper.getResourceFile('some/path/resource.xml')

        then:
        thrown(org.apache.maven.plugin.MojoExecutionException)

        cleanup:
        outputDirectory.toFile().deleteDir()
    }

    void 'getResourceFile works without debug logging enabled'() {
        given:
        Log log = Mock(Log) {
            isDebugEnabled() >> false
        }
        Path outputDirectory = Files.createTempDirectory('ResourceHelperTest-no-debug')
        ResourceManager resourceManager = Mock(ResourceManager) {
            getResourceAsInputStream(_) >> new ByteArrayInputStream('nodebug'.bytes)
        }
        ResourceHelper helper = new ResourceHelper(log, outputDirectory.toFile(), resourceManager)

        when:
        File result = helper.getResourceFile('some/path/resource.txt')

        then:
        result.exists()
        Files.readString(result.toPath()) == 'nodebug'
        0 * log.debug(_)

        cleanup:
        result?.delete()
        Files.deleteIfExists(outputDirectory)
    }

}
