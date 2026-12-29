package app.shosetsu.android.backend.tts

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class NarrationNoticeTest {
	private val request = SpeechRequest("Next chapter", 1f, 1f, "")

	@Test
	fun speechFailureIsReportedInsteadOfThrown() = runBlocking {
		val failures = ArrayList<Int>()

		ThrowingEngine(TtsFailure(-7)).playNotice(request, "system") { failures += it }

		assertEquals(listOf(-7), failures)
	}

	@Test
	fun cancellationStillPropagates() {
		val failures = ArrayList<Int>()

		assertThrows(CancellationException::class.java) {
			runBlocking {
				ThrowingEngine(CancellationException("stopped"))
					.playNotice(request, "system") { failures += it }
			}
		}

		assertEquals(emptyList<Int>(), failures)
	}

	private class ThrowingEngine(private val failure: Exception) : NarrationEngine {
		override var systemEngine: String = ""
		override var systemLanguage: String = ""
		override var systemVoice: String = ""

		override suspend fun play(request: SpeechRequest, backend: String): SpeechResult =
			throw failure

		override fun prefetch(request: SpeechRequest, backend: String) = Unit

		override fun stop() = Unit
	}
}
