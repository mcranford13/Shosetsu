package app.shosetsu.android.backend.workers.onetime

import android.content.Context
import android.database.sqlite.SQLiteException
import android.net.Uri
import android.util.Base64
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Restore
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.net.toUri
import androidx.work.CoroutineWorker
import androidx.work.Data
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.Operation
import androidx.work.WorkInfo
import androidx.work.WorkerParameters
import app.shosetsu.android.R
import app.shosetsu.android.backend.workers.CoroutineWorkerManager
import app.shosetsu.android.backend.workers.NotificationCapable
import app.shosetsu.android.common.NullContentResolverException
import app.shosetsu.android.common.SettingKey
import app.shosetsu.android.common.consts.LogConstants
import app.shosetsu.android.common.consts.Notifications
import app.shosetsu.android.common.consts.Notifications.ID_RESTORE
import app.shosetsu.android.common.consts.VERSION_BACKUP
import app.shosetsu.android.common.consts.WorkerTags.RESTORE_WORK_ID
import app.shosetsu.android.common.ext.addReportErrorAction
import app.shosetsu.android.common.ext.decodeSafeFromStream
import app.shosetsu.android.common.ext.getString
import app.shosetsu.android.common.ext.launchIO
import app.shosetsu.android.common.ext.logE
import app.shosetsu.android.common.ext.logI
import app.shosetsu.android.common.ext.logV
import app.shosetsu.android.common.ext.notificationBuilder
import app.shosetsu.android.common.ext.notificationManager
import app.shosetsu.android.common.ext.removeProgress
import app.shosetsu.android.common.ext.setNotOngoing
import app.shosetsu.android.common.ext.setSmallIcon
import app.shosetsu.android.common.utils.await
import app.shosetsu.android.common.utils.backupJSON
import app.shosetsu.android.domain.model.local.BackupEntity
import app.shosetsu.android.domain.model.local.GenericExtensionEntity
import app.shosetsu.android.domain.model.local.NovelCategoryEntity
import app.shosetsu.android.domain.model.local.NovelEntity
import app.shosetsu.android.domain.model.local.NovelPinEntity
import app.shosetsu.android.domain.model.local.NovelSettingEntity
import app.shosetsu.android.domain.model.local.NovelVoiceCastEntity
import app.shosetsu.android.domain.model.local.backup.BackupChapterEntity
import app.shosetsu.android.domain.model.local.backup.BackupExtensionEntity
import app.shosetsu.android.domain.model.local.backup.BackupNovelEntity
import app.shosetsu.android.domain.model.local.backup.FleshedBackupEntity
import app.shosetsu.android.domain.model.local.backup.MetaBackupEntity
import app.shosetsu.android.domain.repository.base.ChapterHistoryRepository
import app.shosetsu.android.domain.repository.base.IBackupRepository
import app.shosetsu.android.domain.repository.base.ICategoryRepository
import app.shosetsu.android.domain.repository.base.IChaptersRepository
import app.shosetsu.android.domain.repository.base.IExtensionRepoRepository
import app.shosetsu.android.domain.repository.base.IExtensionsRepository
import app.shosetsu.android.domain.repository.base.INovelCategoryRepository
import app.shosetsu.android.domain.repository.base.INovelPinsRepository
import app.shosetsu.android.domain.repository.base.INovelSettingsRepository
import app.shosetsu.android.domain.repository.base.INovelVoiceCastRepository
import app.shosetsu.android.domain.repository.base.INovelsRepository
import app.shosetsu.android.domain.repository.base.ISettingsRepository
import app.shosetsu.android.domain.usecases.AddCategoryUseCase
import app.shosetsu.android.domain.usecases.InstallExtensionUseCase
import app.shosetsu.android.domain.usecases.StartRepositoryUpdateManagerUseCase
import app.shosetsu.lib.Novel
import app.shosetsu.lib.Version
import app.shosetsu.lib.exceptions.InvalidMetaDataException
import kotlinx.coroutines.delay
import kotlinx.serialization.ExperimentalSerializationApi
import org.acra.ACRA
import org.kodein.di.DI
import org.kodein.di.DIAware
import org.kodein.di.android.closestDI
import org.kodein.di.instance
import java.io.BufferedInputStream
import java.io.IOException
import java.io.InputStream
import java.net.SocketTimeoutException
import java.util.zip.GZIPInputStream

