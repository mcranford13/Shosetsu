package app.shosetsu.android.domain.repository.impl

import app.shosetsu.android.common.enums.ReadingStatus
import app.shosetsu.android.datasource.local.database.impl.DBChaptersDataSource
import app.shosetsu.android.datasource.local.file.base.IFileCachedChapterDataSource
import app.shosetsu.android.datasource.local.file.base.IFileChapterDataSource
import app.shosetsu.android.datasource.local.memory.base.IMemChaptersDataSource
import app.shosetsu.android.domain.model.database.DBChapterEntity
import app.shosetsu.android.domain.model.local.ChapterEntity
import app.shosetsu.android.providers.database.dao.ChaptersDao
import app.shosetsu.lib.Novel
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.lang.reflect.Proxy

private const val CHAPTER_ID = 1

class ChaptersRepositoryTest {
	private val dao = FakeChaptersDao()
	private val repository = ChaptersRepository(
		memorySource = FakeMemorySource(),
		cacheSource = FakeCacheSource(),
		dbSource = DBChaptersDataSource(dao),
		fileSource = FakeFileSource(),
		remoteSource = stub(),
	)

	@Test
	fun changesMadeWhileDownloadingAreKept() = runBlocking {
		val beforeFetch = repository.getChapter(CHAPTER_ID)!!

		val changed = dao.rows.getValue(CHAPTER_ID).copy(
			readingStatus = ReadingStatus.READ,
			readingPosition = 0.5,
			bookmarked = true,
		)
		dao.rows[CHAPTER_ID] = changed
		repository.saveChapterPassageToStorage(
			beforeFetch,
			Novel.ChapterType.HTML,
			"passage".encodeToByteArray(),
		)

		assertEquals(changed.copy(isSaved = true), dao.rows.getValue(CHAPTER_ID))
	}

	@Test
	fun chapterDeletedWhileDownloadingIsNotRecreated() = runBlocking {
		val beforeFetch = repository.getChapter(CHAPTER_ID)!!

		dao.rows.clear()
		repository.saveChapterPassageToStorage(
			beforeFetch,
			Novel.ChapterType.HTML,
			"passage".encodeToByteArray(),
		)

		assertTrue(dao.rows.isEmpty())
	}

	private class FakeChaptersDao : ChaptersDao by stub() {
		val rows = mutableMapOf(
			CHAPTER_ID to DBChapterEntity(
				id = CHAPTER_ID,
				url = "chapter/1",
				novelID = 1,
				extensionID = 1,
				title = "Chapter 1",
				releaseDate = "",
				order = 1.0,
			)
		)

		override suspend fun getChapter(chapterID: Int) = rows[chapterID]

		override suspend fun update(data: DBChapterEntity) {
			if (data.id in rows) rows[data.id!!] = data
		}

		override suspend fun markChapterSaved(chapterId: Int) {
			rows.computeIfPresent(chapterId) { _, row -> row.copy(isSaved = true) }
		}
	}

	private class FakeMemorySource : IMemChaptersDataSource by stub() {
		override fun saveChapterInCache(chapterID: Int, chapter: ByteArray) = Unit
	}

	private class FakeCacheSource : IFileCachedChapterDataSource by stub() {
		override fun saveChapterInCache(
			chapterID: Int,
			chapterType: Novel.ChapterType,
			passage: ByteArray,
		) = Unit
	}

	private class FakeFileSource : IFileChapterDataSource by stub() {
		override suspend fun save(
			chapterEntity: ChapterEntity,
			chapterType: Novel.ChapterType,
			passage: ByteArray,
		) = Unit
	}
}

private inline fun <reified T : Any> stub(): T =
	Proxy.newProxyInstance(T::class.java.classLoader, arrayOf(T::class.java)) { _, method, _ ->
		throw UnsupportedOperationException(method.name)
	} as T
