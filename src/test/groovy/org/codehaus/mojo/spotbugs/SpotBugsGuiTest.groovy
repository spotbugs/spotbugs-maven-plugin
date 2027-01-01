/*
 * SPDX-License-Identifier: Apache-2.0
 * See LICENSE file for details.
 *
 * Copyright 2005-2026 the original author or authors.
 */
package org.codehaus.mojo.spotbugs

import org.apache.maven.artifact.Artifact
import org.apache.maven.execution.MavenSession
import org.apache.maven.project.MavenProject
import org.apache.maven.plugin.logging.Log
import org.apache.maven.toolchain.Toolchain
import org.apache.maven.toolchain.ToolchainManager
import org.codehaus.plexus.resource.ResourceManager
import spock.lang.Isolated
import spock.lang.Specification
import spock.lang.TempDir

import java.awt.GraphicsEnvironment

/**
 * The Class SpotBugsGuiTest.
 */
@Isolated
class SpotBugsGuiTest extends Specification {

    void 'launch passes JVM and detector options before the report and relays process output'(@TempDir File dir) {
        given:
        GroovyMock(GraphicsEnvironment, global: true)
        GraphicsEnvironment.isHeadless() >> false
        GroovySpy(ProcessBuilder, global: true)
        Process child = Stub(Process) {
            getInputStream() >> new ByteArrayInputStream('diagnostic message\n'.bytes)
            waitFor() >> 2
        }
        Log log = Mock() {
            isDebugEnabled() >> true
            isInfoEnabled() >> true
        }
        MavenProject project = Stub(MavenProject) { getCompileClasspathElements() >> [] }
        MavenSession session = Stub(MavenSession) { getCurrentProject() >> project }
        Toolchain jdk = Stub(Toolchain) { findTool('java') >> 'toolchain-java' }
        File detector = new File(dir, 'extra.jar')
        detector.createNewFile()
        File report = new File(dir, 'findings.xml')
        report.createNewFile()
        File engine = new File(dir, 'engine.jar')
        Artifact core = Stub(Artifact) {
            getGroupId() >> 'com.github.spotbugs'
            getFile() >> engine
        }
        SpotBugsGui gui = new SpotBugsGui(log: log, session: session, maxHeap: 256, effort: 'Max',
            debug: true, pluginArtifacts: [core], pluginList: detector.absolutePath, resourceManager: Stub(ResourceManager),
            spotbugsXmlOutputDirectory: dir, spotbugsXmlOutputFilename: report.name)
        gui.toolchainManager = Stub(ToolchainManager) { getToolchainFromBuildContext('jdk', session) >> jdk }

        when:
        gui.execute()

        then:
        1 * _.start() >> {
            ProcessBuilder builder = delegate.mockObject.instance
            assert builder.directory() == dir
            assert builder.redirectErrorStream()
            assert builder.command() == ['toolchain-java', '-Xmx256m', '-Dfile.encoding=UTF-8',
                '-Dfindbugs.launchUI=gui2', '-cp', engine.absolutePath, 'edu.umd.cs.findbugs.LaunchAppropriateUI',
                '-effort:max', '-pluginList', new File(dir, 'spotbugs/extra.jar').absolutePath, report.absolutePath]
            child
        }
        1 * log.info('diagnostic message')
        1 * log.error('SpotBugs GUI exited with code: 2')
    }

    void 'launch without a previous report uses the running JDK and no detector options'(@TempDir File dir) {
        given:
        GroovyMock(GraphicsEnvironment, global: true)
        GraphicsEnvironment.isHeadless() >> false
        GroovySpy(ProcessBuilder, global: true)
        Process child = Stub(Process) {
            getInputStream() >> new ByteArrayInputStream('started\n'.bytes)
            waitFor() >> 0
        }
        Log log = Mock()
        String originalJavaHome = System.getProperty('java.home')
        File javaHome = new File(dir, 'jdk')
        System.setProperty('java.home', javaHome.absolutePath)
        MavenProject project = Stub(MavenProject) { getCompileClasspathElements() >> [] }
        MavenSession session = Stub(MavenSession) { getCurrentProject() >> project }
        SpotBugsGui gui = new SpotBugsGui(log: log, session: session, maxHeap: 512, effort: 'Default',
            pluginArtifacts: [], spotbugsXmlOutputDirectory: dir, spotbugsXmlOutputFilename: 'missing.xml')
        if (hasToolchain) {
            Toolchain jdk = Stub(Toolchain) { findTool('java') >> null }
            gui.toolchainManager = Stub(ToolchainManager) { getToolchainFromBuildContext('jdk', session) >> jdk }
        }

        when:
        gui.execute()

        then:
        1 * _.start() >> {
            List<String> command = delegate.mockObject.instance.command()
            String javaName = File.separatorChar == ('\\' as char) ? 'java.exe' : 'java'
            assert command.first() == new File(javaHome, "bin/${javaName}").absolutePath
            assert command.takeRight(2) == ['edu.umd.cs.findbugs.LaunchAppropriateUI', '-effort:default']
            child
        }
        0 * log.error(_)
        0 * log.info(_)

        cleanup:
        System.setProperty('java.home', originalJavaHome)

        where:
        hasToolchain << [true, false]
    }

    void 'headless mode reports #expectedEncoding and skips the GUI'() {
        given:
        GroovyMock(GraphicsEnvironment, global: true)
        GraphicsEnvironment.isHeadless() >> true
        Log log = Mock() { isInfoEnabled() >> true }
        MavenProject project = Stub(MavenProject) { getCompileClasspathElements() >> [] }
        MavenSession session = Stub(MavenSession) { getCurrentProject() >> project }
        SpotBugsGui gui = new SpotBugsGui(log: log, session: session, encoding: encoding)

        when:
        gui.execute()

        then:
        1 * log.info('File Encoding is ' + expectedEncoding)
        1 * log.warn('Skipping SpotBugs GUI launch in headless environment')

        where:
        encoding     | expectedEncoding
        'ISO-8859-1' | 'ISO-8859-1'
        null         | 'UTF-8'
    }
}
