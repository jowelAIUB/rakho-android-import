package app.rakho

import android.content.ClipData
import android.content.Intent
import android.net.Uri
import androidx.test.core.app.ApplicationProvider
import app.rakho.ui.importer.SharedClipStore
import app.rakho.ui.importer.SharedClips
import com.google.common.truth.Truth.assertThat
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import java.io.ByteArrayInputStream
import java.io.File

/** Issue #103: "Share to Rakho" reads only shared video files, and keeps its own copy. */
@RunWith(RobolectricTestRunner::class)
class SharedClipsTest {
    private val context = ApplicationProvider.getApplicationContext<android.content.Context>()
    private val a = Uri.parse("content://com.whatsapp.provider.media/item/1")
    private val b = Uri.parse("content://media/external/video/media/2")

    @Test
    fun `one shared video`() {
        val intent = Intent(Intent.ACTION_SEND).setType("video/mp4").putExtra(Intent.EXTRA_STREAM, a)
        assertThat(SharedClips.urisFrom(intent)).containsExactly(a)
    }

    @Test
    fun `several shared videos keep their order without duplicates`() {
        val intent = Intent(Intent.ACTION_SEND_MULTIPLE).setType("video/*").putParcelableArrayListExtra(Intent.EXTRA_STREAM, arrayListOf(b, a, b))
        assertThat(SharedClips.urisFrom(intent)).containsExactly(b, a).inOrder()
    }

    @Test
    fun `a sender that only fills ClipData still works`() {
        val intent = Intent(Intent.ACTION_SEND).setType("video/mp4").apply { clipData = ClipData.newRawUri("clip", a) }
        assertThat(SharedClips.urisFrom(intent)).containsExactly(a)
    }

    @Test
    fun `file paths, links and other intents are refused`() {
        val file = Intent(Intent.ACTION_SEND).setType("video/mp4").putExtra(Intent.EXTRA_STREAM, Uri.fromFile(File("/sdcard/x.mp4")))
        val link = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, "https://www.facebook.com/reel/1")
        assertThat(SharedClips.urisFrom(file)).isEmpty()
        assertThat(SharedClips.urisFrom(link)).isEmpty()
        assertThat(SharedClips.urisFrom(Intent(Intent.ACTION_MAIN))).isEmpty()
        assertThat(SharedClips.urisFrom(null)).isEmpty()
    }

    private fun store(free: Long, size: Long?) =
        SharedClipStore(context, File(context.filesDir, "shared-test").apply { deleteRecursively() }, freeBytes = { free }, sizeOf = { size })

    @Test
    fun `a shared video is copied into Rakho's own storage`() {
        val bytes = ByteArray(4096) { it.toByte() }
        shadowOf(context.contentResolver).registerInputStream(a, ByteArrayInputStream(bytes))
        val result = store(free = 10L shl 30, size = 4096).copy(a)
        val copied = (result as SharedClipStore.Result.Copied).uri
        assertThat(copied.scheme).isEqualTo("file")
        assertThat(copied.path).startsWith(context.filesDir.path)
        assertThat(File(copied.path!!).readBytes()).isEqualTo(bytes)
    }

    @Test
    fun `a copy that would nearly fill the phone is refused before writing`() {
        shadowOf(context.contentResolver).registerInputStream(a, ByteArrayInputStream(ByteArray(10)))
        val dir = File(context.filesDir, "shared-test")
        val result = store(free = SharedClipStore.RESERVE_BYTES + 100, size = 1_000).copy(a)
        assertThat(result).isEqualTo(SharedClipStore.Result.NoSpace)
        assertThat(dir.listFiles().orEmpty()).isEmpty()
    }

    @Test
    fun `an unreadable or empty share leaves nothing behind`() {
        val dir = File(context.filesDir, "shared-test")
        assertThat(store(free = 10L shl 30, size = null).copy(Uri.parse("content://gone/1"))).isEqualTo(SharedClipStore.Result.Unreadable)
        shadowOf(context.contentResolver).registerInputStream(b, ByteArrayInputStream(ByteArray(0)))
        assertThat(store(free = 10L shl 30, size = null).copy(b)).isEqualTo(SharedClipStore.Result.Unreadable)
        assertThat(dir.listFiles().orEmpty()).isEmpty()
    }
}
