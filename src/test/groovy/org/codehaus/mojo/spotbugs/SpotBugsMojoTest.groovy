/*
 * SPDX-License-Identifier: Apache-2.0
 * See LICENSE file for details.
 *
 * Copyright 2005-2026 the original author or authors.
 */
package org.codehaus.mojo.spotbugs

import groovy.json.JsonSlurper
import groovy.xml.XmlSlurper

import java.lang.reflect.Field
import java.lang.reflect.Method
import java.util.jar.JarEntry
import java.util.jar.JarOutputStream

import org.apache.maven.artifact.Artifact
import org.apache.maven.execution.MavenExecutionRequest
import org.apache.maven.execution.MavenSession
import org.apache.maven.model.Model
import org.apache.maven.model.Plugin
import org.apache.maven.model.ReportPlugin
import org.apache.maven.model.Reporting
import org.apache.maven.plugin.AbstractMojo
import org.apache.maven.plugin.MojoExecution
import org.apache.maven.plugin.logging.Log
import org.apache.maven.project.MavenProject
import org.codehaus.plexus.resource.DefaultResourceManager
import org.codehaus.plexus.resource.loader.FileResourceLoader
import org.codehaus.plexus.resource.loader.URLResourceLoader

import spock.lang.Specification
import spock.lang.TempDir

/**
 * The Class SpotBugsMojoTest.
 */
class SpotBugsMojoTest extends Specification {

    /** The temp dir. */
    @TempDir
    File tempDir

    void 'should extend AbstractMojo'() {
        expect:
        AbstractMojo.isAssignableFrom(SpotBugsMojo)
    }

    void 'should skip generate report'() {
        given:
        Log log = Mock(Log) {
            isDebugEnabled() >> true
        }
        MojoExecution mojoExecution = Mock(MojoExecution)
        Plugin plugin = Mock(Plugin)
        SpotBugsMojo mojo = new SpotBugsMojo()
        mojo.skip = true
        mojo.log = log
        mojo.mojoExecution = mojoExecution

        // Set plugin in mojoExecution
        mojoExecution.getPlugin() >> plugin

        when:
        mojo.execute()

        then:
        1 * log.info('Spotbugs plugin skipped')
    }

    void 'containsJdkClasses returns true for a JAR with java.* classes'() {
        given:
        SpotBugsMojo mojo = new SpotBugsMojo()
        mojo.log = Mock(Log)

        File jarWithJdkClasses = new File(tempDir, 'fake-jdk-api.jar')
        new JarOutputStream(new FileOutputStream(jarWithJdkClasses)).withCloseable { jos ->
            // Add a class file under java/lang/ to simulate a JavaCard-style API JAR
            jos.putNextEntry(new JarEntry('java/lang/Object.class'))
            Object.class.getResourceAsStream('/java/lang/Object.class').withCloseable { is ->
                jos.write(is.readAllBytes())
            }
            jos.closeEntry()
        }

        when:
        Method method = SpotBugsMojo.class.getDeclaredMethod('containsJdkClasses', String.class)
        method.setAccessible(true)
        boolean result = method.invoke(mojo, jarWithJdkClasses.absolutePath)

        then:
        result == true
    }

    void 'containsJdkClasses returns false for a JAR without java.* classes'() {
        given:
        SpotBugsMojo mojo = new SpotBugsMojo()
        mojo.log = Mock(Log)

        File regularJar = new File(tempDir, 'regular-lib.jar')
        new JarOutputStream(new FileOutputStream(regularJar)).withCloseable { jos ->
            jos.putNextEntry(new JarEntry('com/example/SomeClass.class'))
            jos.write([0xCA, 0xFE, 0xBA, 0xBE] as byte[]) // minimal class-file magic bytes
            jos.closeEntry()
        }

        when:
        Method method = SpotBugsMojo.class.getDeclaredMethod('containsJdkClasses', String.class)
        method.setAccessible(true)
        boolean result = method.invoke(mojo, regularJar.absolutePath)

        then:
        result == false
    }

    void 'containsJdkClasses returns false for a directory or a missing jar'() {
        given:
        SpotBugsMojo mojo = new SpotBugsMojo()
        mojo.log = Mock(Log)

        File classesDir = new File(tempDir, 'target/classes')
        classesDir.mkdirs()

        when:
        Method method = SpotBugsMojo.class.getDeclaredMethod('containsJdkClasses', String.class)
        method.setAccessible(true)
        boolean directory = method.invoke(mojo, classesDir.absolutePath)
        boolean missingJar = method.invoke(mojo, new File(classesDir, 'missing.jar').absolutePath)

        then:
        !directory
        !missingJar
    }

    // -------------------------------------------------------------------------
    // canGenerateReport() – skip / no class directory paths
    // -------------------------------------------------------------------------

    /** The cannot gen but must gen report gap warn msg. */
    static final String CANNOT_GEN_BUT_MUST_GEN_REPORT_GAP_WARN_MSG = "No files found to generate report on. Check if compile phase has been run."

    void 'canGenerateReport returns false when skip=true'() {
        given:
        Log log = Mock(Log)
        SpotBugsMojo mojo = new SpotBugsMojo()
        mojo.skip = true
        mojo.log = log
        mojo.classFilesDirectory = new File(tempDir, 'classes')
        mojo.testClassFilesDirectory = new File(tempDir, 'test-classes')
        mojo.spotbugsXmlOutputDirectory = tempDir
        mojo.spotbugsXmlOutputFilename = 'spotbugsXml.xml'

        when:
        boolean result = mojo.canGenerateReport()

        then:
        !result
        1 * log.info('Spotbugs plugin skipped')
    }

    void 'canGenerateReport returns false and does not log a warning when packaging is pom'() {
        given:
        MavenProject project = Mock(MavenProject) {
            getPackaging() >> 'pom'
        }
        MavenSession session = Mock(MavenSession) {
            getCurrentProject() >> project
        }

        SpotBugsMojo mojo = new SpotBugsMojo()
        Log log = Mock(Log)
        mojo.log = log
        mojo.classFilesDirectory = new File(tempDir, 'classes')
        mojo.testClassFilesDirectory = new File(tempDir, 'test-classes')
        mojo.spotbugsXmlOutputDirectory = tempDir
        mojo.spotbugsXmlOutputFilename = 'spotbugsXml.xml'
        mojo.session = session
        setField(mojo, 'project', project)

        when:
        boolean result = mojo.canGenerateReport()

        then:
        !result
        1 * log.info('Skipping execution for packaging "pom"')
        0 * log.warn(_)
    }

    void 'canGenerateReport returns false when class directory does not exist'() {
        given:
        Log log = Mock(Log)
        SpotBugsMojo mojo = new SpotBugsMojo()
        mojo.log = log
        mojo.classFilesDirectory = new File(tempDir, 'nonexistent')
        mojo.testClassFilesDirectory = new File(tempDir, 'nonexistent-tests')
        mojo.spotbugsXmlOutputDirectory = tempDir
        mojo.spotbugsXmlOutputFilename = 'spotbugsXml.xml'

        when:
        boolean result = mojo.canGenerateReport()

        then:
        !result
        1 * log.warn(CANNOT_GEN_BUT_MUST_GEN_REPORT_GAP_WARN_MSG)
    }

