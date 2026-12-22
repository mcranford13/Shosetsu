package app.shosetsu.android.domain.usecases.migrate

import app.shosetsu.android.common.enums.ReadingStatus
import app.shosetsu.android.domain.model.local.ChapterEntity
import app.shosetsu.android.domain.model.local.NovelCategoryEntity
import app.shosetsu.android.domain.model.local.NovelEntity
import app.shosetsu.android.domain.model.local.NovelMigrationEntity
import app.shosetsu.android.domain.model.local.NovelVoiceCastEntity
import app.shosetsu.android.domain.repository.base.IChaptersRepository
import app.shosetsu.android.domain.repository.base.IExtensionsRepository
import app.shosetsu.android.domain.repository.base.INovelCategoryRepository
import app.shosetsu.android.domain.repository.base.INovelMigrationsRepository
import app.shosetsu.android.domain.repository.base.INovelPinsRepository
import app.shosetsu.android.domain.repository.base.INovelReaderSettingsRepository
import app.shosetsu.android.domain.repository.base.INovelSettingsRepository
import app.shosetsu.android.domain.repository.base.INovelVoiceCastRepository
import app.shosetsu.android.domain.repository.base.INovelsRepository
import app.shosetsu.android.domain.usecases.SetNovelCategoriesUseCase
import app.shosetsu.android.domain.usecases.get.GetExtensionUseCase
import app.shosetsu.android.domain.usecases.get.GetRemoteNovelUseCase
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.lang.reflect.Proxy

private const val SOURCE = 1
private const val DESTINATION = 2
private const val CHAPTERS = 20

/**
 * The migration screen closes as soon as Undo is tapped, which cancels the scope the
 * undo runs in. These cancel the caller while the first chapter is being written.
 */
class MigrateNovelUseCaseTest {
	private val novels = FakeNovels()
	private val chapters = FakeChapters()
	private val categories = FakeCategories()
	private val migrations = FakeMigrations()
	private val pins = FakePins()

	private val useCase: MigrateNovelUseCase = run {
		val extensions = unused<IExtensionsRepository>()
		val getExtension = GetExtensionUseCase(extensions, unused())
		MigrateNovelUseCase(
			novels = novels,
			chapters = chapters,
			getExtension = getExtension,
			getRemoteNovel = GetRemoteNovelUseCase(novels, getExtension, chapters, unused()),
			extensions = extensions,
			categories = categories,
			setCategories = SetNovelCategoriesUseCase(categories),
			novelSettings = object : INovelSettingsRepository by unused() {
				override suspend fun get(novelID: Int) = null
			},
			readerSettings = object : INovelReaderSettingsRepository by unused() {
				override suspend fun get(novelID: Int) = null
			},
			voiceCast = object : INovelVoiceCastRepository by unused() {
				override suspend fun getAll(novelId: Int) =
					emptyList<NovelVoiceCastEntity>()
			},
			pins = pins,
			migrations = migrations,
		)
	}

	@Test
	fun undoFinishesWhenTheCallerIsCancelled() = runBlocking {
		val id = useCase.commit(SOURCE, DESTINATION)
		assertMigrated()

		cancelDuringFirstChapterWrite { useCase.undo(id) }

		assertRestored()
	}

	@Test
	fun undoFromTheNovelPageFinishesWhenTheCallerIsCancelled() = runBlocking {
		useCase.commit(SOURCE, DESTINATION)

		cancelDuringFirstChapterWrite { useCase.undoDestination(DESTINATION) }

		assertRestored()
	}

	@Test
	fun commitFinishesAndStaysUndoableWhenTheCallerIsCancelled() = runBlocking {
		cancelDuringFirstChapterWrite { useCase.commit(SOURCE, DESTINATION) }

		assertMigrated()
		useCase.undoDestination(DESTINATION)
		assertRestored()
	}

	private suspend fun cancelDuringFirstChapterWrite(block: suspend () -> Unit) =
		withTimeout(10_000) {
			val started = CompletableDeferred<Unit>()
			val resume = CompletableDeferred<Unit>()
			chapters.beforeUpdate = {
				started.complete(Unit)
				resume.await()
			}
			val job = launch(Dispatchers.IO) { block() }
			started.await()
			job.cancel()
			resume.complete(Unit)
			job.join()
			chapters.beforeUpdate = {}
		}

