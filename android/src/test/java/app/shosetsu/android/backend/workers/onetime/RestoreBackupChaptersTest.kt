package app.shosetsu.android.backend.workers.onetime

import app.shosetsu.android.common.enums.ReadingStatus
import app.shosetsu.android.domain.model.local.ChapterEntity
import app.shosetsu.android.domain.model.local.backup.BackupChapterEntity
import app.shosetsu.android.domain.repository.base.IChaptersRepository
import app.shosetsu.lib.Novel
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test
import java.lang.reflect.Proxy

private const val NOVEL = 7
private const val EXTENSION = 3

class RestoreBackupChaptersTest {
	private val backup = listOf(
		BackupChapterEntity(url = "/1", name = "One", rS = ReadingStatus.READ, order = 5.0),
		BackupChapterEntity(url = "/2", name = "Two", releaseDate = "today"),
	)

	@Test
	fun novelStoredWithoutChaptersReceivesTheBackupChapters() = runBlocking {
		val repository = FakeChapters(emptyList())

		repository.insertBackupChaptersIfEmpty(NOVEL, EXTENSION, backup)

		val inserted = repository.handled.single()
		assertEquals(listOf("/1", "/2"), inserted.map { it.link })
		assertEquals(listOf("One", "Two"), inserted.map { it.title })
		assertEquals(listOf(5.0, 1.0), inserted.map { it.order })
		assertEquals(listOf("", "today"), inserted.map { it.release })
	}

	@Test
	fun novelWithChaptersIsLeftAlone() = runBlocking {
		val stored = ChapterEntity(
			id = 1,
			url = "/3",
			novelID = NOVEL,
			extensionID = EXTENSION,
			title = "Three",
			releaseDate = "",
			order = 2.0,
		)
		val repository = FakeChapters(listOf(stored))

		repository.insertBackupChaptersIfEmpty(NOVEL, EXTENSION, backup)

		assertEquals(emptyList<List<Novel.Chapter>>(), repository.handled)
	}

	private class FakeChapters(
		private val stored: List<ChapterEntity>,
	) : IChaptersRepository by unused() {
		val handled = mutableListOf<List<Novel.Chapter>>()

		override suspend fun getChapters(novelID: Int) = stored

		override suspend fun handleChapters(
			novelID: Int,
			extensionID: Int,
			list: List<Novel.Chapter>,
		) {
			handled += list
		}
	}
}

private inline fun <reified T : Any> unused(): T =
	Proxy.newProxyInstance(T::class.java.classLoader, arrayOf(T::class.java)) { _, method, _ ->
		error("Unexpected call to ${method.name}")
	} as T
