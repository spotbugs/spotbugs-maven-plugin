/*
 * SPDX-License-Identifier: Apache-2.0
 * See LICENSE file for details.
 *
 * Copyright 2005-2026 the original author or authors.
 */
package org.codehaus.mojo.spotbugs

import groovy.xml.XmlSlurper

import org.apache.maven.api.plugin.testing.InjectMojo
import org.apache.maven.api.plugin.testing.MojoParameter
import org.apache.maven.api.plugin.testing.MojoTest
import org.apache.maven.doxia.module.xhtml5.Xhtml5SinkFactory
import org.apache.maven.execution.DefaultMavenExecutionRequest
import org.apache.maven.execution.MavenSession
import org.apache.maven.model.Build
import org.apache.maven.model.Reporting
import org.apache.maven.plugin.MojoExecutionException
import org.apache.maven.plugin.logging.Log
import org.apache.maven.project.MavenProject
import org.apache.maven.reporting.AbstractMavenReport
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

import static org.apache.maven.api.plugin.testing.MojoExtension.setVariableValueToObject
import static org.junit.jupiter.api.Assertions.assertEquals
import static org.junit.jupiter.api.Assertions.assertFalse
import static org.junit.jupiter.api.Assertions.assertThrows
import static org.junit.jupiter.api.Assertions.assertTrue
import static org.mockito.Mockito.mock
import static org.mockito.Mockito.when

/** Exercises both report goals through Maven's reporting API with a real Doxia sink. */
@MojoTest
class ReportMojoHarnessTest {

    private static final String POM = 'src/test/resources/unit/report-mojo/pom.xml'
    private static final String FINDINGS = '''<BugCollection>
        <Project/>
        <BugInstance type="NP_NULL_ON_SOME_PATH" priority="1" category="CORRECTNESS">
            <LongMessage>Possible null dereference</LongMessage>
            <Class classname="example.Foo" primary="true"/>
            <SourceLine classname="example.Foo" sourcepath="example/Foo.java" start="10" end="12"/>
        </BugInstance>
        <Errors errors="0" missingClasses="0"/>
        <FindBugsSummary total_classes="2" total_bugs="1">
            <PackageStats>
                <ClassStats class="example.Foo" bugs="1"/>
                <ClassStats class="example.Clean" bugs="0"/>
            </PackageStats>
        </FindBugsSummary>
    </BugCollection>'''

    @TempDir
    File tempDir

    @Test
    @InjectMojo(goal = 'spotbugs', pom = POM)
    void siteLinksToTestSourcesAndWritesXDoc(SpotBugsMojo mojo) {
        prepareReport(mojo, ['clean', 'site'])
        File source = new File(tempDir, 'src/test/java/example/Foo.java')
        source.parentFile.mkdirs()
        source.createNewFile()
        mojo.xrefLocation.mkdirs()
        enableDebug(mojo)

        String html = render(mojo)

        assertTrue(html.contains('Possible null dereference'))
        assertTrue(html.contains('xref-test/example/Foo.html#L10'))
        assertTrue(html.contains('10-12'))
        assertFalse(html.contains('example.Clean'))
        def xdoc = new XmlSlurper().parse(new File(mojo.xmlOutputDirectory, 'spotbugs.xml'))
        assertEquals('high', xdoc.@threshold.text())
        assertEquals('max', xdoc.@effort.text())
        assertEquals('example.Foo', xdoc.file.@classname.text())
        assertEquals('NP_NULL_ON_SOME_PATH', xdoc.file.BugInstance.@type.text())
        assertEquals('10', xdoc.file.BugInstance.@lineNumber.text())
        assertEquals(2, xdoc.Project.SrcDir.size())
    }

    @Test
    @InjectMojo(goal = 'spotbugs', pom = POM)
    void directGoalWritesOnlyXDoc(SpotBugsMojo mojo) {
        prepareReport(mojo, ['spotbugs:spotbugs'])
        mojo.xmlOutputDirectory.mkdirs()
        File xdoc = new File(mojo.xmlOutputDirectory, 'spotbugs.xml')
        xdoc.text = 'previous report'
        assertTrue(render(mojo).isEmpty())
        assertEquals('Possible null dereference', new XmlSlurper().parse(xdoc).file.BugInstance.@message.text())
    }

