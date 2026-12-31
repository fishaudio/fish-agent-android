package com.fishaudio.agent

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * The guide is several pages that point at each other and at other files of
 * the repository. A heading that is renamed, or a section that moves to
 * another page, leaves links behind that open nothing, and no build notices.
 */
class DocsLinksTest {
    private val root = File(checkNotNull(System.getProperty("fishAgent.versionFile"))).parentFile

    private val pages: List<File> =
        listOf("README.md", "CONTRIBUTING.md", "RELEASING.md", "CHANGELOG.md", "example/README.md").map { File(root, it) } +
            File(root, "docs").listFiles { file -> file.isFile && file.extension == "md" }.orEmpty().sorted()

    @Test
    fun everyLinkToAFileOfTheRepositoryOpens() {
        val broken = ArrayList<String>()
        for (page in pages) {
            for (target in links(page)) {
                val file = target.substringBefore('#').let { if (it.isEmpty()) page else File(page.parentFile, it) }
                val heading = target.substringAfter('#', "")
                val where = "${page.relativeTo(root)}: $target"
                when {
                    !file.exists() -> broken += "$where (no such file)"
                    heading.isNotEmpty() && heading !in headings(file) -> broken += "$where (no such heading)"
                }
            }
        }
        assertEquals("links that open nothing", emptyList<String>(), broken)
    }

    /** A page without its code blocks, where a `#` starts a comment and a bracket is code. */
    private fun prose(page: File): List<String> {
        var code = false
        return page.readLines().filter { line ->
            val fence = line.trimStart().startsWith("```")
            if (fence) code = !code
            !code && !fence
        }
    }

    /** The targets of a page's links, without the ones that leave the repository. */
    private fun links(page: File): List<String> =
        prose(page).flatMap { line -> LINK.findAll(line).map { it.groupValues[1] } }.filterNot { SCHEME.containsMatchIn(it) }

    /** A page's headings, as GitHub names them in a link: `## The call's audio` is `#the-calls-audio`. */
    private fun headings(page: File): Set<String> =
        prose(page).mapNotNull { HEADING.find(it)?.groupValues?.get(1) }
            .map { title -> title.lowercase().filter { it.isLetterOrDigit() || it in " -_" }.trim().replace(' ', '-') }
            .toSet()

    private companion object {
        val LINK = Regex("""]\(([^)\s]+)\)""")
        val SCHEME = Regex("^[a-z]+:")
        val HEADING = Regex("""^#{1,6}\s+(.+)$""")
    }
}
