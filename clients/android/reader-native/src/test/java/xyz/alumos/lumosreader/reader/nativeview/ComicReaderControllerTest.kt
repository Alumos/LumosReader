package xyz.alumos.lumosreader.reader.nativeview

import org.junit.Assert.assertEquals
import org.junit.Test
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class ComicReaderControllerTest {
    @Test fun localComicEntriesFilterAndNaturallySortImages() {
        val file = File.createTempFile("lumos-cbz-", ".cbz")
        ZipOutputStream(file.outputStream()).use { zip ->
            listOf("10.png", "2.png", "cover.jpg", "notes.txt", "folder/1.webp").forEach { name ->
                zip.putNextEntry(ZipEntry(name))
                zip.write(byteArrayOf(1))
                zip.closeEntry()
            }
        }
        assertEquals(listOf("2.png", "10.png", "cover.jpg", "folder/1.webp"), localComicEntries(file))
        file.delete()
    }
}
