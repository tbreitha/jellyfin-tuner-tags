package org.jellyfin.androidtv.tt

import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe

class TtUpdaterTests : FunSpec({
	fun asset(name: String) = """{"name":"$name","size":123,"browser_download_url":"https://example.com/$name"}"""

	test("installedRevOf reads the -tt.<n> suffix") {
		TtUpdater.installedRevOf("0.20.1-tt.24") shouldBe 24
		TtUpdater.installedRevOf("0.20.1") shouldBe null
		TtUpdater.installedRevOf("0.0.0-dev.1") shouldBe null
	}

	test("parseReleases picks the newest TV APK, ignores drafts and other apps") {
		val json = """[
			{"tag_name":"v2026.1208.0700-tt.26","name":"Jellyfin TT 26","draft":true,"body":"draft",
			 "assets":[${asset("jellyfin-tt-tv_0.20.1-tt.26.apk")}]},
			{"tag_name":"v2026.1207.2229-aa.18","name":"Jellyfin AA","draft":false,"body":"aa",
			 "assets":[${asset("jellyfin-AA-2.7.1-aa.18.apk")}]},
			{"tag_name":"v2026.1207.1740-tunertags28","name":"Tuner-Tags 28","draft":false,"body":"**neu**",
			 "assets":[${asset("jellyfin-tt-tv_0.20.1-tt.24.apk")},${asset("jellyfin-tt-tv_0.20.1-tt.24.apk.sha256")}]},
			{"tag_name":"v2026.1208.0650-tt.25","name":"Jellyfin TT 25","draft":false,"body":"neu 25",
			 "assets":[${asset("jellyfin-tt-tv_0.20.1-tt.25.apk")}]}
		]"""
		val update = TtUpdater.parseReleases(json)!!
		update.rev shouldBe 25
		update.version shouldBe "0.20.1-tt.25"
		update.releaseName shouldBe "Jellyfin TT 25"
		update.sha256Url shouldBe null

		val older = TtUpdater.parseReleases(json.replace("tt.25", "tt.20"))!!
		older.rev shouldBe 24
		older.sha256Url shouldBe "https://example.com/jellyfin-tt-tv_0.20.1-tt.24.apk.sha256"
	}

	test("parseReleases returns null without TV APK") {
		TtUpdater.parseReleases("[]") shouldBe null
	}
})
