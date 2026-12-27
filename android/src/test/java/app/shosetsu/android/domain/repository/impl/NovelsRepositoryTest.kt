package app.shosetsu.android.domain.repository.impl

import app.shosetsu.android.datasource.local.database.impl.DBNovelsDataSource
import app.shosetsu.android.domain.model.database.DBNovelEntity
import app.shosetsu.android.providers.database.dao.NovelsDao
import app.shosetsu.lib.Novel
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.lang.reflect.Proxy

private const val ID = 1

class NovelsRepositoryTest {
	private val dao = FakeNovelsDao()
	private val repository = NovelsRepository(DBNovelsDataSource(dao), unused(), unused())

	@Test
	fun novelAddedToLibraryDuringFetchStaysInLibrary() = runBlocking {
		dao.setBookmarked(false)
		val beforeFetch = repository.getNovel(ID)!!

		dao.setBookmarked(true)
		repository.updateNovelData(beforeFetch, info())

		assertTrue(dao.rows.getValue(ID).bookmarked)
		assertFetched()
	}

	@Test
	fun novelRemovedFromLibraryDuringFetchStaysRemoved() = runBlocking {
		dao.setBookmarked(true)
		val beforeFetch = repository.getNovel(ID)!!

		dao.setBookmarked(false)
		repository.updateNovelData(beforeFetch, info())

		assertFalse(dao.rows.getValue(ID).bookmarked)
		assertFetched()
	}

	@Test
	fun novelDeletedDuringFetchIsNotRecreated() = runBlocking {
		val beforeFetch = repository.getNovel(ID)!!

		dao.rows.clear()
		repository.updateNovelData(beforeFetch, info())

		assertTrue(dao.rows.isEmpty())
	}

	private fun info() = Novel.Info(title = "Fetched", description = "Fetched description")

	private fun assertFetched() {
		val row = dao.rows.getValue(ID)
		assertTrue(row.loaded)
		assertEquals("Fetched", row.title)
		assertEquals("Fetched description", row.description)
		assertEquals("novel/1", row.url)
	}

	private class FakeNovelsDao : NovelsDao by unused() {
		val rows = mutableMapOf(
			ID to DBNovelEntity(id = ID, url = "novel/1", extensionID = 1, title = "Listing")
		)

		fun setBookmarked(bookmarked: Boolean) {
			rows[ID] = rows.getValue(ID).copy(bookmarked = bookmarked)
		}

		override fun getNovel(novelID: Int) = rows[novelID]

		override suspend fun update(data: DBNovelEntity) {
			if (data.id in rows) rows[data.id!!] = data
		}

		// Delegation would otherwise send this to the proxy instead of the real implementation
		override suspend fun updateKeepingBookmark(entity: DBNovelEntity) =
			super<NovelsDao>.updateKeepingBookmark(entity)
	}
}

private inline fun <reified T : Any> unused(): T =
	Proxy.newProxyInstance(T::class.java.classLoader, arrayOf(T::class.java)) { _, method, _ ->
		throw UnsupportedOperationException(method.name)
	} as T