    @Test
    @InjectMojo(goal = 'spotbugs', pom = POM)
    @MojoParameter(name = 'skipEmptyReport', value = 'true')
    void mainSourceTakesPriorityOverTestSourceForJxr(SpotBugsMojo mojo) {
        prepareReport(mojo, ['site'])
        ['main', 'test'].each { String scope ->
            File source = new File(tempDir, "src/${scope}/java/example/Foo.java")
            source.parentFile.mkdirs()
            source.createNewFile()
        }
        mojo.xrefLocation.mkdirs()
        String html = render(mojo)
        assertTrue(html.contains('xref/example/Foo.html#L10'))
        assertFalse(html.contains('xref-test/'))
    }

    @Test
    @InjectMojo(goal = 'spotbugs', pom = POM)
    void missingAnalysisFileDoesNotGenerateReports(SpotBugsMojo mojo) {
        prepareReport(mojo, ['site'])
        mojo.outputSpotbugsFile = new File(tempDir, 'missing.xml')
        assertTrue(render(mojo).isEmpty())
        assertFalse(mojo.xmlOutputDirectory.exists())
    }

    @Test
    @InjectMojo(goal = 'spotbugs', pom = POM)
    @MojoParameter(name = 'xmlOutput', value = 'false')
    void siteWithoutXDocOrJxrStillRendersFindings(SpotBugsMojo mojo) {
        prepareReport(mojo, ['site'])
        String html = render(mojo)
        assertTrue(html.contains('NP_NULL_ON_SOME_PATH'))
        assertFalse(html.contains('Foo.html#L10'))
        assertFalse(mojo.xmlOutputDirectory.exists())
    }

    @Test
    @InjectMojo(goal = 'spotbugs', pom = POM)
    void rejectsUnwritableXDocDirectory(SpotBugsMojo mojo) {
        prepareReport(mojo, ['site'])
        mojo.xmlOutputDirectory = new File(mojo.outputSpotbugsFile, 'xdoc')
        def failure = assertThrows(MojoExecutionException) { render(mojo) }
        assertEquals('Cannot create xdoc output directory', failure.message)
    }

    @Test
    @InjectMojo(goal = 'spotbugs', pom = POM)
    void rejectsInvalidAnalysisDirectoryBeforeScanning(SpotBugsMojo mojo) {
        prepareReport(mojo, ['site'])
        mojo.spotbugsXmlOutputDirectory = new File(mojo.outputSpotbugsFile, 'results')
        def failure = assertThrows(MojoExecutionException) { mojo.canGenerateReport() }
        assertEquals('Cannot create xml output directory.', failure.message)
    }

    @Test
    @InjectMojo(goal = 'spotbugs-aggregate', pom = POM)
    @MojoParameter(name = 'skipEmptyReport', value = 'true')
    void aggregateRendersFindingsAndCountsCleanModules(SpotBugsAggregateMojo mojo) {
        prepareAggregate(mojo, [FINDINGS, '<BugCollection><FindBugsSummary total_classes="3"/></BugCollection>'])
        enableDebug(mojo)

        String html = render(mojo)

        assertTrue(html.contains('Possible null dereference'))
        assertFalse(html.contains('example.Clean'))
        def merged = new XmlSlurper().parse(new File(tempDir, 'findings.xml'))
        assertEquals('5', merged.FindBugsSummary.@total_classes.text())
        assertEquals('1', merged.FindBugsSummary.@total_bugs.text())
    }

    @Test
    @InjectMojo(goal = 'spotbugs-aggregate', pom = POM)
    @MojoParameter(name = 'skipEmptyReport', value = 'true')
    void emptyAggregateKeepsXmlAndSuppressesHtml(SpotBugsAggregateMojo mojo) {
        prepareAggregate(mojo, ['<BugCollection/>'])
        assertTrue(render(mojo).isEmpty())
        def merged = new XmlSlurper().parse(new File(tempDir, 'findings.xml'))
        assertEquals('0', merged.FindBugsSummary.@total_bugs.text())
    }