/*
 * This file is part of Shosetsu.
 *
 * Shosetsu is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * Shosetsu is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU General Public License for more details.
 *
 * You should have received a copy of the GNU General Public License
 * along with Shosetsu.  If not, see <https://www.gnu.org/licenses/>.
 */

/**
 * 21 / 01 / 2021
 */
class RestoreBackupWorker(appContext: Context, params: WorkerParameters) : CoroutineWorker(
	appContext,
	params
), DIAware, NotificationCapable {
	override val di: DI by closestDI(applicationContext)

	private val backupRepo by instance<IBackupRepository>()
	private val extensionsRepoRepo by instance<IExtensionRepoRepository>()
	private val initializeExtensionsUseCase by instance<StartRepositoryUpdateManagerUseCase>()
	private val extensionsRepo by instance<IExtensionsRepository>()
	private val installExtension: InstallExtensionUseCase by instance()
	private val novelsRepo by instance<INovelsRepository>()
	private val novelPinsRepo by instance<INovelPinsRepository>()
	private val novelsSettingsRepo by instance<INovelSettingsRepository>()
	private val novelVoiceCastRepo by instance<INovelVoiceCastRepository>()
	private val settingsRepo by instance<ISettingsRepository>()
	private val chaptersRepo by instance<IChaptersRepository>()
	private val chapterHistoryRepo by instance<ChapterHistoryRepository>()
	private val categoriesRepo by instance<ICategoryRepository>()
	private val novelCategoriesRepo by instance<INovelCategoryRepository>()
	private val addCategoryUseCase by instance<AddCategoryUseCase>()
	override val baseNotificationBuilder: NotificationCompat.Builder
		get() = notificationBuilder(applicationContext, Notifications.CHANNEL_BACKUP)
			.setSubText(getString(R.string.restore_notification_subtitle))
			.setSmallIcon(Icons.Outlined.Restore)
			.setOnlyAlertOnce(true)
			.setOngoing(true)

	override val notificationManager: NotificationManagerCompat by notificationManager()
	override val notifyContext: Context = appContext
	override val defaultNotificationID: Int = ID_RESTORE

	@Throws(IOException::class)
	private fun unGZip(content: ByteArray) =
		GZIPInputStream(content.inputStream())

	/**
	 * Loads a backup via the [Uri] provided by Androids file selection
	 */
	@Throws(NullContentResolverException::class)
	private fun loadBackupFromUri(uri: Uri): BackupEntity {
		val contentResolver =
			applicationContext.contentResolver ?: throw NullContentResolverException()

		val inputStream = contentResolver.openInputStream(uri)
		val bis = BufferedInputStream(inputStream)
		return BackupEntity(bis.readBytes())
	}

	private fun isBase64Encoded(inputStream: InputStream): Boolean {
		val buffer = ByteArray(4)
		inputStream.mark(4)
		val bytesRead = inputStream.read(buffer)
		inputStream.reset()
		if (bytesRead >= 4) {
			val content = String(buffer)
			return content.matches(Regex("[A-Za-z0-9+/=]+"))
		}
		return false
	}

	@OptIn(ExperimentalSerializationApi::class)
	@Throws(IOException::class)
	override suspend fun doWork(): Result {
		logI("Starting restore")
		val backupUri = inputData.getString(BACKUP_URI_KEY)?.toUri()

		if (backupUri == null) {
			logE("null backupUri, cannot restore")
			return Result.failure()
		}

		notify(R.string.restore_notification_content_starting)
		val backupEntity = try {
			loadBackupFromUri(backupUri)
		} catch (e: Exception) {//TODO specify
			with(e) {
				logE(" $message", e)
				notify("$message $e") {
					setNotOngoing()
					addReportErrorAction(
						applicationContext,
						defaultNotificationID,
						e
					)
				}
				return Result.failure()
			}
		}

		// Decode encrypted string to bytes via Base64
		notify(R.string.restore_notification_content_decoding_string)
		val decodedBytes: ByteArray = if (isBase64Encoded(backupEntity.content.inputStream())) {
			Base64.decode(backupEntity.content, Base64.DEFAULT)
		} else {
			// assume gzipped
			backupEntity.content
		}

		// Unzip bytes to a string via gzip
		notify(R.string.restore_notification_content_unzipping_bytes)


		unGZip(decodedBytes).use { stream ->
			val metaInfo = backupJSON.decodeSafeFromStream<MetaBackupEntity>(stream)

			// Reads the version line from the json, if it does not exist the process fails

			val metaVersion: String =
				metaInfo.version ?: return Result.failure()
					.also {
						logE(MESSAGE_LOG_JSON_MISSING)
						notify(R.string.restore_notification_content_missing_key) { setNotOngoing() }
					}


			// Checks if the version is compatible
			logV("Version in backup: $metaVersion")

			if (Version(VERSION_BACKUP).major != Version(metaVersion).major) {
				logE(MESSAGE_LOG_JSON_OUTDATED)
				notify(R.string.restore_notification_content_text_outdated) { setNotOngoing() }
				return Result.failure()
			}
		}

		unGZip(decodedBytes).use { stream ->
			val backup = backupJSON.decodeSafeFromStream<FleshedBackupEntity>(stream)
			restoreAudiobookSettings(backup)

			notify("Adding categories")
			val currentCategories = categoriesRepo.getCategories()
			val categoryOrderToCategoryIds =
				backup.categories.sortedBy { it.order }.associate { backupCategory ->
					val currentCategory = currentCategories.find { backupCategory.name == it.name }
					backupCategory.order to if (currentCategory != null) {
						currentCategory.id!!
					} else {
						addCategoryUseCase(backupCategory.name)
					}
				}

			notify("Adding repositories")
			// Adds the repositories
			val oldRepositories = extensionsRepoRepo.loadRepositories()
			val idMap = backup.repos.map { (id, url, name) ->
				notify("") {
					setContentTitle(getString(R.string.restore_notification_title_adding_repos))
					setContentText("$name\n$url")
				}
				oldRepositories.find { it.url == url }?.let {
					logI("Repository already exists, skipping")
					return@map id to it.id
				}
				try {
					return@map id to extensionsRepoRepo.addRepository(
						url,
						name,
					).toInt()
				} catch (e: SQLiteException) {
					logE("Failed to add repo", e)
					// its likely constraint, we can ignore it
					return@map null to null
				}
			}.filter { it.first != null }.toMap()

			notify("Loading repository data")
			// Load the data from the repositories
			initializeExtensionsUseCase()

			// Install the extensions
			val extensions = extensionsRepo.loadRepositoryExtensions()

			backup.extensions.forEach {
				restoreExtension(
					idMap[it.repoId],
					extensions,
					it,
					categoryOrderToCategoryIds
				)
			}
		}


		notify(R.string.restore_notification_content_completed)
		{
			setNotOngoing()
		}
		logI("Completed restore")
		return Result.success()
	}

	/**
	 * @param isRetry If this is a recurssion
	 */
	private suspend fun restoreExtension(
		repoId: Int?,
		extensions: List<GenericExtensionEntity>,
		backupExtensionEntity: BackupExtensionEntity,
		categoryOrderToCategoryIds: Map<Int, Int>,
		isRetry: Boolean = false
	) {
		val extensionID = backupExtensionEntity.id
		val backupNovels = backupExtensionEntity.novels
		logI("$extensionID")
		val extensionEntity = extensions.find { (repoId == null || it.repoID == repoId) && it.id == extensionID }
		if (extensionEntity == null) {
			//TODO this should probably be handled
			notify(
				getString(R.string.restore_notification_content_extension_not_found) + " $extensionID",
				notificationId = extensionID
			)
			logE("Extension not found")
			return
		}
		// Install the extension
		if (!extensionsRepo.isExtensionInstalled(extensionEntity)) {
			logI("Installing extension $extensionID via repo ${extensionEntity.repoID}")
			notify(getString(R.string.installing) + " ${extensionEntity.id} | ${extensionEntity.name}")
			try {
				installExtension(extensionEntity)
			} catch (e: InvalidMetaDataException) {
				notify(
					getString(R.string.worker_extension_install_error_lua) + " ${extensionEntity.id} | ${extensionEntity.name}",
					notificationId = extensionID
				)
				return
			} catch (e: SocketTimeoutException) {
				notify(
					getString(
						// change string if this is a retry or not
						if (isRetry) {
							R.string.worker_extension_install_error_network_retried
						} else {
							R.string.worker_extension_install_error_network
						},
						e.message ?: e.javaClass.simpleName,
						extensionEntity.id,
						extensionEntity.name
					),
					notificationId = extensionID
				)

				// Only retry once
				if (!isRetry) {
					restoreExtension(repoId, extensions, backupExtensionEntity, categoryOrderToCategoryIds, true)
				}

				return
			} catch (e: Exception) {
				notify(
					getString(R.string.worker_extension_install_error_lua) + " ${extensionEntity.id} | ${extensionEntity.name}",
					notificationId = extensionID
				)
				ACRA.errorReporter.handleSilentException(e)
				return
			}
		} else {
			logI("Extension is installed, moving on")
		}

		logI("Restoring extension novels")
		backupNovels.forEach novelLoop@{ novelEntity ->
			try {
				restoreNovel(
					extensionID,
					novelEntity,
					categoryOrderToCategoryIds
				)
			} catch (e: Exception) {
				e.printStackTrace()
			}
		}
	}

	@Throws(Exception::class)
	private suspend fun restoreNovel(
		extensionID: Int,
		backupNovelEntity: BackupNovelEntity,
		categoryOrderToCategoryIds: Map<Int, Int>
	) {
		logV("$extensionID, ${backupNovelEntity.url}")
		val bNovelURL = backupNovelEntity.url
		val name = backupNovelEntity.name
		val bChapters = backupNovelEntity.chapters
		val bSettings = backupNovelEntity.settings

		logI(name)

		var targetNovelID = novelsRepo.loadNovelId(bNovelURL, extensionID) ?: -1
		if (targetNovelID == -1) {
			notify(R.string.restore_notification_content_novel_load) {
				setContentTitle(name)
			}

			val siteNovel = NovelEntity(
				id = null,
				url = backupNovelEntity.url,
				extensionID = extensionID,
				bookmarked = backupNovelEntity.bookmarked,
				loaded = backupNovelEntity.loaded,
				title = backupNovelEntity.name,
				imageURL = backupNovelEntity.imageURL,
				description = backupNovelEntity.description,
				language = backupNovelEntity.language,
				genres = backupNovelEntity.genres,
				authors = backupNovelEntity.authors,
				artists = backupNovelEntity.artists,
				tags = backupNovelEntity.tags,
				status = backupNovelEntity.status
			)

			notify(R.string.restore_notification_content_novel_save) {
				setContentTitle(name)
			}
			novelsRepo.insertReturnStripped(
				siteNovel
			)?.let { (id) ->
				targetNovelID = id
			}
		} else {
			if (backupNovelEntity.bookmarked) {
				novelsRepo.getNovel(targetNovelID)
					?.copy(bookmarked = true)
					?.let { novelsRepo.update(it) }
			}
		}

		// if the ID is still -1, return
		if (targetNovelID == -1) {
			logE("Could not find novel, even after injecting, aborting")
			return
		}

		notify(R.string.restore_notification_content_novel_chapters_save) {
			setContentTitle(name)
		}
		try {
			chaptersRepo.insertBackupChaptersIfEmpty(targetNovelID, extensionID, bChapters)
		} catch (e: Exception) {//TODO Specify
			logE("Failed to handle chapters", e)
			ACRA.errorReporter.handleSilentException(e)
		}

		notify(R.string.restore_notification_content_chapters_load)
		{
			setContentTitle(name)
		}

		// get the chapters
		val repoChapters = chaptersRepo.getChapters(targetNovelID)

		val chapterMap = buildMap {
			bChapters.forEach { backupChapter ->
				repoChapters.find { it.url == backupChapter.url }?.let { repoChapter ->
					this[backupChapter] = repoChapter
				}
			}
		}

		chaptersRepo.restoreBackup(chapterMap)
		chapterHistoryRepo.restoreBackup(chapterMap)

		notify(R.string.restore_notification_content_settings_restore)
		{
			setContentTitle(name)
			removeProgress()
		}

		val settingEntity = try {
			novelsSettingsRepo.get(targetNovelID)
		} catch (e: Exception) {// TODO specify
			logE("Failed to load novel settings")
			ACRA.errorReporter.handleSilentException(e)
			return
		}

		if (settingEntity == null) {
			logI("Inserting novel settings")
			novelsSettingsRepo.insert(
				NovelSettingEntity(
					targetNovelID,
					sortType = bSettings.sortType,
					showOnlyReadingStatusOf = bSettings.showOnlyReadingStatusOf,
					showOnlyBookmarked = bSettings.showOnlyBookmarked,
					showOnlyDownloaded = bSettings.showOnlyDownloaded,
					showOnlyString = bSettings.showOnlyString,
					reverseOrder = bSettings.reverseOrder,
				)
			)
		} else {
			novelsSettingsRepo.update(
				settingEntity.copy(
					sortType = bSettings.sortType,
					showOnlyReadingStatusOf = bSettings.showOnlyReadingStatusOf,
					showOnlyBookmarked = bSettings.showOnlyBookmarked,
					showOnlyDownloaded = bSettings.showOnlyDownloaded,
					showOnlyString = bSettings.showOnlyString,
					reverseOrder = bSettings.reverseOrder,
				)
			)
		}

		notify(R.string.restore_notification_content_categories_restore) {
			setContentTitle(name)
		}
		val novelCategories = try {
			novelCategoriesRepo.getNovelCategoriesFromNovel(targetNovelID)
		} catch (e: Exception) {// TODO specify
			logE("Failed to load novel categories")
			ACRA.errorReporter.handleSilentException(e)
			return
		}

		if (novelCategories.isEmpty()) {
			logI("Inserting novel categories")
			novelCategoriesRepo.setNovelCategories(
				backupNovelEntity.categories.map {
					NovelCategoryEntity(
						targetNovelID,
						categoryOrderToCategoryIds[it]!!
					)
				}
			)
		} else {
			val existingNovelCategories = novelCategories.map { it.categoryID }
			novelCategoriesRepo.setNovelCategories(
				backupNovelEntity.categories.mapNotNull {
					val category = categoryOrderToCategoryIds[it]
					if (category == null || it in existingNovelCategories)
						return@mapNotNull null

					NovelCategoryEntity(
						targetNovelID,
						categoryOrderToCategoryIds[it]!!
					)
				}
			)
		}

		if (backupNovelEntity.pinned) {
			try {
				novelPinsRepo.updateOrInsert(NovelPinEntity(targetNovelID, true))
			} catch (ignored: SQLiteException) {
				// TODO how to handle this issue?
			}
		}

		backupNovelEntity.voiceCast.forEach { cast ->
			novelVoiceCastRepo.upsert(
				NovelVoiceCastEntity(
					novelId = targetNovelID,
					characterKey = cast.characterKey,
					displayName = cast.displayName,
					voicePackId = cast.voicePackId,
				)
			)
		}

		delay(500) // Delay things a bit
	}

	private suspend fun restoreAudiobookSettings(backup: FleshedBackupEntity) {
		val settings = backup.audiobookSettings
		settings.backend?.let { settingsRepo.setString(SettingKey.ReaderTtsBackend, it) }
		settings.narratorVoice?.let { settingsRepo.setString(SettingKey.ReaderNarratorVoice, it) }
		settings.unknownVoice?.let { settingsRepo.setString(SettingKey.ReaderUnknownVoice, it) }
		settings.linePause?.let { settingsRepo.setInt(SettingKey.ReaderTtsLinePause, it) }
		settings.paragraphPause?.let { settingsRepo.setInt(SettingKey.ReaderTtsParagraphPause, it) }
		settings.nextChapter?.let { settingsRepo.setBoolean(SettingKey.ReaderNextChapter, it) }
		settings.nextChapterAlert?.let {
			settingsRepo.setBoolean(SettingKey.ReaderNextChapterAlert, it)
		}
		settings.systemEngine?.let { settingsRepo.setString(SettingKey.ReaderEngine, it) }
		settings.systemLanguage?.let { settingsRepo.setString(SettingKey.ReaderLanguage, it) }
		settings.systemVoice?.let { settingsRepo.setString(SettingKey.ReaderVoice, it) }
		settings.speed?.let { settingsRepo.setFloat(SettingKey.ReaderSpeed, it) }
		settings.pitch?.let { settingsRepo.setFloat(SettingKey.ReaderPitch, it) }
	}

	/**
	 * Manager of [BackupWorker]
	 */
	class Manager(context: Context) : CoroutineWorkerManager(context) {

		override suspend fun getCount(): Int =
			getWorkerInfoList().size

		/**
		 * Returns the status of the service.
		 *
		 * @return true if the service is running, false otherwise.
		 */
		override suspend fun isRunning(): Boolean = try {
			// Is this running
			val a = (getWorkerState() == WorkInfo.State.RUNNING)

			// Don't run if update is being installed
			val b = !AppUpdateInstallWorker.Manager(context).isRunning()
			a && b
		} catch (e: Exception) {
			false
		}

		override suspend fun getWorkerState(index: Int) =
			getWorkerInfoList().getOrNull(index)?.state

		override suspend fun getWorkerInfoList(): List<WorkInfo> =
			workerManager.getWorkInfosForUniqueWork(RESTORE_WORK_ID).await()

		/**
		 * Starts the service. It will be started only if there isn't another instance already
		 * running.
		 */
		override fun start(data: Data) {
			launchIO {
				logI(LogConstants.SERVICE_NEW)
				workerManager.enqueueUniqueWork(
					RESTORE_WORK_ID,
					ExistingWorkPolicy.REPLACE,
					OneTimeWorkRequestBuilder<RestoreBackupWorker>(
					).setInputData(data).build()
				)
				logI(
					"Worker State ${
						workerManager.getWorkInfosForUniqueWork(RESTORE_WORK_ID)
							.await()[0].state
					}"
				)
			}
		}

		/**
		 * Stops the service.
		 */
		override fun stop(): Operation =
			workerManager.cancelUniqueWork(RESTORE_WORK_ID)
	}

	companion object {
		private const val MESSAGE_LOG_JSON_MISSING = "BACKUP JSON DOES NOT CONTAIN KEY 'version'"


		private const val MESSAGE_LOG_JSON_OUTDATED = "BACKUP JSON MISMATCH"

		/**
		 * URI of the backup file
		 */
		const val BACKUP_URI_KEY = "BACKUP_URI"
	}
}

/**
 * Inserts the chapters of a backup into a novel that has none stored.
 *
 * Browsing or searching a source already stores its novels, without chapters.
 * A novel existing therefore does not mean there are chapters to restore progress onto.
 *
 * Novels that do have chapters are left alone, as [IChaptersRepository.handleChapters] would
 * remove those the backup does not know of.
 */
internal suspend fun IChaptersRepository.insertBackupChaptersIfEmpty(
	novelID: Int,
	extensionID: Int,
	chapters: List<BackupChapterEntity>,
) {
	if (chapters.isEmpty() || getChapters(novelID).isNotEmpty()) return

	handleChapters(
		novelID = novelID,
		extensionID = extensionID,
		list = chapters.mapIndexed { index, chapter ->
			Novel.Chapter(
				title = chapter.name,
				link = chapter.url,
				release = chapter.releaseDate.orEmpty(),
				order = chapter.order?.takeUnless { it.isNaN() } ?: index.toDouble()
			)
		}
	)
}
