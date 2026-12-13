package blbl.cat3399.core.update

import blbl.cat3399.core.update.ApkUpdater.InvalidUpdateKeyException
import blbl.cat3399.core.update.ApkUpdater.NoPublishedReleaseException
import blbl.cat3399.core.update.ApkUpdater.PackageIdentity
import blbl.cat3399.core.update.ApkUpdater.UnverifiedUpdateException
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class ApkUpdaterProtocolTest {
    private val packageName = "io.github.sdy17.bilideck"
    private val sha256 = "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad"
    private val sample = JSONObject()
        .put("appId", "bilideck")
        .put("packageName", packageName)
        .put("versionName", "1.0.1")
        .put("versionCode", 1_000_100)
        .put("size", 3)
        .put("sha256", sha256)
        .put("notes", "播放优化\n搜索修复")
        .put("downloadPath", "/public/apps/bilideck/latest.apk")
        .put("updatedAt", "2026-12-13T00:00:00Z")

    private fun parsed() = ApkUpdater.parseMetadata(sample.toString())

    @Test fun onlyTheReleaseApplicationCanCheckOrInstall() {
        assertTrue(ApkUpdater.canSelfUpdate("release", false, packageName))
        assertFalse(ApkUpdater.canSelfUpdate("debug", true, packageName))
        assertFalse(ApkUpdater.canSelfUpdate("preview", false, packageName))
        assertFalse(ApkUpdater.canSelfUpdate("release", true, packageName))
        assertFalse(ApkUpdater.canSelfUpdate("release", false, "$packageName.debug"))
        assertFalse(ApkUpdater.canSelfUpdate("release", false, "$packageName.preview"))
    }

    @Test fun updateKeyIsAHeaderOnTwoFixedEndpointsAndRedirectsAreDisabled() {
        val key = "a".repeat(32)
        for (apk in listOf(true, false)) {
            val req = ApkUpdater.request(apk, key)
            val extension = if (apk) "apk" else "json"
            assertEquals("https://tv.donghub.top/public/apps/bilideck/latest.$extension", req.url.toString())
            assertEquals(key, req.header("X-App-Update-Key"))
            assertNull(req.header("Cookie"))
            assertNull(req.header("Authorization"))
            assertNull(req.url.query)
        }
        assertFalse(ApkUpdater.client.followRedirects)
        assertFalse(ApkUpdater.client.followSslRedirects)
        for (invalid in listOf("", key.uppercase(), key.drop(1), key + "a", "x".repeat(32), key + "\n")) {
            val error = assertThrows(InvalidUpdateKeyException::class.java) { ApkUpdater.request(false, invalid) }
            assertNull(error.message)
        }
    }

    @Test fun distinguishesNoPublishedApkInvalidCredentialsRedirectsAndServiceFailure() {
        ApkUpdater.checkStatus(200)
        assertThrows(NoPublishedReleaseException::class.java) { ApkUpdater.checkStatus(404) }
        assertThrows(InvalidUpdateKeyException::class.java) { ApkUpdater.checkStatus(403) }
        for (status in listOf(301, 302, 307, 308)) {
            assertThrows(UnverifiedUpdateException::class.java) { ApkUpdater.checkStatus(status) }
        }
        assertThrows(IOException::class.java) { ApkUpdater.checkStatus(503) }
        assertThrows(IOException::class.java) { ApkUpdater.checkStatus(206) }
    }

    @Test fun metadataHasNoAuthorityToRedirectOrSelectAnotherApplication() {
        for ((field, value) in listOf(
            "appId" to "other", "packageName" to "$packageName.preview",
            "downloadPath" to "https://example.org/latest.apk", "downloadPath" to "/public/apps/other/latest.apk",
            "downloadPath" to "/public/apps/bilideck/latest.apk?version=2",
            "versionCode" to 0, "versionCode" to 2_100_000_001L, "versionCode" to "123", "versionCode" to 1.5,
            "versionName" to "1.0.1\n", "size" to "3", "size" to 0, "size" to 110L * 1024 * 1024 + 1,
            "sha256" to "z".repeat(64), "sha256" to sha256.drop(1),
        )) {
            val raw = JSONObject(sample.toString()).put(field, value)
            assertThrows(field, UnverifiedUpdateException::class.java) { ApkUpdater.parseMetadata(raw.toString()) }
        }
        assertThrows(UnverifiedUpdateException::class.java) { ApkUpdater.parseMetadata("not-json") }
        assertThrows(UnverifiedUpdateException::class.java) { ApkUpdater.parseMetadata("{}") }
        sample.put("size", 110L * 1024 * 1024)
        assertEquals(110L * 1024 * 1024, parsed().size)
    }

    @Test fun onlyVersionCodeOrdersUpdatesEvenForSameNameOrNewerLookingNames() {
        val update = parsed()
        assertEquals("播放优化\n搜索修复", update.changelog)
        assertTrue(ApkUpdater.isRemoteNewer(update, 1_000_000))
        assertFalse(ApkUpdater.isRemoteNewer(update.copy(versionName = "99.8.7"), 1_000_100))
        assertFalse(ApkUpdater.isRemoteNewer(update, 1_000_200))
        assertFalse(ApkUpdater.isRemoteNewer(ApkUpdater.parseChangelog("## 99.9.9"), 1_000_000))
    }

    @Test fun streamsOnlyTheDeclaredBytesAndRejectsTruncationOrDigestChanges() {
        val update = parsed()
        val output = ByteArrayOutputStream()
        var percent: Int? = null
        ApkUpdater.copyVerified("abc".byteInputStream(), output, update) { percent = it.percent }
        assertEquals(100, percent)
        assertArrayEquals("abc".toByteArray(), output.toByteArray())
        for (body in listOf("ab", "abcd", "abz", "")) {
            output.reset()
            assertThrows(UnverifiedUpdateException::class.java) {
                ApkUpdater.copyVerified(body.byteInputStream(), output, update) {}
            }
            assertTrue(output.size() <= update.size)
        }
    }

    @Test fun retryRechecksCachedBytesAndTreatsStaleOrMissingDataAsAMiss() = runBlocking {
        val file = File.createTempFile("update-test-", ".apk")
        try {
            val update = parsed()
            file.writeText("abc")
            assertTrue(ApkUpdater.matchesCachedBytes(file, update))
            assertFalse(ApkUpdater.matchesCachedBytes(file, update.copy(sha256 = "f".repeat(64))))
            assertFalse(ApkUpdater.matchesCachedBytes(file, update.copy(size = 4)))
            file.writeText("abz")
            assertFalse(ApkUpdater.matchesCachedBytes(file, update))
            assertTrue(file.delete())
            assertFalse(ApkUpdater.matchesCachedBytes(file, update))
        } finally {
            file.delete()
        }
    }

    @Test fun archiveSignerQueriesSupportAndroidNineWithoutSkippingCertificateChecks() {
        assertEquals(64, ApkUpdater.signatureQueryFlags(21))
        assertEquals(64, ApkUpdater.signatureQueryFlags(27))
        for (sdk in listOf(28, 29, 30, 33, 34, 36)) {
            assertEquals(134217728 or 64, ApkUpdater.signatureQueryFlags(sdk))
        }
        assertEquals(listOf("current-a", "current-b"),
            ApkUpdater.preferredSigners(listOf("current-a", "current-b"), listOf("past")))
        assertEquals(listOf("legacy-a", "legacy-b"),
            ApkUpdater.preferredSigners(emptyList(), listOf("legacy-a", "legacy-b")))
        val missing = ApkUpdater.preferredSigners(emptyList<String>(), emptyList()).toSet()
        val installed = PackageIdentity(packageName, "1.0.1", 1_000_100L, setOf("trusted"), false)
        val update = parsed().copy(versionName = "1.0.2", versionCode = 1_000_200)
        for (certs in listOf(missing, setOf("other"), setOf("trusted", "other"))) {
            assertThrows(UnverifiedUpdateException::class.java) {
                ApkUpdater.verifyIdentity(installed,
                    installed.copy(versionName = "1.0.2", versionCode = 1_000_200L, signers = certs), update)
            }
        }
    }

    @Test fun installationRequiresExactIdentityAndCompleteSignerSet() {
        val installed = PackageIdentity(packageName, "1.0.0", 1_000_000L, setOf("first", "second"), false)
        val apk = installed.copy(versionName = "1.0.1", versionCode = 1_000_100L)
        val update = parsed()
        ApkUpdater.verifyIdentity(installed, apk, update)
        for (bad in listOf(
            apk.copy(packageName = "other"), apk.copy(versionName = "1.1.0"),
            apk.copy(versionCode = 1_000_200L), apk.copy(debuggable = true),
            apk.copy(signers = emptySet()), apk.copy(signers = setOf("first")),
            apk.copy(signers = setOf("first", "other")),
        )) {
            assertThrows(UnverifiedUpdateException::class.java) { ApkUpdater.verifyIdentity(installed, bad, update) }
        }
        assertThrows(UnverifiedUpdateException::class.java) { ApkUpdater.verifyIdentity(apk, apk, update) }
        assertThrows(UnverifiedUpdateException::class.java) {
            ApkUpdater.verifyIdentity(installed.copy(signers = emptySet()), apk.copy(signers = emptySet()), update)
        }
    }
}