    void 'canGenerateReport returns false when class directory is empty and noClassOk=false'() {
        given:
        Log log = Mock(Log)
        File classesDir = new File(tempDir, 'empty-classes')
        classesDir.mkdirs()

        SpotBugsMojo mojo = new SpotBugsMojo()
        mojo.log = log
        mojo.skipEmptyReport = false
        mojo.classFilesDirectory = classesDir
        mojo.testClassFilesDirectory = new File(tempDir, 'nonexistent-tests')
        mojo.spotbugsXmlOutputDirectory = tempDir
        mojo.spotbugsXmlOutputFilename = 'spotbugsXml.xml'
        mojo.noClassOk = false

        when:
        boolean result = mojo.canGenerateReport()

        then:
        !result
        1 * log.warn(CANNOT_GEN_BUT_MUST_GEN_REPORT_GAP_WARN_MSG)
    }

    void 'site report eligibility for empty #directory with noClassOk=#allowEmpty and skipEmptyReport=#skipEmpty'() {
        given:
        SpotBugsMojo mojo = buildMinimalMojoForArgs(tempDir)
        mojo.log = Stub(Log) { isDebugEnabled() >> true }
        mojo.session.request >> Stub(MavenExecutionRequest) { getGoals() >> ['site'] }
        mojo.classFilesDirectory = new File(tempDir, 'classes')
        mojo.testClassFilesDirectory = new File(tempDir, 'test-classes')
        new File(tempDir, directory).mkdirs()
        mojo.includeTests = true
        mojo.noClassOk = allowEmpty
        mojo.skipEmptyReport = skipEmpty
        mojo.outputSpotbugsFile = new File(tempDir, 'spotbugsXml.xml')

        expect:
        mojo.canGenerateReport() == expected

        where:
        directory      | allowEmpty | skipEmpty | expected
        'classes'      | true       | false     | true
        'classes'      | true       | true      | false
        'test-classes' | true       | false     | true
        'test-classes' | false      | true      | false
    }

    void 'canGenerateReport returns false when class directory is empty and noClassOk=false and includeTests=true but test dir empty'() {
        given:
        Log log = Mock(Log)
        File classesDir = new File(tempDir, 'empty-classes')
        classesDir.mkdirs()
        File testClassesDir = new File(tempDir, 'empty-test-classes')
        testClassesDir.mkdirs()

        SpotBugsMojo mojo = new SpotBugsMojo()
        mojo.log = log
        mojo.classFilesDirectory = classesDir
        mojo.testClassFilesDirectory = testClassesDir
        mojo.spotbugsXmlOutputDirectory = tempDir
        mojo.spotbugsXmlOutputFilename = 'spotbugsXml.xml'
        mojo.noClassOk = false
        mojo.includeTests = true

        when:
        boolean result = mojo.canGenerateReport()

        then:
        !result
        1 * log.warn(CANNOT_GEN_BUT_MUST_GEN_REPORT_GAP_WARN_MSG)
    }

    void 'canGenerateReport finds nested #archive archives only when enabled'() {
        given:
        Log log = Mock(Log) { isDebugEnabled() >> false }
        File classesDir = new File(tempDir, 'classes-nested')
        classesDir.mkdirs()
        File jarFile = new File(classesDir, archive)
        new JarOutputStream(new FileOutputStream(jarFile)).withCloseable { jos ->
            jos.putNextEntry(new JarEntry('com/example/Foo.class'))
            jos.write([0xCA, 0xFE, 0xBA, 0xBE] as byte[])
            jos.closeEntry()
        }
        File xmlOutputDir = new File(tempDir, 'xmloutput-nested')
        xmlOutputDir.mkdirs()

        // Use a session with site goals so isSiteLifecycle=true and generateXDoc is NOT called
        MavenExecutionRequest request = Mock(MavenExecutionRequest) {
            getGoals() >> ['site']
        }
        MavenSession session = Mock(MavenSession) {
            getRequest() >> request
        }

        SpotBugsMojo mojo = new SpotBugsMojo()
        mojo.log = log
        mojo.session = session
        mojo.classFilesDirectory = classesDir
        mojo.testClassFilesDirectory = new File(tempDir, 'nonexistent-tests')
        mojo.spotbugsXmlOutputDirectory = xmlOutputDir
        mojo.spotbugsXmlOutputFilename = 'spotbugsXml.xml'
        mojo.nested = scanArchives
        mojo.noClassOk = false
        // Pre-set outputSpotbugsFile so executeSpotbugs is not called
        mojo.outputSpotbugsFile = new File(xmlOutputDir, 'nonexistent-spotbugsXml.xml')

        when:
        boolean result = mojo.canGenerateReport()

        then:
        result == scanArchives

        where:
        archive   | scanArchives
        'lib.jar' | true
        'lib.zip' | true
        'lib.zip' | false
    }

    void 'canGenerateReport covers site lifecycle detection via session goals'() {
        given:
        Log log = Mock(Log) { isDebugEnabled() >> false }
        MavenExecutionRequest request = Mock(MavenExecutionRequest) {
            getGoals() >> ['site']
        }
        MavenSession session = Mock(MavenSession) {
            getRequest() >> request
        }

        SpotBugsMojo mojo = new SpotBugsMojo()
        mojo.log = log
        mojo.session = session
        mojo.classFilesDirectory = new File(tempDir, 'nonexistent-classes')
        mojo.testClassFilesDirectory = new File(tempDir, 'nonexistent-tests')
        mojo.spotbugsXmlOutputDirectory = tempDir
        mojo.spotbugsXmlOutputFilename = 'spotbugsXml.xml'

        when:
        boolean result = mojo.canGenerateReport()

        then:
        // classFilesDirectory doesn't exist → canGenerate=false → logs warning
        !result
        1 * log.warn(CANNOT_GEN_BUT_MUST_GEN_REPORT_GAP_WARN_MSG)
    }

    // -------------------------------------------------------------------------
    // Accessor / metadata methods
    // -------------------------------------------------------------------------

    void 'getOutputName returns spotbugs plugin name'() {
        expect:
        new SpotBugsMojo().getOutputName() == SpotBugsInfo.PLUGIN_NAME
    }

    void 'getOutputPath returns spotbugs plugin name'() {
        expect:
        new SpotBugsMojo().getOutputPath() == SpotBugsInfo.PLUGIN_NAME
    }

    // -------------------------------------------------------------------------
    // getThresholdParameter() – threshold value mapping
    // -------------------------------------------------------------------------

    void 'getThresholdParameter returns -high for threshold High'() {
        given:
        SpotBugsMojo mojo = new SpotBugsMojo()
        mojo.log = Mock(Log) { isDebugEnabled() >> true }
        mojo.threshold = 'High'

        expect:
        mojo.getThresholdParameter() == '-high'
    }

    void 'getThresholdParameter returns -experimental for threshold Exp'() {
        given:
        SpotBugsMojo mojo = new SpotBugsMojo()
        mojo.log = Mock(Log) { isDebugEnabled() >> false }
        mojo.threshold = 'Exp'

        expect:
        mojo.getThresholdParameter() == '-experimental'
    }

    void 'getThresholdParameter returns -low for threshold Low'() {
        given:
        SpotBugsMojo mojo = new SpotBugsMojo()
        mojo.log = Mock(Log) { isDebugEnabled() >> false }
        mojo.threshold = 'Low'

        expect:
        mojo.getThresholdParameter() == '-low'
    }

    void 'getThresholdParameter returns -high for lowercase threshold high'() {
        given:
        SpotBugsMojo mojo = new SpotBugsMojo()
        mojo.log = Mock(Log) { isDebugEnabled() >> false }
        mojo.threshold = 'high'

        expect:
        mojo.getThresholdParameter() == '-high'
    }

