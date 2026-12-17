package com.foodcam

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 版本比较：更新页靠它判断「有没有更新」，判错的方向只有两种——该提示不提示、不该提示乱提示，
 * 都会让人以为更新功能坏了，所以这里把常见的几种写法都钉住。
 */
class UpdateCheckerTest {

    @Test
    fun sameVersionIsNotNewer() {
        assertFalse(UpdateChecker.isNewer("0.1.26", "0.1.26"))
    }

    @Test
    fun patchBumpIsNewer() {
        assertTrue(UpdateChecker.isNewer("0.1.27", "0.1.26"))
    }

    @Test
    fun lowerPatchIsNotNewer() {
        assertFalse(UpdateChecker.isNewer("0.1.25", "0.1.26"))
    }

    @Test
    fun minorAndMajorBeatPatch() {
        assertTrue(UpdateChecker.isNewer("0.2.0", "0.1.99"))
        assertTrue(UpdateChecker.isNewer("1.0.0", "0.9.9"))
    }

    @Test
    fun missingSegmentsCountAsZero() {
        assertTrue(UpdateChecker.isNewer("0.2", "0.1.26"))
        assertFalse(UpdateChecker.isNewer("0.1", "0.1.26"))
    }

    @Test
    fun numericCompareNotStringCompare() {
        // 字符串比大小会把 "0.1.9" 判成比 "0.1.26" 新
        assertTrue(UpdateChecker.isNewer("0.1.26", "0.1.9"))
        assertFalse(UpdateChecker.isNewer("0.1.9", "0.1.26"))
    }

    @Test
    fun sameVersionButDifferentArtifactDigestRequiresReinstall() {
        assertTrue(
            UpdateChecker.shouldReinstallArtifact(
                releaseVersion = "0.2.3",
                currentVersion = "0.2.3",
                remoteSha256 = "abc",
                localSha256 = "def"
            )
        )
    }

    @Test
    fun sameVersionAndSameArtifactDigestDoesNotRequireReinstall() {
        assertFalse(
            UpdateChecker.shouldReinstallArtifact(
                releaseVersion = "0.2.3",
                currentVersion = "0.2.3",
                remoteSha256 = "ABC",
                localSha256 = "abc"
            )
        )
    }

    @Test
    fun newerVersionIsHandledByNormalUpdateFlowNotSameVersionReinstall() {
        assertFalse(
            UpdateChecker.shouldReinstallArtifact(
                releaseVersion = "0.2.4",
                currentVersion = "0.2.3",
                remoteSha256 = "abc",
                localSha256 = "def"
            )
        )
    }

    @Test
    fun missingDigestCannotProveOverwrittenRelease() {
        assertFalse(
            UpdateChecker.shouldReinstallArtifact(
                releaseVersion = "0.2.3",
                currentVersion = "0.2.3",
                remoteSha256 = null,
                localSha256 = "def"
            )
        )
    }

    @Test
    fun apkSourcesTryDirectGithubFirst() {
        val release = UpdateChecker.Release(
            tag = "v0.2.4",
            version = "0.2.4",
            notes = "",
            apkUrl = "https://github.com/MidasadiM/foodcam/releases/latest/download/app-debug.apk",
            apkSize = 1L,
            sha256 = "abc"
        )
        val urls = UpdateChecker.apkUrls(release)
        assertTrue(urls.first() == release.apkUrl)
        assertTrue(urls.size > 1)
        // 中转站只是把原地址拼在自己域名后，路径必须一模一样，否则拿不到同一个资产
        urls.drop(1).forEach { assertTrue(it.endsWith(release.apkUrl)) }
    }

    @Test
    fun apiSourcesTryDirectGithubFirstThenMirrors() {
        val bases = UpdateChecker.apiBaseUrls()
        assertTrue(bases.first().isEmpty())
        assertTrue(bases.drop(1).all { it.startsWith("https://") && it.endsWith("/") })
    }
}