package app.shosetsu.android.backend.tts

import app.shosetsu.android.view.uimodels.model.reader.TTSPlayback
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class NarrationFinishTest {
	@Test
	fun finishStopsPlaybackAfterTheLastSentence() = runBlocking {
		val controller = NarrationPlaybackController(FakeEngine())
		val finished = async(start = CoroutineStart.UNDISPATCHED) {
			controller.queueFinished.first()
		}
		controller.submit(plan("one", "two"))
		val chapterId = withTimeout(3_000) { finished.await() }

		assertFalse(controller.finish(chapterId + 1))
		assertEquals(TTSPlayback.Playing, controller.playback.value)
		assertTrue(controller.finish(chapterId))
		assertEquals(TTSPlayback.Stopped, controller.playback.value)
		assertEquals(-1, controller.chapterId)
	}

	@Test
	fun finishDoesNothingBeforeTheQueueEnds() = runBlocking {
		val engine = FakeEngine(holdOn = "two")
		val controller = NarrationPlaybackController(engine)
		controller.submit(plan("one", "two"))
		withTimeout(3_000) { engine.holding.await() }

		assertFalse(controller.finish(4))
		assertEquals(TTSPlayback.Playing, controller.playback.value)
		controller.stop()
	}

	private fun plan(vararg text: String) = NarrationPlan(
		chapterId = 4,
		novelId = 9,
		title = "Chapter",
		items = text.map {
			NarrationQueueItem(it, it, "Narrator", SpeechRequest(it, 1f, 1f, "voice"), "neural", 0)
		},
		systemEngine = "",
		systemLanguage = "",
		systemVoice = "",
	)

	private class FakeEngine(private val holdOn: String? = null) : NarrationEngine {
		override var systemEngine: String = ""
		override var systemLanguage: String = ""
		override var systemVoice: String = ""
		val holding = CompletableDeferred<Unit>()

		override suspend fun play(request: SpeechRequest, backend: String): SpeechResult {
			if (request.text == holdOn) {
				holding.complete(Unit)
				CompletableDeferred<Unit>().await()
			}
			return SpeechResult.Completed
		}

		override fun prefetch(request: SpeechRequest, backend: String) = Unit

		override fun stop() = Unit
	}
}