    void 'getThresholdParameter returns -medium for unknown threshold'() {
        given:
        SpotBugsMojo mojo = new SpotBugsMojo()
        mojo.log = Mock(Log) { isDebugEnabled() >> false }
        mojo.threshold = 'Default'

        expect:
        mojo.getThresholdParameter() == '-medium'
    }

    // -------------------------------------------------------------------------
    // getName / getDescription / getOutputDirectory / setReportOutputDirectory
    // -------------------------------------------------------------------------

    void 'getName returns SpotBugs in English'() {
        expect:
        new SpotBugsMojo().getName(Locale.ENGLISH) == 'SpotBugs'
    }

    void 'getDescription returns non-empty description in English'() {
        expect:
        new SpotBugsMojo().getDescription(Locale.ENGLISH).length() > 0
    }

    void 'getOutputDirectory returns absolute path of outputDirectory'() {
        given:
        SpotBugsMojo mojo = new SpotBugsMojo()
        mojo.outputDirectory = tempDir

        expect:
        mojo.getOutputDirectory() == tempDir.absolutePath
    }

    void 'setReportOutputDirectory sets outputDirectory'() {
        given:
        SpotBugsMojo mojo = new SpotBugsMojo()
        File newDir = new File(tempDir, 'reports')

        when:
        mojo.setReportOutputDirectory(newDir)

        then:
        mojo.@outputDirectory == newDir
    }

    // -------------------------------------------------------------------------
    // isJxrPluginEnabled() – JXR plugin detection
    // -------------------------------------------------------------------------

    void 'isJxrPluginEnabled returns true when xrefLocation exists'() {
        given:
        File existingXref = new File(tempDir, 'xref')
        existingXref.mkdirs()
        SpotBugsMojo mojo = new SpotBugsMojo()
        mojo.log = Mock(Log) { isDebugEnabled() >> false }
        mojo.xrefLocation = existingXref

        expect:
        mojo.isJxrPluginEnabled() == true
    }

    void 'isJxrPluginEnabled returns false when xrefLocation missing and no report plugins'() {
        given:
        MavenProject project = Mock(MavenProject)
        Model model = Mock(Model)
        Reporting reporting = Mock(Reporting)
        MavenSession session = Mock(MavenSession)

        session.getCurrentProject() >> project
        project.getModel() >> model
        model.getReporting() >> reporting
        reporting.getPlugins() >> []

        SpotBugsMojo mojo = new SpotBugsMojo()
        mojo.log = Mock(Log) { isDebugEnabled() >> false }
        mojo.session = session
        mojo.xrefLocation = new File(tempDir, 'nonexistent-xref')

        expect:
        !mojo.isJxrPluginEnabled()
    }

    void 'isJxrPluginEnabled returns true when maven-jxr-plugin is in report plugins'() {
        given:
        ReportPlugin jxrPlugin = Mock(ReportPlugin) { getArtifactId() >> 'maven-jxr-plugin' }
        ReportPlugin otherPlugin = Mock(ReportPlugin) { getArtifactId() >> 'maven-surefire-report-plugin' }
        MavenProject project = Mock(MavenProject)
        Model model = Mock(Model)
        Reporting reporting = Mock(Reporting)
        MavenSession session = Mock(MavenSession)

        session.getCurrentProject() >> project
        project.getModel() >> model
        model.getReporting() >> reporting
        reporting.getPlugins() >> [otherPlugin, jxrPlugin]

        SpotBugsMojo mojo = new SpotBugsMojo()
        mojo.log = Mock(Log) { isDebugEnabled() >> true }
        mojo.session = session
        mojo.xrefLocation = new File(tempDir, 'nonexistent-xref')

        expect:
        mojo.isJxrPluginEnabled() == true
    }

    // -------------------------------------------------------------------------
    // getSpotbugsArgs – via reflection to cover conditional arg-building branches
    // -------------------------------------------------------------------------

    void 'getSpotbugsArgs includes basic required args for a simple configuration'() {
        given:
        SpotBugsMojo mojo = buildMinimalMojoForArgs(tempDir)
        File htmlFile = new File(tempDir, 'spotbugs.html')
        File xmlFile  = new File(tempDir, 'spotbugsTemp.xml')
        File sarifFile = new File(tempDir, 'spotbugsTempSarif.json')

        when:
        List<String> args = invokeGetSpotbugsArgs(mojo, htmlFile, xmlFile, sarifFile, null)

        then:
        // Must always include xml output and project name
        args.contains('-xml:withMessages=' + xmlFile.absolutePath)
        args.contains('-projectName')
        args.contains('test-project')
        // Must include effort and threshold parameters
        args.any { it.startsWith('-effort:') }
        args.contains('-medium')
        // nested:false when nested not enabled
        args.contains('-nested:false')
    }

    void 'getSpotbugsArgs includes -html arg when htmlOutput is true'() {
        given:
        SpotBugsMojo mojo = buildMinimalMojoForArgs(tempDir)
        mojo.htmlOutput = true
        File htmlFile = new File(tempDir, 'spotbugs.html')
        File xmlFile  = new File(tempDir, 'spotbugsTemp.xml')
        File sarifFile = new File(tempDir, 'spotbugsTempSarif.json')

        when:
        List<String> args = invokeGetSpotbugsArgs(mojo, htmlFile, xmlFile, sarifFile, null)

        then:
        args.any { it.startsWith('-html=') }
    }

    void 'getSpotbugsArgs includes -sarif arg when sarifOutput is true'() {
        given:
        SpotBugsMojo mojo = buildMinimalMojoForArgs(tempDir)
        mojo.sarifOutput = true
        File htmlFile = new File(tempDir, 'spotbugs.html')
        File xmlFile  = new File(tempDir, 'spotbugsTemp.xml')
        File sarifFile = new File(tempDir, 'spotbugsTempSarif.json')

        when:
        List<String> args = invokeGetSpotbugsArgs(mojo, htmlFile, xmlFile, sarifFile, null)

        then:
        args.any { it.startsWith('-sarif=') }
    }

    void 'getSpotbugsArgs includes auxclasspathFromFile when auxClasspathFile is provided'() {
        given:
        SpotBugsMojo mojo = buildMinimalMojoForArgs(tempDir)
        File htmlFile = new File(tempDir, 'spotbugs.html')
        File xmlFile  = new File(tempDir, 'spotbugsTemp.xml')
        File sarifFile = new File(tempDir, 'spotbugsTempSarif.json')
        File auxFile  = new File(tempDir, 'spotbugsAuxClasspath.tmp')
        auxFile.text = '/some/dep.jar'

        when:
        List<String> args = invokeGetSpotbugsArgs(mojo, htmlFile, xmlFile, sarifFile, auxFile)

        then:
        args.contains('-auxclasspathFromFile')
        args.contains(auxFile.absolutePath)
    }

    void 'getSpotbugsArgs includes -progress when debug is true'() {
        given:
        SpotBugsMojo mojo = buildMinimalMojoForArgs(tempDir)
        mojo.debug = true
        File xmlFile = new File(tempDir, 'spotbugsTemp.xml')

        when:
        List<String> args = invokeGetSpotbugsArgs(mojo, new File(tempDir, 'x.html'), xmlFile,
            new File(tempDir, 'x.json'), null)

        then:
        args.contains('-progress')
    }

