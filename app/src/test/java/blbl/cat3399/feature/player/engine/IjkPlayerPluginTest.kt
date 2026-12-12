package blbl.cat3399.feature.player.engine

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class IjkPlayerPluginTest {
    private val base = "/data/app/bilideck/base.apk"
    private val split = "/data/app/bilideck/split_config.arm64_v8a.apk"
    private val dir = "/data/app/bilideck/lib/arm64"

    private fun resolve(path: String?, vararg supported: String) =
        resolveBundledIjkAbi(path, dir, base, arrayOf(split), supported.toList().toTypedArray())

    @Test fun acceptsArmAndX86LibrariesInTheSignedPackage() {
        for (abi in listOf("arm64-v8a", "armeabi-v7a", "x86", "x86_64")) {
            assertEquals(abi, resolve("$base!/lib/$abi/libijkplayer.so", abi))
        }
        assertEquals("arm64-v8a", resolve("$split!/lib/arm64-v8a/libijkplayer.so", "arm64-v8a"))
        assertEquals("arm64-v8a", resolve("$dir/libijkplayer.so", "arm64-v8a"))
    }

    @Test fun respectsProcessBitnessAndExtractedArchitectureOnOlderDevices() {
        val arm32 = "/data/app/bilideck/lib/arm"
        assertEquals("armeabi-v7a", resolveBundledIjkAbi(
            "$arm32/libijkplayer.so", arm32, base, null, arrayOf("arm64-v8a", "armeabi-v7a"),
        ))
        assertNull(resolve("$dir/libijkplayer.so", "armeabi-v7a"))
        assertNull(resolve("$base!/lib/x86/libijkplayer.so", "x86_64"))
    }

    @Test fun neverFallsBackToDownloadsOtherPackagesOrSystemLibraries() {
        assertNull(resolve(null, "arm64-v8a"))
        assertNull(resolve("/data/user/0/bilideck/files/plugins/ijkplayer/arm64-v8a/libijkplayer.so", "arm64-v8a"))
        assertNull(resolve("/system/lib64/libijkplayer.so", "arm64-v8a"))
        assertNull(resolve("/other.apk!/lib/arm64-v8a/libijkplayer.so", "arm64-v8a"))
        assertNull(resolve("$base!/lib/riscv64/libijkplayer.so", "riscv64"))
    }
}
