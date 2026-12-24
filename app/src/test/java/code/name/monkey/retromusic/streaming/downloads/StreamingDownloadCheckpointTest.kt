package code.name.monkey.retromusic.streaming.downloads

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class StreamingDownloadCheckpointTest {
    @get:Rule val temporary = TemporaryFolder()

    @Test fun completedTransferAndConversionSurviveProcessRecreation() {
        val directory = temporary.newFolder()
        val source = File(directory, "source.webm").apply { writeText("complete media bytes") }
        val audio = File(directory, "audio.m4a").apply { writeText("complete audio bytes") }
        val output = File(directory, "result.mp4").apply { writeText("muxed bytes") }
        val checkpoint = StreamingDownloadCheckpoint(directory)
        checkpoint.savePrepared(StreamingDownloadCheckpoint.Prepared(source, audio, 128))
        checkpoint.saveConverted(output)
        val restored = StreamingDownloadCheckpoint(directory)
        assertEquals(source, restored.prepared()?.source)
        assertEquals(audio, restored.prepared()?.audio)
        assertEquals(128, restored.prepared()?.bitrateKbps)
        assertEquals(output, restored.converted())
    }

    @Test fun truncatedOrUncommittedEncodeIsNeverReused() {
        val directory = temporary.newFolder()
        val output = File(directory, "result.mp3").apply { writeText("partial") }
        val checkpoint = StreamingDownloadCheckpoint(directory)
        assertNull(checkpoint.converted())
        checkpoint.saveConverted(output)
        output.writeText("cut")
        assertNull(checkpoint.converted())
    }

    @Test fun missingCompanionTrackInvalidatesTransferCheckpoint() {
        val directory = temporary.newFolder()
        val source = File(directory, "source.mp4").apply { writeText("video") }
        val audio = File(directory, "audio.m4a").apply { writeText("audio") }
        val checkpoint = StreamingDownloadCheckpoint(directory)
        checkpoint.savePrepared(StreamingDownloadCheckpoint.Prepared(source, audio, 64))
        audio.delete()
        assertNull(checkpoint.prepared())
    }

    @Test fun enginesHaveSeparateMp3WorkButShareUnconvertedWork() {
        val mp3 = StreamingDownloadChoice("mp3-128", "140", "audio/mpeg", "mp3", mp3BitrateKbps = 128)
        assertNotEquals(StreamingDownloadsRepository.workName("abcdefghijk", mp3, StreamingMp3Engine.FAST),
            StreamingDownloadsRepository.workName("abcdefghijk", mp3, StreamingMp3Engine.FIDELITY))
        val native = mp3.copy(id = "140", mp3BitrateKbps = 0)
        assertEquals(StreamingDownloadsRepository.workName("abcdefghijk", native, StreamingMp3Engine.FAST),
            StreamingDownloadsRepository.workName("abcdefghijk", native, StreamingMp3Engine.FIDELITY))
    }
}