    void 'getSpotbugsArgs includes -nested:true when nested is enabled'() {
        given:
        SpotBugsMojo mojo = buildMinimalMojoForArgs(tempDir)
        mojo.nested = true
        File xmlFile = new File(tempDir, 'spotbugsTemp.xml')

        when:
        List<String> args = invokeGetSpotbugsArgs(mojo, new File(tempDir, 'x.html'), xmlFile,
            new File(tempDir, 'x.json'), null)

        then:
        args.contains('-nested:true')
        !args.contains('-nested:false')
    }

    void 'getSpotbugsArgs includes visitors when set'() {
        given:
        SpotBugsMojo mojo = buildMinimalMojoForArgs(tempDir)
        mojo.visitors = 'FindNullDeref,FindDeadLocalStores'
        File xmlFile = new File(tempDir, 'spotbugsTemp.xml')

        when:
        List<String> args = invokeGetSpotbugsArgs(mojo, new File(tempDir, 'x.html'), xmlFile,
            new File(tempDir, 'x.json'), null)

        then:
        args.contains('-visitors')
        args.contains('FindNullDeref,FindDeadLocalStores')
    }

    void 'getSpotbugsArgs includes omitVisitors when set'() {
        given:
        SpotBugsMojo mojo = buildMinimalMojoForArgs(tempDir)
        mojo.omitVisitors = 'FindBugs'
        File xmlFile = new File(tempDir, 'spotbugsTemp.xml')

        when:
        List<String> args = invokeGetSpotbugsArgs(mojo, new File(tempDir, 'x.html'), xmlFile,
            new File(tempDir, 'x.json'), null)

        then:
        args.contains('-omitVisitors')
        args.contains('FindBugs')
    }

    void 'getSpotbugsArgs includes chooseVisitors when set'() {
        given:
        SpotBugsMojo mojo = buildMinimalMojoForArgs(tempDir)
        mojo.chooseVisitors = '+FindNullDeref,-FindDeadLocalStores'
        File xmlFile = new File(tempDir, 'spotbugsTemp.xml')

        when:
        List<String> args = invokeGetSpotbugsArgs(mojo, new File(tempDir, 'x.html'), xmlFile,
            new File(tempDir, 'x.json'), null)

        then:
        args.contains('-chooseVisitors')
        args.contains('+FindNullDeref,-FindDeadLocalStores')
    }

    void 'getSpotbugsArgs includes -relaxed when relaxed is true'() {
        given:
        SpotBugsMojo mojo = buildMinimalMojoForArgs(tempDir)
        mojo.relaxed = true
        File xmlFile = new File(tempDir, 'spotbugsTemp.xml')

        when:
        List<String> args = invokeGetSpotbugsArgs(mojo, new File(tempDir, 'x.html'), xmlFile,
            new File(tempDir, 'x.json'), null)

        then:
        args.contains('-relaxed')
    }

    void 'getSpotbugsArgs includes -maxRank when maxRank is set'() {
        given:
        SpotBugsMojo mojo = buildMinimalMojoForArgs(tempDir)
        mojo.maxRank = 12
        File xmlFile = new File(tempDir, 'spotbugsTemp.xml')

        when:
        List<String> args = invokeGetSpotbugsArgs(mojo, new File(tempDir, 'x.html'), xmlFile,
            new File(tempDir, 'x.json'), null)

        then:
        args.contains('-maxRank')
        args.contains('12')
    }

    void 'getSpotbugsArgs includes -noClassOk when noClassOk is true'() {
        given:
        SpotBugsMojo mojo = buildMinimalMojoForArgs(tempDir)
        mojo.noClassOk = true
        File xmlFile = new File(tempDir, 'spotbugsTemp.xml')

        when:
        List<String> args = invokeGetSpotbugsArgs(mojo, new File(tempDir, 'x.html'), xmlFile,
            new File(tempDir, 'x.json'), null)

        then:
        args.contains('-noClassOk')
    }

    void 'getSpotbugsArgs includes class directory when it exists'() {
        given:
        File classesDir = new File(tempDir, 'classes')
        classesDir.mkdirs()
        SpotBugsMojo mojo = buildMinimalMojoForArgs(tempDir)
        mojo.classFilesDirectory = classesDir
        File xmlFile = new File(tempDir, 'spotbugsTemp.xml')

        when:
        List<String> args = invokeGetSpotbugsArgs(mojo, new File(tempDir, 'x.html'), xmlFile,
            new File(tempDir, 'x.json'), null)

        then:
        args.contains(classesDir.absolutePath)
    }

    void 'getSpotbugsArgs includes test class directory when includeTests=true and dir exists'() {
        given:
        File testClassesDir = new File(tempDir, 'test-classes')
        testClassesDir.mkdirs()
        SpotBugsMojo mojo = buildMinimalMojoForArgs(tempDir)
        mojo.testClassFilesDirectory = testClassesDir
        mojo.includeTests = true
        File xmlFile = new File(tempDir, 'spotbugsTemp.xml')

        when:
        List<String> args = invokeGetSpotbugsArgs(mojo, new File(tempDir, 'x.html'), xmlFile,
            new File(tempDir, 'x.json'), null)

        then:
        args.contains(testClassesDir.absolutePath)
    }

    void 'getSpotbugsArgs copies #option filters and preserves the order of both configuration forms'() {
        given:
        SpotBugsMojo mojo = buildMinimalMojoForArgs(tempDir)
        List<File> filters = ['one.xml', 'two.xml', 'three.xml'].collect { String name ->
            File file = new File(tempDir, name)
            file.text = "<FindBugsFilter><!-- ${name} --></FindBugsFilter>"
            file
        }
        mojo."${property}" = filters[0].absolutePath + ', ' + filters[1].absolutePath
        mojo."${property}s" = [filters[2].absolutePath]

        when:
        List<String> args = invokeGetSpotbugsArgs(mojo, null, new File(tempDir, 'result.xml'), null, null)
        List<File> copies = args.findIndexValues { it == option }.collect { index ->
            new File(args[index.intValue() + 1])
        }

        then:
        copies == filters.collect { new File(mojo.spotbugsXmlOutputDirectory, it.name) }
        copies*.text == filters*.text

        where:
        property            | option
        'includeFilterFile' | '-include'
        'excludeFilterFile' | '-exclude'
        'excludeBugsFile'   | '-excludeBugs'
    }

    void 'getSpotbugsArgs expands onlyAnalyze files alongside literal class names'() {
        given:
        SpotBugsMojo mojo = buildMinimalMojoForArgs(tempDir)
        File classes = new File(tempDir, 'analysis scope.txt')
        classes.text = 'example.One\nexample.Two\n'
        mojo.onlyAnalyze = "example.First,file:${classes.absolutePath},example.Last"

        when:
        List<String> args = invokeGetSpotbugsArgs(mojo, null, new File(tempDir, 'result.xml'), null, null)

        then:
        args[args.indexOf('-onlyAnalyze') + 1] == 'example.First,example.One,example.Two,example.Last'
    }

    void 'getSpotbugsArgs passes staged preferences and detector paths to the engine'() {
        given:
        SpotBugsMojo mojo = buildMinimalMojoForArgs(tempDir)
        mojo.log = Stub(Log) { isDebugEnabled() >> true }
        File prefs = new File(tempDir, 'settings.prefs')
        prefs.text = 'effort=max'
        File detector = new File(tempDir, 'custom.jar')
        detector.createNewFile()
        mojo.userPrefs = prefs.absolutePath
        mojo.pluginList = detector.absolutePath

        when:
        List<String> args = invokeGetSpotbugsArgs(mojo, null, new File(tempDir, 'result.xml'), null, null)

        then:
        args[args.indexOf('-userPrefs') + 1] == new File(mojo.spotbugsXmlOutputDirectory, prefs.name).absolutePath
        args[args.indexOf('-pluginList') + 1] == new File(mojo.spotbugsXmlOutputDirectory, 'spotbugs/custom.jar').absolutePath
    }

