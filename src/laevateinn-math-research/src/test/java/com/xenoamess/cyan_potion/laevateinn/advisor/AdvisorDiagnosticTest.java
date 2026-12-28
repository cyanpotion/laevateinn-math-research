package com.xenoamess.cyan_potion.laevateinn.advisor;

import com.xenoamess.cyan_potion.laevateinn.advisor.Advisor.Diagnostic;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import static org.junit.jupiter.api.Assertions.assertEquals;

class AdvisorDiagnosticTest {
    @ParameterizedTest
    @CsvSource({
            "0, headers_interrupted, headers_timeout, HEADERS_TIMEOUT",
            "0, headers_interrupted, headers_io, HEADERS_IO",
            "200, stream_stalled, stream_silence_timeout, STREAM_SILENCE_TIMEOUT",
            "200, stream_stalled, stream_progress_timeout, STREAM_PROGRESS_TIMEOUT",
            "200, stream_stalled, stream_eof_timeout, STREAM_EOF_TIMEOUT",
            "200, body_interrupted, stream_read_timeout, STREAM_READ_TIMEOUT",
            "200, body_interrupted, stream_read_eof, TRUNCATED_BODY",
            "200, body_interrupted, stream_read_socket, SOCKET_INTERRUPTED",
            "200, body_interrupted, stream_read_reset, SOCKET_RESET",
            "200, body_interrupted, stream_read_closed, SOCKET_CLOSED",
            "503, body_interrupted, stream_read_reset, DISCONNECTED",
            "200, body_interrupted, stream_read_reset_after_completed, RESET_AFTER_COMPLETION",
            "200, body_interrupted, stream_read_reset_after_completed_done, RESET_AFTER_DONE",
            "200, body_interrupted, stream_read_reset_after_done_only, RESET_DONE_ONLY",
            "200, body_interrupted, stream_read_timeout_after_completed, INTERRUPTED_AFTER_COMPLETION",
            "200, body_interrupted, stream_read_io_after_completed_done, INTERRUPTED_AFTER_DONE",
            "200, body_interrupted, stream_read_eof_after_done_only, INTERRUPTED_DONE_ONLY",
            "503, body_interrupted, stream_read_reset_after_completed, DISCONNECTED",
            "200, body_interrupted, stream_read_other_after_completed, DISCONNECTED",
            "200, body_interrupted, stream_read_reset_after_completed_extra, DISCONNECTED",
            "200, other, stream_read_reset_after_completed, UNKNOWN",
            "200, missing_completion, stream_missing_completion, MISSING_COMPLETION",
            "200, missing_completion, stream_truncated_event, TRUNCATED_EVENT",
            "200, missing_completion, stream_trailing_event, TRAILING_EVENT",
            "200, headers_interrupted, headers_timeout, UNKNOWN",
            "0, headers_interrupted, private, UNKNOWN",
            "200, stream_stalled, stream, DEADLINE",
            "200, body_interrupted, stream_read_io, DISCONNECTED",
            "502, body_interrupted, stream_read_eof, DISCONNECTED",
            "200, missing_completion, stream, MISSING_COMPLETION",
            "200, conflicting_event, stream_read_eof, PROTOCOL",
            "200, private, stream_progress_timeout, UNKNOWN"
    })
    void onlyMatchingTransportEvidenceIdentifiesTheInterruption(int status, String code, String shape,
                                                               Diagnostic expected) {
        assertEquals(expected, Diagnostic.interrupted(status, code, shape));
    }
}
