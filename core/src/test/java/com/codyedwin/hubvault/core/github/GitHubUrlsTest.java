package com.codyedwin.hubvault.core.github;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.fail;

import org.junit.Test;

public class GitHubUrlsTest {
    @Test
    public void buildsDocumentedRestPaths() {
        GitHubUrls u = GitHubUrls.defaultApi();
        assertEquals("https://api.github.com", u.base());
        assertEquals("https://api.github.com/user/repos", u.userRepos());
        assertEquals("https://api.github.com/repos/CodyEdwin/hubvault",
                u.repo("CodyEdwin", "hubvault"));
        assertEquals("https://api.github.com/repos/CodyEdwin/hubvault/git/ref/heads/main",
                u.gitRef("CodyEdwin", "hubvault", "main"));
        assertEquals("https://api.github.com/repos/CodyEdwin/hubvault/git/ref/heads/feature/x-1",
                u.gitRef("CodyEdwin", "hubvault", "feature/x-1"));
        assertEquals("https://api.github.com/repos/CodyEdwin/hubvault/git/refs/heads/main",
                u.gitRefUpdate("CodyEdwin", "hubvault", "main"));
        assertEquals("https://api.github.com/repos/o/r/git/refs/heads/feature/x-1",
                u.gitRefUpdate("o", "r", "feature/x-1"));
        assertEquals("https://api.github.com/repos/o/r/git/refs", u.gitRefs("o", "r"));
        assertEquals("https://api.github.com/repos/o/r/git/blobs", u.gitBlobs("o", "r"));
        assertEquals("https://api.github.com/repos/o/r/git/blobs/abc",
                u.gitBlob("o", "r", "abc"));
        assertEquals("https://api.github.com/repos/o/r/git/trees/abc?recursive=1",
                u.gitTree("o", "r", "abc", true));
        assertEquals("https://api.github.com/repos/o/r/git/trees/abc",
                u.gitTree("o", "r", "abc", false));
        assertEquals("https://api.github.com/repos/o/r/git/commits",
                u.gitCommits("o", "r"));
        assertEquals("https://api.github.com/repos/o/r/git/commits/abc",
                u.gitCommit("o", "r", "abc"));
        assertEquals("https://api.github.com/repos/o/r/contents/hubvault/.hubvault",
                u.contents("o", "r", "hubvault/.hubvault"));
        assertEquals("https://api.github.com/repos/o/r/contents/dossier/caf%C3%A9.txt",
                u.contents("o", "r", "dossier/café.txt"));
        try {
            u.contents("o", "r", "a b/c");
            fail("Unsafe paths with spaces must be rejected");
        } catch (com.codyedwin.hubvault.core.layout.LayoutException expected) {
        }
    }

    @Test
    public void stripsTrailingSlashesAndEncodesSegments() {
        assertEquals("https://ghe.example.com/api/v3",
                new GitHubUrls("https://ghe.example.com/api/v3///").base());
        assertEquals("https://api.github.com/repos/a%20b/c",
                new GitHubUrls("https://api.github.com/").repo("a b", "c"));
        assertEquals("feature/caf%C3%A9-x", GitHubUrls.encodeBranch("feature/café-x"));
        assertEquals("a%2Fb", GitHubUrls.seg("a/b"));
    }

    @Test
    public void acceptsOnlyTlsExceptLoopbackTests() {
        new GitHubUrls("https://api.github.com");
        new GitHubUrls("http://127.0.0.1:8080");
        new GitHubUrls("http://localhost:9000/");
        try {
            new GitHubUrls("http://api.github.com");
            fail("Plain HTTP to a remote host must be rejected");
        } catch (IllegalArgumentException expected) {
        }
        try {
            new GitHubUrls(null);
            fail();
        } catch (IllegalArgumentException expected) {
        }
        try {
            GitHubUrls.defaultApi().gitRef("o", "r", "../main");
            fail();
        } catch (IllegalArgumentException expected) {
        }
        try {
            GitHubUrls.defaultApi().gitRef("o", "r", "");
            fail();
        } catch (IllegalArgumentException expected) {
        }
    }
}