    void 'getSpotbugsArgs adds test sources to the source path only when requested'() {
        given:
        File classesDir = new File(tempDir, 'classes')
        classesDir.mkdirs()
        String srcRoot = new File(tempDir, 'src/main/java').absolutePath
        String testRoot = new File(tempDir, 'src/test/java').absolutePath

        MavenProject project = Mock(MavenProject) {
            getName() >> 'test-project'
            getCompileSourceRoots() >> [srcRoot]
            getTestCompileSourceRoots() >> [testRoot]
        }
        MavenSession session = Mock(MavenSession) {
            getCurrentProject() >> project
        }

        SpotBugsMojo mojo = buildMinimalMojoForArgs(tempDir)
        mojo.classFilesDirectory = classesDir
        mojo.addSourceDirs = true
        mojo.includeTests = analyzeTests
        mojo.session = session
        // Override the project field via reflection so getSpotbugsArgs can call project.name
        setField(mojo, 'project', project)

        File xmlFile = new File(tempDir, 'spotbugsTemp.xml')

        when:
        List<String> args = invokeGetSpotbugsArgs(mojo, new File(tempDir, 'x.html'), xmlFile,
            new File(tempDir, 'x.json'), null)

        then:
        args[args.indexOf('-sourcepath') + 1] == (analyzeTests ? srcRoot + File.pathSeparator + testRoot : srcRoot)

        where:
        analyzeTests << [false, true]
    }

    void 'getSpotbugsArgs uses -high threshold parameter'() {
        given:
        SpotBugsMojo mojo = buildMinimalMojoForArgs(tempDir)
        mojo.threshold = 'High'
        File xmlFile = new File(tempDir, 'spotbugsTemp.xml')

        when:
        List<String> args = invokeGetSpotbugsArgs(mojo, new File(tempDir, 'x.html'), xmlFile,
            new File(tempDir, 'x.json'), null)

        then:
        args.contains('-high')
    }

    void 'getSpotbugsArgs uses -effort:max when effort is Max'() {
        given:
        SpotBugsMojo mojo = buildMinimalMojoForArgs(tempDir)
        mojo.effort = 'Max'
        File xmlFile = new File(tempDir, 'spotbugsTemp.xml')

        when:
        List<String> args = invokeGetSpotbugsArgs(mojo, new File(tempDir, 'x.html'), xmlFile,
            new File(tempDir, 'x.json'), null)

        then:
        args.contains('-effort:max')
    }

    // -------------------------------------------------------------------------
    // createSpotbugsAuxClasspathFile – via reflection
    // -------------------------------------------------------------------------

    void 'createSpotbugsAuxClasspathFile returns null when classpath elements are null'() {
        given:
        File classesDir = new File(tempDir, 'classes')
        classesDir.mkdirs()

        MavenProject project = Mock(MavenProject) {
            getCompileClasspathElements() >> null
        }
        org.apache.maven.model.Build build = Mock(org.apache.maven.model.Build) {
            getOutputDirectory() >> classesDir.absolutePath
            getDirectory() >> tempDir.absolutePath
        }
        project.getBuild() >> build

        MavenSession session = Mock(MavenSession) {
            getCurrentProject() >> project
        }

        SpotBugsMojo mojo = new SpotBugsMojo()
        mojo.log = Mock(Log) { isDebugEnabled() >> false }
        mojo.classFilesDirectory = classesDir
        mojo.testClassFilesDirectory = new File(tempDir, 'test-classes')
        mojo.includeTests = false
        mojo.session = session
        setField(mojo, 'project', project)

        when:
        Method method = SpotBugsMojo.class.getDeclaredMethod('createSpotbugsAuxClasspathFile')
        method.setAccessible(true)
        File result = method.invoke(mojo) as File

        then:
        result == null
    }

    void 'createSpotbugsAuxClasspathFile returns null when classpath elements are empty'() {
        given:
        File classesDir = new File(tempDir, 'classes')
        classesDir.mkdirs()

        MavenProject project = Mock(MavenProject) {
            getCompileClasspathElements() >> []
        }
        org.apache.maven.model.Build build = Mock(org.apache.maven.model.Build) {
            getOutputDirectory() >> classesDir.absolutePath
            getDirectory() >> tempDir.absolutePath
        }
        project.getBuild() >> build

        MavenSession session = Mock(MavenSession) {
            getCurrentProject() >> project
        }

        SpotBugsMojo mojo = new SpotBugsMojo()
        mojo.log = Mock(Log) { isDebugEnabled() >> false }
        mojo.classFilesDirectory = classesDir
        mojo.testClassFilesDirectory = new File(tempDir, 'test-classes')
        mojo.includeTests = false
        mojo.session = session
        setField(mojo, 'project', project)

        when:
        Method method = SpotBugsMojo.class.getDeclaredMethod('createSpotbugsAuxClasspathFile')
        method.setAccessible(true)
        File result = method.invoke(mojo) as File

        then:
        result == null
    }

    void 'no auxiliary classpath is written if all entries are being analyzed'() {
        given:
        SpotBugsMojo mojo = buildMinimalMojoForArgs(tempDir)
        mojo.classFilesDirectory.mkdirs()
        String classes = mojo.classFilesDirectory.absolutePath
        MavenProject project = mojo.session.currentProject
        project.getCompileClasspathElements() >> [classes]
        project.getBuild() >> new org.apache.maven.model.Build(outputDirectory: classes, directory: tempDir.absolutePath)

        expect:
        mojo.createSpotbugsAuxClasspathFile() == null
        !tempDir.list().any { it.startsWith('spotbugsAuxClasspath') }
    }

    void 'createSpotbugsAuxClasspathFile creates file with filtered classpath'() {
        given:
        File classesDir = new File(tempDir, 'classes')
        classesDir.mkdirs()
        File depJar = new File(tempDir, 'my-dep.jar')
        depJar.createNewFile()

        MavenProject project = Mock(MavenProject) {
            getCompileClasspathElements() >> [classesDir.absolutePath, depJar.absolutePath]
        }
        org.apache.maven.model.Build build = Mock(org.apache.maven.model.Build) {
            // outputDirectory matches classesDir → should be excluded from aux classpath
            getOutputDirectory() >> classesDir.absolutePath
            getDirectory() >> tempDir.absolutePath
        }
        project.getBuild() >> build

        MavenSession session = Mock(MavenSession) {
            getCurrentProject() >> project
        }

        SpotBugsMojo mojo = new SpotBugsMojo()
        mojo.log = Mock(Log) { isDebugEnabled() >> false }
        mojo.classFilesDirectory = classesDir
        mojo.testClassFilesDirectory = new File(tempDir, 'test-classes')
        mojo.includeTests = false
        mojo.session = session
        setField(mojo, 'project', project)

        when:
        Method method = SpotBugsMojo.class.getDeclaredMethod('createSpotbugsAuxClasspathFile')
        method.setAccessible(true)
        File result = method.invoke(mojo) as File

        then:
        result != null
        result.exists()
        // classesDir (= outputDirectory) is excluded; depJar remains
        result.text.contains(depJar.absolutePath)
        !result.text.contains(classesDir.absolutePath)

        cleanup:
        result?.delete()
    }

