/*
 * SPDX-License-Identifier: Apache-2.0
 * See LICENSE file for details.
 *
 * Copyright 2005-2026 the original author or authors.
 */
package org.codehaus.mojo.spotbugs

/** Resolves the Java executable for the running JVM, including when hosted by an IDE. */
final class JavaExecutable {

    private JavaExecutable() {
    }

    static String current() {
        String executable = File.separatorChar == ('\\' as char) ? 'java.exe' : 'java'
        return new File(System.getProperty('java.home'), "bin/${executable}").absolutePath
    }
}
