package com.jameslovallo.updates.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class RepoInputTest {

    @Test
    fun parsesPlainRepoAndGithubUrls() {
        assertEquals("owner/app", RepoInput.parse("owner/app"))
        assertEquals("owner/app", RepoInput.parse("  owner/app/  "))
        assertEquals("owner/app", RepoInput.parse("https://github.com/owner/app"))
        assertEquals("owner/app", RepoInput.parse("http://www.github.com/owner/app/"))
        assertEquals("owner/app", RepoInput.parse("github.com/owner/app.git"))
        assertEquals("owner/app", RepoInput.parse("https://github.com/owner/app/releases?tab=readme"))
        assertEquals("my-org/my_app.js", RepoInput.parse("https://github.com/my-org/my_app.js"))
    }

    @Test
    fun rejectsInputThatIsNotARepo() {
        assertNull(RepoInput.parse(""))
        assertNull(RepoInput.parse("firefox"))
        assertNull(RepoInput.parse("owner/"))
        assertNull(RepoInput.parse("/app"))
        assertNull(RepoInput.parse("owner/app/extra"))
        assertNull(RepoInput.parse("owner/app name"))
        assertNull(RepoInput.parse("../etc"))
        assertNull(RepoInput.parse("https://gitlab.com/owner/app"))
    }
}