    void 'createSpotbugsAuxClasspathFile uses testClasspathElements when includeTests=true'() {
        given:
        File testClassesDir = new File(tempDir, 'test-classes')
        testClassesDir.mkdirs()
        File depJar = new File(tempDir, 'test-dep.jar')
        depJar.createNewFile()

        org.apache.maven.model.Build build = Mock(org.apache.maven.model.Build) {
            getOutputDirectory() >> new File(tempDir, 'classes').absolutePath
            getDirectory() >> tempDir.absolutePath
        }
        MavenProject project = Mock(MavenProject) {
            getTestClasspathElements() >> [depJar.absolutePath]
            getBuild() >> build
        }
        MavenSession session = Mock(MavenSession) {
            getCurrentProject() >> project
        }

        SpotBugsMojo mojo = new SpotBugsMojo()
        mojo.log = Mock(Log) { isDebugEnabled() >> false }
        mojo.classFilesDirectory = new File(tempDir, 'classes')
        mojo.testClassFilesDirectory = testClassesDir
        mojo.includeTests = true
        mojo.session = session
        setField(mojo, 'project', project)

        when:
        Method method = SpotBugsMojo.class.getDeclaredMethod('createSpotbugsAuxClasspathFile')
        method.setAccessible(true)
        File result = method.invoke(mojo) as File

        then:
        result != null
        result.exists()
        result.text.contains(depJar.absolutePath)

        cleanup:
        result?.delete()
    }

    void 'createSpotbugsAuxClasspathFile excludes JARs containing java.* classes'() {
        given:
        File classesDir = new File(tempDir, 'classes')
        classesDir.mkdirs()

        // Create a JAR that simulates a JavaCard-style API with java.* classes
        File jdkStyleJar = new File(tempDir, 'fake-jdk.jar')
        new java.util.jar.JarOutputStream(new FileOutputStream(jdkStyleJar)).withCloseable { jos ->
            jos.putNextEntry(new JarEntry('java/lang/Object.class'))
            jos.write(Object.class.getResourceAsStream('/java/lang/Object.class').readAllBytes())
            jos.closeEntry()
        }

        // Create a regular dep jar
        File regularJar = new File(tempDir, 'regular.jar')
        new java.util.jar.JarOutputStream(new FileOutputStream(regularJar)).withCloseable { jos ->
            jos.putNextEntry(new JarEntry('java/'))
            jos.closeEntry()
            jos.putNextEntry(new JarEntry('java/readme.txt'))
            jos.closeEntry()
            jos.putNextEntry(new JarEntry('com/example/SomeClass.class'))
            jos.write([0xCA, 0xFE, 0xBA, 0xBE] as byte[])
            jos.closeEntry()
        }

        org.apache.maven.model.Build build = Mock(org.apache.maven.model.Build) {
            getOutputDirectory() >> new File(tempDir, 'output').absolutePath
            getDirectory() >> tempDir.absolutePath
        }
        MavenProject project = Mock(MavenProject) {
            getCompileClasspathElements() >> [jdkStyleJar.absolutePath, regularJar.absolutePath]
            getBuild() >> build
        }
        MavenSession session = Mock(MavenSession) {
            getCurrentProject() >> project
        }

        SpotBugsMojo mojo = new SpotBugsMojo()
        mojo.log = Mock(Log) { isDebugEnabled() >> true }
        mojo.classFilesDirectory = classesDir
        mojo.testClassFilesDirectory = new File(tempDir, 'test-classes')
        mojo.includeTests = false
        mojo.session = session
        setField(mojo, 'project', project)

        when:
        Method method = SpotBugsMojo.class.getDeclaredMethod('createSpotbugsAuxClasspathFile')
        method.setAccessible(true)
        File result = method.invoke(mojo) as File

        then:
        result != null
        result.exists()
        // JDK-style jar must be excluded
        !result.text.contains(jdkStyleJar.absolutePath)
        // Regular jar must be present
        result.readLines() == [regularJar.absolutePath]
        1 * mojo.log.debug({ it.toString().contains('Excluding from auxClasspath') && it.toString().contains(jdkStyleJar.name) })

        cleanup:
        result?.delete()
    }

    // -------------------------------------------------------------------------
    // forceFileCreation – static helper
    // -------------------------------------------------------------------------

    void 'forceFileCreation creates file and parent directories'() {
        given:
        File target = new File(tempDir, 'nested/subdir/output.xml')

        when:
        Method method = SpotBugsMojo.class.getDeclaredMethod('forceFileCreation', File)
        method.setAccessible(true)
        method.invoke(null, target)

        then:
        target.exists()
        target.isFile()
    }

    void 'forceFileCreation replaces an existing file'() {
        given:
        File target = new File(tempDir, 'existing.xml')
        target.text = 'old content'

        when:
        Method method = SpotBugsMojo.class.getDeclaredMethod('forceFileCreation', File)
        method.setAccessible(true)
        method.invoke(null, target)

        then:
        target.exists()
        target.length() == 0
    }

    // -------------------------------------------------------------------------
    // getEffortParameter
    // -------------------------------------------------------------------------

    void 'getEffortParameter returns -effort:min for Min'() {
        given:
        SpotBugsMojo mojo = new SpotBugsMojo()
        mojo.log = Mock(Log) { isDebugEnabled() >> false }
        mojo.effort = 'Min'

        expect:
        mojo.getEffortParameter() == '-effort:min'
    }

    void 'getEffortParameter returns -effort:default for Default'() {
        given:
        SpotBugsMojo mojo = new SpotBugsMojo()
        mojo.log = Mock(Log) { isDebugEnabled() >> false }
        mojo.effort = 'Default'

        expect:
        mojo.getEffortParameter() == '-effort:default'
    }

    // -------------------------------------------------------------------------
    // executeSpotbugs() – forks and runs the real SpotBugs engine
    // -------------------------------------------------------------------------
    //
    // These tests exercise executeSpotbugs(File) via canGenerateReport or reflection. Some tests
    // use the real test classpath (SpotBugs core is a compile dependency of this module)
    // to exercise a genuine successful analysis/toolchain/timeout run, while others use an
    // empty classpath to deterministically and quickly trigger the failure / noClassOk /
    // debug-retention branches without depending on a real SpotBugs execution succeeding.

    void 'site analysis runs once and reuses the XML report on subsequent checks'() {
        given:
        File classesDir = compileBuggyClass(tempDir)
        SpotBugsMojo mojo = buildExecuteSpotbugsMojo(tempDir, classesDir, realClasspathArtifacts())
        mojo.session.request >> Stub(MavenExecutionRequest) { getGoals() >> ['site'] }
        mojo.spotbugsXmlOutputFilename = 'spotbugsXml.xml'
        File outputFile = new File(tempDir, 'spotbugsXml.xml')

        when:
        boolean eligible = mojo.canGenerateReport()

        then:
        eligible
        mojo.outputSpotbugsFile == outputFile
        outputFile.text.contains('BugInstance')
        mojo.bugCount >= 1
        mojo.errorCount == 0

        when:
        String original = outputFile.text
        mojo.pluginArtifacts = []

        then:
        mojo.canGenerateReport()
        outputFile.text == original
    }

