// ZAVIS Relay · 2026-12-29 · AGPL-3.0
package com.mcnaveen.watchrelay

import com.mcnaveen.watchrelay.update.*
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.io.ByteArrayOutputStream

class ReleaseFeedTest {
    private val checksum = "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad"
    private val sample = Release("1.2.0", 10200, 3L, checksum)
    private fun asset() = JSONObject().put("name",sample.filename)
        .put("browser_download_url",sample.url).put("state","uploaded")
        .put("size",3).put("digest","sha256:$checksum")
    private fun release(apk: JSONObject = asset()) = JSONObject()
        .put("draft",false).put("prerelease",false).put("tag_name","v1.2.0")
        .put("assets", JSONArray().put(JSONObject().put("name","docs.zip")).put(apk))
    private fun fails(block: () -> Any?) {
        assertThrows(UpdateFailure::class.java) { block() }
    }

    @Test fun installedVersionAndDowngradeDoNotPrompt() {
        assertNull(ReleaseFeed.parse(release(),10200))
        assertNull(ReleaseFeed.parse(release(),10201))
        assertEquals(sample, ReleaseFeed.parse(release(),10100))
        assertEquals("https://github.com/luck-clover-WB/zavis-relay/releases/download/v1.2.0/ZAVIS-Relay-1.2.0.apk", sample.url)
    }

    @Test fun ignoresUnpublishedOrMalformedChannels() {
        for (field in listOf("draft","prerelease")) {
            fails { ReleaseFeed.parse(release().put(field, true),10100) }
        }
        for (tag in listOf("v1.2.0-rc1","v1.02.0","v1.2.100","../old","v9999999999999.0.0","1.2")) {
            fails { ReleaseFeed.parse(release().put("tag_name",tag),10100) }
        }
    }

    @Test fun refusesAmbiguousAndUnverifiedAssets() {
        val empty = release().put("assets", JSONArray())
        fails { ReleaseFeed.parse(empty,10100) }
        fails { ReleaseFeed.parse(release().put("assets",JSONArray().put(asset()).put(asset())), 10100) }
        for ((field,bad) in listOf(
            "digest" to "", "digest" to "sha256:abcd", "size" to -1, "size" to 128000000,
            "state" to "pending", "name" to "different.apk", "browser_download_url" to "https://other.example/test.apk",
            "browser_download_url" to sample.url.replace("https","http")
        )) fails { ReleaseFeed.parse(release(asset().put(field,bad)),10100) }
    }

    @Test fun redirectsOnlyToHttpsAssets() {
        val url = sample.url.toHttpUrl()
        val good = "https://release-assets.githubusercontent.com/releases/asset?signature=test"
        assertEquals(good,ReleaseFeed.redirect(url,good).toString())
        for (bad in listOf("https://github.com.evil.example/file.apk","http://objects.githubusercontent.com/file",
            "https://other.example@objects.githubusercontent.com/file", "https://objects.githubusercontent.com:8443/file",
            "https://release-assets.githubusercontent.com.evil.example/file","//other.example/a","/other/repo")) {
            fails { ReleaseFeed.redirect(url,bad) }
        }
    }

    @Test fun validatesEntireDownloadAndReportsProgress() {
        val out = ByteArrayOutputStream()
        val progress = mutableListOf<Int>()
        ReleaseFeed.copyChecked("abc".byteInputStream(),out,sample) { progress.add(it) }
        assertEquals("abc",out.toString("UTF-8"))
        assertEquals(100,progress.last())
        for (damaged in listOf("","ab","abd","abcd")) {
            fails { ReleaseFeed.copyChecked(damaged.byteInputStream(),null,sample) }
        }
    }

    @Test fun validatesPackageVersionMinimumSdkAndSigners() {
        val current = ApkIdentity("kr.zavis.watchrelay",10100,"1.1.0",setOf("original"),26)
        val candidate = current.copy(versionCode = 10200,versionName = "1.2.0")
        validateUpgrade(current,candidate,sample,36)
        for (bad in listOf(candidate.copy(packageName="other.app"), candidate.copy(versionCode=10201),
            candidate.copy(versionName="1.2.1"), candidate.copy(minSdk=37), current,
            candidate.copy(certificates=emptySet()),candidate.copy(certificates=setOf("unrelated")),
            candidate.copy(certificates=setOf("original","another")))) {
            fails { validateUpgrade(current,bad,sample,36) }
        }
        fails { validateUpgrade(candidate,candidate,sample,36) }
        fails { validateUpgrade(current.copy(certificates=emptySet()),candidate.copy(certificates=emptySet()),sample,36) }
    }
}
