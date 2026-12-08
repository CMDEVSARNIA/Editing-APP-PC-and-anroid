package com.editforge.desktop.media

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class FfmpegInstallerTest {
    @Test fun picksTheNewestLgplWindowsReleaseBuild() {
        val names = listOf(
            "ffmpeg-master-latest-win64-gpl.zip", "ffmpeg-master-latest-win64-lgpl.zip",
            "ffmpeg-n7.1-latest-win64-gpl-7.1.zip", "ffmpeg-n7.1-latest-win64-lgpl-7.1.zip",
            "ffmpeg-n6.1-latest-win64-lgpl-6.1.zip", "ffmpeg-n7.1.1-latest-win64-lgpl-7.1.zip",
            "ffmpeg-n7.1-latest-linux64-lgpl-7.1.tar.xz", "ffmpeg-n7.1-latest-win64-lgpl-shared-7.1.zip",
        )
        assertEquals("ffmpeg-n7.1.1-latest-win64-lgpl-7.1.zip", FfmpegInstaller.pickAsset(names))
        // Never a GPL build; the rolling LGPL build if there's no numbered one.
        assertEquals("ffmpeg-master-latest-win64-lgpl.zip", FfmpegInstaller.pickAsset(listOf("ffmpeg-master-latest-win64-gpl.zip", "ffmpeg-master-latest-win64-lgpl.zip")))
        assertEquals(null, FfmpegInstaller.pickAsset(listOf("ffmpeg-n7.1-latest-win64-gpl-7.1.zip")))
    }

    @Test fun unpacksOnlyTheTwoToolsAndTheLicence() {
        val dir = Files.createTempDirectory("ef-ffinst").toFile()
        try {
            val zip = File(dir, "b.zip")
            ZipOutputStream(zip.outputStream()).use { z ->
                for ((name, body) in listOf("ffmpeg-n7.1/bin/ffmpeg.exe" to "A", "ffmpeg-n7.1/bin/ffprobe.exe" to "B", "ffmpeg-n7.1/bin/ffplay.exe" to "C",
                        "ffmpeg-n7.1/LICENSE.txt" to "L", "ffmpeg-n7.1/doc/x.html" to "D")) {
                    z.putNextEntry(ZipEntry(name)); z.write(body.toByteArray()); z.closeEntry()
                }
            }
            val out = File(dir, "ffmpeg")
            FfmpegInstaller.extract(zip, out)
            assertEquals(setOf("ffmpeg.exe", "ffprobe.exe", "FFMPEG-LICENSE.txt"), out.list()!!.toSet())
            assertEquals("A", File(out, "ffmpeg.exe").readText())
            val bad = File(dir, "bad.zip")
            ZipOutputStream(bad.outputStream()).use { z -> z.putNextEntry(ZipEntry("readme.txt")); z.closeEntry() }
            assertTrue(runCatching { FfmpegInstaller.extract(bad, File(dir, "x")) }.isFailure)
        } finally { dir.deleteRecursively() }
    }
}

class LgplFilterTest {
    @Test fun spotsGplFiltersButNotLookAlikes() {
        assertEquals(listOf("perspective"), Ffmpeg.gplFiltersIn("[0:v]scale=2:2,perspective=x0=1:sense=destination[v]"))
        assertEquals(listOf("eq", "boxblur"), Ffmpeg.gplFiltersIn("[a]eq=contrast=2[b];\n[b]boxblur=2,null[c]"))
        // geq, eq() inside expressions, file names and option values are fine.
        assertEquals(emptyList<String>(), Ffmpeg.gplFiltersIn("geq=lum='if(eq(X,0),255,0)',gblur=sigma=2,drawtext=textfile=pp.txt,lut3d=file=look.cube"))
    }
}