    void 'executeSpotbugs writes HTML and project-relative SARIF paths for test sources'() {
        given:
        File classesDir = compileBuggyClass(tempDir)
        SpotBugsMojo mojo = buildExecuteSpotbugsMojo(tempDir, classesDir, realClasspathArtifacts())
        mojo.htmlOutput = true
        mojo.sarifOutput = true
        mojo.sarifFullPath = true
        mojo.log = Stub(Log) { isDebugEnabled() >> true }
        mojo.includeTests = true
        mojo.testClassFilesDirectory = classesDir
        mojo.classFilesDirectory = new File(tempDir, 'missing-main')
        mojo.sarifOutputDirectory = tempDir
        mojo.sarifOutputFilename = 'spotbugsSarif.json'
        File outputFile = new File(tempDir, 'spotbugsXml.xml')
        outputFile.text = 'stale results'

        when:
        invokeExecuteSpotbugs(mojo, outputFile)

        then:
        new File(tempDir, 'spotbugs.html').text.contains('Buggy')
        def result = new XmlSlurper().parse(outputFile)
        result.Project.SrcDir*.text().contains(new File(tempDir, 'src').absolutePath)
        def sarif = new JsonSlurper().parse(new File(tempDir, 'spotbugsSarif.json'))
        sarif.runs[0].results.any { finding ->
            finding.locations.any { it.physicalLocation.artifactLocation.uri == 'src/Buggy.java' }
        }
        !new File(tempDir, 'spotbugsTempSarif.json').exists()
    }

    void 'executeSpotbugs uses toolchain-provided java executable when available'() {
        given:
        File classesDir = compileBuggyClass(tempDir)
        SpotBugsMojo mojo = buildExecuteSpotbugsMojo(tempDir, classesDir, realClasspathArtifacts())
        String javaBin = new File(System.getProperty('java.home'), 'bin/java').absolutePath
        org.apache.maven.toolchain.Toolchain toolchain = Mock(org.apache.maven.toolchain.Toolchain) {
            findTool('java') >> javaBin
        }
        mojo.toolchainManager = Mock(org.apache.maven.toolchain.ToolchainManager) {
            getToolchainFromBuildContext('jdk', _) >> toolchain
        }
        File outputFile = new File(tempDir, 'spotbugsXml.xml')

        when:
        invokeExecuteSpotbugs(mojo, outputFile)

        then:
        outputFile.exists()
        mojo.bugCount >= 1
    }

    void 'executeSpotbugs passes custom JVM properties and preserves source-relative SARIF paths by default'() {
        given:
        File classesDir = compileBuggyClass(tempDir)
        SpotBugsMojo mojo = buildExecuteSpotbugsMojo(tempDir, classesDir, realClasspathArtifacts())
        mojo.jvmArgs = '-Dcustom.arg=true'
        mojo.log = Mock(Log) { isDebugEnabled() >> true }
        mojo.systemPropertyVariables = ['my.sys.prop': 'value']
        mojo.sarifOutput = true
        mojo.sarifOutputDirectory = tempDir
        mojo.sarifOutputFilename = 'result.sarif'
        File outputFile = new File(tempDir, 'spotbugsXml.xml')

        when:
        invokeExecuteSpotbugs(mojo, outputFile)

        then:
        outputFile.exists()
        1 * mojo.log.debug({ message ->
            String command = message.toString()
            command.startsWith('SpotBugs command:') && command.contains('-Dcustom.arg=true') && command.contains('-Dmy.sys.prop=value')
        })
        def sarif = new JsonSlurper().parse(new File(tempDir, 'result.sarif'))
        sarif.runs[0].results.any { finding ->
            finding.locations.any { it.physicalLocation.artifactLocation.uri == 'Buggy.java' }
        }
    }

    void 'executeSpotbugs throws MojoExecutionException on timeout'() {
        given:
        File classesDir = compileBuggyClass(tempDir)
        SpotBugsMojo mojo = buildExecuteSpotbugsMojo(tempDir, classesDir, realClasspathArtifacts())
        mojo.timeout = 1

        when:
        invokeExecuteSpotbugs(mojo, new File(tempDir, 'spotbugsXml.xml'))

        then:
        org.apache.maven.plugin.MojoExecutionException ex = thrown(org.apache.maven.plugin.MojoExecutionException)
        ex.message.contains('timed out')
    }

    void 'executeSpotbugs throws MojoExecutionException when SpotBugs process fails and failOnError is true'() {
        given:
        File classesDir = new File(tempDir, 'classes-broken-1')
        classesDir.mkdirs()
        SpotBugsMojo mojo = buildExecuteSpotbugsMojo(tempDir, classesDir, [])
        mojo.failOnError = true

        when:
        invokeExecuteSpotbugs(mojo, new File(tempDir, 'spotbugsXml.xml'))

        then:
        thrown(org.apache.maven.plugin.MojoExecutionException)
    }

    void 'executeSpotbugs does not throw when SpotBugs process fails and failOnError is false'() {
        given:
        File classesDir = new File(tempDir, 'classes-broken-2')
        classesDir.mkdirs()
        SpotBugsMojo mojo = buildExecuteSpotbugsMojo(tempDir, classesDir, [])
        mojo.failOnError = false
        File outputFile = new File(tempDir, 'spotbugsXml.xml')

        when:
        invokeExecuteSpotbugs(mojo, outputFile)

        then:
        noExceptionThrown()
        // xmlTempFile ends up empty (process never ran SpotBugs), and noClassOk=false,
        // so the final xml output file is never written.
        !outputFile.exists()
    }

    void 'executeSpotbugs writes minimal BugCollection xml when noClassOk=true and analysis produced no output'() {
        given:
        File classesDir = new File(tempDir, 'classes-broken-3')
        classesDir.mkdirs()
        SpotBugsMojo mojo = buildExecuteSpotbugsMojo(tempDir, classesDir, [])
        mojo.failOnError = false
        mojo.noClassOk = true
        File outputFile = new File(tempDir, 'spotbugsXml.xml')

        when:
        invokeExecuteSpotbugs(mojo, outputFile)

        then:
        outputFile.exists()
        outputFile.text.contains('<BugCollection')
    }

    void 'executeSpotbugs keeps xml temp file when debug is true'() {
        given:
        File classesDir = new File(tempDir, 'classes-broken-4')
        classesDir.mkdirs()
        SpotBugsMojo mojo = buildExecuteSpotbugsMojo(tempDir, classesDir, [])
        mojo.failOnError = false
        mojo.debug = true
        File xmlTempFile = new File(tempDir, 'spotbugsTemp.xml')

        when:
        invokeExecuteSpotbugs(mojo, new File(tempDir, 'spotbugsXml.xml'))

        then:
        xmlTempFile.exists()
    }

    void 'executeSpotbugs does not create html or sarif temp files when both outputs disabled'() {
        given:
        File classesDir = new File(tempDir, 'classes-broken-5')
        classesDir.mkdirs()
        SpotBugsMojo mojo = buildExecuteSpotbugsMojo(tempDir, classesDir, [])
        mojo.failOnError = false
        mojo.htmlOutput = false
        mojo.sarifOutput = false

        when:
        invokeExecuteSpotbugs(mojo, new File(tempDir, 'spotbugsXml.xml'))

        then:
        !new File(tempDir, 'spotbugs.html').exists()
    }

    // -------------------------------------------------------------------------
    // Helper methods
    // -------------------------------------------------------------------------