	private fun assertMigrated() {
		assertFalse(novels.rows.getValue(SOURCE).bookmarked)
		assertTrue(novels.rows.getValue(DESTINATION).bookmarked)
		assertEquals(CHAPTERS, chapters.readCount(DESTINATION))
		assertEquals(listOf(7), categories.idsOf(DESTINATION))
		assertEquals(emptyList<Int>(), categories.idsOf(SOURCE))
		assertEquals(1, migrations.rows.size)
	}

	private fun assertRestored() {
		assertTrue(novels.rows.getValue(SOURCE).bookmarked)
		assertFalse(novels.rows.getValue(DESTINATION).bookmarked)
		assertEquals(0, chapters.readCount(DESTINATION))
		assertEquals(emptyList<Int>(), categories.idsOf(DESTINATION))
		assertEquals(listOf(7), categories.idsOf(SOURCE))
		assertTrue(migrations.rows.isEmpty())
	}

	private class FakeNovels : INovelsRepository by unused() {
		val rows = listOf(SOURCE, DESTINATION).associateWith { id ->
			NovelEntity(
				id = id,
				url = "novel/$id",
				extensionID = id,
				title = "Novel",
				bookmarked = id == SOURCE,
			)
		}.toMutableMap()

		override suspend fun getNovel(novelID: Int) = rows[novelID]?.copy()

		override suspend fun update(novelEntity: NovelEntity) = withContext(Dispatchers.IO) {
			rows[novelEntity.id!!] = novelEntity.copy()
		}
	}

	private class FakeChapters : IChaptersRepository by unused() {
		var beforeUpdate: suspend () -> Unit = {}

		private val rows = listOf(SOURCE, DESTINATION).flatMap { novelId ->
			(1..CHAPTERS).map { number ->
				ChapterEntity(
					id = novelId * 1000 + number,
					url = "chapter/$novelId/$number",
					novelID = novelId,
					extensionID = novelId,
					title = "Chapter $number",
					releaseDate = "",
					order = number.toDouble(),
					readingStatus = if (novelId == SOURCE) ReadingStatus.READ else ReadingStatus.UNREAD,
				)
			}
		}.associateBy { it.id!! }.toMutableMap()

		fun readCount(novelId: Int) =
			rows.values.count { it.novelID == novelId && it.readingStatus == ReadingStatus.READ }

		override suspend fun getChapters(novelID: Int) =
			rows.values.filter { it.novelID == novelID }

		override suspend fun updateChapter(chapterEntity: ChapterEntity) =
			withContext(Dispatchers.IO) {
				beforeUpdate()
				rows[chapterEntity.id!!] = chapterEntity
			}
	}

	private class FakeCategories : INovelCategoryRepository by unused() {
		private val rows = mutableListOf(NovelCategoryEntity(SOURCE, 7))

		fun idsOf(novelId: Int) = rows.filter { it.novelID == novelId }.map { it.categoryID }

		override suspend fun getNovelCategoriesFromNovel(novelID: Int) =
			rows.filter { it.novelID == novelID }

		override suspend fun setNovelCategories(entities: List<NovelCategoryEntity>): Array<Long> {
			rows += entities
			return emptyArray()
		}

		override suspend fun deleteNovelCategories(novelID: Int) {
			rows.removeAll { it.novelID == novelID }
		}
	}

	private class FakePins : INovelPinsRepository by unused() {
		private val pinned = mutableSetOf<Int>()

		override suspend fun isPinned(id: Int) = id in pinned

		override suspend fun setPinned(ids: List<Int>, pinned: Boolean) {
			if (pinned) this.pinned += ids else this.pinned -= ids.toSet()
		}
	}

	private class FakeMigrations : INovelMigrationsRepository by unused() {
		val rows = mutableMapOf<Int, NovelMigrationEntity>()

		override suspend fun insert(entity: NovelMigrationEntity): Int {
			val id = rows.size + 1
			rows[id] = entity.copy(id = id)
			return id
		}

		override suspend fun get(id: Int) = rows[id]

		override suspend fun latestForDestination(novelId: Int) =
			rows.values.lastOrNull { it.toNovelId == novelId }

		override suspend fun delete(id: Int) {
			rows.remove(id)
		}
	}
}

private inline fun <reified T : Any> unused(): T =
	Proxy.newProxyInstance(T::class.java.classLoader, arrayOf(T::class.java)) { _, method, _ ->
		throw UnsupportedOperationException(method.name)
	} as T