    @Test
    @InjectMojo(goal = 'spotbugs-aggregate', pom = POM)
    void invalidModuleDoesNotProduceAnAggregate(SpotBugsAggregateMojo mojo) {
        prepareAggregate(mojo, ['<invalid>'])
        assertTrue(render(mojo).isEmpty())
        assertFalse(new File(tempDir, 'findings.xml').exists())
    }

    @Test
    @InjectMojo(goal = 'spotbugs-aggregate', pom = POM)
    void emptyAggregateRendersSummaryByDefault(SpotBugsAggregateMojo mojo) {
        prepareAggregate(mojo, ['<BugCollection><Project><SrcDir/></Project></BugCollection>', ''])
        new File(tempDir, 'site').mkdirs()
        String html = render(mojo)
        assertTrue(html.contains('SpotBugs'))
        assertFalse(html.contains('example.Foo'))
        def merged = new XmlSlurper().parse(new File(tempDir, 'findings.xml'))
        assertEquals(0, merged.Project.SrcDir.size())
        assertEquals('0', merged.FindBugsSummary.@total_bugs.text())
    }

    private void prepareReport(SpotBugsMojo mojo, List<String> goals) {
        MavenProject project = projectIn(tempDir)
        project.model.reporting = new Reporting()
        project.addCompileSourceRoot(new File(tempDir, 'src/main/java').absolutePath)
        project.addTestCompileSourceRoot(new File(tempDir, 'src/test/java').absolutePath)
        setVariableValueToObject(mojo, 'project', project)
        mojo.session = mock(MavenSession)
        when(mojo.session.currentProject).thenReturn(project)
        when(mojo.session.request).thenReturn(new DefaultMavenExecutionRequest().setGoals(goals))
        mojo.classFilesDirectory = new File(tempDir, 'classes')
        mojo.testClassFilesDirectory = new File(tempDir, 'test-classes')
        mojo.testClassFilesDirectory.mkdirs()
        new File(mojo.testClassFilesDirectory, 'Foo.class').createNewFile()
        mojo.spotbugsXmlOutputDirectory = tempDir
        mojo.xmlOutputDirectory = new File(tempDir, 'xdoc')
        mojo.xrefLocation = new File(tempDir, 'site/xref')
        mojo.xrefTestLocation = new File(tempDir, 'site/xref-test')

        // Reuse the result of analysis as Maven does when generating the site.
        mojo.outputSpotbugsFile = new File(tempDir, mojo.spotbugsXmlOutputFilename)
        mojo.outputSpotbugsFile.text = FINDINGS
        mojo.bugCount = 1
    }

    private void prepareAggregate(SpotBugsAggregateMojo mojo, List<String> reports) {
        setVariableValueToObject(mojo, 'project', projectIn(tempDir))
        List<MavenProject> projects = []
        reports.eachWithIndex { String xml, int i ->
            File module = new File(tempDir, "module-${i}")
            module.mkdirs()
            new File(module, 'findings.xml').text = xml
            projects.add(projectIn(module))
        }
        setVariableValueToObject(mojo, 'reactorProjects', projects)
    }

    private static MavenProject projectIn(File directory) {
        new MavenProject(name: directory.name, build: new Build(directory: directory.absolutePath))
    }

    private static void enableDebug(AbstractMavenReport mojo) {
        mojo.log = mock(Log)
        when(mojo.log.isDebugEnabled()).thenReturn(true)
    }

    private String render(AbstractMavenReport mojo) {
        mojo.reportOutputDirectory = new File(tempDir, 'site')
        ByteArrayOutputStream html = new ByteArrayOutputStream()
        mojo.generate(new Xhtml5SinkFactory().createSink(html, 'UTF-8'), Locale.ENGLISH)
        return html.toString('UTF-8')
    }
}