    /**
     * Builds a SpotBugsMojo wired with minimal mocks sufficient for getSpotbugsArgs to run.

     * @param baseDir the base dir
     * @return the spot bugs mojo
     */
    private SpotBugsMojo buildMinimalMojoForArgs(File baseDir) {
        File xmlOutputDir = new File(baseDir, 'spotbugs-output')
        xmlOutputDir.mkdirs()

        MavenProject project = Mock(MavenProject) {
            getName() >> 'test-project'
            getCompileSourceRoots() >> []
            getTestCompileSourceRoots() >> []
        }
        MavenSession session = Mock(MavenSession) {
            getCurrentProject() >> project
        }

        org.codehaus.plexus.resource.ResourceManager rm = Mock(org.codehaus.plexus.resource.ResourceManager)

        SpotBugsMojo mojo = new SpotBugsMojo()
        mojo.log = Mock(Log) { isDebugEnabled() >> false }
        mojo.effort = 'Default'
        mojo.threshold = 'Default'
        mojo.spotbugsXmlOutputDirectory = xmlOutputDir
        mojo.classFilesDirectory = new File(baseDir, 'nonexistent-classes')
        mojo.testClassFilesDirectory = new File(baseDir, 'nonexistent-test-classes')
        mojo.resourceManager = rm
        mojo.pluginArtifacts = []
        mojo.session = session
        mojo.plugins = null
        mojo.pluginList = null
        setField(mojo, 'project', project)

        return mojo
    }

    /**
     * Invoke get spotbugs args.
     *
     * @param mojo the mojo
     * @param htmlFile the html file
     * @param xmlFile the xml file
     * @param sarifFile the sarif file
     * @param auxFile the aux file
     * @return the list
     */
    private static List<String> invokeGetSpotbugsArgs(SpotBugsMojo mojo, File htmlFile, File xmlFile,
            File sarifFile, File auxFile) {
        Method method = SpotBugsMojo.class.getDeclaredMethod('getSpotbugsArgs',
            File, File, File, File)
        method.setAccessible(true)
        return method.invoke(mojo, htmlFile, xmlFile, sarifFile, auxFile) as List<String>
    }

    /**
     * Set field.
     *
     * @param target the target
     * @param fieldName the field name
     * @param value the value
     */
    private static void setField(Object target, String fieldName, Object value) {
        Class<?> clazz = target.getClass()
        while (clazz != null) {
            try {
                Field field = clazz.getDeclaredField(fieldName)
                field.setAccessible(true)
                field.set(target, value)
                return
            } catch (NoSuchFieldException ignored) {
                clazz = clazz.getSuperclass()
            }
        }
        throw new NoSuchFieldException("Field '${fieldName}' not found in ${target.getClass().name} hierarchy")
    }

    /**
     * Builds a SpotBugsMojo wired with minimal mocks sufficient to invoke the private
     * executeSpotbugs(File) method end-to-end (real ProcessBuilder fork).
     *
     * @param baseDir the base dir
     * @param classesDir the classes dir
     * @param pluginArtifactsList the plugin artifacts list
     * @return the spot bugs mojo
     */
    private SpotBugsMojo buildExecuteSpotbugsMojo(File baseDir, File classesDir, List<Artifact> pluginArtifactsList) {
        org.apache.maven.model.Build build = Mock(org.apache.maven.model.Build) {
            getDirectory() >> baseDir.absolutePath
        }
        MavenProject project = Mock(MavenProject) {
            getName() >> 'test-project'
            getBasedir() >> baseDir
            getResources() >> []
            getTestResources() >> []
            getCompileSourceRoots() >> [new File(baseDir, 'src/main/java').absolutePath]
            getTestCompileSourceRoots() >> [new File(baseDir, 'src').absolutePath]
            getCompileClasspathElements() >> []
            getTestClasspathElements() >> []
            getBuild() >> build
            getFile() >> new File(baseDir, 'pom.xml')
            getRemoteProjectRepositories() >> []
        }
        MavenSession session = Mock(MavenSession) {
            getExecutionRootDirectory() >> baseDir.canonicalPath
            getCurrentProject() >> project
        }

        SpotBugsMojo mojo = new SpotBugsMojo()
        mojo.log = Mock(Log) { isDebugEnabled() >> false }
        mojo.session = session
        mojo.resourceManager = new DefaultResourceManager([
            (FileResourceLoader.ID): new FileResourceLoader(),
            (URLResourceLoader.ID): new URLResourceLoader()
        ])
        mojo.pluginArtifacts = pluginArtifactsList
        mojo.classFilesDirectory = classesDir
        mojo.testClassFilesDirectory = new File(baseDir, 'nonexistent-test-classes')
        mojo.includeTests = false
        mojo.outputDirectory = baseDir
        mojo.spotbugsXmlOutputDirectory = baseDir
        mojo.effort = 'Default'
        mojo.threshold = 'Default'
        mojo.systemPropertyVariables = [:]
        mojo.maxHeap = 256
        mojo.timeout = 0
        mojo.failOnError = true
        setField(mojo, 'project', project)

        return mojo
    }

    /**
     * Builds an Artifact list mirroring the real test JVM's classpath, so the forked
     * SpotBugs process can actually locate and run edu.umd.cs.findbugs.FindBugs2
     * (SpotBugs core is a compile dependency of this module, so it is already present).
     *
     * @return the list
     */
    private List<Artifact> realClasspathArtifacts() {
        String cp = System.getProperty('java.class.path')
        return cp.split(File.pathSeparator).findAll { String path -> new File(path).exists() }.collect { String path ->
            return Mock(Artifact) {
                getFile() >> new File(path)
                // Avoid the extension-plugin auto-detection loop opening every real jar on the classpath.
                getGroupId() >> 'com.github.spotbugs'
            }
        }
    }

    /**
     * Compiles a tiny Java class containing a guaranteed, default-severity SpotBugs
     * finding (DLS_DEAD_LOCAL_STORE) into a fresh classes directory under baseDir.
     *
     * @param baseDir the base dir
     * @return the file
     */
    private static File compileBuggyClass(File baseDir) {
        File srcDir = new File(baseDir, 'src')
        srcDir.mkdirs()
        File srcFile = new File(srcDir, 'Buggy.java')
        srcFile.text = '''
            public class Buggy {
                public void bug() {
                    String s = null;
                    s.length();
                }
            }
        '''.stripIndent()

        File classesDir = new File(baseDir, 'classes')
        classesDir.mkdirs()

        javax.tools.JavaCompiler compiler = javax.tools.ToolProvider.getSystemJavaCompiler()
        javax.tools.StandardJavaFileManager fileManager = compiler.getStandardFileManager(null, null, null)
        try {
            Iterable<? extends javax.tools.JavaFileObject> units = fileManager.getJavaFileObjectsFromFiles([srcFile])
            List<String> options = ['-d', classesDir.absolutePath]
            boolean success = compiler.getTask(null, fileManager, null, options, null, units).call()
            if (!success) {
                throw new IllegalStateException('Failed to compile Buggy.java test fixture')
            }
        } finally {
            fileManager.close()
        }

        return classesDir
    }

    /**
     * Invokes the private executeSpotbugs(File) method via reflection, unwrapping and
     * rethrowing the original (possibly checked) exception rather than the reflection
     * InvocationTargetException wrapper, so Spock's thrown() works naturally.
     *
     * @param mojo the mojo
     * @param outputFile the output file
     */
    private static void invokeExecuteSpotbugs(SpotBugsMojo mojo, File outputFile) {
        Method method = SpotBugsMojo.class.getDeclaredMethod('executeSpotbugs', File)
        method.setAccessible(true)
        try {
            method.invoke(mojo, outputFile)
        } catch (java.lang.reflect.InvocationTargetException e) {
            throw e.cause
        }
    }

}

